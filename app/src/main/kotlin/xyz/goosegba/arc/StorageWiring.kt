// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.database.GamePrefsEntity
import xyz.goosegba.arc.core.storage.Channel
import xyz.goosegba.arc.core.storage.ConflictKind
import xyz.goosegba.arc.core.storage.RestoreReport
import xyz.goosegba.arc.engine.api.CoreSelection
import xyz.goosegba.arc.feature.game.LayoutSync

/**
 * E0-S wiring: which folder this build owns (release / `_Dev` / `_Dev/_Test/<run>`), the game lookup, ROM copies
 * into `ROMs/`, the generated public files (layouts, settings, controllers, library) and the matching recovery.
 */
object StorageWiring {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Missing game files found by the last recovery (titles), for the result message. */
    @Volatile var missingRoms: List<String> = emptyList()
        private set
    @Volatile var relinked: Int = 0
        private set

    /** Instrumented tests set this system property (GaTestRunner) before the app starts. */
    const val TEST_RUN_PROPERTY = "gooseyarc.storageRun"

    fun channelFor(testRun: String?): Channel = when {
        testRun != null -> Channel.Test(testRun)
        BuildConfig.CANDIDATE.isNotEmpty() -> Channel.Candidate(BuildConfig.BUILD_TYPE)
        BuildConfig.DEBUG -> Channel.Dev
        else -> Channel.Release
    }

