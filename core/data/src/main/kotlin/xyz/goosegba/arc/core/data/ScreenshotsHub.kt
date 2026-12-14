// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.database.LibraryExtrasDao
import xyz.goosegba.arc.core.database.ScreenshotEntity
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.storage.Kind
import xyz.goosegba.arc.core.storage.StoragePaths
import xyz.goosegba.arc.core.storage.joinPath
import xyz.goosegba.arc.core.storage.nameOf
import xyz.goosegba.arc.core.storage.parentOf

/**
 * Screenshot album (X-LIB-06): an index of the screenshots GooseyArc wrote under `Screenshots/<平台>/<名称>_<id>/` (or,
 * without a grant on Android 10+, the same path through MediaStore). The files are the player's: the album lists,
 * shows, renames, deletes (after confirmation), exports and shares them; it never scans the system gallery and never
 * touches any other file. A screenshot used as a cover is copied into Covers/, so deleting it later leaves the cover.
 */
object ScreenshotsHub {
    private var dao: LibraryExtrasDao? = null
    private lateinit var app: Context
    fun init(context: Context, dao: LibraryExtrasDao) { app = context.applicationContext; this.dao = dao }
    private fun d() = checkNotNull(dao) { "ScreenshotsHub not initialised" }

    val all by lazy { d().observeScreenshots() }

    /** Called right after a screenshot was saved ([path]: public path for "saf", MediaStore uri for "mediastore"). */
    suspend fun record(path: String, source: String, gameId: String, platform: Platform, name: String, size: Long, at: Long = System.currentTimeMillis()) = withContext(Dispatchers.IO) {
        d().upsertScreenshot(ScreenshotEntity(path, gameId, platform.name, name, at, size, source, false))
    }

    /** Every indexed screenshot (backups). */
    suspend fun list(): List<ScreenshotEntity> = withContext(Dispatchers.IO) { d().screenshots() }

    /** Uri the system can open for [s] (thumbnail, full screen, share, cover), or null when it cannot be reached. */
    fun uriOf(s: ScreenshotEntity): Uri? = when (s.source) {
        "saf" -> StorageHub.tree()?.documentUri(s.path)
        else -> runCatching { Uri.parse(s.path) }.getOrNull()
    }

    suspend fun bitmap(s: ScreenshotEntity, maxEdge: Int): Bitmap? = withContext(Dispatchers.IO) {
        val uri = uriOf(s) ?: return@withContext null
        runCatching {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
            var sample = 1
            while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= maxEdge) sample *= 2
            app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        }.getOrNull()
    }

    /**
     * "刷新": finds screenshots in the granted Screenshots/ folder that are not indexed yet (e.g. after a reinstall; the game
     * comes from the folder name's content id), and marks indexed ones whose file was deleted or moved elsewhere as missing.
     * Never deletes a file. Returns (added, missing).
     */
    suspend fun refresh(gameIdOf: (String) -> Pair<String, Platform>?): Pair<Int, Int> = withContext(Dispatchers.IO) {
        var added = 0; var missing = 0
        val t = StorageHub.tree()
        val known = d().screenshots().associateBy { it.path }
        if (t != null && t.available()) {
            for (plat in t.list(Kind.SCREENSHOTS.folder).orEmpty().filter { it.isDir }) {
                for (g in t.list(joinPath(Kind.SCREENSHOTS.folder, plat.name)).orEmpty().filter { it.isDir }) {
                    val game = gameIdOf(g.name) ?: continue
                    for (f in t.list(joinPath(Kind.SCREENSHOTS.folder, plat.name, g.name)).orEmpty()) {
                        if (f.isDir || StoragePaths.isTemp(f.name) || !f.name.endsWith(".png", true)) continue
                        val p = joinPath(Kind.SCREENSHOTS.folder, plat.name, g.name, f.name)
                        val k = known[p]
                        if (k == null) { d().upsertScreenshot(ScreenshotEntity(p, game.first, game.second.name, f.name, f.lastModified, f.size, "saf", false)); added++ }
                        else if (k.missing) d().upsertScreenshot(k.copy(missing = false))
                    }
                }
            }
        }
        for (s in d().screenshots()) {
            val there = when (s.source) {
                "saf" -> t?.let { tr -> runCatching { tr.exists(s.path) }.getOrNull() }
                else -> runCatching { app.contentResolver.query(Uri.parse(s.path), arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.count > 0 } }.getOrNull()
            }
            if (there == false && !s.missing) { d().upsertScreenshot(s.copy(missing = true)); missing++ }
        }
        added to missing
    }

    /** Renames only the file name (".png" kept, unsafe characters replaced, an existing name is refused). */
    suspend fun rename(s: ScreenshotEntity, newBase: String): Boolean = withContext(Dispatchers.IO) {
        val name = StoragePaths.safeName(newBase.removeSuffix(".png"), 80) + ".png"
        if (name == s.name) return@withContext true
        when (s.source) {
            "saf" -> {
                val t = StorageHub.tree() ?: return@withContext false
                val dest = joinPath(parentOf(s.path), name)
                if (runCatching { t.exists(dest) }.getOrDefault(true)) return@withContext false
                if (runCatching { t.rename(s.path, name) }.isFailure) return@withContext false
                d().deleteScreenshot(s.path)
                d().upsertScreenshot(s.copy(path = dest, name = name))
                true
            }
            else -> {
                val ok = runCatching { app.contentResolver.update(Uri.parse(s.path), ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, name) }, null, null) > 0 }.getOrDefault(false)
                if (ok) d().upsertScreenshot(s.copy(name = name))
                ok
            }
        }
    }

    /** Removes an index row only (undo of a restore that added the file). */
    suspend fun forget(path: String) = withContext(Dispatchers.IO) { d().deleteScreenshot(path) }

    /** After the player confirmed: deletes this one screenshot file (and only it). A cover made from it stays. */
    suspend fun delete(s: ScreenshotEntity): Boolean = withContext(Dispatchers.IO) {
        val ok = when (s.source) {
            "saf" -> StorageHub.tree()?.let { t -> runCatching { t.delete(s.path) || !t.exists(s.path) }.getOrDefault(false) } ?: false
            else -> runCatching { app.contentResolver.delete(Uri.parse(s.path), null, null) >= 0 }.getOrDefault(false)
        }
        if (ok || s.missing) d().deleteScreenshot(s.path)
        ok || s.missing
    }

    /** The game a Screenshots/<平台>/<folder> belongs to, from the fixed folder registry or the folder's id suffix. */
    fun gameOfFolder(folder: String, games: List<Pair<String, Platform>>): Pair<String, Platform>? {
        StorageHub.core.folders.contentIdOf(folder)?.let { id -> games.firstOrNull { it.first == id }?.let { return it } }
        val id12 = folder.substringAfterLast('_', "").lowercase()
        if (id12.length != StoragePaths.ID_CHARS) return null
        return games.firstOrNull { it.first.lowercase().startsWith(id12) }
    }

    @Suppress("unused") private fun nameOnly(p: String) = nameOf(p)
}
