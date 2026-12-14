// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.backup

import xyz.goosegba.arc.core.gamedata.AtomicFiles
import xyz.goosegba.arc.core.gamedata.DataEvents
import xyz.goosegba.arc.core.storage.StoragePaths
import java.io.File
import java.io.FileOutputStream

/** How differences between the backup and this device are settled (owner instruction E2-B). */
enum class RestoreMode {
    /** 合并恢复: add what is missing; where both differ, the data on this device stays and the item is listed as a conflict. */
    MERGE,
    /** 以备份为准: add what is missing and replace what differs (after the pre-restore backup). Data not in the backup stays. */
    OVERWRITE,
}

/** What restoring an item will do, shown to the player before anything happens. */
enum class Action {
    ADD, OVERWRITE, SAME,
    /** Both differ and MERGE keeps the local data. */
    CONFLICT,
    /** A save state of another core / core version: never replaces data; only restored into an empty place. */
    INCOMPATIBLE,
    /** The target save is locked in the vault: never replaced. */
    LOCKED,
    /** Failed a content check (wrong game, not a save, damaged …). */
    REJECTED,
}

data class PlanItem(
    val path: String,
    val category: Category,
    val contentId: String?,
    val action: Action,
    val reason: String? = null,
    /** Part that applies the item. */
    val part: String,
    /** Sub-item key inside a file (note id, album id …); null for whole files. */
    val key: String? = null,
    val label: String = key ?: path,
    /** INCOMPATIBLE items that go into an empty place are restored (kept, but the current core cannot load them). */
    val writes: Boolean = action == Action.ADD || action == Action.OVERWRITE,
)

data class RestoreOptions(
    val categories: Set<Category>,
    /** Content ids to restore game data for; null = every game in the backup. */
    val games: Set<String>? = null,
    val mode: RestoreMode = RestoreMode.MERGE,
)

data class RestorePlan(val items: List<PlanItem>, val options: RestoreOptions, val missingRoms: List<GameEntry>) {
    fun count(a: Action) = items.count { it.action == a }
    val writes: List<PlanItem> get() = items.filter { it.writes }
}

/**
 * One kind of data a backup can restore. Parts that change data record how to undo each change in the [RestoreTx]
 * BEFORE making it, so a failed or killed restore can be rolled back.
 */
interface RestorePart {
    val id: String
    fun handles(path: String, category: Category): Boolean
    /** False when the player's choice does not include this part (a file read by two parts, such as library.json). */
    fun wanted(chosen: Set<Category>): Boolean = true
    suspend fun plan(staged: StagedBackup, paths: List<String>, options: RestoreOptions): List<PlanItem>
    suspend fun apply(staged: StagedBackup, items: List<PlanItem>, options: RestoreOptions, tx: RestoreTx)
    /** Undoes one snapshot record this part wrote ([RestoreTx.snapshot]). */
    suspend fun undo(key: String, before: ByteArray?)
    /** After a restore was applied or rolled back: export again, refresh caches (once, not per item). */
    suspend fun finish() {}
}

/**
 * The restore transaction journal (write-ahead undo log) in a private folder. Every change is preceded by a durable
 * record of how to undo it: a copy of the file it replaces (or a note that it did not exist), or a snapshot a part
 * takes of its own data. [rollback] replays the records backwards. A journal still "APPLYING" at the next start means
 * the process died during a restore: the caller rolls it back.
 */
class RestoreTx private constructor(val dir: File, private val journal: File) {
    private var n = 0
    private val undoDir = File(dir, "undo")

    data class Record(val type: String, val index: Int, val existed: Boolean, val partId: String, val target: String)

    private fun append(line: String) {
        FileOutputStream(journal, true).use { o -> o.write((line + "\n").toByteArray(Charsets.UTF_8)); o.flush(); o.fd.sync() }
    }

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")