    @OptIn(FlowPreview::class)
    fun start(app: GooseyArcApp, c: AppContainer) {
        val testRun = if (BuildConfig.BUILD_TYPE == "production") null else
            System.getProperty(TEST_RUN_PROPERTY)?.takeIf { it.isNotBlank() } ?: BuildConfig.STORAGE_TEST_RUN.ifEmpty { null }
        StorageHub.init(app, channelFor(testRun), c.database.games(), coreFor = { p ->
            when (val s = c.cores.select(p, 0)) {
                is CoreSelection.Selected -> s.core.id to false
                else -> c.cores.testCore()?.takeIf { p in it.platforms }?.let { it.id to true } ?: ("" to false)
            }
        }, testRun = testRun)
        c.importer.publicCopy = { p, name, size, open -> StorageHub.copyRomToPublic(p, name, size, open) }
        xyz.goosegba.arc.core.data.PlayStatsHub.init(c.database.extras(), c.database.games()) // E1: play time (closes sessions cut off by a kill)
        xyz.goosegba.arc.core.data.NotesHub.init(c.database.extras())     // E1: game notes
        xyz.goosegba.arc.core.data.AlbumsHub.init(c.database.extras())    // E1-B: the player's albums
        xyz.goosegba.arc.core.data.ScreenshotsHub.init(app, c.database.extras()) // E1: screenshot album index
        xyz.goosegba.arc.core.data.RecordingsHub.init(app) // E5-E: recordings index; removes unfinished files of a killed run

        // ---- generated public files ----
        scope.launch { c.layouts.raw.debounce(500).collect { LayoutSync.export(it) } }
        scope.launch { c.settings.prefs.debounce(500).collect { exportSettings(c) } }
        scope.launch { c.database.games().observeAll().debounce(500).collect { exportLibrary(c) } }

        // ---- "导入公共版本" for generated files ----
        StorageHub.mirrorImporters["Layouts/"] = LayoutSync.importer(c.layouts)
        StorageHub.mirrorImporters[StorageHub.SETTINGS_JSON] = { _, b -> runCatching { kotlinx.coroutines.runBlocking { c.settings.putRaw(parseValues(String(b, Charsets.UTF_8), "values")) } }.exceptionOrNull()?.message }
        StorageHub.mirrorImporters[StorageHub.CONTROLLERS_JSON] = { _, b -> runCatching { kotlinx.coroutines.runBlocking { c.settings.putRaw(parseValues(String(b, Charsets.UTF_8), "values")) } }.exceptionOrNull()?.message }

        // ---- E2-A full backups: every generated file is exported again and pending save writes finish first ----
        xyz.goosegba.arc.core.data.backup.ReminderHub.init(app)
        DataCleaner.init(app, c) // E2-G secure delete
        xyz.goosegba.arc.core.data.backup.BackupHub.init(app, xyz.goosegba.arc.core.backup.AppInfo(BuildConfig.APPLICATION_ID, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong(), StorageHub.channel.downloadPath))
        xyz.goosegba.arc.core.data.backup.MediaBackupHub.init(app, xyz.goosegba.arc.core.backup.AppInfo(BuildConfig.APPLICATION_ID, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong(), StorageHub.channel.downloadPath))
        xyz.goosegba.arc.core.data.backup.BackupHub.beforeBackup += { xyz.goosegba.arc.feature.saves.SaveWriteGate.awaitAll() }
        xyz.goosegba.arc.core.data.backup.BackupHub.beforeBackup += { exportSettings(c); exportLibrary(c) }
        xyz.goosegba.arc.core.data.backup.BackupHub.beforeBackup += { LayoutSync.export(c.layouts.raw.first()) }
        xyz.goosegba.arc.core.data.backup.BackupHub.beforeBackup += { xyz.goosegba.arc.core.data.NotesHub.exportAll() }
        xyz.goosegba.arc.core.data.backup.BackupHub.beforeBackup += { xyz.goosegba.arc.core.data.AlbumsHub.export() }
        xyz.goosegba.arc.core.data.backup.BackupHub.beforeBackup += { xyz.goosegba.arc.core.data.PlayStatsHub.export() }

        // ---- E2-B restore: parts only the app layer can build, start-up rollback of a cut-off restore ----
        xyz.goosegba.arc.core.data.backup.RestoreHub.libraryChanged = { exportLibrary(c) }
        // E2-C: a save or backup locked in the vault is never replaced by a restore nor pruned.
        xyz.goosegba.arc.core.data.backup.RestoreHub.isLocked = { path, f ->
            if (path.startsWith("backup:")) xyz.goosegba.arc.core.data.backup.BackupHub.vault.isLocked(xyz.goosegba.arc.core.gamedata.VaultStore.backupId(f.name))
            else xyz.goosegba.arc.core.gamedata.VaultStore.lockedTarget(f)
        }
        xyz.goosegba.arc.core.data.backup.RestoreHub.init(app, { c.database.games() }, { c.database.extras() }) {
            listOf(
                xyz.goosegba.arc.core.backup.RecordPart(SettingsSource(c, StorageHub.SETTINGS_JSON)),
                xyz.goosegba.arc.core.backup.RecordPart(SettingsSource(c, StorageHub.CONTROLLERS_JSON)),
                xyz.goosegba.arc.core.backup.RecordPart(LayoutsSource(c)),
            )
        }

        // ---- recovery of the app layers (after saves, covers and backgrounds) ----
        StorageHub.restorers += { LayoutSync.restore(c.layouts) }
        StorageHub.restorers += { restoreSettings(c, StorageHub.SETTINGS_JSON) + restoreSettings(c, StorageHub.CONTROLLERS_JSON) }
        StorageHub.restorers += { restoreLibrary(c) }
        StorageHub.restorers += { xyz.goosegba.arc.core.data.PlayStatsHub.restore() }
        StorageHub.restorers += { xyz.goosegba.arc.core.data.NotesHub.restore() }
        StorageHub.restorers += { xyz.goosegba.arc.core.data.AlbumsHub.restore() }
    }

    // ---- settings / controllers ----

    /** E2-B: one record per stored setting ("s:<key>" in settings.json, "c:<key>" in controllers.json). */
    private class SettingsSource(private val c: AppContainer, private val file: String) : xyz.goosegba.arc.core.backup.RecordSource {
        private val pad = file == StorageHub.CONTROLLERS_JSON
        override val id = if (pad) "controllers" else "settings"
        override fun handles(path: String, category: xyz.goosegba.arc.core.backup.Category) = path == file
        private fun enc(v: Any): String? = when (v) {
            is Boolean -> "b:$v"; is Int -> "i:$v"; is String -> "s:$v"; else -> null
        }
        private fun dec(p: String): Any? = when (p.substringBefore(':')) {
            "b" -> p.substringAfter(':').toBooleanStrictOrNull(); "i" -> p.substringAfter(':').toIntOrNull(); "s" -> p.substringAfter(':'); else -> null
        }
        private fun mine(k: String) = if (pad) k == PAD_KEY else k != PAD_KEY
        override suspend fun records(path: String, bytes: ByteArray): List<xyz.goosegba.arc.core.backup.BackupRecord>? {
            val text = bytes.toString(Charsets.UTF_8)
            val fmt = runCatching { JSONObject(text).optString("format") }.getOrNull() ?: return null
            if (fmt != (if (pad) "gooseyarc-controllers" else "gooseyarc-settings")) return null
            val values = runCatching { parseValues(text, "values") }.getOrNull() ?: return null
            return values.filterKeys { mine(it) && it.length <= 80 }.mapNotNull { (k, v) -> enc(v)?.let { xyz.goosegba.arc.core.backup.BackupRecord(k, it, k) } }
        }
        override suspend fun local(key: String) = c.settings.rawValues()[key]?.let { enc(it) }
        override suspend fun put(key: String, payload: String) { dec(payload)?.let { c.settings.putRaw(mapOf(key to it)) } }
        override suspend fun delete(key: String) { c.settings.removeRaw(listOf(key)) }
        override suspend fun afterApply(keys: Set<String>) = exportSettings(c)
    }

