// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data.backup

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.backup.AppInfo
import xyz.goosegba.arc.core.backup.BackupCollector
import xyz.goosegba.arc.core.backup.BackupFormat
import xyz.goosegba.arc.core.backup.BackupReader
import xyz.goosegba.arc.core.backup.BackupWriter
import xyz.goosegba.arc.core.backup.Category
import xyz.goosegba.arc.core.backup.ExtraSource
import xyz.goosegba.arc.core.backup.Manifest
import xyz.goosegba.arc.core.backup.RandomRead
import xyz.goosegba.arc.core.backup.ReadResult
import xyz.goosegba.arc.core.backup.ZipPeek
import xyz.goosegba.arc.core.data.ScreenshotsHub
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.gamedata.CoreStamp
import xyz.goosegba.arc.core.gamedata.isNoSpace
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.storage.Kind
import xyz.goosegba.arc.core.storage.SafeWrite
import xyz.goosegba.arc.core.storage.StoragePaths
import xyz.goosegba.arc.core.storage.joinPath
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Where a finished backup lives. */
enum class BackupPlace {
    /** `Download/GooseyArc/…/Backups/` through the player's folder grant. */
    PUBLIC_TREE,
    /** The same folder written through MediaStore (Android 10+, no grant). */
    PUBLIC_MEDIA,
    /** Inside the app only (no grant, Android 8–9): lost when the app is uninstalled. */
    PRIVATE,
    /** A place the player chose in the system file picker. */
    PICKED,
}

data class BackupInfo(
    val name: String,
    val place: BackupPlace,
    /** Public path (tree), content uri (media, picked) or absolute file path (private). */
    val location: String,
    val shown: String,
    val size: Long,
    val modified: Long,
    /** Null when the manifest cannot be read without a full check (unfinished, damaged, or an unusual archive). */
    val manifest: Manifest?,
)

sealed interface BackupOutcome {
    data class Done(val info: BackupInfo, val sha256: String, val skipped: List<String>) : BackupOutcome
    data class Failed(val reason: BackupFailure, val detail: String) : BackupOutcome
}

enum class BackupFailure { NO_SPACE, IO, VERIFY, BUSY, NOTHING_CHOSEN }

/** Progress shown while a backup runs. */
data class BackupProgress(val stage: Stage, val bytes: Long = 0) {
    enum class Stage { PREPARING, COLLECTING, VERIFYING, PUBLISHING }
}

/**
 * Full personal backup on Android (E2-A, X-SAVE-01). One run at a time, and never during a restore or a cleanup
 * ([dataLock]). Order:
 *
 * 1. [beforeBackup] hooks: pending save writes finish (SaveWriteGate), generated files are exported again, the storage
 *    queue is flushed, so the private mirror holds the current library, albums, notes, play history and settings;
 * 2. the backup is written to a private work file (`files/backup-work/…part`), saves read through
 *    [BackupWriter.addStable] (committed version, unchanged while it was read);
 * 3. the work file is checked completely ([BackupReader.verify]); a failed check never produces a backup;
 * 4. the checked file is published (`Backups/` through the grant with SafeWrite, else MediaStore, else kept private;
 *    or the file the player picked), and the published copy is read back and compared by SHA-256;
 * 5. the work file is removed. Any failure removes what this run wrote and leaves every other file as it was.
 */
object BackupHub {
    private lateinit var app: Context
    private lateinit var appInfo: AppInfo
    @Volatile var initialized = false
        private set

    /** Run before every backup (and before a pre-restore backup), in order. */
    val beforeBackup = mutableListOf<suspend () -> Unit>()

    /** Backups, restores and cleanups never run at the same time. */
    val dataLock = Mutex()

    private val _progress = MutableStateFlow<BackupProgress?>(null)
    val progress: StateFlow<BackupProgress?> = _progress.asStateFlow()

    /** Test hook: called before each step / entry ("collect:<path>", "verify", "publish"); may throw. */
    @Volatile var faults: (String) -> Unit = {}

    private const val PREFS = "gooseyarc_backup"

    fun init(context: Context, info: AppInfo) {
        app = context.applicationContext
        appInfo = info
        initialized = true
        // a run killed half-way leaves only its work file: never a backup
        runCatching { workDir.listFiles()?.forEach { it.deleteRecursively() } }
    }

    val workDir: File get() = File(app.filesDir, "backup-work")
    val privateDir: File get() = File(app.filesDir, "backups")

