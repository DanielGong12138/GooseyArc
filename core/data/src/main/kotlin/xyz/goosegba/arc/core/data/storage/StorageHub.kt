// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data.storage

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.database.GameDao
import xyz.goosegba.arc.core.gamedata.DataEvents
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.storage.Channel
import xyz.goosegba.arc.core.storage.DirMapping
import xyz.goosegba.arc.core.storage.GameRef
import xyz.goosegba.arc.core.storage.Kind
import xyz.goosegba.arc.core.storage.Mapping
import xyz.goosegba.arc.core.storage.PublicChecks
import xyz.goosegba.arc.core.storage.RestoreReport
import xyz.goosegba.arc.core.storage.RomMapping
import xyz.goosegba.arc.core.storage.SafeWrite
import xyz.goosegba.arc.core.storage.StorageCore
import xyz.goosegba.arc.core.storage.StoragePaths
import xyz.goosegba.arc.core.storage.SyncSummary
import xyz.goosegba.arc.core.storage.joinPath
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** What the player sees about the public folder (UNIFIED_STORAGE §4 "目录与授权"). */
enum class StorageStatus {
    /** Nothing done yet (first start, or the player chose "以后再说"). */
    NOT_INITIALIZED,
    /** The folder was created (MediaStore README) but not granted yet. */
    CREATED_NEEDS_GRANT,
    GRANTED,
    /** A grant exists but the folder cannot be reached (moved, renamed, deleted, revoked). */
    GRANT_LOST,
    /** No shared storage on this device / profile. */
    UNAVAILABLE,
}

enum class GrantResult { OK, WRONG_FOLDER, FAILED }

/** Where a screenshot went. [shown] is the player-facing location ("Download/GooseyArc/_Dev/Screenshots/…"). */
sealed interface MediaResult {
    /** [path]: public path inside the GooseyArc folder ([publicFolder]) or the MediaStore uri; [name] file name. */
    data class Saved(val shown: String, val publicFolder: Boolean, val path: String = "", val name: String = "", val size: Long = 0) : MediaResult
    data class Failed(val needsGrant: Boolean, val noSpace: Boolean) : MediaResult
}

/**
 * Android side of the unified storage (E0-S, X-STORE-01/02): the player's grant of `Download/GooseyArc` (or the
 * channel folder `_Dev`, `_Dev/_Test/<run>`), MediaStore creation of the folder on Android 10+, the SAF tree, the
 * sync worker and the hooks every feature calls. No storage permission is declared: MediaStore needs none for the
 * app's own files and SAF works through the player's choice in the system folder picker (Android 11+: only the
 * GooseyArc sub-folder is ever requested, never the Download root).
 */
object StorageHub {
    private const val PREFS = "gooseyarc_storage"
    const val TAG = "GaStorage"
    private const val K_TREE = "treeUri"
    private const val K_ROOT = "rootDocId"
    private const val K_CREATED = "createdReadme"
    private const val K_DECLINED = "declined"
    private const val K_ONBOARDED = "onboarded"

    lateinit var app: Context
        private set
    lateinit var channel: Channel
        private set
    lateinit var core: StorageCore
        private set
    private var dao: GameDao? = null
    private var coreFor: (Platform) -> Pair<String, Boolean> = { "" to false }
    private val refs = ConcurrentHashMap<String, GameRef>()
    private val events = Executors.newSingleThreadExecutor { Thread(it, "GaStorageEvents").apply { isDaemon = true } }
    @Volatile var initialized = false
        private set

    /** Instrumented tests run in their own channel and never see the first-start prompt unless a test asks for it. */
    @Volatile var testRun: String? = null
        private set
    @Volatile var onboardingInTests = false

    private val _status = MutableStateFlow(StorageStatus.NOT_INITIALIZED)
    val status: StateFlow<StorageStatus> = _status.asStateFlow()
    private val _summary = MutableStateFlow(SyncSummary(0, 0, 0, 0, 0))
    val summary: StateFlow<SyncSummary> = _summary.asStateFlow()