    /** E2-B: one record per stored layout (landscape / portrait per family, NDS portrait presets). */
    private class LayoutsSource(private val c: AppContainer) : xyz.goosegba.arc.core.backup.RecordSource {
        override val id = "layouts"
        override fun handles(path: String, category: xyz.goosegba.arc.core.backup.Category) = category == xyz.goosegba.arc.core.backup.Category.LAYOUTS
        override suspend fun records(path: String, bytes: ByteArray): List<xyz.goosegba.arc.core.backup.BackupRecord>? {
            val r = LayoutSync.decodeFile(path, bytes) ?: return null
            return listOf(xyz.goosegba.arc.core.backup.BackupRecord(r.first, LayoutSync.canonical(r.first, r.second) ?: return null, path.substringAfterLast('/')))
        }
        override suspend fun local(key: String) = c.layouts.raw.first()[key]?.let { LayoutSync.canonical(key, it) }
        override suspend fun put(key: String, payload: String) { c.layouts.putRaw(key, payload) }
        override suspend fun delete(key: String) { c.layouts.removeRaw(key) }
        override suspend fun afterApply(keys: Set<String>) = LayoutSync.export(c.layouts.raw.first())
    }

    private fun valuesJson(values: Map<String, Any>): JSONObject = JSONObject().apply {
        for ((k, v) in values.toSortedMap()) when (v) {
            is Boolean -> put(k, JSONObject().put("t", "b").put("v", v))
            is Int -> put(k, JSONObject().put("t", "i").put("v", v))
            is String -> put(k, JSONObject().put("t", "s").put("v", v))
        }
    }

    private fun parseValues(text: String, field: String): Map<String, Any> {
        val o = JSONObject(text).getJSONObject(field)
        return o.keys().asSequence().mapNotNull { k ->
            val e = o.optJSONObject(k) ?: return@mapNotNull null
            when (e.optString("t")) {
                "b" -> k to e.getBoolean("v")
                "i" -> k to e.getInt("v")
                "s" -> k to e.getString("v")
                else -> null
            }
        }.toMap()
    }

    private suspend fun exportSettings(c: AppContainer) {
        val all = c.settings.rawValues()
        val pad = all.filterKeys(::isPad)
        val rest = all.filterKeys { !isPad(it) }
        StorageHub.export(StorageHub.SETTINGS_JSON, JSONObject().put("format", "gooseyarc-settings").put("version", 1).put("values", valuesJson(rest)).toString(2).toByteArray())
        StorageHub.export(StorageHub.CONTROLLERS_JSON, JSONObject().put("format", "gooseyarc-controllers").put("version", 1).put("values", valuesJson(pad)).toString(2).toByteArray())
    }

    private const val PAD_KEY = "padMapping"
    /** E6-C: the global mapping, the per-platform ones (padMapping.GB / .GBA / .NDS) and the stick calibration all go to Controllers. */
    private fun isPad(k: String) = k == PAD_KEY || k.startsWith("$PAD_KEY.") || k == xyz.goosegba.arc.core.model.StickCalibration.KEY

