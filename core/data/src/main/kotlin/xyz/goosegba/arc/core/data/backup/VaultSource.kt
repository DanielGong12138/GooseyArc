// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data.backup

import xyz.goosegba.arc.core.backup.BackupRecord
import xyz.goosegba.arc.core.backup.Category
import xyz.goosegba.arc.core.backup.RecordSource
import xyz.goosegba.arc.core.gamedata.KeyValue
import xyz.goosegba.arc.core.gamedata.VaultEntry
import xyz.goosegba.arc.core.gamedata.VaultStore
import java.io.File

/**
 * Restores the save vault files of each game (`SaveStates/…/vault-meta.txt`, `vault-history.txt`) record by record
 * (E2-C), so a restore never removes or loosens a lock:
 *
 *  - `<path>#<id>#lock`: a lock in the backup is added when the save is not locked here; a lock here always stays.
 *  - `<path>#<id>#info`: name, tags, note, important flag — added, or replaced (以备份为准) / kept (合并) when different.
 *  - `<path>#h#<line>`: history lines are only ever added.
 *
 * [privateFile] maps the public path to this device's private file by the same rules as sync.
 */
class VaultSource(private val privateFile: (String) -> File?) : RecordSource {
    override val id = "vault"

    override fun handles(path: String, category: Category) =
        category == Category.VAULT && (path.endsWith("/" + xyz.goosegba.arc.core.storage.VAULT_META) || path.endsWith("/" + xyz.goosegba.arc.core.storage.VAULT_HISTORY))

    private fun isHistory(path: String) = path.endsWith("/" + xyz.goosegba.arc.core.storage.VAULT_HISTORY)

    private fun store(path: String): VaultStore? = privateFile(path)?.parentFile?.let { VaultStore(it) }

    private fun infoPayload(e: VaultEntry): String? = if (!e.hasInfo) null else KeyValue.encode(
        linkedMapOf(
            "name" to (e.name ?: ""), "tags" to e.tags.joinToString(","), "note" to (e.note ?: ""),
            "important" to e.important.toString(), "updated" to e.updatedAt.toString(),
        ),
    ).toString(Charsets.UTF_8)

    private fun parseInfo(id: String, payload: String): VaultEntry {
        val m = KeyValue.decode(payload.toByteArray(Charsets.UTF_8))
        return VaultEntry(
            id, name = m["name"]?.takeIf { it.isNotEmpty() }, tags = m["tags"]?.split(',')?.filter { it.isNotBlank() }.orEmpty(),
            note = m["note"]?.takeIf { it.isNotEmpty() }, important = m["important"] == "true", updatedAt = m["updated"]?.toLongOrNull() ?: 0,
        )
    }

    override suspend fun records(path: String, bytes: ByteArray): List<BackupRecord>? {
        val text = bytes.toString(Charsets.UTF_8)
        if (isHistory(path)) {
            val probe = VaultStore(File("history-check")) // parser only, never touches a file
            val lines = text.lines().filter { it.isNotBlank() }
            if (lines.any { probe.parseHistory(it) == null }) return null
            return lines.map { BackupRecord("$path#h#$it", it, it.split('	').getOrElse(1) { "" }) }
        }
        // the same parser the store uses, on a scratch copy kept in memory only
        val raw = KeyValue.decode(bytes)
        if (raw.keys.any { k -> '|' !in k || !VaultStore.ID.matches(k.substringBeforeLast('|')) }) return null
        val entries = parseEntries(raw)
        val out = ArrayList<BackupRecord>()
        for (e in entries) {
            if (e.locked) out += BackupRecord("$path#${e.id}#lock", "${e.lockedSha}|${e.lockedAt ?: 0}", e.name ?: e.id)
            infoPayload(e)?.let { out += BackupRecord("$path#${e.id}#info", it, e.name ?: e.id) }
        }
        return out
    }

    private fun parseEntries(raw: Map<String, String>): List<VaultEntry> {
        // the same field rules as VaultStore, applied to the backup's copy in memory
        val byId = LinkedHashMap<String, MutableMap<String, String>>()
        for ((k, v) in raw) byId.getOrPut(k.substringBeforeLast('|')) { HashMap() }[k.substringAfterLast('|')] = v
        return byId.map { (id, m) ->
            VaultEntry(
                id, lockedSha = m["locked"]?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }, lockedAt = m["lockedAt"]?.toLongOrNull(),
                name = m["name"]?.takeIf { it.isNotEmpty() }, tags = m["tags"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty(),
                note = m["note"]?.takeIf { it.isNotEmpty() }, important = m["important"] == "true", updatedAt = m["updated"]?.toLongOrNull() ?: 0,
            )
        }
    }

    private data class Key(val path: String, val id: String, val kind: String)

    private fun split(key: String): Key {
        val path = key.substringBefore('#')
        val rest = key.substringAfter('#')
        return if (rest.startsWith("h#")) Key(path, rest.removePrefix("h#"), "h") else Key(path, rest.substringBeforeLast('#'), rest.substringAfterLast('#'))
    }

    override suspend fun local(key: String): String? {
        val k = split(key)
        val s = store(k.path) ?: return null
        return when (k.kind) {
            "h" -> k.id.takeIf { it in s.historyLines() }
            "lock" -> s.entry(k.id)?.takeIf { it.locked }?.let { "${it.lockedSha}|${it.lockedAt ?: 0}" }
            else -> s.entry(k.id)?.let(::infoPayload)
        }
    }

    override suspend fun put(key: String, payload: String) {
        val k = split(key)
        val s = store(k.path) ?: throw java.io.IOException("no target for ${k.path}")
        when (k.kind) {
            "h" -> s.appendHistory(listOf(payload))
            "lock" -> s.setLockRaw(k.id, payload.substringBefore('|'), payload.substringAfter('|').toLongOrNull() ?: 0)
            else -> s.setInfoRaw(k.id, parseInfo(k.id, payload))
        }
    }

    override suspend fun delete(key: String) {
        val k = split(key)
        val s = store(k.path) ?: return
        when (k.kind) {
            "h" -> s.removeHistory(k.id)
            "lock" -> s.clearLockRaw(k.id)
            else -> s.setInfoRaw(k.id, null)
        }
    }
}
