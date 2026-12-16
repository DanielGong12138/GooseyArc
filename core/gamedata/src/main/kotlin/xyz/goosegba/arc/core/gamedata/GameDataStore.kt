// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import xyz.goosegba.arc.core.model.Platform
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * Everything one game owns besides its library entry, under `<root>/<contentId>/` (SAVE_SPEC §1: by the
 * game's stable content id, so it comes back when the same ROM is imported again):
 *
 *     sav/game.sav            in-game save (raw chip image) + game.sav.size (size the core reported)
 *     backups/                multi-generation SAV backups (BackupStore)
 *     states/slot-N.gadevstate  save states, slot 0 = quick save; slot-N.prev = last good copy
 *     states/order            user's slot order (ids, independent of the slot contents)
 *     states/.reserve-N       space reserved for empty slots (SAVE_SPEC §7)
 *     resume/resume.gadevstate  continue point
 *     protect/before-load.gadevstate  progress just before the last load (E3-B "undo load"; local only, never synced)
 *     prefs                   per-game choices (GBA save type, filter, …)
 *     cheats                  cheat list
 */
class GameDataStore(root: File, val contentId: String, private val faults: FaultInjector = FaultInjector.None, private val clock: () -> Long = System::currentTimeMillis) {
    val dir = File(root, contentId)
    val sav = SavStore(File(dir, "sav"), faults)
    /** Save vault (E2-C): locks, names, tags, notes and history of this game's saves. */
    val vault = VaultStore(File(dir, "vault"), faults, clock)
    val backups = BackupStore(File(dir, "backups"), faults, clock, vault)
    val slots = SlotStore(File(dir, "states"), contentId, faults, clock, vault)
    val resume = ResumeStore(File(dir, "resume"), faults)
    /** E3-B: the progress right before the last load, so the load can be undone. Kept on this device only. */
    val beforeLoad = BeforeLoadStore(File(dir, "protect"), faults)
    val prefs = PrefsStore(File(dir, "prefs"), faults)
    val cheats = CheatStore(File(dir, "cheats"), faults)

    /** D-125 §十三: the GBA save type each snapshot was made under (M8-NOTE-01). */
    val saveTypes = SaveTypeLedger(prefs)

    /**
     * Bind the real cartridge before the first import as well as before the first run. An existing
     * unowned image may be from a test core. Keep it outside the active SAV and its restore history;
     * never replace a previous quarantine copy. The owner is committed only after isolation succeeds.
     */
    fun prepareSavForCore(coreId: String) = synchronized(PrefsStore) {
        check(coreId.isNotBlank())
        if (prefs[PrefsStore.SAV_CORE] == coreId) return@synchronized
        val source = sav.file.toPath()
        val kept = if (Files.notExists(source, LinkOption.NOFOLLOW_LINKS)) null else {
            if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) throw IOException("Cannot isolate SAV")
            val base = "${sav.file.name}.mockcore-test"
            var target = source.resolveSibling(base)
            var n = 2
            while (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) target = source.resolveSibling("$base-${n++}")
            faults.before(WriteStep.RENAME, sav.file)
            Files.move(source, target) // no REPLACE_EXISTING, including on a concurrent name collision
        }
        try {
            prefs.set(PrefsStore.SAV_CORE, coreId)
        } catch (e: IOException) {
            if (kept != null) try { Files.move(kept, source) } catch (restore: IOException) { e.addSuppressed(restore) }
            throw e
        }
        sav.forgetReportedSize()
    }

    /** A test save's reported size must not reject or truncate a real first import. */
    fun importSavSize(coreId: String?, nds: Boolean): Int? {
        if (coreId != null && prefs[PrefsStore.SAV_CORE] != coreId) return null
        // The presence of an old file alone cannot establish an FC cartridge's battery flag.
        if (coreId == "fc") return sav.reportedSize()?.takeIf { it == SavRules.FC_BATTERY_BYTES }
        return sav.reportedSize() ?: if (nds) null else sav.size()?.toInt()
    }

    /** A failed pre-import backup leaves the current cartridge and continue point untouched. */
    fun importSav(bytes: ByteArray, coreId: String?): Boolean {
        if (coreId == "fc" && bytes.size != SavRules.FC_BATTERY_BYTES) return false
        if (coreId != null) prepareSavForCore(coreId)
        // A same-size FC import cannot change the chip. Keep its verified size across a failed relaunch.
        val keepFcSize = coreId == "fc" && sav.reportedSize() == bytes.size
        if (backups.create(sav.read(), BackupSource.BEFORE_IMPORT) is BackupResult.Failed) return false
        sav.write(bytes)
        resume.delete()
        if (!keepFcSize) sav.forgetReportedSize()
        return true
    }

    /** D-125: stable ids of every snapshot of this game (slots, their previous copies, the continue point). */
    fun snapshotIds(): List<String> =
        slots.headers().map { it.stableId } + listOfNotNull((resume.read() as? StateDecode.Ok)?.file?.header?.stableId)

    /**
     * D-125 §十三: the player starts with the new save type instead of an older continue point ([held], made under [type]).
     * The continue point is kept, never deleted: it goes into the first empty slot 1–9 under [name] (and stays marked as
     * made under [type], so loading it later asks again); with no empty slot it is kept as
     * `resume/before-type-change-<time>.gadevstate` - a new file every time, never over an earlier kept copy (D-127:
     * a second type change with no free slot replaced the first copy). Returns the slot, or -1 for the kept file. The
     * continue point file itself is left alone here; GameSession only replaces it after this returned (D-127).
     * Throws when nothing could be kept.
     */
    fun keepOldContinuePoint(held: StateFile, name: String, type: GbaSaveType): Int {
        val free = (1 until SlotStore.COUNT).firstOrNull { val i = slots.info(it); i.state == null && i.problem == null }
        if (free != null) {
            val h = slots.save(free, held.header, held.state, held.thumbnail)
            runCatching { vault.setInfo(h.stableId, name, emptyList(), null, false) }
            saveTypes.record(h.stableId, type)
            return free
        }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date())
        var f = File(dir, "resume/before-type-change-$stamp.${StateContainer.EXTENSION}")
        var n = 2
        while (f.exists()) f = File(dir, "resume/before-type-change-$stamp-${n++}.${StateContainer.EXTENSION}")
        AtomicFiles.write(f, StateContainer.encode(held), faults)
        return -1
    }

    /** Anything that counts as "this game has saves" (F-LIB-11 "清除存档…"). */
    fun hasSaves(): Boolean = sav.exists() || backups.list().isNotEmpty() || slots.list().any { it.state != null } || resume.exists()

    /**
     * "清除存档": SAV, backups, save states (incl. reserved space), continue point. Keeps cover, cheats, prefs (SAVE_SPEC §8).
     * Saves locked in the vault are kept (E2-C: unlock first); returns how many were kept.
     */
    fun clearSaves(): Int {
        val locked = vault.lockedIds()
        File(dir, "sav").deleteRecursively()
        File(dir, "resume").deleteRecursively()
        beforeLoad.delete()
        listOf("sav", "resume").forEach { DataEvents.changed(File(dir, it)) }
        if (locked.isEmpty()) {
            File(dir, "backups").deleteRecursively()
            File(dir, "states").deleteRecursively()
            listOf("backups", "states").forEach { DataEvents.changed(File(dir, it)) }
            vault.all().keys.forEach { vault.forget(it) }
            return 0
        }
        val keptBackups = backups.deleteAll()
        val keptSlots = slots.deleteAllUnlocked()
        vault.all().keys.forEach { vault.forget(it) }
        return keptBackups + keptSlots
    }

    /**
     * "清理旧存档" (E2-G): save states last written before [before] and SAV backups made before it, except locked ones
     * and the newest SAV backup (always one left to go back to). The SAV itself and the continue point are never touched.
     */
    fun deleteOld(before: Long, dryRun: Boolean = false): Cleaned {
        var n = 0; var bytes = 0L; var kept = 0
        for (s in slots.list()) {
            val h = s.state ?: continue
            if (h.updatedAt >= before) continue
            val size = File(dir, "states").listFiles().orEmpty().filter { it.name.startsWith("slot-${s.slot}.") }.sumOf { it.length() }
            if (slots.isLocked(s.slot)) kept++ else if (dryRun || slots.delete(s.slot)) { n++; bytes += size } else kept++
        }
        val all = backups.list().sortedByDescending { it.createdAt }
        for (b in all.drop(1)) {
            if (b.createdAt >= before) continue
            val size = b.file.length()
            if (backups.isLocked(b)) kept++ else if (dryRun || backups.delete(b)) { n++; bytes += size } else kept++
        }
        return Cleaned(n, bytes, kept)
    }

    /**
     * "删除全部数据" for this game (E2-G): saves, continue point, SAV backups, save states, cheats, game settings and
     * vault data, except locked saves (they must be unlocked first) with their vault entries and the history about
     * them. The folder itself goes when nothing is left.
     */
    fun deleteAllData(): Cleaned {
        fun files() = if (dir.exists()) dir.walkTopDown().filter { it.isFile }.toList() else emptyList()
        val before = files(); val bytesBefore = before.sumOf { it.length() }
        val kept = clearSaves()
        for (d in listOf("cheats", "prefs")) { File(dir, d).deleteRecursively(); DataEvents.changed(File(dir, d)) }
        val locked = vault.lockedIds()
        if (locked.isEmpty()) { vault.dir.deleteRecursively(); DataEvents.changed(vault.dir) }
        else vault.historyLines().filter { l -> l.split('\t').getOrNull(2) !in locked }.forEach { vault.removeHistory(it) }
        if (files().isEmpty()) { dir.deleteRecursively(); DataEvents.changed(dir) }
        val after = files()
        return Cleaned(before.size - after.size, bytesBefore - after.sumOf { it.length() }, kept)
    }

    /** Everything in this game the vault can lock, with its vault entry (E2-C page, E2-D labels). */
    fun vaultItems(): List<VaultItem> {
        val entries = vault.all()
        val out = ArrayList<VaultItem>()
        for (s in slots.list()) {
            val h = s.state ?: continue
            out += VaultItem.State(h.stableId, entries[h.stableId], s.slot, h, s.thumbnail, s.usedPrevious)
        }
        for (b in backups.list()) {
            val id = VaultStore.savId(b.file.name)
            out += VaultItem.SavBackup(id, entries[id], b)
        }
        return out
    }

    /**
     * Timeline of this game's saves (E2-D), newest first: SAV backups, save states, the continue point, and from the vault
     * history the restores and the saves that were overwritten or deleted. History entries are never loadable.
     */
    fun timeline(): List<TimelineEntry> {
        val out = ArrayList<TimelineEntry>()
        for (i in vaultItems()) out += when (i) {
            is VaultItem.State -> TimelineEntry(i.header.updatedAt, if (i.slot == SlotStore.QUICK) TimelineKind.QUICK_SAVE else TimelineKind.SAVE_STATE, i.id, i, slot = i.slot, damaged = i.fromPrevious)
            is VaultItem.SavBackup -> TimelineEntry(i.backup.createdAt, if (i.backup.source.rotates) TimelineKind.AUTO_BACKUP else TimelineKind.MANUAL_BACKUP, i.id, i, source = i.backup.source, damaged = i.backup.health == BackupHealth.CORRUPT)
        }
        (resume.read() as? StateDecode.Ok)?.file?.header?.let { out += TimelineEntry(it.updatedAt, TimelineKind.CONTINUE_POINT, "resume", null) }
        val live = out.map { it.id }.toSet()
        for (h in vault.history()) {
            val kind = when (h.event) { "RESTORED" -> TimelineKind.RESTORE; "OVERWRITTEN" -> TimelineKind.OVERWRITTEN; "DELETED" -> TimelineKind.DELETED; else -> null } ?: continue
            if (kind != TimelineKind.RESTORE && h.id in live) continue
            out += TimelineEntry(h.at, kind, h.id, null, detail = h.detail)
        }
        return out.sortedByDescending { it.at }
    }

    /** Locks [item] with the checksum it has now. */
    fun lock(item: VaultItem): VaultEntry = vault.lock(item.id, item.sha256)
    fun unlock(item: VaultItem): VaultEntry = vault.unlock(item.id)

    /**
     * Integrity of every locked save (E2-C): it must still exist, decode and have the checksum it had when it was locked.
     * A save made with the test core is "尚未验证" with a real core whatever this says (the caller shows that).
     */
    fun checkLocked(): List<VaultCheck> {
        val items = vaultItems().associateBy { it.id }
        return vault.all().values.filter { it.locked }.map { e ->
            val item = items[e.id]
            val status = when {
                item == null -> VaultCheckStatus.MISSING
                item is VaultItem.SavBackup && item.backup.health == BackupHealth.CORRUPT -> VaultCheckStatus.DAMAGED
                item is VaultItem.State && item.fromPrevious -> VaultCheckStatus.DAMAGED
                item.sha256 != e.lockedSha -> VaultCheckStatus.CHANGED
                else -> VaultCheckStatus.OK
            }
            VaultCheck(e, item, status)
        }
    }

    /** Removes temp files a killed process may have left (start of a session; never during a write). */
    fun cleanInterrupted(): Int = listOf("sav", "backups", "states", "resume").sumOf { AtomicFiles.cleanTemps(File(dir, it)) } + AtomicFiles.cleanTemps(dir)
}

