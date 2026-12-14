// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** A write would replace or remove a save that is locked in the vault (E2-C). Nothing was changed. */
class VaultLockedException(val id: String) : IOException("locked in the vault: $id")

/**
 * Vault data of one save (E2-C lock, E2-D name / tags / note / important). [id] is the save's stable id: a save state's
 * [StateHeader.stableId], `sav:<file>` for a SAV backup, `backup:<file>` for a full backup. Never a slot number.
 */
data class VaultEntry(
    val id: String,
    /** SHA-256 recorded when the save was locked (integrity check); null = not locked. */
    val lockedSha: String? = null,
    val lockedAt: Long? = null,
    val name: String? = null,
    val tags: List<String> = emptyList(),
    val note: String? = null,
    val important: Boolean = false,
    val updatedAt: Long = 0,
) {
    val locked: Boolean get() = lockedSha != null
    val hasInfo: Boolean get() = name != null || tags.isNotEmpty() || note != null || important
}

/** One line of the vault history (lock, unlock, refused overwrite / delete, restore …). */
data class VaultHistory(val at: Long, val event: String, val id: String, val detail: String)

/**
 * The save vault of one game (`<gamedata>/<contentId>/vault/`, public mirror `SaveStates/…/vault-meta.txt` and
 * `vault-history.txt`), or of the full backups (`files/vault/`). Locks are enforced by the stores that write saves
 * ([SlotStore], [BackupStore], [GameDataStore.clearSaves]), not by the screens: a locked save is never overwritten,
 * rotated out, imported over or deleted until it is unlocked. The in-game SAV is never locked and always written.
 *
 * meta.txt is a [KeyValue] file with keys `<id>|<field>`; history.txt has one tab-separated line per event.
 */
class VaultStore(val dir: File, private val faults: FaultInjector = FaultInjector.None, private val clock: () -> Long = System::currentTimeMillis) {
    companion object {
        /** Allowed ids: never contain the key separators, never a path. */
        val ID = Regex("[A-Za-z0-9:._-]{1,160}")
        const val HISTORY_MAX = 1000
        const val TAG_MAX = 12
        const val TEXT_MAX = 2000
        private val locks = ConcurrentHashMap<String, Any>()

        fun savId(backupFileName: String) = "sav:" + backupFileName.removeSuffix(".meta")
        fun backupId(fileName: String) = "backup:$fileName"
        fun newSaveId(): String = "s-" + java.util.UUID.randomUUID().toString().replace("-", "").take(24)

        /**
         * Whether the private file [target] (a save state slot file or its fall-back, a SAV backup or its description)
         * holds a save locked in its game's vault. Used by restore so a locked save is never replaced.
         */
        fun lockedTarget(target: File): Boolean {
            val parent = target.parentFile ?: return false
            val game = parent.parentFile ?: return false
            val vault = VaultStore(File(game, "vault"))
            return when {
                parent.name == "states" && target.name.startsWith("slot-") && (target.name.endsWith("." + StateContainer.EXTENSION) || target.name.endsWith(".prev")) -> {
                    val h = (bytesOrNull(target)?.let { StateContainer.decode(it) } as? StateDecode.Ok)?.file?.header ?: return false
                    vault.isLocked(h.stableId)
                }
                parent.name == "backups" && target.name.startsWith("b-") -> vault.isLocked(savId(target.name))
                else -> false
            }
        }

        internal fun cleanTag(t: String) = t.trim().replace(",", " ").replace("|", " ").take(40)
        internal fun cleanText(t: String) = t.replace("\t", " ").take(TEXT_MAX)
    }

    val metaFile = File(dir, "meta.txt")
    val historyFile = File(dir, "history.txt")
    private val lock: Any = locks.computeIfAbsent(dir.absolutePath) { Any() }

    private fun raw(): Map<String, String> = bytesOrNull(metaFile)?.let { KeyValue.decode(it) } ?: emptyMap()

