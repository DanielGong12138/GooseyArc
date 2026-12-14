// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data.backup

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.backup.BackupFormat
import xyz.goosegba.arc.core.backup.BackupProblem
import xyz.goosegba.arc.core.backup.BackupReader
import xyz.goosegba.arc.core.backup.Category
import xyz.goosegba.arc.core.backup.FilePart
import xyz.goosegba.arc.core.backup.ReadResult
import xyz.goosegba.arc.core.backup.RecordPart
import xyz.goosegba.arc.core.backup.RestoreEngine
import xyz.goosegba.arc.core.backup.RestoreOptions
import xyz.goosegba.arc.core.backup.RestorePart
import xyz.goosegba.arc.core.backup.RestorePlan
import xyz.goosegba.arc.core.backup.StagedBackup
import xyz.goosegba.arc.core.backup.StorageTargets
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.database.GameDao
import xyz.goosegba.arc.core.database.LibraryExtrasDao
import xyz.goosegba.arc.core.gamedata.GameDataStore
import xyz.goosegba.arc.core.gamedata.VaultStore
import java.io.File
import java.util.UUID

/**
 * Restore and migration (E2-B, X-SAVE-02). A backup is first checked completely and copied into a private staging
 * folder ([open]); the player sees what will be added, replaced, skipped or is in conflict ([plan]); [apply] makes the
 * pre-restore backup (private, so it never depends on the public folder), then changes data inside a transaction whose
 * undo journal survives a crash: a failure rolls everything back at once, a killed process at the next start ([init]).
 * Data that is not in the backup is never deleted. Nothing from a backup is ever executed.
 */
object RestoreHub {
    private lateinit var app: Context
    private var games: (() -> GameDao)? = null
    private var extras: (() -> LibraryExtrasDao)? = null
    @Volatile var initialized = false
        private set

    /** Parts only the app layer can build (settings, controller mapping, layouts); registered at start. */
    private lateinit var appParts: () -> List<RestorePart>
    private lateinit var startup: Job

    /** Called after library choices changed (library.json export). */
    var libraryChanged: suspend () -> Unit = {}

    /** Save vault lock check (E2-C): a locked target is never replaced. */
    @Volatile var isLocked: (path: String, target: File) -> Boolean = { _, _ -> false }

    /** Tests: fails the restore at a chosen plan item. */
    @Volatile var faults: (xyz.goosegba.arc.core.backup.PlanItem) -> Unit = {}

    /** What the start found and rolled back (a restore cut off by a killed process), for one message. */
    private val _interrupted = MutableStateFlow<List<String>?>(null)
    val interrupted: StateFlow<List<String>?> = _interrupted.asStateFlow()
    fun interruptedSeen() { _interrupted.value = null }

    val txDir: File get() = File(app.filesDir, "restore-tx")
    val stagingDir: File get() = File(app.filesDir, "restore-staging")

    const val PRE_RESTORE = "GooseyArc-PreRestore"
    /** Pre-restore backups kept (the oldest go first; vault-locked ones are never removed). */
    const val KEEP_PRE_RESTORE = 3