    /** Settings come back only into an app that has none of its own (fresh install); otherwise a difference is a conflict. */
    private suspend fun restoreSettings(c: AppContainer, path: String): RestoreReport {
        val text = StorageHub.core.readPublicText(path) ?: return RestoreReport()
        val values = runCatching { parseValues(text, "values") }.getOrNull() ?: return RestoreReport(rejected = listOf(path to "not a settings file"))
        val mine = c.settings.rawValues().filterKeys { if (path == StorageHub.CONTROLLERS_JSON) isPad(it) else !isPad(it) }
        return when {
            values.isEmpty() -> RestoreReport()
            mine.isEmpty() -> { c.settings.putRaw(values); StorageHub.onEvents { StorageHub.core.adoptPublicText(path, text.toByteArray()) }; RestoreReport(restored = listOf(path)) }
            mine == values -> RestoreReport(identical = listOf(path))
            else -> { StorageHub.onEvents { StorageHub.core.engine.markConflict(path, ConflictKind.PUBLIC_CHANGED) }; RestoreReport(conflicts = listOf(path)) }
        }
    }

    // ---- library ----

    private suspend fun exportLibrary(c: AppContainer) {
        val dao = c.database.games()
        val prefs = dao.allPrefs().associateBy { it.gameId }
        val arr = JSONArray()
        for (g in dao.allGames().sortedBy { it.id }) {
            val p = prefs[g.id]
            arr.put(JSONObject().put("id", g.id).put("title", g.title).put("platform", g.platform).put("fileName", g.fileName)
                .put("favorite", p?.favorite ?: false).put("excludeFromSeries", p?.excludeFromSeries ?: false)
                .put("cover", p?.coverPath ?: JSONObject.NULL).put("inGooseyArcFolder", g.sourceUri?.contains("GooseyArc") == true))
        }
        StorageHub.export(StorageHub.LIBRARY_JSON, JSONObject().put("format", "gooseyarc-library").put("version", 1).put("games", arr).toString(2).toByteArray())
    }

    /**
     * Games in `ROMs/` are imported again in place (their saves are already back, keyed by the same content id);
     * favourites, series choice and cover come back from library.json for games without local choices. Games whose
     * file is not there are listed so the player can import them again.
     */
    private suspend fun restoreLibrary(c: AppContainer): RestoreReport {
        // Links into the GooseyArc folder that no longer open (the player renamed or moved the file): the library row
        // goes (its favourites, cover and series choice stay in game_prefs) and the content scan below links it again.
        val dao0 = c.database.games()
        for (g in dao0.allGames()) if (!g.ownedCopy && StorageHub.isStaleLink(g.sourceUri)) {
            c.importer.rememberBeforeRemoval(listOf(g))
            dao0.removeFromLibrary(g.id)
        }
        val uris = StorageHub.publicRoms()
        val report = if (uris.isNotEmpty()) c.importer.importInPlace(uris) else null
        val relinkedIds = report?.added?.map { it.id }?.toSet().orEmpty()
        relinked = report?.added?.size ?: 0
        val text = StorageHub.core.readPublicText(StorageHub.LIBRARY_JSON) ?: run { missingRoms = emptyList(); return RestoreReport(restored = report?.added?.map { "ROMs/" + it.title }.orEmpty()) }
        val games = runCatching { JSONObject(text).getJSONArray("games") }.getOrNull() ?: return RestoreReport(rejected = listOf(StorageHub.LIBRARY_JSON to "not a library file"))
        val dao = c.database.games()
        val missing = mutableListOf<String>()
        for (i in 0 until games.length()) {
            val g = games.getJSONObject(i)
            val id = g.optString("id").takeIf { it.isNotEmpty() } ?: continue
            val now = dao.game(id)
            if (now == null) { missing += g.optString("title", id); continue }
            // a game linked again by content keeps the title it had (a renamed file must not rename the game)
            val title = g.optString("title")
            if (id in relinkedIds && title.isNotBlank() && title != now.title) dao.rename(id, title)
            if (dao.prefs(id) == null) {
                val cover = g.optString("cover").takeIf { it.isNotEmpty() && it != "null" && java.io.File(c.covers.dir, it).isFile }
                dao.upsertPrefs(GamePrefsEntity(id, favorite = g.optBoolean("favorite"), excludeFromSeries = g.optBoolean("excludeFromSeries"), coverPath = cover))
            }
        }
        missingRoms = missing
        StorageHub.onEvents { StorageHub.core.adoptPublicText(StorageHub.LIBRARY_JSON, text.toByteArray()) }
        return RestoreReport(restored = report?.added?.map { "ROMs/" + it.title }.orEmpty())
    }
}