    /** Before [target] is written or deleted: keeps its current content (if any) for the rollback. */
    fun beforeFile(target: File) {
        val i = ++n
        val existed = target.isFile
        if (existed) { undoDir.mkdirs(); AtomicFiles.write(File(undoDir, i.toString()), target.readBytes()) }
        append(listOf("F", i.toString(), if (existed) "1" else "0", "-", esc(target.absolutePath)).joinToString("\t"))
    }

    /** Before a part changes its data: [before] is what the part needs to put things back (null = there was nothing). */
    fun snapshot(partId: String, key: String, before: ByteArray?) {
        val i = ++n
        if (before != null) { undoDir.mkdirs(); AtomicFiles.write(File(undoDir, i.toString()), before) }
        append(listOf("S", i.toString(), if (before != null) "1" else "0", esc(partId), esc(key)).joinToString("\t"))
    }

    private val snapshotted = HashSet<String>()

    /** [snapshot] only the first time [key] of [partId] is about to change in this transaction. */
    fun snapshotOnce(partId: String, key: String, before: () -> ByteArray?) {
        if (snapshotted.add("$partId\u0000$key")) snapshot(partId, key, before())
    }

    fun commit() = append("state\tDONE")

    val state: String get() = journal.readLines(Charsets.UTF_8).lastOrNull { it.startsWith("state\t") }?.substringAfter('\t') ?: "?"

    fun records(): List<Record> = journal.readLines(Charsets.UTF_8).filter { it.startsWith("F\t") || it.startsWith("S\t") }.mapNotNull { l ->
        val f = l.split('\t').map(::unesc)
        if (f.size < 5) null else Record(f[0], f[1].toIntOrNull() ?: return@mapNotNull null, f[2] == "1", f[3], f[4])
    }

    /** Puts everything back, newest change first; then marks the journal ROLLED_BACK. Returns problems (empty = clean). */
    suspend fun rollback(parts: Map<String, RestorePart>): List<String> {
        val problems = ArrayList<String>()
        for (r in records().asReversed()) {
            val saved = File(undoDir, r.index.toString())
            try {
                when (r.type) {
                    "F" -> {
                        val t = File(r.target)
                        if (r.existed) AtomicFiles.write(t, saved.readBytes())
                        else if (t.exists()) { t.delete(); DataEvents.changed(t) }
                    }
                    "S" -> {
                        val p = parts[r.partId] ?: run { problems += "no part ${r.partId} for ${r.target}"; null }
                        p?.undo(r.target, if (r.existed) saved.readBytes() else null)
                    }
                }
            } catch (e: Exception) {
                problems += "${r.target}: ${e.message ?: e.javaClass.simpleName}"
            }
        }
        append("state\tROLLED_BACK")
        return problems
    }

    companion object {
        const val JOURNAL = "journal.txt"

        fun begin(dir: File, label: String): RestoreTx {
            dir.deleteRecursively(); dir.mkdirs()
            val j = File(dir, JOURNAL)
            val tx = RestoreTx(dir, j)
            tx.append("gooseyarc-restore-tx\t1")
            tx.append("label\t" + tx.esc(label))
            tx.append("state\tAPPLYING")
            return tx
        }

        /** A journal left by an earlier run, or null. */
        fun open(dir: File): RestoreTx? = File(dir, JOURNAL).takeIf { it.isFile }?.let { RestoreTx(dir, it) }

        private fun unesc(s: String): String {
            val b = StringBuilder(); var i = 0
            while (i < s.length) {
                if (s[i] == '\\' && i + 1 < s.length) { b.append(when (s[i + 1]) { 't' -> '\t'; 'n' -> '\n'; else -> s[i + 1] }); i += 2 } else { b.append(s[i]); i++ }
            }
            return b.toString()
        }
    }
}