    /** Vault of the full backups (E2-C): `backup:<file name>` locks; a locked backup is never pruned or deleted. */
    val vault: xyz.goosegba.arc.core.gamedata.VaultStore get() = xyz.goosegba.arc.core.gamedata.VaultStore(File(app.filesDir, "vault"))
    fun isLocked(info: BackupInfo): Boolean = vault.isLocked(xyz.goosegba.arc.core.gamedata.VaultStore.backupId(info.name))

    /** SHA-256 of the whole backup file, streamed; null when it cannot be read. */
    suspend fun sha256(info: BackupInfo): String? = withContext(Dispatchers.IO) {
        val s = open(info) ?: return@withContext null
        runCatching {
            s.use { input ->
                val md = java.security.MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(64 * 1024)
                while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
                md.digest().joinToString("") { "%02x".format(it) }
            }
        }.getOrNull()
    }

    /** Locks a full backup in the vault with its current checksum; false when it cannot be read. */
    suspend fun lock(info: BackupInfo): Boolean {
        val sha = sha256(info) ?: return false
        vault.lock(xyz.goosegba.arc.core.gamedata.VaultStore.backupId(info.name), sha)
        return true
    }

    fun unlock(info: BackupInfo) { vault.unlock(xyz.goosegba.arc.core.gamedata.VaultStore.backupId(info.name)) }

    /** Integrity of the locked full backups: present, same checksum as when locked, and a valid backup. */
    suspend fun checkLocked(all: List<BackupInfo>): List<Pair<xyz.goosegba.arc.core.gamedata.VaultEntry, xyz.goosegba.arc.core.gamedata.VaultCheckStatus>> {
        val byId = all.associateBy { xyz.goosegba.arc.core.gamedata.VaultStore.backupId(it.name) }
        return vault.all().values.filter { it.locked }.map { e ->
            val info = byId[e.id]
            e to when {
                info == null -> xyz.goosegba.arc.core.gamedata.VaultCheckStatus.MISSING
                sha256(info) != e.lockedSha -> xyz.goosegba.arc.core.gamedata.VaultCheckStatus.CHANGED
                check(info) !is ReadResult.Ok -> xyz.goosegba.arc.core.gamedata.VaultCheckStatus.DAMAGED
                else -> xyz.goosegba.arc.core.gamedata.VaultCheckStatus.OK
            }
        }
    }

    private const val K_LAST_BACKUP = "lastBackup"

    /**
     * Newest full backup made by the player (E2-F): the last one this install made, or the newest one found in the usual
     * places (after a reinstall or a restore); pre-restore backups do not count.
     */
    suspend fun lastBackupAt(): Long? {
        if (!initialized) return null
        val made = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(K_LAST_BACKUP, 0L).takeIf { it > 0 }
        val found = runCatching { list() }.getOrDefault(emptyList()).filter { !it.name.startsWith(RestoreHub.PRE_RESTORE) && it.manifest != null }
            .maxOfOrNull { it.manifest!!.createdAt.takeIf { c -> c > 0 } ?: it.modified }
        return listOfNotNull(made, found).maxOrNull()
    }

    // ---- cores seen (core type and version for the manifest and the compatibility check) ----

    // A stamp from before an APK replacement must not authorize an import into a newer core.
    private val installation by lazy {
        runCatching { app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime }.getOrNull()
    }

    fun currentInstallCore(platform: Platform): CoreStamp? {
        if (!initialized) return null
        val updated = installation ?: return null
        if (app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("seen." + platform.name, -1L) != updated) return null
        return currentCore(platform)
    }

    /** Called when a core was loaded: the last core of each platform is remembered for backups made later. */
    fun noteCore(platform: Platform, stamp: CoreStamp) {
        if (!initialized) return
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("seen." + platform.name, installation ?: -1L)
            .putString("core." + platform.name, listOf(stamp.id, stamp.name, stamp.version, stamp.abi.toString(), stamp.isTestCore.toString()).joinToString("\u0001"))
            .apply()
    }

    /** The core that last ran games of [platform] here; null when none ran yet (then nothing is judged against it). */
    fun currentCore(platform: Platform): CoreStamp? {
        if (!initialized) return null
        val s = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("core." + platform.name, null) ?: return null
        val p = s.split("\u0001")
        if (p.size != 5) return null
        return CoreStamp(p[0], p[1], p[2], p[3].toIntOrNull() ?: 0, p[4] == "true")
    }

    // ---- creating ----