    private fun parse(raw: Map<String, String>): Map<String, VaultEntry> {
        val byId = LinkedHashMap<String, MutableMap<String, String>>()
        for ((k, v) in raw) {
            val id = k.substringBeforeLast('|', "")
            val field = k.substringAfterLast('|')
            if (!ID.matches(id)) continue
            byId.getOrPut(id) { HashMap() }[field] = v
        }
        return byId.mapValues { (id, m) ->
            VaultEntry(
                id = id,
                lockedSha = m["locked"]?.takeIf { it.isNotEmpty() },
                lockedAt = m["lockedAt"]?.toLongOrNull(),
                name = m["name"]?.takeIf { it.isNotEmpty() },
                tags = m["tags"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty(),
                note = m["note"]?.takeIf { it.isNotEmpty() },
                important = m["important"] == "true",
                updatedAt = m["updated"]?.toLongOrNull() ?: 0,
            )
        }
    }

    private fun encode(e: VaultEntry, into: MutableMap<String, String>) {
        val id = e.id
        e.lockedSha?.let { into["$id|locked"] = it; into["$id|lockedAt"] = (e.lockedAt ?: 0).toString() }
        e.name?.let { into["$id|name"] = it }
        if (e.tags.isNotEmpty()) into["$id|tags"] = e.tags.joinToString(",")
        e.note?.let { into["$id|note"] = it }
        if (e.important) into["$id|important"] = "true"
        if (e.updatedAt > 0) into["$id|updated"] = e.updatedAt.toString()
    }

    private fun writeAll(entries: Collection<VaultEntry>) {
        val m = LinkedHashMap<String, String>()
        for (e in entries.sortedBy { it.id }) if (e.locked || e.hasInfo) encode(e, m)
        if (m.isEmpty() && !metaFile.exists()) return
        dir.mkdirs()
        AtomicFiles.write(metaFile, KeyValue.encode(m), faults)
    }

    fun all(): Map<String, VaultEntry> = synchronized(lock) { parse(raw()) }
    fun entry(id: String): VaultEntry? = all()[id]
    fun isLocked(id: String): Boolean = entry(id)?.locked == true
    fun lockedIds(): Set<String> = all().values.filter { it.locked }.map { it.id }.toSet()

    /** Changes one entry under the lock; an entry left with no lock and no info is removed. */
    fun update(id: String, change: (VaultEntry) -> VaultEntry): VaultEntry = synchronized(lock) {
        require(ID.matches(id)) { "bad vault id" }
        val all = parse(raw()).toMutableMap()
        val next = change(all[id] ?: VaultEntry(id))
        all[id] = next
        writeAll(all.values)
        next
    }

    fun lock(id: String, sha256: String): VaultEntry = update(id) { it.copy(lockedSha = sha256, lockedAt = clock()) }.also { record("LOCK", id, "") }
    fun unlock(id: String): VaultEntry = update(id) { it.copy(lockedSha = null, lockedAt = null) }.also { record("UNLOCK", id, "") }

    /** E2-D: name, tags, note, important flag. */
    fun setInfo(id: String, name: String?, tags: List<String>, note: String?, important: Boolean): VaultEntry = update(id) {
        it.copy(
            name = name?.let(::cleanText)?.trim()?.takeIf(String::isNotEmpty)?.take(80),
            tags = tags.map(::cleanTag).filter { t -> t.isNotEmpty() }.distinct().take(TAG_MAX),
            note = note?.let(::cleanText)?.takeIf { n -> n.isNotBlank() },
            important = important,
            updatedAt = clock(),
        )
    }

    /** Drops the info of a save that no longer exists (never a locked entry). */
    fun forget(id: String) = synchronized(lock) {
        val all = parse(raw()).toMutableMap()
        val e = all[id] ?: return@synchronized
        if (e.locked) return@synchronized
        all.remove(id)
        writeAll(all.values)
    }

    /** Copies name / tags / note / important (never the lock) to a new id: the copy of a save is a new save. */
    fun copyInfo(from: String, to: String) {
        val src = entry(from) ?: return
        if (!src.hasInfo) return
        update(to) { it.copy(name = src.name, tags = src.tags, note = src.note, important = src.important, updatedAt = clock()) }
        record("COPY", to, from)
    }

    // ---- raw access for restore (exact, so a rolled-back restore leaves the file as it was) -------------------------

    fun setLockRaw(id: String, sha: String, at: Long) { update(id) { it.copy(lockedSha = sha, lockedAt = at) } }
    fun clearLockRaw(id: String) { update(id) { it.copy(lockedSha = null, lockedAt = null) } }
    fun setInfoRaw(id: String, info: VaultEntry?) {
        update(id) { e -> if (info == null) e.copy(name = null, tags = emptyList(), note = null, important = false, updatedAt = 0) else e.copy(name = info.name, tags = info.tags, note = info.note, important = info.important, updatedAt = info.updatedAt) }
    }

    // ---- history -----------------------------------------------------------------------------------------------

    fun history(): List<VaultHistory> = synchronized(lock) { historyLines().mapNotNull(::parseHistory) }

    fun historyLines(): List<String> = bytesOrNull(historyFile)?.toString(Charsets.UTF_8)?.lines()?.filter { it.isNotBlank() }.orEmpty()

    fun record(event: String, id: String, detail: String) {
        runCatching { appendHistory(listOf(historyLine(clock(), event, id, detail))) }
    }

    fun appendHistory(lines: List<String>) = synchronized(lock) {
        val all = (historyLines() + lines.filter { parseHistory(it) != null }).distinct().sortedBy { parseHistory(it)?.at ?: 0 }.takeLast(HISTORY_MAX)
        dir.mkdirs()
        AtomicFiles.write(historyFile, all.joinToString("\n").toByteArray(Charsets.UTF_8), faults)
    }

    fun removeHistory(line: String) = synchronized(lock) {
        val all = historyLines()
        if (line !in all) return@synchronized
        AtomicFiles.write(historyFile, (all - line).joinToString("\n").toByteArray(Charsets.UTF_8), faults)
    }

    fun historyLine(at: Long, event: String, id: String, detail: String) =
        listOf(at.toString(), event.filter { it.isLetterOrDigit() || it == '_' }, id, detail.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').take(200)).joinToString("\t")

    fun parseHistory(line: String): VaultHistory? {
        val p = line.split('\t')
        if (p.size < 3) return null
        val at = p[0].toLongOrNull() ?: return null
        if (!ID.matches(p[2]) || p[1].isEmpty()) return null
        return VaultHistory(at, p[1], p[2], p.getOrElse(3) { "" })
    }
}
