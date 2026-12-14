// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.data.storage.MediaResult
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.storage.Kind
import xyz.goosegba.arc.core.storage.RecordingEntry
import xyz.goosegba.arc.core.storage.RecordingIndex
import xyz.goosegba.arc.core.storage.joinPath
import xyz.goosegba.arc.core.storage.RestoreReport
import xyz.goosegba.arc.core.storage.parentOf
import java.io.File

/**
 * E5-E: GooseyArc's own game recordings (X-PLAY-09). A recording is encoded into a private temporary file, checked,
 * then copied into `Recordings/` of the unified storage (E0-S); only then is the temporary file removed. When the
 * public folder cannot be written (grant withdrawn, no space there) the checked file is kept inside the app as
 * "待导出" and copied later — a finished recording is never thrown away. An unfinished one (process killed while
 * recording) has no index and cannot be played: its temporary file is removed at the next start and never listed.
 *
 * The list holds only what GooseyArc recorded. Recordings are not part of the full backup (BackupFormat, D-098); the
 * player's files are only touched on the player's own rename / delete (after confirmation).
 */
/**
 * P6 §6: fault injection for the recording safety tests only. Every switch is off by default (null / false / -1 / 0);
 * normal use never sets them. Faults are injected where the real fault would surface (free space read, encoder call,
 * the finished file, the public copy), so the code that handles them is the real code.
 */
object RecProbe {
    /** Record without GooseyArc's mark (a look-alike video that must not be taken back after a reinstall). */
    @Volatile var noIdentity = false
    /** Pretend this many free bytes in private storage. */
    @Volatile var freeBytes: Long? = null
    /** The public copy of a finished recording fails (as a failed sync). */
    @Volatile var publishFails = false
    /** The encoder throws once this many pictures went in (as a codec error). */
    @Volatile var encoderFailAfter = -1
    /** The finished file is damaged (cut in half) before it is checked. */
    @Volatile var corruptBeforeCheck = false
    /** Holds the "saving" phase this long before the file is finished (leaving while saving). */
    @Volatile var finishDelayMs = 0L
    /**
     * D-129 (NEXT-RD-AV-02, tests only): told of each picture marker (a grabbed picture turning bright, mean > 128) and
     * each sound marker (1 ms RMS above 1500 after at least 30 ms of quiet) inside the recorder, before encoding:
     * kind "pic" with its recording time (µs, the picture's timestamp), kind "snd" with the recording time the core made
     * it (µs) and the time it was placed in the sound track (µs). Null = no detection work at all.
     */
    @Volatile var markers: ((kind: String, us: Long, placedUs: Long) -> Unit)? = null
    fun reset() { noIdentity = false; freeBytes = null; publishFails = false; encoderFailAfter = -1; corruptBeforeCheck = false; finishDelayMs = 0; markers = null }
}

object RecordingsHub {
    const val TAG = "GaRec"
    private lateinit var app: Context
    private val lock = Mutex()
    private val _all = MutableStateFlow<List<RecordingEntry>>(emptyList())
    val all: StateFlow<List<RecordingEntry>> = _all
    @Volatile var initialized = false; private set
    private var restorerAdded = false

    private val root get() = File(app.filesDir, "recordings")
    private val tmpDir get() = File(root, "tmp")
    private val pendingDir get() = File(root, "pending")
    private val indexFile get() = File(root, "index.txt")

    /** Temporary files of recordings running in this process (never removed by [cleanupOrphans]). */
    private val active = java.util.Collections.synchronizedSet(HashSet<String>())

    fun init(context: Context) {
        app = context.applicationContext
        root.mkdirs(); tmpDir.mkdirs(); pendingDir.mkdirs()
        _all.value = runCatching { RecordingIndex.decode(indexFile.readText()) }.getOrDefault(emptyList())
        initialized = true
        if (!restorerAdded) { restorerAdded = true; StorageHub.restorers += { recoverFromPublic() } }
        val n = cleanupOrphans()
        if (n > 0) Log.i(TAG, "removed $n unfinished recording file(s) from an earlier run")
    }

    /** Free bytes where recordings are encoded (the app's private storage). */
    fun privateFree(): Long? = RecProbe.freeBytes ?: runCatching { root.usableSpace }.getOrNull()

