// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data.backup

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.util.Log
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.backup.AppInfo
import xyz.goosegba.arc.core.backup.BackupException
import xyz.goosegba.arc.core.backup.MediaFile
import xyz.goosegba.arc.core.backup.MediaFormat
import xyz.goosegba.arc.core.backup.MediaKind
import xyz.goosegba.arc.core.backup.MediaManifest
import xyz.goosegba.arc.core.backup.MediaRead
import xyz.goosegba.arc.core.backup.MediaReader
import xyz.goosegba.arc.core.backup.MediaWriter
import xyz.goosegba.arc.core.data.RecordingsHub
import xyz.goosegba.arc.core.data.ScreenshotsHub
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.gamedata.isNoSpace
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.storage.Kind
import xyz.goosegba.arc.core.storage.SafeWrite
import xyz.goosegba.arc.core.storage.StoragePaths
import xyz.goosegba.arc.core.storage.joinPath

/**
 * P6 §7.3 the standalone media backup (`.gamedia`, [MediaFormat]): screenshots, recordings or both, separate from the
 * full backup (whose format is unchanged). Before anything is written the player sees the counts, the size and the free
 * space ([summary]). Everything is streamed: no file is held in memory and no private copy of the backup is made — the
 * archive is written straight to its place as `<name>.part`, checked in full there, then renamed.
 *
 * Restoring uses the backup's safety rules: the archive is checked completely first (paths, sizes, executables,
 * manifest against every entry); then each file is streamed into the granted public folder and checked again; a file
 * that exists with other content is never replaced (listed as a conflict); identical files are skipped; when anything
 * fails, every file this restore added is removed again (and nothing else). Needs the granted public folder.
 */
object MediaBackupHub {
    const val TAG = "GaMediaBk"
    private lateinit var app: Context
    private lateinit var appInfo: AppInfo
    /** Test hook: called with a stage or path; throwing there simulates a failure at that point. Never set by the app. */
    @Volatile var faults: (String) -> Unit = {}
    private const val SPACE_MARGIN = 64L * 1024 * 1024

    fun init(context: Context, info: AppInfo) { app = context.applicationContext; appInfo = info }

    /** Where the backup goes when the player does not pick a place: Backups/ in the granted folder. */
    val folder: String get() = Kind.BACKUPS.folder

    data class Source(val path: String, val kind: MediaKind, val size: Long, val meta: Map<String, String>, val open: () -> InputStream?)

    data class Summary(val screenshots: Int, val screenshotBytes: Long, val recordings: Int, val recordingBytes: Long, val freeBytes: Long?, val publicFolder: Boolean) {
        fun bytes(kinds: Set<MediaKind>) = (if (MediaKind.SCREENSHOTS in kinds) screenshotBytes else 0) + (if (MediaKind.RECORDINGS in kinds) recordingBytes else 0)
        fun count(kinds: Set<MediaKind>) = (if (MediaKind.SCREENSHOTS in kinds) screenshots else 0) + (if (MediaKind.RECORDINGS in kinds) recordings else 0)
        /** Enough room for the backup plus the margin; null when the free space is not known. */
        fun fits(kinds: Set<MediaKind>): Boolean? = freeBytes?.let { it >= bytes(kinds) + SPACE_MARGIN }
    }

    data class Progress(val done: Long, val total: Long, val stage: String)
    private val _progress = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = _progress

    // ---- what is there ----

    private fun gamePath(kind: Kind, gameId: String, platform: String, name: String): String? {
        val p = runCatching { Platform.valueOf(platform) }.getOrNull() ?: return null
        val ref = (StorageHub.gameRef(gameId) ?: StorageHub.core.knownGame(gameId))?.let { StorageHub.refFor(gameId, it.title, it.platform) } ?: StorageHub.refFor(gameId, "game", p)
        return joinPath(StoragePaths.gameDir(kind, ref), name)
    }

