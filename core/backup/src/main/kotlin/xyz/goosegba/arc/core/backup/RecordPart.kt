// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.backup

/** One record inside a generated file of a backup (a note, an album, a play session, one setting …). */
data class BackupRecord(
    val key: String,
    /** Canonical text of the record: equal text = equal record. Also what [RecordSource.put] receives. */
    val payload: String,
    val label: String = key,
    val contentId: String? = null,
)

/**
 * Data kept by the app itself (database, settings store) that a backup carries as a generated JSON file. The source
 * splits a backup file into records and reads / writes the same records on this device, in the same canonical text,
 * so restores compare, apply and undo record by record. Restoring twice adds nothing the second time.
 */
interface RecordSource {
    /** Unique id; also the part id in the restore journal. */
    val id: String
    fun handles(path: String, category: Category): Boolean
    /** False when the player did not choose this source's data (two sources reading one file). */
    fun wanted(chosen: Set<Category>): Boolean = true
    /** Records of a backup file; null when the file is not valid for this source (the whole file is rejected). */
    suspend fun records(path: String, bytes: ByteArray): List<BackupRecord>?
    /** The record with [key] on this device in canonical text, or null. */
    suspend fun local(key: String): String?
    suspend fun put(key: String, payload: String)
    suspend fun delete(key: String)
    /**
     * What restoring [incoming] over [local] does. Default: missing → ADD, equal → SAME, else OVERWRITE (以备份为准) or
     * CONFLICT (合并). Sources whose data only grows (play history) answer differently.
     */
    fun decide(local: String?, incoming: String, mode: RestoreMode): Action = when {
        local == null -> Action.ADD
        local == incoming -> Action.SAME
        mode == RestoreMode.OVERWRITE -> Action.OVERWRITE
        else -> Action.CONFLICT
    }
    /** After the records of a restore were applied (export again, refresh caches). */
    suspend fun afterApply(keys: Set<String>) {}
}

/** [RestorePart] over a [RecordSource]: one plan item per record; every change is preceded by an undo snapshot. */
class RecordPart(private val source: RecordSource) : RestorePart {
    override val id: String get() = source.id

    override fun handles(path: String, category: Category) = source.handles(path, category)
    override fun wanted(chosen: Set<Category>) = source.wanted(chosen)

    private val pending = HashMap<String, String>() // key → payload of the planned record
    private val touched = LinkedHashSet<String>()       // keys changed or undone since the last finish()

    override suspend fun plan(staged: StagedBackup, paths: List<String>, options: RestoreOptions): List<PlanItem> {
        val out = ArrayList<PlanItem>()
        val seen = HashSet<String>()
        pending.clear()
        for (path in paths) {
            val e = staged.entry(path) ?: continue
            val bytes = staged.bytes(path) ?: continue
            val recs = runCatching { source.records(path, bytes) }.getOrNull()
            if (recs == null) { out += PlanItem(path, e.category, e.contentId, Action.REJECTED, "not a valid file of this kind", id); continue }
            for (r in recs) {
                if (options.games != null && r.contentId != null && r.contentId !in options.games) continue
                if (!seen.add(r.key)) continue // the same record twice in one backup: the first counts
                val a = source.decide(source.local(r.key), r.payload, options.mode)
                pending[r.key] = r.payload
                out += PlanItem(path, e.category, r.contentId ?: e.contentId, a, null, id, key = r.key, label = r.label)
            }
        }
        return out
    }

    override suspend fun apply(staged: StagedBackup, items: List<PlanItem>, options: RestoreOptions, tx: RestoreTx) {
        for (it in items) {
            if (!it.writes) continue
            val key = it.key ?: continue
            val payload = pending[key] ?: continue
            val now = source.local(key)
            // decided again right before writing: the data may have changed since the preview
            val a = source.decide(now, payload, options.mode)
            if (a != Action.ADD && a != Action.OVERWRITE) continue
            tx.snapshotOnce(id, key) { now?.toByteArray(Charsets.UTF_8) }
            source.put(key, payload)
            touched += key
        }
    }

    override suspend fun undo(key: String, before: ByteArray?) {
        if (before == null) source.delete(key) else source.put(key, before.toString(Charsets.UTF_8))
        touched += key
    }

    override suspend fun finish() {
        if (touched.isEmpty()) return
        val keys = touched.toSet(); touched.clear()
        source.afterApply(keys)
    }
}

/** Canonical JSON text of a parsed value (sorted keys), so equal records compare equal whatever the key order. */
fun canonical(v: Any?): String = MiniJson.write(sortDeep(v), 0, 0)

private fun sortDeep(v: Any?): Any? = when (v) {
    is Map<*, *> -> v.entries.sortedBy { it.key.toString() }.associateTo(LinkedHashMap()) { it.key.toString() to sortDeep(it.value) }
    is List<*> -> v.map { sortDeep(it) }
    else -> v
}