    /** A new private temporary file for one recording. */
    fun newTemp(): File = File(tmpDir, "rec_" + System.nanoTime() + ".mp4.part").also { active += it.absolutePath }

    /** The temporary file is finished with (published, kept as pending, or failed and deleted). */
    fun release(f: File) { active -= f.absolutePath }

    /** Unfinished temporary files left by a run that ended while recording. Returns how many were removed. */
    fun cleanupOrphans(): Int = tmpDir.listFiles().orEmpty().count { f -> f.absolutePath !in active && f.delete() }

    private fun save(list: List<RecordingEntry>) {
        _all.value = list.sortedByDescending { it.takenAt }
        val tmp = File(root, "index.txt.part")
        tmp.writeText(RecordingIndex.encode(_all.value))
        if (!tmp.renameTo(indexFile)) { indexFile.delete(); tmp.renameTo(indexFile) }
    }

    /**
     * Copies the checked recording [file] to the public folder and indexes it. On failure it is moved to the app's
     * pending folder and indexed as "private". Returns the entry and where it is shown.
     */
    suspend fun publish(
        file: File, contentId: String, title: String, platform: Platform, stamp: String,
        durationMs: Long, width: Int, height: Int, hasAudio: Boolean, recId: String = "", takenAt: Long = System.currentTimeMillis(),
    ): Pair<RecordingEntry, String> = withContext(Dispatchers.IO) {
        val r = if (RecProbe.publishFails) MediaResult.Failed(false, false) else if (StorageHub.initialized) runCatching {
            StorageHub.saveMediaFile(Kind.RECORDINGS, StorageHub.refFor(contentId, title, platform), stamp, "mp4", "video/mp4", file)
        }.getOrElse { MediaResult.Failed(false, false) } else MediaResult.Failed(false, false)
        val entry: RecordingEntry
        val shown: String
        if (r is MediaResult.Saved) {
            entry = RecordingEntry(r.path, contentId, platform.name, r.name, takenAt, r.size, durationMs, width, height, hasAudio, if (r.publicFolder) "saf" else "mediastore", recId = recId)
            shown = r.shown
            file.delete()
        } else {
            val name = xyz.goosegba.arc.core.storage.StoragePaths.safeName(title, 60) + "_" + stamp + ".mp4"
            var dest = File(pendingDir, name)
            var n = 1
            while (dest.exists()) dest = File(pendingDir, name.removeSuffix(".mp4") + "_" + (n++) + ".mp4")
            if (!file.renameTo(dest)) { file.copyTo(dest); file.delete() }
            entry = RecordingEntry(dest.absolutePath, contentId, platform.name, dest.name, takenAt, dest.length(), durationMs, width, height, hasAudio, "private", recId = recId)
            shown = dest.name
            Log.w(TAG, "public folder not writable ($r): kept inside the app as pending")
        }
        release(file)
        lock.withLock { save(_all.value.filter { it.path != entry.path } + entry) }
        entry to shown
    }

    /** Copies recordings kept inside the app to the public folder (after a new grant). Returns how many moved. */
    suspend fun retryPending(platformOf: (String) -> Platform?, titleOf: (String) -> String?): Int = withContext(Dispatchers.IO) {
        var moved = 0
        for (e in _all.value.filter { it.source == "private" }) {
            val f = File(e.path)
            if (!f.exists()) continue
            val p = platformOf(e.gameId) ?: runCatching { Platform.valueOf(e.platform) }.getOrNull() ?: continue
            val r = if (RecProbe.publishFails) null else runCatching {
                StorageHub.saveMediaFile(Kind.RECORDINGS, StorageHub.refFor(e.gameId, titleOf(e.gameId) ?: e.name.substringBeforeLast('_'), p),
                    e.name.removeSuffix(".mp4").substringAfterLast('_', "rec"), "mp4", "video/mp4", f)
            }.getOrNull()
            if (r is MediaResult.Saved) {
                f.delete(); moved++
                lock.withLock { save(_all.value.filter { it.path != e.path } + e.copy(path = r.path, name = r.name, source = if (r.publicFolder) "saf" else "mediastore")) }
            }
        }
        moved
    }