    /** Everything a media backup of [kinds] would hold now, at its public path (demo cards excluded, D-110). */
    suspend fun sources(kinds: Set<MediaKind>): List<Source> = withContext(Dispatchers.IO) {
        val out = ArrayList<Source>(); val seen = HashSet<String>()
        if (MediaKind.SCREENSHOTS in kinds) for (s in runCatching { ScreenshotsHub.list() }.getOrDefault(emptyList())) {
            if (s.missing || StorageHub.isLocalOnly(s.gameId)) continue
            val path = if (s.source == "saf") s.path else gamePath(Kind.SCREENSHOTS, s.gameId, s.platform, s.name) ?: continue
            if (MediaFormat.classify(path) != MediaKind.SCREENSHOTS || !seen.add(path)) continue
            val uri = ScreenshotsHub.uriOf(s) ?: continue
            out += Source(path, MediaKind.SCREENSHOTS, s.sizeBytes, mapOf("gameId" to s.gameId, "platform" to s.platform, "name" to s.name, "takenAt" to s.takenAt.toString())) {
                runCatching { app.contentResolver.openInputStream(uri) }.getOrNull()
            }
        }
        if (MediaKind.RECORDINGS in kinds) for (e in RecordingsHub.all.value) {
            if (e.missing || StorageHub.isLocalOnly(e.gameId)) continue
            val path = if (e.source == "saf") e.path else gamePath(Kind.RECORDINGS, e.gameId, e.platform, e.name) ?: continue
            if (MediaFormat.classify(path) != MediaKind.RECORDINGS || !seen.add(path)) continue
            val meta = mapOf("recId" to e.recId, "gameId" to e.gameId, "platform" to e.platform, "name" to e.name, "takenAt" to e.takenAt.toString(),
                "durationMs" to e.durationMs.toString(), "width" to e.width.toString(), "height" to e.height.toString(), "hasAudio" to e.hasAudio.toString()).filterValues { it.isNotEmpty() }
            out += Source(path, MediaKind.RECORDINGS, e.sizeBytes, meta) {
                runCatching { if (e.source == "private") File(e.path).inputStream() else RecordingsHub.uriOf(e)?.let { app.contentResolver.openInputStream(it) } }.getOrNull()
            }
        }
        out
    }

