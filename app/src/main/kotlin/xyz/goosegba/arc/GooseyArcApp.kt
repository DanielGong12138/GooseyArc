// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.app.Application
import xyz.goosegba.arc.core.data.CoverStore
import xyz.goosegba.arc.core.data.GameRepository
import xyz.goosegba.arc.core.data.RomImporter
import xyz.goosegba.arc.core.database.GaDatabase
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.engine.api.CoreRegistry
import xyz.goosegba.arc.feature.game.LayoutStore

/** Manual dependency container (no DI framework needed at this size; see ARCHITECTURE.md §3). */
class AppContainer(app: Application) {
    val database: GaDatabase by lazy { GaDatabase.get(app) }
    val covers: CoverStore by lazy { CoverStore(app) }
    val importer: RomImporter by lazy { RomImporter(app, database.games(), fcEnabled = cores.fcEnabled) }
    val games: GameRepository by lazy { GameRepository(database.games(), importer, covers) }
    val settings: SettingsStore by lazy { SettingsStore(app) }
    /** Neither production channel may fall through to a test registry. */
    val cores: CoreRegistry = when {
        BuildConfig.BUILD_TYPE == "production" -> {
            check(BuildConfig.CHANNEL == "production" && BuildConfig.APPLICATION_ID == "com.gooseyarc.emulator" &&
                !BuildConfig.DEBUG && !BuildConfig.INTERNAL_CORES && !BuildConfig.DEV_TOOLS &&
                BuildConfig.CANDIDATE.isEmpty() && BuildConfig.STORAGE_TEST_RUN.isEmpty())
            CoreRegistry.production(
                BuildConfig.PLAY_CORE_IDS.split(",").toSet(),
                BuildConfig.CHANNEL_STATUS,
                BuildConfig.LOCAL_PLAY_VALIDATION,
            )
        }
        BuildConfig.CANDIDATE.isNotEmpty() -> CoreRegistry.candidate(BuildConfig.CANDIDATE.split(",").toSet())
        BuildConfig.INTERNAL_CORES -> CoreRegistry.internal(includeFc = BuildConfig.FC_ENABLED)
        else -> CoreRegistry.default()
    }
    val layouts: LayoutStore by lazy { LayoutStore(app) }
}

class GooseyArcApp : Application() {
    internal val updates: UpdateController by lazy { ChannelUpdates(this) }
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        xyz.goosegba.arc.feature.game.TranslationPack.configure(this, BuildConfig.MODEL_URL)
        container = AppContainer(this)
        StorageWiring.start(this, container) // E0-S unified storage
    }

    /** X-GPQ-03 / 06: one release point for picture caches and generated layers (ImageMemory). */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        xyz.goosegba.arc.core.designsystem.ImageMemory.onTrim(level)
        android.util.Log.i("GA-mem", "trim level=$level after=" + xyz.goosegba.arc.core.designsystem.ImageMemory.describe())
    }
}