/** A save the vault can lock: a save state in a slot, or a SAV backup. */
sealed interface VaultItem {
    val id: String
    val entry: VaultEntry?
    /** Checksum compared by the integrity check: the snapshot's for a state, the file's for a SAV backup. */
    val sha256: String
    val locked: Boolean get() = entry?.locked == true

    data class State(override val id: String, override val entry: VaultEntry?, val slot: Int, val header: StateHeader, val thumbnail: ByteArray?, val fromPrevious: Boolean) : VaultItem {
        override val sha256: String get() = header.stateSha256
    }
    data class SavBackup(override val id: String, override val entry: VaultEntry?, val backup: Backup) : VaultItem {
        override val sha256: String get() = backup.sha256
    }
}

enum class VaultCheckStatus { OK, CHANGED, DAMAGED, MISSING }

enum class TimelineKind(val loadable: Boolean) {
    SAVE_STATE(true), QUICK_SAVE(true), CONTINUE_POINT(true), AUTO_BACKUP(true), MANUAL_BACKUP(true),
    /** A restore that changed this game (from the vault history). */
    RESTORE(false),
    /** A save that was replaced or deleted: shown, never loadable. */
    OVERWRITTEN(false), DELETED(false),
}

data class TimelineEntry(
    val at: Long,
    val kind: TimelineKind,
    val id: String,
    val item: VaultItem?,
    val slot: Int? = null,
    val source: BackupSource? = null,
    val damaged: Boolean = false,
    val detail: String = "",
) {
    /** Only a save that exists now (and is readable) can be loaded or restored from the timeline. */
    val loadable: Boolean get() = kind.loadable && !damaged
}
data class VaultCheck(val entry: VaultEntry, val item: VaultItem?, val status: VaultCheckStatus)