    /** Free space where the backup goes: the granted folder, else shared storage (where the system picker usually saves). */
    fun freeBytes(): Long? = StorageHub.tree()?.takeIf { it.available() }?.let { runCatching { it.freeBytes() }.getOrNull() }
        ?: runCatching { StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrNull()

    suspend fun summary(): Summary = withContext(Dispatchers.IO) {
        val all = sources(MediaKind.entries.toSet())
        val s = all.filter { it.kind == MediaKind.SCREENSHOTS }; val r = all.filter { it.kind == MediaKind.RECORDINGS }
        Summary(s.size, s.sumOf { maxOf(0L, it.size) }, r.size, r.sumOf { maxOf(0L, it.size) }, freeBytes(), StorageHub.tree()?.available() == true)
    }

    // ---- making one ----

    sealed interface Outcome {
        data class Done(val name: String, val shown: String, val size: Long, val sha256: String, val manifest: MediaManifest) : Outcome
        data class Failed(val reason: Reason, val detail: String) : Outcome
    }
    enum class Reason { NOTHING, BUSY, NO_FOLDER, NO_SPACE, VERIFY, IO }

    /**
     * Writes a media backup of [kinds] to [target] (a document the player created in the system picker) or, when null,
     * to Backups/ in the granted folder. Streamed straight to its place, checked there in full, then made final.
     */
    suspend fun create(kinds: Set<MediaKind>, target: Uri? = null, now: Long = System.currentTimeMillis()): Outcome {
        if (kinds.isEmpty()) return Outcome.Failed(Reason.NOTHING, "")
        if (!BackupHub.dataLock.tryLock()) return Outcome.Failed(Reason.BUSY, "another backup, restore or cleanup is running")
        try { return withContext(Dispatchers.IO) { createLocked(kinds, target, now) } } finally { BackupHub.dataLock.unlock(); _progress.value = null }
    }

    private fun createLocked(kinds: Set<MediaKind>, target: Uri?, now: Long): Outcome {
        val src = kotlinx.coroutines.runBlocking { sources(kinds) }
        if (src.isEmpty()) return Outcome.Failed(Reason.NOTHING, "no ${kinds.joinToString("/")} to back up")
        val total = src.sumOf { maxOf(0L, it.size) }
        val name = MediaFormat.fileName(BackupHub.stamp(now))
        val t = if (target == null) StorageHub.tree()?.takeIf { it.available() } ?: return Outcome.Failed(Reason.NO_FOLDER, "no granted folder") else null
        val free = if (t != null) runCatching { t.freeBytes() }.getOrNull() else freeBytes()
        if (free != null && free < total + SPACE_MARGIN) return Outcome.Failed(Reason.NO_SPACE, "$free bytes free, $total needed")
        val r = app.contentResolver
        val dir = folder
        var finalName = name
        if (t != null) { var n = 2; while (runCatching { t.exists(joinPath(dir, finalName)) }.getOrDefault(false)) finalName = name.removeSuffix(".${MediaFormat.EXTENSION}") + "-${n++}.${MediaFormat.EXTENSION}" }
        val part = joinPath(dir, finalName + StoragePaths.PART)
        fun open(): java.io.OutputStream = if (t != null) { t.mkdirs(dir); t.openWrite(part) } else r.openOutputStream(target!!, "wt") ?: throw java.io.IOException("cannot write the chosen file")
        fun read(): InputStream = if (t != null) t.openRead(part) ?: throw java.io.IOException("written file vanished") else r.openInputStream(target!!) ?: throw java.io.IOException("cannot read the chosen file back")
        // p6mb3: the half-written file stayed behind (a single delete right after the failed write did not take effect):
        // delete, look again, retry; what still cannot be removed is logged (and repaired as a `.part` on the next start)
        fun drop() {
            if (t == null) { runCatching { android.provider.DocumentsContract.deleteDocument(r, target!!) }; return }
            repeat(10) { i ->
                val there = runCatching { t.exists(part) }.getOrDefault(true)
                if (!there) { if (i > 0) Log.i(TAG, "removed $part (attempt $i)"); return }
                val ok = runCatching { t.delete(part) }
                if (i > 0 || ok.isFailure || ok.getOrNull() == false) Log.w(TAG, "delete $part attempt ${i + 1}: $ok")
                Thread.sleep(100L * (i + 1))
            }
            Log.e(TAG, "could not remove $part")
        }
        try {
            _progress.value = Progress(0, total, "writing")
            val m = open().use { o ->
                MediaWriter(o, appInfo, now) { p -> faults("write:$p") }.use { w ->
                    for (s in src) w.add(s.path, s.size, s.meta, { done -> _progress.value = Progress(done, total, "writing") }, s.open)
                    w.finish(kinds)
                }
            }
            faults("verify")
            _progress.value = Progress(total, total, "verifying")
            // the copy in its final place, checked completely (every entry against the manifest), and its own checksum
            val md = MessageDigest.getInstance("SHA-256"); var size = 0L
            val v = read().use { s ->
                val tee = object : java.io.FilterInputStream(s) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int { val n = super.read(b, off, len); if (n > 0) { md.update(b, off, n); size += n }; return n }
                    override fun read(): Int { val c = super.read(); if (c >= 0) { md.update(c.toByte()); size++ }; return c }
                }
                MediaReader.verify(tee, File(app.cacheDir, "media-verify")).also { tee.readBytes() }
            }
            if (v !is MediaRead.Ok || v.manifest != m) { drop(); return Outcome.Failed(Reason.VERIFY, (v as? MediaRead.Bad)?.let { "${it.problem}: ${it.detail}" } ?: "manifest differs") }
            val sha = md.digest().joinToString("") { "%02x".format(it) }
            faults("finish")
            val shown = if (t != null) { t.rename(part, finalName); "${StorageHub.shownPath}/$dir/$finalName" } else displayName(target!!) ?: finalName
            Log.i(TAG, "media backup $shown: ${m.files.size} files ${m.totalBytes} B (archive $size B) sha=$sha")
            return Outcome.Done(finalName, shown, size, sha, m)
        } catch (e: Throwable) {
            drop()
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "media backup failed: $e")
            return Outcome.Failed(if (isNoSpace(e)) Reason.NO_SPACE else Reason.IO, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun displayName(u: Uri): String? = runCatching {
        app.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    // ---- restoring ----

    enum class Action { ADD, SAME, CONFLICT, REJECTED }
    data class Item(val file: MediaFile, val action: Action, val reason: String? = null)
    data class Plan(val manifest: MediaManifest, val items: List<Item>) {
        fun count(a: Action) = items.count { it.action == a }
        val addBytes: Long get() = items.filter { it.action == Action.ADD }.sumOf { it.file.size }
    }
    sealed interface Checked {
        data class Ok(val plan: Plan, val freeBytes: Long?) : Checked
        data class Bad(val problem: String, val detail: String) : Checked
    }

    /** Checks the whole archive at [uri] and says what restoring it would do; nothing is written. */
    suspend fun check(uri: Uri): Checked = withContext(Dispatchers.IO) {
        val v = runCatching { app.contentResolver.openInputStream(uri)?.use { MediaReader.verify(it, File(app.cacheDir, "media-verify")) } }.getOrElse { return@withContext Checked.Bad("IO", it.message ?: "") }
            ?: return@withContext Checked.Bad("IO", "cannot open the file")
        if (v is MediaRead.Bad) return@withContext Checked.Bad(v.problem.name, v.detail)
        val m = (v as MediaRead.Ok).manifest
        val t = StorageHub.tree()?.takeIf { it.available() }
        val ids = RecordingsHub.all.value.map { it.recId }.filter { it.isNotEmpty() }.toSet()
        val items = m.files.map { f ->
            when {
                t == null -> Item(f, Action.REJECTED, "needs the public folder")
                f.kind == MediaKind.RECORDINGS && f.meta["recId"]?.let { it in ids } == true -> Item(f, Action.SAME, "already in the recordings")
                else -> when (val h = runCatching { SafeWrite.hashOf(t, f.path) }.getOrNull()) {
                    null -> Item(f, Action.ADD)
                    else -> if (h.sha == f.sha256 && h.size == f.size) Item(f, Action.SAME) else Item(f, Action.CONFLICT, "a different file of this name is kept")
                }
            }
        }
        Checked.Ok(Plan(m, items), t?.let { runCatching { it.freeBytes() }.getOrNull() })
    }

    data class Restored(val added: List<String>, val same: Int, val conflicts: List<String>, val rejected: List<String>, val failed: String? = null, val rolledBack: Int = 0)

    /**
     * Restores what [plan] adds. Each file is streamed from the archive into the granted folder and checked (SHA-256 and
     * size against the manifest, the place still empty) before it is made final. On any failure every file this restore
     * added is removed again and its index row dropped; files that were there before are never touched.
     */
    suspend fun restore(uri: Uri, plan: Plan): Restored {
        if (!BackupHub.dataLock.tryLock()) return Restored(emptyList(), 0, emptyList(), emptyList(), "BUSY")
        try { return withContext(Dispatchers.IO) { restoreLocked(uri, plan) } } finally { BackupHub.dataLock.unlock(); _progress.value = null }
    }

    private suspend fun restoreLocked(uri: Uri, plan: Plan): Restored {
        val conflicts = plan.items.filter { it.action == Action.CONFLICT }.map { it.file.path }
        val rejected = plan.items.filter { it.action == Action.REJECTED }.map { it.file.path }
        val same = plan.count(Action.SAME)
        val adds = plan.items.filter { it.action == Action.ADD }.associateBy { it.file.path }
        if (adds.isEmpty()) return Restored(emptyList(), same, conflicts, rejected)
        val t = StorageHub.tree()?.takeIf { it.available() } ?: return Restored(emptyList(), same, conflicts, rejected + adds.keys, "NO_FOLDER")
        val need = adds.values.sumOf { it.file.size }
        runCatching { t.freeBytes() }.getOrNull()?.let { if (it < need + SPACE_MARGIN) return Restored(emptyList(), same, conflicts, rejected, "NO_SPACE: $it bytes free, $need needed") }
        val written = ArrayList<MediaFile>()
        var done = 0L
        try {
            app.contentResolver.openInputStream(uri)?.use { input ->
                MediaReader.entries(input, plan.manifest) { f, s ->
                    if (f.path !in adds) return@entries
                    faults("restore:${f.path}")
                    _progress.value = Progress(done, need, "restoring")
                    // the place must still be empty when the file is made final: a file the player put there meanwhile stays
                    val w = SafeWrite.writeStream(t, f.path, f.size, { s }, expect = { it == null })
                    if (w.sha != f.sha256 || w.size != f.size) { runCatching { t.delete(f.path) }; throw BackupException(xyz.goosegba.arc.core.backup.BackupProblem.MISMATCH, "${f.path} differs from the manifest") }
                    written += f; done += f.size
                }
            } ?: throw java.io.IOException("cannot open the file")
            if (written.size != adds.size) throw java.io.IOException("${adds.size - written.size} files were not in the archive")
            faults("index")
            val notPlaying = ArrayList<String>()
            for (f in written) {
                val name = f.path.substringAfterLast('/')
                when (f.kind) {
                    MediaKind.SCREENSHOTS -> {
                        val seg = f.path.split('/')
                        val gameId = f.meta["gameId"]; val p = runCatching { Platform.valueOf(seg[1]) }.getOrNull()
                        if (gameId != null && p != null) ScreenshotsHub.record(f.path, "saf", gameId, p, name, f.size, f.meta["takenAt"]?.toLongOrNull() ?: System.currentTimeMillis())
                    }
                    MediaKind.RECORDINGS -> if (RecordingsHub.adoptRestored(f.path, f.size, f.meta) == null) notPlaying += f.path
                }
            }
            Log.i(TAG, "media restore: ${written.size} added, $same same, ${conflicts.size} conflicts, ${rejected.size} rejected; not in the list (does not play / no game): $notPlaying")
            return Restored(written.map { it.path }, same, conflicts, rejected + notPlaying)
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // undo: only files this restore wrote (they did not exist before, see the plan and expect = empty)
            for (f in written) runCatching { t.delete(f.path) }
            runCatching { RecordingsHub.forgetPaths(written.map { it.path }.toSet()) }
            for (f in written) if (f.kind == MediaKind.SCREENSHOTS) runCatching { ScreenshotsHub.forget(f.path) }
            Log.w(TAG, "media restore failed, ${written.size} files removed again: $e")
            return Restored(emptyList(), same, conflicts, rejected, (if (isNoSpace(e)) "NO_SPACE: " else "") + (e.message ?: e.javaClass.simpleName), written.size)
        }
    }
}