    fun init(context: Context, games: () -> GameDao, extras: () -> LibraryExtrasDao, appParts: () -> List<RestorePart>) {
        app = context.applicationContext
        this.games = games; this.extras = extras
        this.appParts = appParts
        startup = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            BackupHub.dataLock.withLock {
                val problems = runCatching { engine().recoverInterrupted(txDir) }.getOrElse { listOf(it.message ?: "rollback failed") }
                if (problems != null) _interrupted.value = problems
                stagingDir.deleteRecursively() // a staging copy never outlives the run that made it
            }
        }
        initialized = true
    }

    /** A fresh engine for one restore (record parts remember their plan until it is applied). */
    fun engine(): RestoreEngine {
        val core = StorageHub.core
        val targets = StorageTargets(core, BackupHub::currentCore) { p, f -> isLocked(p, f) }
        val g = checkNotNull(games); val x = checkNotNull(extras)
        val parts = listOf<RestorePart>(
            FilePart(targets, setOf(Category.GAME_SAV, Category.SAVE_STATES, Category.SAV_BACKUPS, Category.RESUME, Category.CHEATS, Category.SETTINGS, Category.COVERS, Category.BACKGROUNDS)),
            RecordPart(VaultSource(targets::privateFile)),
            RecordPart(NotesSource(x)),
            RecordPart(AlbumsSource(x)),
            RecordPart(PlayHistorySource(x)),
            RecordPart(LibraryPrefsSource(g, File(app.filesDir, "covers"), favorites = true) { libraryChanged() }),
            RecordPart(LibraryPrefsSource(g, File(app.filesDir, "covers"), favorites = false) { libraryChanged() }),
            RecordPart(DeletionsSource { StorageHub.core }),
            ScreenshotsPart(app),
        ) + appParts()
        return RestoreEngine(parts)
    }

    /** One opened backup: checked, staged privately, with the engine that plans and applies it. */
    class Session internal constructor(val info: BackupInfo, val staged: StagedBackup, internal val engine: RestoreEngine) {
        var plan: RestorePlan? = null
            internal set

        private var closed = false
        private var active = false

        // Never hold the monitor across IO. A page can disappear while a plan or transaction is running.
        internal suspend fun <T : Any> usePreview(block: suspend () -> T): T? {
            synchronized(this) {
                if (closed || active) return null
                active = true
            }
            try {
                return block()
            } finally {
                val discard = synchronized(this) {
                    active = false
                    closed
                }
                if (discard) staged.discard()
            }
        }

        internal fun close() {
            synchronized(this) {
                if (closed) return
                closed = true
                if (active) return
            }
            staged.discard()
        }
    }

    sealed interface Opened {
        data class Ok(val session: Session) : Opened
        data class Bad(val problem: BackupProblem, val detail: String) : Opened
    }

    /** Full check and private staging of [info]; refused files leave nothing behind. */
    suspend fun open(info: BackupInfo): Opened {
        startup.join() // startup removes only abandoned previews from the previous process
        val dir = File(stagingDir, UUID.randomUUID().toString())
        var handedOff = false
        try {
            val result = withContext(Dispatchers.IO) {
                val input = BackupHub.open(info) ?: return@withContext Opened.Bad(BackupProblem.IO, "cannot open ${info.shown}")
                when (val r = input.use { BackupReader.stage(it, dir) }) {
                    is ReadResult.Ok -> Opened.Ok(Session(info, r.staged, engine()))
                    is ReadResult.Bad -> Opened.Bad(r.problem, r.detail)
                }
            }
            // Cancellation can drop the result on the way back to the UI.
            handedOff = result is Opened.Ok
            return result
        } finally {
            if (!handedOff) withContext(NonCancellable + Dispatchers.IO) { dir.deleteRecursively() }
        }
    }

    /** What restoring [options] would do, item by item (nothing is changed). */
    suspend fun plan(s: Session, options: RestoreOptions): RestorePlan = withContext(Dispatchers.IO) {
        s.usePreview {
            s.plan = null
            val dao = checkNotNull(games)()
            s.engine.plan(s.staged, options, { id -> kotlinx.coroutines.runBlocking { dao.game(id) } != null }, StorageTargets(StorageHub.core, BackupHub::currentCore) { p, f -> isLocked(p, f) })
                .also { s.plan = it }
        } ?: throw kotlinx.coroutines.CancellationException("restore preview closed or busy")
    }

    /**
     * Applies the session's plan. Returns NotStarted when another data operation runs or the pre-restore backup could not
     * be made (nothing was changed then).
     */
    suspend fun apply(s: Session): RestoreEngine.Outcome = withContext(Dispatchers.IO) {
        s.usePreview {
            val plan = s.plan ?: return@usePreview RestoreEngine.Outcome.NotStarted("no plan")
            if (!BackupHub.dataLock.tryLock()) return@usePreview RestoreEngine.Outcome.NotStarted("busy")
            // Once admitted, finish commit or rollback even when the requesting screen disappears.
            withContext(NonCancellable) { applyLocked(s, plan) }
        } ?: RestoreEngine.Outcome.NotStarted("preview closed or busy")
    }

    private suspend fun applyLocked(s: Session, plan: RestorePlan): RestoreEngine.Outcome {
        try {
            val out = s.engine.apply(s.staged, plan, txDir, preRestore = {
                when (val b = BackupHub.createLocked(Category.selectable.toSet(), null, PRE_RESTORE, toPrivate = true, now = System.currentTimeMillis())) {
                    is BackupOutcome.Done -> { prunePreRestore(); File(b.info.location) }
                    is BackupOutcome.Failed -> throw java.io.IOException("${b.reason}: ${b.detail}")
                }
            }, faults = faults)
            if (out is RestoreEngine.Outcome.Done && out.applied > 0) recordRestore(s.info, plan)
            StorageHub.syncNow()
            return out
        } finally {
            BackupHub.dataLock.unlock()
        }
    }

    /** E2-D timeline: one "RESTORED" line in the history of every game the restore changed, and one in the backups' vault. */
    private fun recordRestore(info: BackupInfo, plan: RestorePlan) {
        val id = VaultStore.backupId(info.name).takeIf { VaultStore.ID.matches(it) } ?: "backup:restore"
        val written = plan.writes
        runCatching { BackupHub.vault.record("RESTORED", id, "${written.size}") }
        for ((cid, items) in written.filter { it.contentId != null }.groupBy { it.contentId!! }) {
            if (!cid.matches(Regex("[0-9a-zA-Z-]{8,128}"))) continue
            runCatching { GameDataStore(StorageHub.gamedataRoot, cid).vault.record("RESTORED", id, "${items.size}") }
        }
    }

    /** Leaves the restore page: the staging copy goes. */
    fun close(s: Session) = s.close()

    /** Pre-restore backups beyond [KEEP_PRE_RESTORE], oldest first; a backup locked in the vault is never removed. */
    private fun prunePreRestore() {
        val all = BackupHub.privateDir.listFiles().orEmpty().filter { it.isFile && it.name.startsWith(PRE_RESTORE) && it.name.endsWith("." + BackupFormat.EXTENSION) }.sortedWith(newestFirst)
        for (f in all.drop(KEEP_PRE_RESTORE)) if (!isLocked("backup:" + f.name, f)) f.delete()
    }

    /** Newest first: by time stamp in the name; a "-2" suffix (same second) is the later one. */
    private fun stampOf(f: File) = f.name.removePrefix(PRE_RESTORE + "_").substringBefore('.').substringBefore('-')
    private fun sameSecondNo(f: File) = f.name.substringBefore('.').substringAfter('_').substringAfter('-', "1").toIntOrNull() ?: 1
    private val newestFirst = compareByDescending<File> { stampOf(it) }.thenByDescending { sameSecondNo(it) }

    fun preRestoreBackups(): List<File> = BackupHub.privateDir.listFiles().orEmpty().filter { it.isFile && it.name.startsWith(PRE_RESTORE) }.sortedWith(newestFirst)
}