    fun stamp(now: Long): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(now))

    /** Screenshots indexed by the album, wherever they are (granted folder or MediaStore), at their public path. */
    private suspend fun screenshotSources(): List<ExtraSource> {
        val out = ArrayList<ExtraSource>()
        val seen = HashSet<String>()
        for (s in runCatching { ScreenshotsHub.list() }.getOrDefault(emptyList())) {
            if (s.missing) continue
            if (StorageHub.isLocalOnly(s.gameId)) continue   // D-110: demo cards are not in a player's backup
            val path = if (s.source == "saf") s.path else {
                val p = runCatching { Platform.valueOf(s.platform) }.getOrNull() ?: continue
                val ref = (StorageHub.gameRef(s.gameId) ?: StorageHub.core.knownGame(s.gameId))?.let { StorageHub.refFor(s.gameId, it.title, it.platform) } ?: StorageHub.refFor(s.gameId, "game", p)
                joinPath(StoragePaths.gameDir(Kind.SCREENSHOTS, ref), s.name)
            }
            if (BackupFormat.classify(path) != Category.SCREENSHOTS || !seen.add(path)) continue
            val uri = ScreenshotsHub.uriOf(s) ?: continue
            out += ExtraSource(path, Category.SCREENSHOTS, s.gameId, -1) { runCatching { app.contentResolver.openInputStream(uri) }.getOrNull() }
        }
        return out
    }

    /**
     * Makes a backup of [chosen]. [target]: a document the player created in the system picker, or null for the default
     * place. [label] names the file ("GooseyArc-Backup", "GooseyArc-PreRestore"). [toPrivate] forces the private folder
     * (pre-restore backups, which must not depend on the public folder).
     */
    suspend fun create(chosen: Set<Category>, target: Uri? = null, label: String = "GooseyArc-Backup", toPrivate: Boolean = false, now: Long = System.currentTimeMillis()): BackupOutcome {
        if (chosen.isEmpty()) return BackupOutcome.Failed(BackupFailure.NOTHING_CHOSEN, "")
        if (!dataLock.tryLock()) return BackupOutcome.Failed(BackupFailure.BUSY, "another backup, restore or cleanup is running")
        try { return createLocked(chosen, target, label, toPrivate, now) } finally { dataLock.unlock(); _progress.value = null }
    }

    /** For callers already holding [dataLock] (the pre-restore backup inside a restore). */
    suspend fun createLocked(chosen: Set<Category>, target: Uri?, label: String, toPrivate: Boolean, now: Long): BackupOutcome = withContext(Dispatchers.IO) {
        _progress.value = BackupProgress(BackupProgress.Stage.PREPARING)
        for (h in beforeBackup) runCatching { h() }
        StorageHub.flush(5_000)
        // Never the name of a backup that exists: two backups in the same second must not replace each other.
        val name = freeName(BackupFormat.fileName(stamp(now), label), target != null)
        workDir.mkdirs()
        val work = File(workDir, "$name.part")
        try {
            _progress.value = BackupProgress(BackupProgress.Stage.COLLECTING)
            val collector = BackupCollector(StorageHub.core, StorageHub.gamedataRoot, File(app.filesDir, "covers"), File(app.filesDir, "backgrounds"), ::currentCore)
            val extras = if (Category.SCREENSHOTS in chosen) screenshotSources() else emptyList()
            val result = work.outputStream().use { o ->
                BackupWriter(o, appInfo, now) { p -> faults("collect:$p"); _progress.value = BackupProgress(BackupProgress.Stage.COLLECTING, 0) }.use { w ->
                    StorageHub.onEvents { } // everything queued before this point is in the mirror
                    collector.collect(w, chosen, extras)
                }
            }
            // 3. full check of what was written
            _progress.value = BackupProgress(BackupProgress.Stage.VERIFYING, work.length())
            faults("verify")
            val v = work.inputStream().use { BackupReader.verify(it, File(workDir, "verify")) }
            if (v !is ReadResult.Ok) { work.delete(); return@withContext BackupOutcome.Failed(BackupFailure.VERIFY, (v as ReadResult.Bad).problem.name + ": " + v.detail) }
            val sha = sha256(work)
            // 4. publish and read back
            _progress.value = BackupProgress(BackupProgress.Stage.PUBLISHING, work.length())
            faults("publish")
            val info = publish(work, name, target, toPrivate, result.manifest, sha)
            if (label != RestoreHub.PRE_RESTORE) app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(K_LAST_BACKUP, now).apply()
            BackupOutcome.Done(info, sha, result.skipped)
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            BackupOutcome.Failed(if (isNoSpace(e)) BackupFailure.NO_SPACE else BackupFailure.IO, e.message ?: e.javaClass.simpleName)
        } finally {
            work.delete()
            File(workDir, "verify").deleteRecursively()
        }
    }

    private suspend fun freeName(base: String, picked: Boolean): String {
        if (picked) return base
        val taken = HashSet<String>()
        runCatching { list().forEach { taken += it.name } }
        privateDir.listFiles()?.forEach { taken += it.name }
        if (base !in taken) return base
        val stem = base.removeSuffix("." + BackupFormat.EXTENSION)
        var n = 2
        while ("$stem-$n.${BackupFormat.EXTENSION}" in taken) n++
        return "$stem-$n.${BackupFormat.EXTENSION}"
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val b = ByteArray(256 * 1024); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256(s: InputStream): Pair<String, Long> {
        val md = MessageDigest.getInstance("SHA-256")
        var total = 0L
        s.use { val b = ByteArray(256 * 1024); while (true) { val n = it.read(b); if (n < 0) break; md.update(b, 0, n); total += n } }
        return md.digest().joinToString("") { "%02x".format(it) } to total
    }

    private fun publish(work: File, name: String, target: Uri?, toPrivate: Boolean, m: Manifest, sha: String): BackupInfo {
        val size = work.length()
        val now = System.currentTimeMillis()
        if (target != null) {
            val r = app.contentResolver
            try {
                (r.openOutputStream(target, "wt") ?: throw java.io.IOException("cannot write the chosen file")).use { out -> work.inputStream().use { it.copyTo(out, 256 * 1024) } }
                val back = sha256(r.openInputStream(target) ?: throw java.io.IOException("cannot read the chosen file back"))
                if (back.first != sha || back.second != size) throw java.io.IOException("the copy in the chosen place differs from the backup")
            } catch (e: Throwable) {
                runCatching { android.provider.DocumentsContract.deleteDocument(r, target) }
                throw e
            }
            return BackupInfo(name, BackupPlace.PICKED, target.toString(), displayName(target) ?: name, size, now, m)
        }
        val t = StorageHub.tree()?.takeIf { !toPrivate && it.available() }
        if (t != null) {
            val path = joinPath(Kind.BACKUPS.folder, name)
            SafeWrite.writeStream(t, path, size, { work.inputStream() }) // verified after commit (SHA-256 and length)
            return BackupInfo(name, BackupPlace.PUBLIC_TREE, path, "${StorageHub.shownPath}/$path", size, now, m)
        }
        if (!toPrivate && Build.VERSION.SDK_INT >= 29) {
            val r = app.contentResolver
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${StorageHub.shownPath}/${Kind.BACKUPS.folder}/")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)
            if (uri != null) {
                try {
                    (r.openOutputStream(uri, "wt") ?: throw java.io.IOException("MediaStore refused the file")).use { out -> work.inputStream().use { it.copyTo(out, 256 * 1024) } }
                    val back = sha256(r.openInputStream(uri) ?: throw java.io.IOException("MediaStore file vanished"))
                    if (back.first != sha || back.second != size) throw java.io.IOException("the public copy differs from the backup")
                    r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                    val shown = displayName(uri) ?: name
                    return BackupInfo(shown, BackupPlace.PUBLIC_MEDIA, uri.toString(), "${StorageHub.shownPath}/${Kind.BACKUPS.folder}/$shown", size, now, m)
                } catch (e: Throwable) {
                    runCatching { r.delete(uri, null, null) }
                    if (isNoSpace(e)) throw e
                    // fall through to the private folder
                }
            }
        }
        privateDir.mkdirs()
        val dst = File(privateDir, name)
        val tmp = File(privateDir, "$name.tmp")
        work.copyTo(tmp, overwrite = true)
        if (sha256(tmp) != sha) { tmp.delete(); throw java.io.IOException("private copy differs from the backup") }
        if (!tmp.renameTo(dst)) { tmp.delete(); throw java.io.IOException("could not finish the private copy") }
        return BackupInfo(name, BackupPlace.PRIVATE, dst.absolutePath, name, size, now, m)
    }

    private fun displayName(uri: Uri): String? = runCatching {
        app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    // ---- listing ----

    private fun peekUri(uri: Uri): Manifest? = runCatching {
        app.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            FileInputStream(pfd.fileDescriptor).use { fis ->
                val ch = fis.channel
                ZipPeek.manifest(object : RandomRead {
                    override val size = ch.size()
                    override fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int = ch.read(java.nio.ByteBuffer.wrap(buf, off, len), pos)
                })
            }
        }
    }.getOrNull()

    /** Backups in the default places (public Backups/ folder, and the private folder), newest first. */
    suspend fun list(): List<BackupInfo> = withContext(Dispatchers.IO) {
        val out = ArrayList<BackupInfo>()
        val ext = "." + BackupFormat.EXTENSION
        val t = StorageHub.tree()?.takeIf { it.available() }
        if (t != null) {
            for (e in runCatching { t.list(Kind.BACKUPS.folder) }.getOrNull().orEmpty()) {
                if (e.isDir || !e.name.endsWith(ext)) continue
                val path = joinPath(Kind.BACKUPS.folder, e.name)
                val uri = t.documentUri(path)
                out += BackupInfo(e.name, BackupPlace.PUBLIC_TREE, path, "${StorageHub.shownPath}/$path", e.size, e.lastModified, peekUri(uri))
            }
        } else if (Build.VERSION.SDK_INT >= 29) {
            val rel = "${StorageHub.shownPath}/${Kind.BACKUPS.folder}/"
            runCatching {
                app.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED),
                    "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf(rel), null)?.use { c ->
                    while (c.moveToNext()) {
                        val n = c.getString(1) ?: continue
                        if (!n.endsWith(ext)) continue
                        val uri = android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0))
                        out += BackupInfo(n, BackupPlace.PUBLIC_MEDIA, uri.toString(), rel + n, c.getLong(2), c.getLong(3) * 1000, peekUri(uri))
                    }
                }
            }
        }
        privateDir.listFiles()?.filter { it.isFile && it.name.endsWith(ext) }?.forEach { f ->
            out += BackupInfo(f.name, BackupPlace.PRIVATE, f.absolutePath, f.name, f.length(), f.lastModified(), BackupReader.peek(f))
        }
        out.sortedByDescending { it.manifest?.createdAt ?: it.modified }
    }

    /**
     * Deletes one full backup (E2-G) in the app or in the GooseyArc Backups folder; refused (false) when it is locked in
     * the vault. A backup at a place the player picked elsewhere is never deleted by the app.
     */
    suspend fun delete(info: BackupInfo): Boolean = withContext(Dispatchers.IO) {
        if (isLocked(info)) return@withContext false
        val ok = when (info.place) {
            BackupPlace.PRIVATE -> File(info.location).let { f -> f.canonicalPath.startsWith(privateDir.canonicalPath + File.separator) && f.delete() }
            BackupPlace.PUBLIC_TREE -> info.location.startsWith(Kind.BACKUPS.folder + "/") && runCatching { StorageHub.tree()?.delete(info.location) == true }.getOrDefault(false)
            BackupPlace.PUBLIC_MEDIA -> runCatching { app.contentResolver.delete(Uri.parse(info.location), null, null) > 0 }.getOrDefault(false)
            else -> false
        }
        if (ok) vault.forget(xyz.goosegba.arc.core.gamedata.VaultStore.backupId(info.name))
        ok
    }

    /** Opens a backup for reading (full check / restore). */
    fun open(info: BackupInfo): InputStream? = when (info.place) {
        BackupPlace.PUBLIC_TREE -> StorageHub.tree()?.openRead(info.location)
        BackupPlace.PRIVATE -> File(info.location).takeIf { it.isFile }?.inputStream()
        else -> runCatching { app.contentResolver.openInputStream(Uri.parse(info.location)) }.getOrNull()
    }

    /** Describes a file the player picked (open document) without reading it in full. */
    fun describe(uri: Uri): BackupInfo {
        val name = displayName(uri) ?: "backup"
        val size = runCatching { app.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() ?: -1
        return BackupInfo(name, BackupPlace.PICKED, uri.toString(), name, size, 0, peekUri(uri))
    }

    /** Full check of a finished backup (every file against its SHA-256 in the manifest); nothing is kept. */
    suspend fun check(info: BackupInfo): ReadResult = withContext(Dispatchers.IO) {
        val s = open(info) ?: return@withContext ReadResult.Bad(xyz.goosegba.arc.core.backup.BackupProblem.IO, "cannot open ${info.shown}")
        val dir = File(workDir, "check-" + System.nanoTime())
        try { s.use { BackupReader.verify(it, dir) } } finally { dir.deleteRecursively() }
    }
}