/** In-game save (SAVE_SPEC §2). */
class SavStore(private val dir: File, private val faults: FaultInjector) {
    val file = File(dir, "game.sav")
    private val sizeFile = File(dir, "game.sav.size")

    fun exists() = file.isFile
    fun read(): ByteArray? = if (file.isFile) file.readBytes() else null
    fun lastModified(): Long? = if (file.isFile) file.lastModified() else null
    fun size(): Long? = if (file.isFile) file.length() else null

    /** Atomic write (temp → fsync → verify → rename). Throws on failure; the old file stays intact. */
    fun write(data: ByteArray) = AtomicFiles.write(file, data, faults)

    fun reportedSize(): Int? = if (sizeFile.isFile) sizeFile.readText().trim().toIntOrNull() else null
    fun rememberReportedSize(n: Int) = runCatching { AtomicFiles.write(sizeFile, n.toString().toByteArray(), faults) }
    fun forgetReportedSize() { sizeFile.delete(); DataEvents.changed(sizeFile) }

    fun delete() { file.delete(); sizeFile.delete(); DataEvents.changed(file); DataEvents.changed(sizeFile) }
}

/** One slot as the UI shows it. [state] is null for an empty slot; [problem] set when the slot exists but cannot be read. */
/** What a cleanup removed: files, bytes, and items kept because they are locked. */
data class Cleaned(val files: Int, val bytes: Long, val keptLocked: Int)