    /** Recovery of things only the app layers know (layouts, settings, library); registered at start. */
    val restorers = mutableListOf<suspend () -> RestoreReport>()

    private val prefs get() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val privateRoot: File get() = privateRootOf(app)
    val gamedataRoot: File get() = File(app.filesDir, "gamedata")

    fun init(context: Context, channel: Channel, dao: GameDao, coreFor: (Platform) -> Pair<String, Boolean>, testRun: String? = null) {
        if (initialized) return
        app = context.applicationContext
        this.channel = channel
        this.dao = dao
        this.coreFor = coreFor
        this.testRun = testRun
        val covers = DirMapping(Kind.COVERS.folder, File(app.filesDir, "covers"), { it.name.endsWith(".png") && !it.name.endsWith(".tmp") })
        val bgDir = File(app.filesDir, "backgrounds")
        val backgrounds = DirMapping(
            Kind.BACKGROUNDS.folder, bgDir,
            accept = { it.name.endsWith(".img") || it.name == "index.json" },
            publicName = { f -> if (f.name == "index.json") BG_INDEX else f.takeIf { it.isFile }?.let { imgName(it) } },
            privateName = { n -> if (n == BG_INDEX) "index.json" else n.substringBeforeLast('.', "").takeIf { it.isNotEmpty() && n.substringAfterLast('.') in setOf("png", "jpg", "webp") }?.plus(".img") },
            check = { b -> if (b.isNotEmpty() && b[0] == '{'.code.toByte()) PublicChecks.text(b) else PublicChecks.image(b) },
        )
        val roms = RomMapping(File(privateRootOf(app), "roms.txt"))
        core = StorageCore(
            privateRootOf(app), File(app.filesDir, "gamedata"), ::gameRef, ::tree,
            extra = listOf<Mapping>(covers, backgrounds, roms),
            mirrorImporters = { path -> mirrorImporters.entries.firstOrNull { path.startsWith(it.key) }?.value?.let { f -> { b: ByteArray -> f(path, b) } } },
        )
        romMapping = roms
        coverMapping = covers
        bgMapping = backgrounds
        core.engine.onChange = { _summary.value = core.engine.summary() }
        _summary.value = core.engine.summary()
        DataEvents.listener = { f -> events.execute { runCatching { core.onPrivateChanged(f) } } }
        core.engine.start()
        initialized = true
        refreshStatus()
        if (_status.value == StorageStatus.GRANTED) events.execute { runCatching { core.onTreeReady() } }
    }

    // A test run has its own public tree. Its journal, generated mirrors and deletion
    // records must describe that same tree, including across restarts of the same run.
    private fun privateRootOf(c: Context): File {
        val root = File(c.filesDir, "storage")
        return if (channel is Channel.Test) File(root, channel.subPath) else root
    }

    /** Importers for generated files coming back from the public folder ("导入公共版本"), by path prefix. */
    val mirrorImporters = ConcurrentHashMap<String, (String, ByteArray) -> String?>()

    lateinit var romMapping: RomMapping
        private set
    lateinit var coverMapping: DirMapping
        private set
    lateinit var bgMapping: DirMapping
        private set

    const val BG_INDEX = "backgrounds.json"

    private fun imgName(f: File): String? {
        val head = runCatching { f.inputStream().use { s -> ByteArray(16).also { s.read(it) } } }.getOrNull() ?: return null
        val ext = PublicChecks.imageExt(head) ?: return null
        return f.name.removeSuffix(".img") + "." + ext
    }

    /** Game facts for the path rules (library database; cached; called off the main thread only). */
    fun gameRef(contentId: String): GameRef? {
        refs[contentId]?.let { return it }
        val e = runCatching { runBlocking { dao?.game(contentId) } }.getOrNull() ?: return null
        // D-110: a development demo card (its library row's own isDemo flag) stays on this device only
        if (e.isDemo) { markLocalOnly(contentId); return null }
        val p = runCatching { Platform.valueOf(e.platform) }.getOrNull() ?: return null
        val (coreId, testOnly) = coreFor(p)
        return GameRef(contentId, e.title, p, coreId, testOnly).also { refs[contentId] = it }
    }