/** Where the files of a backup go on this device, and the checks a file must pass there (supplied by the storage layer). */
interface FileTargets {
    /** Makes a game of the backup known to the path rules (its ROM may not be in the library). */
    fun adoptGame(g: GameEntry)
    /** Private file behind a backup path, or null when it has none (then the item is rejected). */
    fun privateFile(path: String): File?
    /** Content check for [bytes] going to [target]: null = fine, else the reason (wrong game, not a save …). */
    fun check(path: String, target: File, bytes: ByteArray): String?
    /** A save state the current core of its platform cannot load: the reason, else null. */
    fun incompatible(path: String, bytes: ByteArray): String? = null
    /** The save at [target] is locked in the vault. */
    fun locked(path: String, target: File): Boolean = false
    /** Writes a checked file (atomic; the storage layer queues its public copy). */
    fun write(target: File, bytes: ByteArray) = AtomicFiles.write(target, bytes)
}

/**
 * Files that map one-to-one to private files (saves, save states, SAV backups, continue points, cheats, per-game prefs,
 * vault files, covers, background images). Each item is checked against its target on this device.
 */
class FilePart(private val targets: FileTargets, private val accept: Set<Category>) : RestorePart {
    override val id = "files"

    override fun handles(path: String, category: Category) = category in accept && (category != Category.SETTINGS || path.endsWith("/prefs.txt"))

    override suspend fun plan(staged: StagedBackup, paths: List<String>, options: RestoreOptions): List<PlanItem> {
        val out = ArrayList<PlanItem>()
        for (path in paths) {
            val e = staged.entry(path) ?: continue
            val bytes = staged.bytes(path) ?: continue
            val target = targets.privateFile(path)
            if (target == null) { out += PlanItem(path, e.category, e.contentId, Action.REJECTED, "no place for this file on this device", id); continue }
            val problem = targets.check(path, target, bytes)
            if (problem != null) { out += PlanItem(path, e.category, e.contentId, Action.REJECTED, problem, id); continue }
            val here = target.takeIf { it.isFile }?.readBytes()
            val incompatible = targets.incompatible(path, bytes)
            val action = when {
                here != null && here.contentEquals(bytes) -> Action.SAME
                here != null && targets.locked(path, target) -> Action.LOCKED
                incompatible != null && here != null -> Action.INCOMPATIBLE
                incompatible != null -> Action.INCOMPATIBLE
                here == null -> Action.ADD
                options.mode == RestoreMode.OVERWRITE -> Action.OVERWRITE
                else -> Action.CONFLICT
            }
            out += PlanItem(path, e.category, e.contentId, action, incompatible ?: if (action == Action.LOCKED) "locked in the vault" else null, id,
                writes = action == Action.ADD || action == Action.OVERWRITE || (action == Action.INCOMPATIBLE && here == null))
        }
        return out
    }

    override suspend fun apply(staged: StagedBackup, items: List<PlanItem>, options: RestoreOptions, tx: RestoreTx) {
        for (it in items) {
            if (!it.writes) continue
            val target = targets.privateFile(it.path) ?: continue
            val bytes = staged.bytes(it.path) ?: continue
            // checked again right before writing: the place may have been locked or filled since the preview
            if (target.isFile && targets.locked(it.path, target)) continue
            if (it.action == Action.ADD && target.isFile && options.mode == RestoreMode.MERGE) continue
            tx.beforeFile(target)
            targets.write(target, bytes)
        }
    }

    override suspend fun undo(key: String, before: ByteArray?) = Unit // file records are undone by the transaction itself
}

/**
 * Runs a restore: plan every chosen path through its part, then apply inside a [RestoreTx]. [preRestore] makes the
 * pre-restore backup of the data the restore may change (owner E2-B "恢复前备份"); without it nothing is changed.
 * [faults] lets tests fail the restore at a chosen item. A failure rolls everything back.
 */