data class SlotInfo(val slot: Int, val state: StateHeader?, val thumbnail: ByteArray?, val problem: StateProblem? = null, val usedPrevious: Boolean = false)

sealed interface SlotLoad {
    data class Ok(val file: StateFile, val fromPrevious: Boolean) : SlotLoad
    data object Empty : SlotLoad
    data class Invalid(val problem: StateProblem) : SlotLoad
    data class Incompatible(val compat: StateCompat) : SlotLoad
}

sealed interface SlotImport {
    data class Ok(val header: StateHeader) : SlotImport
    data class Invalid(val problem: StateProblem) : SlotImport
    data class OtherGame(val title: String) : SlotImport
    data class Failed(val noSpace: Boolean) : SlotImport
    /** The slot holds a save locked in the vault (E2-C). */
    data object Locked : SlotImport
}

/**
 * Save-state slots (SAVE_SPEC §5): 10 slots, quick save = 0. Writing keeps the previous file as a
 * fall-back and only replaces it after the new one is complete and verified; reading checks the
 * main file first, then the fall-back. Display order is stored apart from the contents, as a list of
 * slot ids, so re-ordering can never swap, lose or overwrite a snapshot.
 */
class SlotStore(private val dir: File, private val contentId: String, private val faults: FaultInjector, private val clock: () -> Long, private val vault: VaultStore? = null) {
    companion object {
        const val COUNT = 10
        const val QUICK = 0
        const val RESERVE_EXTRA = 64L * 1024
        private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()
    }