    /**
     * P6 §7.1, after a reinstall or on another device ("恢复已有数据", run by [StorageHub.recover] once the player has
     * granted the folder again): the videos under `Recordings/` of the granted folder that carry GooseyArc's own mark
     * ([RecIdentity]) and play are indexed again. Never by file name or title alone; never outside `Recordings/` (no
     * system gallery); nothing is written, moved or renamed in the public folder. Already indexed (same path or same
     * recording id) counts as identical; unmarked or unreadable videos are reported as rejected and left alone.
     */
    suspend fun recoverFromPublic(): RestoreReport = withContext(Dispatchers.IO) {
        val t = StorageHub.tree() ?: return@withContext RestoreReport()
        val found = ArrayList<Pair<String, Long>>()
        fun walk(dir: String, depth: Int) {
            if (depth > 4) return
            for (e in runCatching { t.list(dir) }.getOrNull().orEmpty()) {
                val p = joinPath(dir, e.name)
                if (e.isDir) walk(p, depth + 1) else if (e.name.endsWith(".mp4", ignoreCase = true)) found += p to e.size
            }
        }
        walk(Kind.RECORDINGS.folder, 0)
        val restored = ArrayList<String>(); val identical = ArrayList<String>(); val rejected = ArrayList<Pair<String, String>>()
        val added = ArrayList<RecordingEntry>()
        val now = _all.value
        val paths = now.filter { it.source == "saf" }.map { it.path }.toHashSet()
        val ids = now.map { it.recId }.filter { it.isNotEmpty() }.toHashSet()
        for ((path, size) in found) {
            if (path in paths) { identical += path; continue }
            val uri = t.documentUri(path)
            val id = RecIdentity.read(app, uri)
            if (id == null) { rejected += path to "no GooseyArc mark"; continue }
            if (id.recId in ids) { identical += path; continue }
            val m = MediaMetadataRetriever()
            val e = try {
                m.setDataSource(app, uri)
                val dur = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }
                val w = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                val h = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                val audio = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
                if (dur == null || w == null || h == null) null
                else RecordingEntry(path, id.gameId, id.platform, xyz.goosegba.arc.core.storage.nameOf(path), id.takenAt, size, dur, w, h, audio, "saf", recId = id.recId)
            } catch (_: Exception) { null } finally { runCatching { m.release() } }
            if (e == null) { rejected += path to "does not play"; continue }
            added += e; ids += id.recId; restored += path
        }
        if (added.isNotEmpty()) lock.withLock { save(_all.value + added) }
        Log.i(TAG, "recover: ${restored.size} taken back, ${identical.size} already known, ${rejected.size} left alone $rejected")
        RestoreReport(restored = restored, identical = identical, rejected = rejected)
    }

    /**
     * P6 §7.3: a recording a media backup put back at [path] in the granted folder. Its game, time and id come from the
     * file's own mark when it has one, else from the backup's [meta]; length and size from the file itself. Not added
     * (null) when it does not play, or when the index already has it (same path or same recording id).
     */
    suspend fun adoptRestored(path: String, size: Long, meta: Map<String, String>): RecordingEntry? = withContext(Dispatchers.IO) {
        val t = StorageHub.tree() ?: return@withContext null
        val uri = t.documentUri(path)
        val id = RecIdentity.read(app, uri)
        val gameId = id?.gameId ?: meta["gameId"]?.takeIf { it.matches(Regex("[A-Za-z0-9_.:-]{1,128}")) } ?: return@withContext null
        val platform = id?.platform ?: meta["platform"] ?: path.split('/').getOrNull(1) ?: return@withContext null
        val m = MediaMetadataRetriever()
        val e = try {
            m.setDataSource(app, uri)
            val dur = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }
            val w = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            val h = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            val audio = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            if (dur == null || w == null || h == null) null
            else RecordingEntry(path, gameId, platform, xyz.goosegba.arc.core.storage.nameOf(path), id?.takenAt ?: meta["takenAt"]?.toLongOrNull() ?: System.currentTimeMillis(),
                size, dur, w, h, audio, "saf", recId = id?.recId ?: meta["recId"].orEmpty())
        } catch (_: Exception) { null } finally { runCatching { m.release() } }
        if (e == null) return@withContext null
        lock.withLock {
            val cur = _all.value
            if (cur.any { it.path == path && it.source == "saf" } || (e.recId.isNotEmpty() && cur.any { it.recId == e.recId })) return@withLock null
            save(cur + e); e
        }
    }

    /** Index rows only (the file is not touched): a media restore that is rolled back forgets what it added. */
    suspend fun forgetPaths(paths: Set<String>) = withContext(Dispatchers.IO) { lock.withLock { save(_all.value.filter { it.path !in paths }) } }

    /** Uri the system can play or share, or null ("private" recordings are copied out first). */
    fun uriOf(e: RecordingEntry): Uri? = when (e.source) {
        "saf" -> StorageHub.tree()?.documentUri(e.path)
        "mediastore" -> runCatching { Uri.parse(e.path) }.getOrNull()
        else -> null
    }

    /** First picture of the video, for the list (null when the file cannot be read). */
    suspend fun thumbnail(e: RecordingEntry, maxEdge: Int): Bitmap? = withContext(Dispatchers.IO) {
        val m = MediaMetadataRetriever()
        try {
            if (e.source == "private") m.setDataSource(e.path) else m.setDataSource(app, uriOf(e) ?: return@withContext null)
            val b = m.getFrameAtTime(0) ?: return@withContext null
            val k = maxEdge.toFloat() / maxOf(b.width, b.height)
            if (k < 1f) Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true).also { if (it !== b) b.recycle() } else b // X-GPQ-08
        } catch (_: Exception) { null } finally { runCatching { m.release() } }
    }

    /** Marks recordings whose file is gone (deleted or moved outside GooseyArc) as missing; never deletes a file. */
    suspend fun refresh(): Int = withContext(Dispatchers.IO) {
        lock.withLock {
            var missing = 0
            val list = _all.value.map { e ->
                val there = when (e.source) {
                    "saf" -> StorageHub.tree()?.let { t -> runCatching { t.exists(e.path) }.getOrNull() }
                    "mediastore" -> runCatching { app.contentResolver.query(Uri.parse(e.path), null, null, null, null)?.use { it.count > 0 } }.getOrNull()
                    else -> File(e.path).exists()
                }
                val gone = there == false
                if (gone) missing++
                if (there == null) e else e.copy(missing = gone)
            }
            save(list)
            missing
        }
    }

    suspend fun rename(e: RecordingEntry, newBase: String): Boolean = withContext(Dispatchers.IO) {
        val name = RecordingIndex.renamed(e.name, newBase) ?: return@withContext false
        if (name == e.name) return@withContext true
        val updated: RecordingEntry? = when (e.source) {
            "saf" -> {
                val t = StorageHub.tree() ?: return@withContext false
                val dest = joinPath(parentOf(e.path), name)
                if (runCatching { t.exists(dest) }.getOrDefault(true)) return@withContext false
                if (runCatching { t.rename(e.path, name) }.isFailure) null else e.copy(path = dest, name = name)
            }
            "mediastore" -> {
                val ok = runCatching { app.contentResolver.update(Uri.parse(e.path), ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name) }, null, null) > 0 }.getOrDefault(false)
                if (ok) e.copy(name = name) else null
            }
            else -> {
                val f = File(e.path); val dest = File(f.parentFile, name)
                if (dest.exists() || !f.renameTo(dest)) null else e.copy(path = dest.absolutePath, name = name)
            }
        }
        if (updated == null) return@withContext false
        lock.withLock { save(_all.value.filter { it.path != e.path } + updated) }
        true
    }

    /** After the player confirmed: deletes this one recording file (and only it) and its index line. */
    suspend fun delete(e: RecordingEntry): Boolean = withContext(Dispatchers.IO) {
        val ok = when (e.source) {
            "saf" -> StorageHub.tree()?.let { t -> runCatching { t.delete(e.path) || !t.exists(e.path) }.getOrDefault(false) } ?: false
            "mediastore" -> runCatching { app.contentResolver.delete(Uri.parse(e.path), null, null) >= 0 }.getOrDefault(false)
            else -> File(e.path).let { it.delete() || !it.exists() }
        }
        if (ok || e.missing) lock.withLock { save(_all.value.filter { it.path != e.path }) }
        ok || e.missing
    }

    /** Test helper: removes index lines of the given game only (the files stay; the caller deletes its own files). */
    suspend fun forgetGame(gameId: String) = withContext(Dispatchers.IO) { lock.withLock { save(_all.value.filter { it.gameId != gameId }) } }
}