    /**
     * D-110: [contentId] is a built-in development demo card — its data is never synced, recovered or backed up. Called
     * with the library row's isDemo flag (seeding and lookup); never derived from a name.
     */
    fun markLocalOnly(contentId: String) {
        if (!initialized) return
        if (core.localOnly.mark(contentId, "demo")) refs.remove(contentId)
    }

    fun isLocalOnly(contentId: String): Boolean = initialized && core.localOnly.contains(contentId)

    fun refFor(contentId: String, title: String, platform: Platform): GameRef {
        val (coreId, testOnly) = coreFor(platform)
        val g = GameRef(contentId, title, platform, coreId, testOnly)
        return g.copy(folder = core.folders.folderFor(contentId) { StoragePaths.gameFolder(g) })
    }

    // ---- folder and grant -------------------------------------------------------------------------------------

    /** Document id of this channel's root on the primary volume, e.g. "primary:Download/GooseyArc/_Dev". */
    val channelDocId: String get() = "primary:" + Environment_DIRECTORY_DOWNLOADS + "/" + channel.downloadPath
    private const val Environment_DIRECTORY_DOWNLOADS = "Download"

    /** What the player sees as the folder ("Download/GooseyArc/_Dev"). */
    val shownPath: String get() = Environment_DIRECTORY_DOWNLOADS + "/" + channel.downloadPath

    fun tree(): SafTree? {
        if (!initialized) return null
        val t = prefs.getString(K_TREE, null) ?: return null
        val root = prefs.getString(K_ROOT, null) ?: return null
        // A grant for another channel folder (a different test run) is not this folder's grant.
        if (root != channelDocId) return null
        val uri = Uri.parse(t)
        if (app.contentResolver.persistedUriPermissions.none { it.uri == uri && it.isWritePermission }) return null
        return SafTree(app.contentResolver, uri, root)
    }

    fun refreshStatus(): StorageStatus {
        val s = when {
            prefs.getString(K_TREE, null) != null -> {
                val t = tree()
                if (t != null && t.available()) StorageStatus.GRANTED else StorageStatus.GRANT_LOST
            }
            prefs.getBoolean(K_CREATED, false) -> StorageStatus.CREATED_NEEDS_GRANT
            else -> StorageStatus.NOT_INITIALIZED
        }
        _status.value = s
        return s
    }

    fun previousCandidateFolder(): String? {
        if (channel !is Channel.Candidate) return null
        return prefs.getString(K_ROOT, null)?.takeIf { it != channelDocId }?.removePrefix("primary:")
    }

    /** The first-start prompt is due (not granted, never answered; tests only when they ask for it). */
    fun onboardingDue(): Boolean {
        if (testRun != null && !onboardingInTests) return false
        if (prefs.getBoolean(K_DECLINED, false)) return false
        // Earlier candidates shared the release tree. Ask for the isolated folder on upgrade.
        if (previousCandidateFolder() != null) return true
        if (prefs.getBoolean(K_ONBOARDED, false)) return false
        return _status.value != StorageStatus.GRANTED
    }

    /** "以后再说": basic play continues, saves stay safe inside the app; the settings page keeps the entry. */
    fun decline() { prefs.edit().putBoolean(K_DECLINED, true).apply() }

    val declined: Boolean get() = prefs.getBoolean(K_DECLINED, false)