    // One lock per slot directory, shared by every store instance of the same game (the UI, the running session and
    // tests each open their own GameDataStore): a slot is never read while another instance rotates it.
    private val lock: Any = locks.computeIfAbsent(dir.absolutePath) { Any() }
    private fun main(slot: Int) = File(dir, "slot-$slot.${StateContainer.EXTENSION}")
    private fun previous(slot: Int) = File(dir, "slot-$slot.prev")
    private fun reserve(slot: Int) = File(dir, ".reserve-$slot")
    private val orderFile = File(dir, "order")

    // A writer (another store instance, or the rotation main -> previous) can remove the file between the check and the
    // read: a vanished file reads as missing, so the caller falls back to the previous copy instead of failing.
    private fun read(f: File): StateDecode? = bytesOrNull(f)?.let { StateContainer.decode(it) }

    fun info(slot: Int): SlotInfo = synchronized(lock) {
        val m = read(main(slot))
        if (m is StateDecode.Ok) return SlotInfo(slot, m.file.header, m.file.thumbnail)
        val p = read(previous(slot))
        if (p is StateDecode.Ok) return SlotInfo(slot, p.file.header, p.file.thumbnail, usedPrevious = true)
        val problem = (m as? StateDecode.Invalid)?.problem ?: (p as? StateDecode.Invalid)?.problem
        SlotInfo(slot, null, null, problem)
    }

    fun list(): List<SlotInfo> = (0 until COUNT).map { info(it) }

    /** D-125: the headers of every readable snapshot in the slots, main files and their previous copies. */
    fun headers(): List<StateHeader> = synchronized(lock) {
        (0 until COUNT).flatMap { listOf(main(it), previous(it)) }.mapNotNull { (read(it) as? StateDecode.Ok)?.file?.header }
    }