class RestoreEngine(private val parts: List<RestorePart>) {
    companion object {
        private val separated = setOf(Category.GAME_SAV, Category.SAVE_STATES, Category.SAV_BACKUPS, Category.RESUME)

        /**
         * [g] with testCore / coreId as the backup's own files show them: saves of a development core lie one level
         * deeper in `core-<id>/`. The files are what has to be placed again, so they win over the manifest's game entry
         * (backups written before E2-H recorded the core current at backup time there).
         */
        fun layoutOf(g: GameEntry, files: List<ManifestFile>): GameEntry {
            val marks = files.filter { it.contentId == g.contentId && it.category in separated }.mapNotNull { f ->
                val s = f.path.split('/')
                val i = s.indexOf(g.folder)
                if (i < 0) null else s.getOrNull(i + 1)?.takeIf { i + 2 < s.size && it.startsWith("core-") } ?: ""
            }
            if (marks.isEmpty()) return g
            val dev = marks.firstOrNull { it.isNotEmpty() }
            return when {
                dev != null && !g.testCore -> g.copy(testCore = true, coreId = dev.removePrefix("core-"), coreVersion = null)
                dev != null && dev != "core-" + StoragePaths.safeName(g.coreId.ifEmpty { "test" }, 20) -> g.copy(coreId = dev.removePrefix("core-"), coreVersion = null)
                dev == null && g.testCore -> g.copy(testCore = false)
                else -> g
            }
        }
    }

    val byId: Map<String, RestorePart> = parts.associateBy { it.id }

    suspend fun plan(staged: StagedBackup, options: RestoreOptions, inLibrary: (String) -> Boolean, targets: FileTargets?): RestorePlan {
        val m = staged.manifest
        val chosen = BackupFormat.expand(options.categories)
        targets?.let { t -> m.games.filter { options.games == null || it.contentId in options.games }.forEach { t.adoptGame(layoutOf(it, m.files)) } }
        val byPart = LinkedHashMap<RestorePart, MutableList<String>>()
        for (f in m.files) {
            if (f.category == Category.GAME_INFO) continue // regenerated by the storage layer
            if (f.category !in chosen) continue
            if (f.contentId != null && options.games != null && f.contentId !in options.games) continue
            for (p in parts) if (p.wanted(options.categories) && p.handles(f.path, f.category)) byPart.getOrPut(p) { ArrayList() } += f.path
        }
        val items = ArrayList<PlanItem>()
        for ((p, paths) in byPart) items += p.plan(staged, paths, options)
        val missing = m.games.filter { (options.games == null || it.contentId in options.games) && !inLibrary(it.contentId) && items.any { i -> i.contentId == it.contentId } }
        return RestorePlan(items, options, missing)
    }

    sealed interface Outcome {
        data class Done(val applied: Int, val preRestoreBackup: File?) : Outcome
        data class RolledBack(val error: String, val rollbackProblems: List<String>, val preRestoreBackup: File?) : Outcome
        data class NotStarted(val reason: String) : Outcome
    }

    suspend fun apply(staged: StagedBackup, plan: RestorePlan, txDir: File, preRestore: suspend () -> File?, faults: (PlanItem) -> Unit = {}): Outcome {
        val writes = plan.items.filter { it.writes }
        if (writes.isEmpty()) return Outcome.Done(0, null)
        val pre = try { preRestore() } catch (e: Exception) { return Outcome.NotStarted("pre-restore backup failed: ${e.message}") }
        val tx = RestoreTx.begin(txDir, "restore ${staged.manifest.createdAt}")
        return try {
            for (i in writes) {
                val p = byId[i.part] ?: continue
                faults(i)
                p.apply(staged, listOf(i), plan.options, tx)
            }
            tx.commit()
            finishAll()
            Outcome.Done(writes.size, pre)
        } catch (e: Exception) {
            val problems = tx.rollback(byId)
            finishAll()
            Outcome.RolledBack(e.message ?: e.javaClass.simpleName, problems, pre)
        }
    }

    /** Start of the app: a restore that was cut off is rolled back. Returns null when there was none. */
    suspend fun recoverInterrupted(txDir: File): List<String>? {
        val tx = RestoreTx.open(txDir) ?: return null
        if (tx.state != "APPLYING") return null
        return tx.rollback(byId).also { finishAll() }
    }

    private suspend fun finishAll() { for (p in parts) runCatching { p.finish() } }
}