    /**
     * Android 10+: creates the folder by writing README.txt through MediaStore (no permission needed). Never
     * assumes that an empty folder can be created this way; a failure is reported and the folder picker takes
     * over (12.1). Returns true when the README was written.
     */
    fun createFolder(): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        // A README written for another channel folder (a different test run) says nothing about this one.
        if (prefs.getString(K_README_CH, null) != channelDocId) prefs.edit().remove(K_README_URI).remove(K_CREATED).putString(K_README_CH, channelDocId).apply()
        // Only when the README written earlier is still there: a folder deleted or moved by the player is created again.
        prefs.getString(K_README_URI, null)?.let { u ->
            val still = runCatching { app.contentResolver.query(Uri.parse(u), arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.count > 0 } }.getOrNull() == true
            if (prefs.getBoolean(K_CREATED, false) && still) return true
            prefs.edit().remove(K_README_URI).apply()
        }
        // With access to the folder its README answers directly (our MediaStore row may have been the cleaned-up duplicate).
        if (tree()?.let { t -> runCatching { t.exists(StoragePaths.README) }.getOrDefault(false) } == true) { prefs.edit().putBoolean(K_CREATED, true).apply(); return true }
        return runCatching {
            val r = app.contentResolver
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, StoragePaths.README)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$shownPath/")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: return false
            val ok = runCatching { r.openOutputStream(uri, "wt")?.use { it.write(StoragePaths.README_TEXT.toByteArray(Charsets.UTF_8)) } != null }.getOrDefault(false)
            if (!ok) { r.delete(uri, null, null); return false }
            r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            // MediaStore renames on a clash ("README (1).txt"): the folder and its README are still there, keep no duplicate.
            val name = runCatching { r.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } }.getOrNull()
            if (name != null && name != StoragePaths.README) {
                r.delete(uri, null, null)
                prefs.edit().putBoolean(K_CREATED, true).apply()
                return true
            }
            prefs.edit().putBoolean(K_CREATED, true).putString(K_README_URI, uri.toString()).apply()
            refreshStatus()
            true
        }.getOrDefault(false)
    }

    private const val K_README_URI = "readmeUri"
    private const val K_README_CH = "readmeChannel"

    /** System folder picker, opening at the channel folder (Download on Android 8–9, where the player creates it). */
    fun accessIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        val initial = if (Build.VERSION.SDK_INT >= 29) channelDocId else "primary:$Environment_DIRECTORY_DOWNLOADS"
        putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(SafTree.AUTHORITY, initial))
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
    }

    /**
     * The player picked a folder. Only Download/GooseyArc itself, or the channel folder inside it, is accepted
     * (Android 11+ never grants the Download root anyway); anything else is released again and reported.
     */
    fun onTreePicked(uri: Uri): GrantResult {
        if (uri.authority != SafTree.AUTHORITY) return GrantResult.WRONG_FOLDER
        val treeId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return GrantResult.WRONG_FOLDER
        val base = "primary:$Environment_DIRECTORY_DOWNLOADS/${StoragePaths.ROOT}"
        val ok = treeId == channelDocId || (treeId.startsWith(base) && channelDocId.startsWith("$treeId/"))
        if (!ok) { android.util.Log.w(TAG, "folder not accepted: picked '$treeId', expected '$channelDocId' or a GooseyArc parent"); return GrantResult.WRONG_FOLDER }
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            app.contentResolver.takePersistableUriPermission(uri, flags)
        } catch (e: SecurityException) {
            return GrantResult.FAILED
        }
        // Create the channel folder inside a granted parent (Android 8–9, or GooseyArc chosen for a Dev build).
        if (treeId != channelDocId) {
            val rel = channelDocId.removePrefix("$treeId/")
            val ok2 = runCatching { SafTree(app.contentResolver, uri, treeId).mkdirs(rel) }.isSuccess
            if (!ok2) return GrantResult.FAILED
        }
        if (previousCandidateFolder() != null && runCatching { core.engine.prepareDifferentRoot() }.isFailure) {
            return GrantResult.FAILED
        }
        prefs.edit().putString(K_TREE, uri.toString()).putString(K_ROOT, channelDocId).putBoolean(K_ONBOARDED, true).putBoolean(K_DECLINED, false).apply()
        refreshStatus()
        cleanDuplicateReadme()
        events.execute { runCatching { core.onTreeReady(newGrant = true) } }
        return if (_status.value == StorageStatus.GRANTED) GrantResult.OK else GrantResult.FAILED
    }

    /** MediaStore names a second README "README (1).txt" when the folder already existed (reinstall): remove ours. */
    private fun cleanDuplicateReadme() {
        val mine = prefs.getString(K_README_URI, null)?.let(Uri::parse) ?: return
        val t = tree() ?: return
        val name = runCatching {
            app.contentResolver.query(mine, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: return
        if (name != StoragePaths.README && runCatching { t.exists(StoragePaths.README) }.getOrDefault(false)) {
            runCatching { app.contentResolver.delete(mine, null, null) }
        }
    }

    /** "停止使用公共目录" / tests: releases the grant. Private data is untouched; sync pauses. */
    fun releaseGrant() {
        prefs.getString(K_TREE, null)?.let { t ->
            runCatching { app.contentResolver.releasePersistableUriPermission(Uri.parse(t), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        }
        refreshStatus()
    }

    /**
     * Instrumented tests only (refused otherwise): back to a fresh install's storage state — grant released, first-start
     * prompt due again. Private game data is not touched.
     */
    fun resetForTests() {
        check(testRun != null) { "only in instrumented test runs" }
        releaseGrant()
        prefs.edit().clear().commit()
        refreshStatus()
    }

    /** Forgets the stored folder completely (after a grant was lost and the player wants to choose again). */
    fun forgetFolder() {
        releaseGrant()
        prefs.edit().remove(K_TREE).remove(K_ROOT).apply()
        refreshStatus()
    }

    // ---- writing -----------------------------------------------------------------------------------------------

    /**
     * Screenshots / recordings (X-STORE-05): `<Kind>/<平台>/<名称>_<id>/<名称>_<时间>.<ext>`, written `.part` first.
     * Without a grant on Android 10+ the same relative path is used through MediaStore (the file is still in
     * the GooseyArc folder); Android 8–9 without a grant cannot save and says so.
     */
    suspend fun saveMedia(kind: Kind, game: GameRef, stamp: String, ext: String, mime: String, bytes: ByteArray): MediaResult = withContext(Dispatchers.IO) {
        val g = game.copy(folder = core.folders.folderFor(game.contentId) { StoragePaths.gameFolder(game) })
        val dir = StoragePaths.gameDir(kind, g)
        val name = StoragePaths.mediaName(g, stamp, ext)
        val t = tree()
        if (t != null && t.available()) {
            return@withContext try {
                var path = joinPath(dir, name)
                var n = 1
                while (t.exists(path)) path = joinPath(dir, name.substringBeforeLast('.') + "_" + (n++) + "." + ext)
                SafeWrite.write(t, path, bytes)
                MediaResult.Saved("$shownPath/$path", true, path, xyz.goosegba.arc.core.storage.nameOf(path), bytes.size.toLong())
            } catch (e: Exception) {
                MediaResult.Failed(false, xyz.goosegba.arc.core.gamedata.isNoSpace(e))
            }
        }
        if (Build.VERSION.SDK_INT < 29) return@withContext MediaResult.Failed(needsGrant = true, noSpace = false)
        val r = app.contentResolver
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$shownPath/$dir/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = runCatching { r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) }.getOrNull() ?: return@withContext MediaResult.Failed(false, false)
        val ok = runCatching { r.openOutputStream(uri)?.use { it.write(bytes) } != null }.getOrDefault(false)
        if (!ok) { r.delete(uri, null, null); return@withContext MediaResult.Failed(false, false) }
        r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        prefs.edit().putBoolean(K_CREATED, true).apply()
        MediaResult.Saved("$shownPath/$dir/$name", false, uri.toString(), name, bytes.size.toLong())
    }

    /**
     * E6-D: a report the player saves (`Reports/<name>`, owner B-3). Written once, like a screenshot: SAF when the
     * folder is granted, else MediaStore on Android 10+, else "needs the folder". Never mirrored privately, never
     * tracked as a generated file: "删除全部数据" and restore leave it alone. An existing name gets a _n suffix.
     */
    suspend fun saveReport(name: String, bytes: ByteArray): MediaResult = withContext(Dispatchers.IO) {
        val dir = "Reports"
        val t = tree()
        if (t != null && t.available()) {
            return@withContext try {
                var path = joinPath(dir, name)
                var n = 1
                while (t.exists(path)) path = joinPath(dir, name.substringBeforeLast('.') + "_" + (n++) + "." + name.substringAfterLast('.'))
                SafeWrite.write(t, path, bytes)
                MediaResult.Saved("$shownPath/$path", true, path, xyz.goosegba.arc.core.storage.nameOf(path), bytes.size.toLong())
            } catch (e: Exception) {
                MediaResult.Failed(false, xyz.goosegba.arc.core.gamedata.isNoSpace(e))
            }
        }
        if (Build.VERSION.SDK_INT < 29) return@withContext MediaResult.Failed(needsGrant = true, noSpace = false)
        val r = app.contentResolver
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$shownPath/$dir/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = runCatching { r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) }.getOrNull() ?: return@withContext MediaResult.Failed(false, false)
        val ok = runCatching { r.openOutputStream(uri)?.use { it.write(bytes) } != null }.getOrDefault(false)
        if (!ok) { r.delete(uri, null, null); return@withContext MediaResult.Failed(false, false) }
        r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        MediaResult.Saved("$shownPath/$dir/$name", false, uri.toString(), name, bytes.size.toLong())
    }

    /**
     * E5-E: copies a finished, checked recording [file] into `Recordings/<平台>/<名称>_<id>/` the same way as [saveMedia]
     * (SAF with `.part` first, else MediaStore pending → done), streamed instead of held in memory. The private file is
     * left alone: the caller deletes it only after a Saved result.
     */
    suspend fun saveMediaFile(kind: Kind, game: GameRef, stamp: String, ext: String, mime: String, file: java.io.File): MediaResult = withContext(Dispatchers.IO) {
        val g = game.copy(folder = core.folders.folderFor(game.contentId) { StoragePaths.gameFolder(game) })
        val dir = StoragePaths.gameDir(kind, g)
        val name = StoragePaths.mediaName(g, stamp, ext)
        val size = file.length()
        val t = tree()
        if (t != null && t.available()) {
            return@withContext try {
                var path = joinPath(dir, name)
                var n = 1
                while (t.exists(path)) path = joinPath(dir, name.substringBeforeLast('.') + "_" + (n++) + "." + ext)
                SafeWrite.writeStream(t, path, size, { file.inputStream() })
                MediaResult.Saved("$shownPath/$path", true, path, xyz.goosegba.arc.core.storage.nameOf(path), size)
            } catch (e: Exception) {
                MediaResult.Failed(false, xyz.goosegba.arc.core.gamedata.isNoSpace(e))
            }
        }
        if (Build.VERSION.SDK_INT < 29) return@withContext MediaResult.Failed(needsGrant = true, noSpace = false)
        val r = app.contentResolver
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$shownPath/$dir/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = runCatching { r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) }.getOrNull() ?: return@withContext MediaResult.Failed(false, false)
        val copied = runCatching { r.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o, 256 * 1024) } } }.getOrNull()
        if (copied == null || copied != size) { r.delete(uri, null, null); return@withContext MediaResult.Failed(false, false) }
        r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        prefs.edit().putBoolean(K_CREATED, true).apply()
        MediaResult.Saved("$shownPath/$dir/$name", false, uri.toString(), name, size)
    }

    /**
     * Copy-import of a game (X-STORE-08): `ROMs/<平台>/<文件名>` (a different file of the same name gets "_2", "_3" …),
     * returned as a document URI the library reads in place. Null without a grant or when the copy fails (the
     * importer then keeps its private copy).
     */
    suspend fun copyRomToPublic(platform: Platform, name: String, size: Long, open: () -> java.io.InputStream): String? = withContext(Dispatchers.IO) {
        val t = tree()?.takeIf { it.available() } ?: return@withContext null
        val dir = joinPath(Kind.ROMS.folder, StoragePaths.platformFolder(platform))
        val safe = StoragePaths.safeName(name, 120)
        var path = joinPath(dir, safe)
        var n = 2
        while (runCatching { t.exists(path) }.getOrDefault(true)) {
            path = joinPath(dir, if ('.' in safe) safe.substringBeforeLast('.') + "_" + n + "." + safe.substringAfterLast('.') else "${safe}_$n")
            n++
            if (n > 999) return@withContext null
        }
        runCatching { SafeWrite.writeStream(t, path, size, open); t.documentUri(path).toString() }.getOrNull()
    }

    /**
     * Document URIs of every file below `ROMs/` (recovery), up to four folder levels, so files the player renamed or
     * moved into sub-folders are found again; the importer recognises them by content, not by name.
     */
    fun publicRoms(): List<Uri> {
        val t = tree() ?: return emptyList()
        val out = ArrayList<Uri>()
        fun walk(dir: String, depth: Int) {
            if (depth > 4) return
            for (e in t.list(dir).orEmpty()) {
                val p = joinPath(dir, e.name)
                if (e.isDir) walk(p, depth + 1) else if (!StoragePaths.isTemp(e.name)) out += t.documentUri(p)
            }
        }
        runCatching { walk(Kind.ROMS.folder, 0) }
        return out
    }

    /** True when [uri] points into the granted GooseyArc folder but can no longer be opened (renamed / moved / gone). */
    fun isStaleLink(uri: String?): Boolean {
        if (uri == null || !uri.startsWith("content://" + SafTree.AUTHORITY)) return false
        val t = tree() ?: return false
        if (!uri.startsWith(t.treeUri.toString())) return false
        return runCatching { app.contentResolver.openInputStream(Uri.parse(uri))?.close() ?: Unit; false }.getOrDefault(true)
    }

    /** Generated file for the public folder (layouts, settings, library …): private mirror, then queued. */
    fun export(path: String, bytes: ByteArray) {
        if (!initialized) return
        events.execute { runCatching { core.export(path, bytes) } }
    }

    /** E3-J: withdraws generated files in [folder] that are no longer produced (see StorageCore.unexportMissing). */
    fun unexportMissing(folder: String, keep: Set<String>) {
        if (!initialized) return
        events.execute { runCatching { core.unexportMissing(folder, keep) } }
    }

    /** "立即同步" / start / new grant. */
    fun syncNow() { if (initialized) events.execute { runCatching { core.onTreeReady() } } }

    /** Leaving a game / closing the app: give pending copies a moment (journal keeps the rest for the next start). */
    fun flush(timeoutMs: Long): Boolean {
        if (!initialized) return true
        val done = java.util.concurrent.CountDownLatch(1)
        events.execute { done.countDown() }
        val start = android.os.SystemClock.elapsedRealtime()
        if (!done.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)) return false
        val spent = android.os.SystemClock.elapsedRealtime() - start
        return core.engine.awaitIdle((timeoutMs - spent).coerceAtLeast(0))
    }

    /** Runs [block] on the storage event thread (ordered after every queued change). */
    fun <T> onEvents(block: () -> T): T {
        val f = java.util.concurrent.FutureTask(block)
        events.execute(f)
        return f.get()
    }

    // ---- existing data, migration, recovery -------------------------------------------------------------------

    /** The granted folder already holds GooseyArc data (a reinstall or another device). */
    suspend fun hasExistingData(): Boolean = withContext(Dispatchers.IO) {
        val t = tree() ?: return@withContext false
        runCatching {
            core.scanGames().isNotEmpty() || t.exists(LIBRARY_JSON) || (t.list(Kind.LAYOUTS.folder)?.isNotEmpty() == true) ||
                (t.list(Kind.ROMS.folder)?.isNotEmpty() == true) ||
                (t.list(Kind.RECORDINGS.folder)?.isNotEmpty() == true)
        }.getOrDefault(false)
    }

    const val LIBRARY_JSON = "Collections/library.json"
    const val SETTINGS_JSON = "Settings/settings.json"
    const val CONTROLLERS_JSON = "Controllers/controllers.json"

    data class Recovery(val report: RestoreReport, val games: Int)

    /** "恢复已有数据" (X-STORE-09): saves per game, covers, backgrounds, then the app layers (layouts, settings, library). */
    suspend fun recover(): Recovery = withContext(Dispatchers.IO) {
        onEvents { core.restoreDeletions() } // deletions made before the reinstall stay deleted (Phase 1 follow-up 2.2)
        val found = onEvents { core.scanGames() }
        var rep = RestoreReport()
        for (fg in found) rep += onEvents { core.restoreGame(fg) }
        rep += onEvents { core.restoreDir(coverMapping) { n -> n.takeIf { it.endsWith(".png") } } }
        rep += onEvents { core.restoreDir(bgMapping) { n -> if (n == BG_INDEX) "index.json" else n.substringBeforeLast('.', "").takeIf { it.isNotEmpty() && n.substringAfterLast('.') in setOf("png", "jpg", "webp") }?.plus(".img") } }
        for (r in restorers) rep += runCatching { r() }.getOrDefault(RestoreReport())
        refs.clear()
        Recovery(rep, found.size)
    }

    /** "迁移现有数据" (X-STORE-10): every game folder in private storage plus covers and backgrounds. */
    suspend fun migrate(stamp: String): xyz.goosegba.arc.core.storage.MigrationReport = withContext(Dispatchers.IO) {
        val ids = gamedataRoot.listFiles()?.filter { it.isDirectory }?.map { it.name }.orEmpty()
        val others: List<File> = File(app.filesDir, "covers").listFiles()?.toList().orEmpty() + File(app.filesDir, "backgrounds").listFiles()?.toList().orEmpty()
        val roms = runCatching { runBlocking { dao?.allGames() } }.getOrNull().orEmpty().filter { it.ownedCopy && it.sourceUri != null }.mapNotNull { e ->
            val f = File(e.sourceUri!!)
            val p = runCatching { Platform.valueOf(e.platform) }.getOrNull() ?: return@mapNotNull null
            if (!f.isFile) return@mapNotNull null
            romMapping.register(joinPath(Kind.ROMS.folder, StoragePaths.platformFolder(p), StoragePaths.safeName(e.fileName, 120)), f)
            f
        }
        onEvents { core.migrate(ids, others + roms, stamp, timeoutMs = 600_000) }.also { _summary.value = core.engine.summary() }
    }

    /** E2-G: withdraws every generated public file except the deletion record (see StorageCore.unexportGenerated). */
    fun unexportGenerated(): Int = if (!initialized) 0 else onEvents { core.unexportGenerated() }

    /** Deletions that an uninstall right now could lose (see StorageCore.unsyncedDeletions). */
    fun unsyncedDeletions(): Int = if (!initialized) 0 else runCatching { onEvents { core.unsyncedDeletions() } }.getOrDefault(0)

    // ---- space ------------------------------------------------------------------------------------------------

    data class Usage(val label: String, val bytes: Long)

    /** Space per category inside the app (what the player would lose if the app data were cleared). */
    suspend fun usage(): List<Usage> = withContext(Dispatchers.IO) {
        fun size(f: File): Long = if (!f.exists()) 0 else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val games = gamedataRoot.listFiles().orEmpty()
        listOf(
            Usage("saves", games.sumOf { size(File(it, "sav")) }),
            Usage("states", games.sumOf { size(File(it, "states")) + size(File(it, "resume")) }),
            Usage("backups", games.sumOf { size(File(it, "backups")) }),
            Usage("backgrounds", size(File(app.filesDir, "backgrounds"))),
            Usage("covers", size(File(app.filesDir, "covers"))),
            Usage("roms", size(File(app.filesDir, "roms"))),
            Usage("cache", size(app.cacheDir)),
        )
    }

    /** "安全清理缓存": only the cache directory (never saves, screenshots, backgrounds, layouts or notes). */
    suspend fun clearCache(): Long = withContext(Dispatchers.IO) {
        var freed = 0L
        app.cacheDir.listFiles()?.forEach { f -> val s = f.walkTopDown().filter { it.isFile }.sumOf { it.length() }; if (f.deleteRecursively()) freed += s }
        freed
    }
}