    /**
     * Display order (F-SLOT-03): the user's order if one is stored and valid (a permutation of all
     * slot ids); otherwise saved slots newest first, then empty slots by number.
     */
    fun displayOrder(infos: List<SlotInfo> = list()): List<Int> {
        userOrder()?.let { return it }
        val saved = infos.filter { it.state != null }.sortedByDescending { it.state!!.updatedAt }.map { it.slot }
        return saved + infos.filter { it.state == null }.map { it.slot }
    }

    fun userOrder(): List<Int>? {
        if (!orderFile.isFile) return null
        val ids = orderFile.readText().split(',').mapNotNull { it.trim().toIntOrNull() }
        return ids.takeIf { it.size == COUNT && it.toSet() == (0 until COUNT).toSet() }
    }

    /** Stores a new display order. Invalid input is refused (nothing written). */
    fun setOrder(ids: List<Int>): Boolean {
        if (ids.size != COUNT || ids.toSet() != (0 until COUNT).toSet()) return false
        AtomicFiles.write(orderFile, ids.joinToString(",").toByteArray(), faults)
        return true
    }

    /** Saves a snapshot into [slot]; the previous content becomes the fall-back copy. */
    fun save(slot: Int, header: StateHeader, state: ByteArray, thumbnail: ByteArray): StateHeader = synchronized(lock) {
        require(slot in 0 until COUNT)
        // E2-C: a locked save is never overwritten (quick save included); the caller tells the player.
        val old = info(slot).state
        if (old != null) refuseIfLocked(old.stableId, "OVERWRITE_REFUSED", "slot $slot")
        dir.mkdirs()
        AtomicFiles.cleanTemps(dir)
        val now = clock()
        val created = (read(main(slot)) as? StateDecode.Ok)?.file?.header?.createdAt ?: now
        // A new snapshot is a new save with its own id; the replaced save's name / tags / note go with it (E2-D).
        val h = header.copy(slot = slot, kind = SaveKind.SAVE_STATE, createdAt = created, updatedAt = now, contentId = contentId, saveId = VaultStore.newSaveId())
        val bytes = StateContainer.encode(StateFile(h, state, thumbnail))
        if (bytes.size > StateContainer.MAX_BYTES) throw IOException("state larger than 48 MB")
        reserve(slot).delete() // the reserved space is exactly for this moment (SAVE_SPEC §7)
        AtomicFiles.write(main(slot), bytes, faults, previous = fallbackTarget(slot))
        if (old != null) vault?.let { v -> v.forget(old.stableId); if (v.entry(old.stableId) == null) v.record("OVERWRITTEN", old.stableId, "slot $slot") }
        h
    }

    private fun refuseIfLocked(id: String, event: String, detail: String) {
        val v = vault ?: return
        if (v.isLocked(id)) { v.record(event, id, detail); throw VaultLockedException(id) }
    }

    /** Whether the save now in [slot] is locked in the vault. */
    fun isLocked(slot: Int): Boolean = info(slot).state?.let { vault?.isLocked(it.stableId) } == true

    /** Only a readable main file may become the fall-back; a damaged one must not overwrite a good fall-back. */
    private fun fallbackTarget(slot: Int): File? {
        if (read(main(slot)) !is StateDecode.Ok) return null
        // a locked save kept only as the fall-back copy is never replaced by the rotation
        val prev = (read(previous(slot)) as? StateDecode.Ok)?.file?.header
        if (prev != null && vault?.isLocked(prev.stableId) == true) return null
        return previous(slot)
    }

