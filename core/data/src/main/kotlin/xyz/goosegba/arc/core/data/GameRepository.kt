// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data

import android.net.Uri
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import xyz.goosegba.arc.core.database.GameDao
import xyz.goosegba.arc.core.database.GameEntity
import xyz.goosegba.arc.core.database.GamePrefsEntity
import xyz.goosegba.arc.core.model.Game
import xyz.goosegba.arc.core.model.Platform

/**
 * Library business logic that does not need an emulation core (UI batch 2): favourites, version
 * grouping opt-out, rename, custom covers, removal (keeping per-game data), import and folder scans.
 * [importer] / [covers] are null in pure-database tests.
 */
class GameRepository(
    private val dao: GameDao,
    private val importer: RomImporter? = null,
    private val covers: CoverStore? = null,
) {

    val games: Flow<List<Game>> = dao.observeAll().map { rows -> rows.map { it.toModel(covers?.dir?.absolutePath) } }

    suspend fun setFavorite(id: String, favorite: Boolean) = editPrefs(id) { it.copy(favorite = favorite) }

    suspend fun setExcludeFromSeries(id: String, exclude: Boolean) = editPrefs(id) { it.copy(excludeFromSeries = exclude) }

    /** F-LIB-12: blank names are not saved; saves / cover / cheats stay with the content id. */
    suspend fun rename(id: String, title: String): Boolean {
        val t = title.trim()
        if (t.isEmpty()) return false
        dao.rename(id, t)
        return true
    }

    /** F-COV-02: returns false when the picture cannot be used. */
    suspend fun setCustomCover(id: String, image: Uri): Boolean {
        val store = covers ?: return false
        val name = store.save(id, image) ?: return false
        editPrefs(id) { it.copy(coverPath = name) }
        return true
    }

    /** F-COV-03: back to the default cover; automatic covers stay off for this game afterwards. */
    suspend fun resetCover(id: String) {
        covers?.delete(id)
        editPrefs(id) { it.copy(coverPath = null, noAutoCover = true) }
    }

    /**
     * F-LIB-13 / F-LIB-14: removes library entries only. Per-game data (favourite, cover, and later
     * saves / states / cheats) is kept by content id. A copy the app made itself is deleted; the
     * user's own file is never touched.
     */
    suspend fun removeFromLibrary(ids: Collection<String>) {
        val entities: List<GameEntity> = dao.games(ids.toList())
        importer?.rememberBeforeRemoval(entities)
        // Mark first: automatic rescans of remembered folders must not bring these games back.
        ids.forEach { id -> editPrefs(id) { it.copy(removedByUser = true) } }
        dao.removeAll(ids.toList())
        entities.forEach { importer?.deleteOwnedCopy(it) }
    }

    suspend fun removeFromLibrary(id: String) = removeFromLibrary(listOf(id))

    suspend fun importFiles(uris: List<Uri>, onProgress: (Int, Int) -> Unit = { _, _ -> }, sink: RomImporter.ReportSink? = null): ImportReport =
        requireNotNull(importer).importFiles(uris, onProgress, sink)

    suspend fun scanFolder(tree: Uri, onProgress: (Int, Int) -> Unit = { _, _ -> }, sink: RomImporter.ReportSink? = null): ImportReport =
        requireNotNull(importer).scanFolder(tree, remember = true, onProgress, sink)

    suspend fun rescanRememberedFolders(): Int = importer?.rescanRemembered() ?: 0

    private suspend fun editPrefs(id: String, f: (GamePrefsEntity) -> GamePrefsEntity) {
        val p = dao.prefs(id) ?: GamePrefsEntity(id)
        dao.upsertPrefs(f(p))
    }

    /**
     * Inserts clearly-labelled placeholder entries so the library UI can be exercised without ROMs.
     * Titles are invented test names; no real game, cover or ROM is involved.
     */
    suspend fun seedDemo(now: Long = System.currentTimeMillis()) {
        val h = 3_600_000L
        val demo = listOf(
            Triple("测试卡带 Alpha v1.0", Platform.GBA, now - 2 * 60_000L),
            Triple("测试卡带 Alpha v1.2 修复版", Platform.GBA, now - 3 * h),
            Triple("测试卡带 Alpha（汉化）", Platform.GBA, null),
            Triple("像素花园", Platform.GBC, now - 26 * h),
            Triple("Demo Cartridge Beta", Platform.GB, now - 4 * 24 * h),
            Triple("Test Pattern 64M", Platform.GBA_EXTENDED, null),
            Triple("双屏测试卡", Platform.NDS, now - 10 * 24 * h),
            Triple("小鹅散步 v0.3", Platform.GB, null),
        )
        demo.forEachIndexed { i, (title, platform, played) ->
            // D-110: demo data stays on this device (marked by its source, before any of its files can be written)
            xyz.goosegba.arc.core.data.storage.StorageHub.markLocalOnly("demo-$i")
            dao.upsertGame(
                GameEntity(
                    id = "demo-$i", title = title, fileName = "demo-$i", platform = platform.name,
                    gameCode = "DMO$i", sizeBytes = if (platform == Platform.GBA_EXTENDED) 64L shl 20 else 1L shl 20,
                    sourceUri = null, importedAt = now - (demo.size - i) * h, lastPlayedAt = played, isDemo = true,
                ),
            )
        }
        dao.upsertPrefs(GamePrefsEntity("demo-3", favorite = true))
    }

    suspend fun clearDemo() {
        dao.deleteDemo()
        dao.deleteDemoPrefs()
    }
}