    /** Loads [slot] for the running game / core: main file, else the fall-back; then the compatibility check. */
    fun load(slot: Int, core: CoreStamp, platform: Platform? = null): SlotLoad = synchronized(lock) {
        val m = read(main(slot))
        val (file, fromPrev, problem) = when {
            m is StateDecode.Ok -> Triple(m.file, false, null)
            else -> when (val p = read(previous(slot))) {
                is StateDecode.Ok -> Triple(p.file, true, null)
                else -> Triple(null, false, (m as? StateDecode.Invalid)?.problem ?: (p as? StateDecode.Invalid)?.problem)
            }
        }
        if (file == null) return if (problem != null) SlotLoad.Invalid(problem) else SlotLoad.Empty
        when (val c = StateContainer.compat(file.header, contentId, core, platform)) {
            StateCompat.Ok -> SlotLoad.Ok(file, fromPrev)
            else -> SlotLoad.Incompatible(c)
        }
    }

    /** Deletes [slot]; false (nothing deleted) when its save is locked in the vault. */
    fun delete(slot: Int): Boolean = synchronized(lock) {
        val h = info(slot).state
        if (h != null && vault?.isLocked(h.stableId) == true) { vault.record("DELETE_REFUSED", h.stableId, "slot $slot"); return false }
        val prev = (read(previous(slot)) as? StateDecode.Ok)?.file?.header
        main(slot).delete()
        if (prev == null || vault?.isLocked(prev.stableId) != true) previous(slot).delete()
        DataEvents.changed(main(slot))
        h?.let { vault?.forget(it.stableId); vault?.record("DELETED", it.stableId, "slot $slot") }
        true
    }

    /** "清除存档" with locked saves: every unlocked slot goes (with order and reserved space); returns slots kept. */
    fun deleteAllUnlocked(): Int = synchronized(lock) {
        var kept = 0
        for (s in 0 until COUNT) if (!delete(s)) kept++
        orderFile.delete(); DataEvents.changed(orderFile)
        for (s in 0 until COUNT) reserve(s).delete()
        kept
    }

    /** Bytes for "导出" (the stored file as is, already checksummed). */
    fun exportBytes(slot: Int): ByteArray? = synchronized(lock) {
        val m = main(slot)
        if (m.isFile && StateContainer.decode(m.readBytes()) is StateDecode.Ok) m.readBytes()
        else previous(slot).takeIf { it.isFile && StateContainer.decode(it.readBytes()) is StateDecode.Ok }?.readBytes()
    }

    /** The library migration preview promises an empty slot. Recheck inside the same lock as import. */
    internal fun importEmpty(slot: Int, bytes: ByteArray): SlotImport = synchronized(lock) {
        if (slot !in 1 until COUNT || main(slot).exists() || previous(slot).exists()) return SlotImport.Locked
        import(slot,bytes).also { if (it is SlotImport.Ok) reserve(slot).delete() }
    }

    /** "导入" into [slot]: must be a valid state of this same game (F-SLOT-04). */
    fun import(slot: Int, bytes: ByteArray): SlotImport = synchronized(lock) {
        val f = when (val d = StateContainer.decode(bytes)) {
            is StateDecode.Ok -> d.file
            is StateDecode.Invalid -> return SlotImport.Invalid(d.problem)
        }
        if (f.header.contentId != contentId) return SlotImport.OtherGame(f.header.gameTitle)
        val old = info(slot).state
        if (old != null && vault?.isLocked(old.stableId) == true) { vault.record("IMPORT_REFUSED", old.stableId, "slot $slot"); return SlotImport.Locked }
        return try {
            dir.mkdirs()
            // The same save already in another slot: this one is a copy, a new save with its own id (info copied, lock not).
            val incoming = f.header.stableId
            val usedElsewhere = (0 until COUNT).any { it != slot && info(it).state?.stableId == incoming }
            val h = f.header.copy(slot = slot, saveId = if (usedElsewhere) VaultStore.newSaveId() else f.header.saveId)
            if (usedElsewhere) vault?.copyInfo(incoming, h.saveId)
            if (old != null && old.stableId != h.stableId) vault?.forget(old.stableId)
            AtomicFiles.write(main(slot), StateContainer.encode(StateFile(h, f.state, f.thumbnail)), faults, previous = fallbackTarget(slot))
            SlotImport.Ok(h)
        } catch (e: IOException) {
            SlotImport.Failed(isNoSpace(e))
        }
    }

    /**
     * Reserves "snapshot size + 64 KB" for every empty slot (SAVE_SPEC §7), so saving still works on a
     * nearly full device. Returns false if the reservation failed (the game still starts).
     */
    fun reserveEmpty(stateSize: Int): Boolean = synchronized(lock) {
        dir.mkdirs()
        val want = stateSize + RESERVE_EXTRA
        return try {
            for (s in 0 until COUNT) {
                val r = reserve(s)
                if (main(s).isFile) { r.delete(); continue }
                if (r.length() == want) continue
                faults.before(WriteStep.WRITE, r)
                java.io.RandomAccessFile(r, "rw").use { it.setLength(want) }
            }
            true
        } catch (e: IOException) {
            false
        }
    }

    fun reservedBytes(): Long = (0 until COUNT).sumOf { reserve(it).takeIf(File::isFile)?.length() ?: 0L }
}

/** Continue point (SAVE_SPEC §4). One file; a damaged one is reported and the game starts from its SAV. */
class ResumeStore(private val dir: File, private val faults: FaultInjector) {
    val file = File(dir, "resume.${StateContainer.EXTENSION}")
    fun exists() = file.isFile
    fun write(f: StateFile) = AtomicFiles.write(file, StateContainer.encode(f.copy(header = f.header.copy(kind = SaveKind.RESUME))), faults)
    fun read(): StateDecode? = bytesOrNull(file)?.let { StateContainer.decode(it) }
    fun delete() { file.delete(); DataEvents.changed(file) }
}

/**
 * E3-B "读取前进度保护": one copy of the progress taken right before a save state was loaded. Only the newest copy is
 * kept; it is a private safety copy (not mapped to the public folders, not in the full backup) and is removed with the
 * game's saves. Undoing a load reads it back and removes it, so the same undo never runs twice.
 */
class BeforeLoadStore(private val dir: File, private val faults: FaultInjector) {
    val file = File(dir, "before-load.${StateContainer.EXTENSION}")
    fun exists() = file.isFile
    fun write(f: StateFile) = AtomicFiles.write(file, StateContainer.encode(f), faults)
    fun read(): StateDecode? = bytesOrNull(file)?.let { StateContainer.decode(it) }
    fun delete() { file.delete() }
}

/** Small per-game settings: GBA save type (next launch), screen filter, etc. */
class PrefsStore(private val file: File, private val faults: FaultInjector) {
    fun all(): Map<String, String> = if (file.isFile) KeyValue.decode(file.readBytes()) else emptyMap()
    operator fun get(key: String): String? = all()[key]
    fun set(key: String, value: String?) = synchronized(Companion) {
        val m = all().toMutableMap()
        if (value == null) m.remove(key) else m[key] = value
        AtomicFiles.write(file, KeyValue.encode(m), faults)
    }

    companion object {
        const val SAV_CORE = "savCore"
        const val GBA_SAVE_TYPE = "gbaSaveType"
        const val FILTER = "filter"
        /** E3-B: this game's quick save slot / quick load slot (0–9); absent = the default for all games. */
        const val QUICK_SAVE_SLOT = "quickSaveSlot"
        const val QUICK_LOAD_SLOT = "quickLoadSlot"
        const val FILTER_STRENGTH = "filterStrength"
    }
}

/** Header for a new snapshot of the running game (slot / times are filled in by the store). */
fun newStateHeader(contentId: String, title: String, platform: Platform, core: CoreStamp, kind: SaveKind = SaveKind.SAVE_STATE, slot: Int = 0, now: Long = System.currentTimeMillis()) =
    StateHeader(StateContainer.FORMAT_VERSION, kind, contentId, title, platform, core, slot, now, now, 0, "", "image/png")

/** Contents of [f], or null when it does not exist (also when it disappears while being opened). */
internal fun bytesOrNull(f: File): ByteArray? = try { if (f.isFile) f.readBytes() else null } catch (_: java.io.FileNotFoundException) { null }
