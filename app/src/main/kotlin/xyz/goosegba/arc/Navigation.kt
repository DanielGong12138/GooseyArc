// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import xyz.goosegba.arc.core.designsystem.LocalGaReduceMotion
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import xyz.goosegba.arc.core.model.SettingKeys
import android.content.res.Configuration
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import xyz.goosegba.arc.core.model.Game
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.feature.dex.DexScreen
import xyz.goosegba.arc.feature.game.GameLaunch
import xyz.goosegba.arc.feature.game.GameScreen
import xyz.goosegba.arc.feature.game.InsertAnimation
import xyz.goosegba.arc.feature.game.LayoutEditorScreen
import xyz.goosegba.arc.feature.game.LayoutFamily
import xyz.goosegba.arc.feature.library.rememberCover
import xyz.goosegba.arc.feature.about.AboutDoc
import xyz.goosegba.arc.feature.about.AboutDocScreen
import xyz.goosegba.arc.feature.about.AboutScreen
import xyz.goosegba.arc.feature.about.LicensesScreen
import xyz.goosegba.arc.feature.about.OpenSourceLicensesScreen
import xyz.goosegba.arc.feature.about.OssInventory
import xyz.goosegba.arc.feature.library.GameListKind
import xyz.goosegba.arc.feature.library.GameListScreen
import xyz.goosegba.arc.feature.library.LibraryScreen
import xyz.goosegba.arc.feature.library.LibraryViewModel
import xyz.goosegba.arc.feature.settings.SettingsCatalogUi
import xyz.goosegba.arc.feature.settings.SettingsHomeScreen
import xyz.goosegba.arc.feature.settings.SettingsPage
import xyz.goosegba.arc.feature.settings.SettingsSubScreen

object Routes {
    const val BRAND = "brand"
    const val LIBRARY = "library"
    const val SERIES = "series/{key}"
    const val FAVORITES = "favorites"
    const val RECENT = "recent"
    const val SETTINGS = "settings"
    const val SETTINGS_PAGE = "settings/{page}"
    const val ABOUT = "about"
    const val LICENSES = "licenses"
    const val ABOUT_DOC = "about/{doc}"
    const val MOCKRUN = "mockrun"
    const val GAME = "game/{id}?slot={slot}&sav={sav}"
    const val DEX = "dex"
    const val EDITOR = "editor/{family}"
    const val BACKGROUNDS = "backgrounds"
    const val STORAGE = "storage"
    const val VAULT = "vault"
    const val BACKUP = "vault/backup"
    const val MEDIA_BACKUP = "vault/media"
    const val RESTORE = "vault/restore"
    const val VAULT_LOCKS = "vault/locks"
    const val VAULT_TIMELINE = "vault/timeline"
    const val VAULT_SPACE = "vault/space"
    const val VAULT_INTEGRITY = "vault/integrity"
    const val VAULT_CLEANUP = "vault/cleanup"
    const val PLAY_STATS = "playStats"
    const val NOTES_ALL = "notes"
    const val NOTES_GAME = "notes/{id}"
    const val SHOTS_ALL = "shots"
    const val RECORDINGS = "recordings"
    const val MOTION = "motion"
    const val SHOTS_GAME = "shots/{id}"
    const val ALBUMS = "albums"
    const val ALBUM = "albums/{id}"
}

@Composable
fun GooseyArcNavHost(container: AppContainer, showDevTools: Boolean, navController: NavHostController = rememberNavController()) {
    val libraryVm: LibraryViewModel = viewModel(factory = viewModelFactory {
        initializer { LibraryViewModel(container.games, container.settings, container.cores) }
    })
    val libraryState by libraryVm.state.collectAsStateWithLifecycle()
    val reduceMotion by container.settings.bool(SettingKeys.reduceMotion).collectAsState(initial = false)
    val context = LocalContext.current
    val play = BuildConfig.FLAVOR == "play"
    val updates = remember(context) { (context.applicationContext as GooseyArcApp).updates }
    val notice = releaseNotice(updates)

    fun link(nav: GuardedNav, target: String) = when (target) {
        SettingsCatalogUi.TARGET_UPDATES, SettingsCatalogUi.TARGET_HISTORY,
        SettingsCatalogUi.TARGET_MIGRATION, SettingsCatalogUi.TARGET_FEEDBACK -> nav.navigate(target)
        SettingsCatalogUi.TARGET_ABOUT -> nav.navigate(Routes.ABOUT)
        SettingsCatalogUi.TARGET_SUPPORT -> nav.navigate("about/${AboutDoc.CONTACT.name}")
        SettingsCatalogUi.TARGET_MOCKRUN -> if (showDevTools) nav.navigate(Routes.MOCKRUN) else Unit
        SettingsCatalogUi.TARGET_PAD, SettingsCatalogUi.TARGET_STICK -> nav.navigate(target)
        SettingsCatalogUi.TARGET_SKIN -> nav.navigate("studio")
        SettingsCatalogUi.TARGET_GB -> nav.navigate("editor/" + LayoutFamily.GB.name)
        SettingsCatalogUi.TARGET_FC -> nav.navigate("editor/" + LayoutFamily.FC.name)
        SettingsCatalogUi.TARGET_NDS -> nav.navigate("editor/" + LayoutFamily.NDS.name)
        SettingsCatalogUi.TARGET_LAYOUT -> nav.navigate("editor/" + LayoutFamily.GBA.name)
        SettingsCatalogUi.TARGET_BACKGROUND -> nav.navigate(Routes.BACKGROUNDS)
        SettingsCatalogUi.TARGET_STORAGE -> nav.navigate(Routes.STORAGE)
        SettingsCatalogUi.TARGET_STATS -> nav.navigate(Routes.PLAY_STATS)
        SettingsCatalogUi.TARGET_NOTES -> nav.navigate(Routes.NOTES_ALL)
        SettingsCatalogUi.TARGET_SHOTS -> nav.navigate(Routes.SHOTS_ALL)
        SettingsCatalogUi.TARGET_RECORDINGS -> nav.navigate(Routes.RECORDINGS)
        SettingsCatalogUi.TARGET_MOTION -> nav.navigate(Routes.MOTION)
        OssInventory.ROUTE -> nav.navigate(OssInventory.ROUTE)
        else -> Unit // layout editor etc. arrive in later phases
    }

    // E1-B: a game chosen on the albums pages is started by the library (insert animation, same checks).
    var pendingLaunch by remember { mutableStateOf<Game?>(null) }
    // D-133 UI-D06: library titles for pages that list data by content id (never show the id itself as a name)
    val gameTitles = remember(libraryState.all) { libraryState.all.associate { it.id to it.title } }
    CompositionLocalProvider(xyz.goosegba.arc.core.designsystem.LocalReleaseNotice provides notice, LocalGaReduceMotion provides reduceMotion, xyz.goosegba.arc.core.designsystem.LocalGameTitles provides gameTitles) {
    // 1.6-rc5 switches pages without any transition (ANIMATION_REFERENCE §1 / §6, A-09–A-12: 0 ms).
    // No transition also means a page can never be popped while it is still entering.
    NavHost(
        navController, startDestination = Routes.BRAND,
        enterTransition = { EnterTransition.None }, exitTransition = { ExitTransition.None },
        popEnterTransition = { EnterTransition.None }, popExitTransition = { ExitTransition.None },
    ) {
        composable(Routes.BRAND) {
            val nav = GuardedNav(navController, it)
            BrandScreen(BuildConfig.VERSION_NAME, reduceMotion) {
                nav.navigate(Routes.LIBRARY) { popUpTo(Routes.BRAND) { inclusive = true } }
            }
        }
        composable("localLink") {
            val nav = GuardedNav(navController, it)
            xyz.goosegba.arc.feature.game.LocalLinkScreen(settings = container.settings, onExit = { nav.popBackStack() })
        }
        composable(Routes.LIBRARY) {
            androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                updates.check(automatic = true)
            }
            val nav = GuardedNav(navController, it)
            // Development builds only: tapping a cartridge plays the insert animation and opens the
            // MockCore test run (clearly labelled). Release builds keep the honest "no approved core" answer.
            var launching by remember { mutableStateOf<Pair<Game, Rect?>?>(null) }
            val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
            val quick by container.settings.bool(SettingKeys.quickStart).collectAsState(initial = false)
            val opacity by container.settings.int(SettingKeys.opacity).collectAsState(initial = SettingKeys.opacity.default)
            val volume by container.settings.int(SettingKeys.volume).collectAsState(initial = SettingKeys.volume.default)
            Box(Modifier.fillMaxSize()) {
                LibraryScreen(
                    vm = libraryVm, state = libraryState, showDemoTools = showDevTools,
                    onOpenSettings = { nav.navigate(Routes.SETTINGS) },
                    onMigrateSaves = { id -> nav.navigate(SettingsCatalogUi.TARGET_MIGRATION + (id?.let { "?game=" + Uri.encode(it) } ?: "")) },
                    onOpenDex = { nav.navigate(Routes.DEX) },
                    onLaunch = launch@{ g, r ->
                        if (!showDevTools && !libraryVm.canRun(g)) return@launch false
                        if (launching == null) {
                            if (reduceMotion) nav.navigate("game/" + Uri.encode(g.id)) else launching = g to r
                        }
                        true
                    },
                    launchingId = launching?.first?.id,
                    // Library save-state list "读取" / "从游戏内存档启动" open the game directly (F-SLOT-02).
                    onOpenNotes = { g -> nav.navigate("notes/" + Uri.encode(g.id)) },
                    onOpenShots = { g -> nav.navigate("shots/" + Uri.encode(g.id)) },
                    onOpenAlbums = { nav.navigate(Routes.ALBUMS) },
                    onLocalLink = if (showDevTools || BuildConfig.PLAY_CORE_IDS.isNotEmpty() || BuildConfig.CANDIDATE == "mgba,melonds" ||
                        BuildConfig.CANDIDATE == "melonds,mgba") ({ nav.navigate("localLink") }) else null,
                    pendingLaunch = pendingLaunch, onPendingHandled = { pendingLaunch = null },
                    onOpenGame = if (!showDevTools && BuildConfig.PLAY_CORE_IDS.isEmpty() && BuildConfig.CANDIDATE.isEmpty()) null else { g, slot, fromSav ->
                        nav.navigate("game/" + Uri.encode(g.id) + "?slot=" + (slot ?: -1) + "&sav=" + fromSav)
                    },
                )
                // E0-S first start: ask once for the GooseyArc folder (never in instrumented tests unless asked).
                StorageOnboarding()
                launching?.let { (g, r) ->
                    InsertAnimation(
                        platform = g.platform, cover = rememberCover(g.coverPath), from = r, landscape = landscape, quick = quick,
                        layouts = container.layouts, opacity = opacity / 100f, soundOn = volume > 0,
                        // The overlay keeps its last frame (the full-screen machine) until the game route
                        // replaces this one: clearing it here showed the library for one frame (batch 3.1).
                        // `launching` is plain remember, so it is gone when the library comes back.
                        onDone = { nav.navigate("game/" + Uri.encode(g.id)) },
                        onCancel = { launching = null },
                        skin = xyz.goosegba.arc.feature.game.rememberPadSkin(container.settings),
                    )
                }
            }
        }
        composable(
            Routes.GAME,
            arguments = listOf(
                navArgument("slot") { type = NavType.IntType; defaultValue = -1 },
                navArgument("sav") { type = NavType.BoolType; defaultValue = false },
            ),
        ) { e ->
            val nav = GuardedNav(navController, e)
            val id = e.arguments?.getString("id")?.let(Uri::decode)
            val g = libraryState.all.firstOrNull { it.id == id }
            // Restoring a route after disabling an optional core must never give its save ID to MockCore.
            if (g == null) {
                if (libraryState.loaded) androidx.compose.runtime.LaunchedEffect(id) { nav.popBackStack() }
                return@composable
            }
            val slot = e.arguments?.getInt("slot")?.takeIf { it >= 0 }
            GameScreen(
                launch = GameLaunch(g.id, g.title, g.platform, g.source, slot,
                    e.arguments?.getBoolean("sav") == true, romBytes = g.sizeBytes),
                settings = container.settings, layouts = container.layouts,
                onEditLayout = { f -> nav.navigate("editor/" + f.name) },
                onExit = { nav.popBackStack() },
                // E3-A: the quick menu opens these pages over the held game
                tools = xyz.goosegba.arc.feature.game.GameTools(
                    feedback = { back -> FeedbackScreen(g.platform.shortName.lowercase()) { back() } },
                    notes = { back -> xyz.goosegba.arc.feature.library.NotesScreen(g, libraryState.all, onBack = back) },
                    dex = { back -> DexScreen(source = developmentDex, onDone = back, assist = xyz.goosegba.arc.feature.game.LocalGameAssist.current) }, // Phase 7: assist page of the held game
                    // E3-I (X-PLAY-06): another game from inside this one; the screen saves, ends and releases itself first
                    switcher = { cur, notice, pick, back ->
                        xyz.goosegba.arc.feature.library.SwitchGameScreen(libraryState.all, cur, leaveNotice = notice, canRun = { x -> libraryVm.canRun(x) || showDevTools },
                            onPick = { x -> pick(xyz.goosegba.arc.feature.game.GameSwitchTarget(x.id, x.title)) }, onBack = back)
                    },
                    random = { cur, notice, pick, back ->
                        xyz.goosegba.arc.feature.library.GameRandomSwitch(libraryState.all, cur, leaveNotice = notice, canRun = { x -> libraryVm.canRun(x) || showDevTools },
                            onPick = { x -> pick(xyz.goosegba.arc.feature.game.GameSwitchTarget(x.id, x.title)) }, onBack = back)
                    },
                    insert = { nextId, done, cancel ->
                        val next = libraryState.all.firstOrNull { it.id == nextId }
                        if (next == null || reduceMotion) androidx.compose.runtime.LaunchedEffect(nextId) { done() } else {
                            val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
                            val quick by container.settings.bool(SettingKeys.quickStart).collectAsState(initial = false)
                            val opacity by container.settings.int(SettingKeys.opacity).collectAsState(initial = SettingKeys.opacity.default)
                            val volume by container.settings.int(SettingKeys.volume).collectAsState(initial = SettingKeys.volume.default)
                            InsertAnimation(
                                platform = next.platform, cover = rememberCover(next.coverPath), from = null, landscape = landscape, quick = quick,
                                layouts = container.layouts, opacity = opacity / 100f, soundOn = volume > 0,
                                onDone = done, onCancel = cancel,
                                skin = xyz.goosegba.arc.feature.game.rememberPadSkin(container.settings),
                            )
                        }
                    },
                    // the old game route is replaced: back from the new game returns to the library, never to the old one
                    onSwitch = { nextId -> nav.navigate("game/" + Uri.encode(nextId)) { popUpTo(Routes.GAME) { inclusive = true } } },
                ),
                cores = container.cores,
            )
        }
        composable(SettingsCatalogUi.TARGET_MIGRATION + "?game={game}", arguments = listOf(
            navArgument("game") { type = NavType.StringType; nullable = true; defaultValue = null }
        )) { entry ->
            val nav = GuardedNav(navController, entry)
            xyz.goosegba.arc.feature.saves.SaveMigrationScreen(libraryState.all, entry.arguments?.getString("game")) {
                nav.popBackStack()
            }
        }
        composable(SettingsCatalogUi.TARGET_FEEDBACK) { entry ->
            val nav = GuardedNav(navController, entry)
            FeedbackScreen("unknown") { nav.popBackStack() }
        }
        composable(Routes.EDITOR) { e ->
            val nav = GuardedNav(navController, e)
            val f = runCatching { LayoutFamily.valueOf(e.arguments?.getString("family") ?: "GBA") }.getOrDefault(LayoutFamily.GBA)
            LayoutEditorScreen(f, container.settings, container.layouts, onClose = { nav.popBackStack() })
        }
        composable(Routes.BACKGROUNDS) {
            val nav = GuardedNav(navController, it)
            xyz.goosegba.arc.feature.game.BackgroundsScreen(container.settings, xyz.goosegba.arc.feature.game.BgScope(null, null), onBack = { nav.popBackStack() })
        }
        // tilt control outside a game (same page and settings as in-game; GBA picture for the ball preview)
        composable(Routes.MOTION) { val nav = GuardedNav(navController, it); xyz.goosegba.arc.feature.game.MotionSettingsScreen(container.settings, Platform.GBA, onBack = { nav.popBackStack() }) }
        composable(Routes.RECORDINGS) { val nav = GuardedNav(navController, it); xyz.goosegba.arc.feature.library.RecordingsScreen(libraryState.all, onBack = { nav.popBackStack() }) }
        composable(Routes.SHOTS_ALL) { val nav = GuardedNav(navController, it); xyz.goosegba.arc.feature.library.ScreenshotsScreen(null, libraryState.all, onSetCover = { g, u -> libraryVm.setCover(g, u) }, onBack = { nav.popBackStack() }) }
        composable(Routes.SHOTS_GAME) { e ->
            val nav = GuardedNav(navController, e)
            val id = e.arguments?.getString("id")?.let(Uri::decode)
            xyz.goosegba.arc.feature.library.ScreenshotsScreen(libraryState.all.firstOrNull { it.id == id }, libraryState.all, onSetCover = { g, u -> libraryVm.setCover(g, u) }, onBack = { nav.popBackStack() })
        }
        composable(Routes.NOTES_ALL) { val nav = GuardedNav(navController, it); xyz.goosegba.arc.feature.library.NotesScreen(null, libraryState.all, onBack = { nav.popBackStack() }) }
        composable(Routes.NOTES_GAME) { e ->
            val nav = GuardedNav(navController, e)
            val id = e.arguments?.getString("id")?.let(Uri::decode)
            xyz.goosegba.arc.feature.library.NotesScreen(libraryState.all.firstOrNull { it.id == id }, libraryState.all, onBack = { nav.popBackStack() })
        }
        composable(Routes.ALBUMS) { val nav = GuardedNav(navController, it); xyz.goosegba.arc.feature.library.AlbumsScreen(libraryState.all, onOpen = { id -> nav.navigate("albums/" + Uri.encode(id)) }, onBack = { nav.popBackStack() }) }
        composable(Routes.ALBUM) { e ->
            val id = e.arguments?.getString("id")?.let(Uri::decode) ?: ""
            xyz.goosegba.arc.feature.library.AlbumDetailScreen(id, libraryState.all, canRun = { g -> libraryVm.canRun(g) || showDevTools },
                onPlay = { g -> pendingLaunch = g; navController.popBackStack(Routes.LIBRARY, false) },
                onBack = { navController.popBackStack() })
        }
        composable(Routes.PLAY_STATS) { val nav = GuardedNav(navController, it); xyz.goosegba.arc.feature.library.PlayStatsScreen(libraryState.all, onBack = { nav.popBackStack() }) }
        composable(Routes.STORAGE) { val nav = GuardedNav(navController, it); StorageScreen(onBack = { nav.popBackStack() }, onVault = { nav.navigate(Routes.VAULT) }) }
        composable(Routes.VAULT) { val nav = GuardedNav(navController, it); VaultScreen(onBack = { nav.popBackStack() }, onOpen = { r -> nav.navigate(r) }) }
        composable(Routes.BACKUP) { val nav = GuardedNav(navController, it); BackupScreen(onBack = { nav.popBackStack() }, onRestore = { b -> RestoreRequest.pending = b; nav.navigate(Routes.RESTORE) }) }
        composable(Routes.MEDIA_BACKUP) { val nav = GuardedNav(navController, it); MediaBackupScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.RESTORE) { val nav = GuardedNav(navController, it); RestoreScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.VAULT_TIMELINE) { val nav = GuardedNav(navController, it); VaultTimelineScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.VAULT_LOCKS) { val nav = GuardedNav(navController, it); VaultLocksScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.VAULT_SPACE) { val nav = GuardedNav(navController, it); VaultSpaceScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.VAULT_INTEGRITY) { val nav = GuardedNav(navController, it); VaultIntegrityScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.VAULT_CLEANUP) { val nav = GuardedNav(navController, it); CleanupScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.SERIES) { e ->
            val nav = GuardedNav(navController, e)
            GameListScreen(libraryVm, libraryState, GameListKind.SERIES, e.arguments?.getString("key")?.let(Uri::decode), nav::popBackStack)
        }
        composable(Routes.FAVORITES) { val nav = GuardedNav(navController, it); GameListScreen(libraryVm, libraryState, GameListKind.FAVORITES, null, nav::popBackStack) }
        composable(Routes.RECENT) { val nav = GuardedNav(navController, it); GameListScreen(libraryVm, libraryState, GameListKind.RECENT, null, nav::popBackStack) }
        composable(Routes.SETTINGS) {
            val nav = GuardedNav(navController, it)
            SettingsHomeScreen(container.settings, play, devTools = showDevTools, onDone = { nav.popBackStack() }, onOpenPage = { nav.navigate("settings/${it.name}") }, onLink = { link(nav, it) })
        }
        composable(Routes.SETTINGS_PAGE) { e ->
            val nav = GuardedNav(navController, e)
            val page = SettingsPage.valueOf(e.arguments?.getString("page") ?: SettingsPage.DISPLAY.name)
            SettingsSubScreen(container.settings, page, play, devTools = showDevTools, onBack = { nav.popBackStack() },
                onDone = { nav.popBackStack(Routes.SETTINGS, inclusive = true) }, onLink = { link(nav, it) })
        }
        composable(SettingsCatalogUi.TARGET_UPDATES) {
            val nav = GuardedNav(navController, it)
            UpdatePage(updates, history = false, back = { nav.popBackStack() },
                historyPage = { nav.navigate(SettingsCatalogUi.TARGET_HISTORY) })
        }
        composable(SettingsCatalogUi.TARGET_HISTORY) {
            val nav = GuardedNav(navController, it)
            UpdatePage(updates, history = true, back = { nav.popBackStack() },
                historyPage = { nav.navigate("about/"+AboutDoc.CHANGELOG.name) })
        }
        composable(Routes.ABOUT) {
            val nav = GuardedNav(navController, it)
            AboutScreen(BuildConfig.VERSION_NAME, BuildConfig.CHANNEL, onBack = { nav.popBackStack() },
                onUpdate = { nav.navigate(SettingsCatalogUi.TARGET_UPDATES) },
                onHistory = { nav.navigate(SettingsCatalogUi.TARGET_HISTORY) },
                onFeedback = { nav.navigate(SettingsCatalogUi.TARGET_FEEDBACK) },
                onLicenses = { nav.navigate(Routes.LICENSES) }, onDoc = { nav.navigate("about/${it.name}") })
        }
        composable(OssInventory.ROUTE) { val nav = GuardedNav(navController, it); OpenSourceLicensesScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.LICENSES) {
            val nav = GuardedNav(navController, it)
            LicensesScreen(onBack = { nav.popBackStack() }, onInventory = { nav.navigate(OssInventory.ROUTE) })
        }
        composable(Routes.ABOUT_DOC) { e ->
            val nav = GuardedNav(navController, e)
            // Restored back stacks may name a document removed in an update.
            val doc = AboutDoc.entries.firstOrNull { it.name == e.arguments?.getString("doc") } ?: AboutDoc.SOURCE
            val infoUrl = when (doc) {
                AboutDoc.SOURCE -> BuildConfig.SOURCE_INFO_URL
                AboutDoc.PRIVACY -> BuildConfig.PRIVACY_URL
                AboutDoc.CONTACT -> BuildConfig.SUPPORT_URL
                AboutDoc.CHANGELOG -> ""
            }
            AboutDocScreen(doc, BuildConfig.VERSION_NAME, BuildConfig.SOURCE_URL, infoUrl, onBack = { nav.popBackStack() })
        }
        composable(Routes.DEX) {
            val nav = GuardedNav(navController, it)
            // E6-A: existing features open their own pages (no second copy of any of them)
            DexScreen(source = developmentDex, onDone = { nav.popBackStack() }, settings = container.settings,
                // E6-D: Reports/ (owner B-3), written once like a screenshot (never mirrored, never withdrawn by "删除全部数据")
                exportReport = { n, t -> (xyz.goosegba.arc.core.data.storage.StorageHub.saveReport(n, t.toByteArray()) as? xyz.goosegba.arc.core.data.storage.MediaResult.Saved)?.shown },
                onLink = { l ->
                when (l) {
                    xyz.goosegba.arc.feature.dex.ToolLink.PAD_MAPPING -> nav.navigate("settings/" + SettingsPage.INPUT.name)
                    xyz.goosegba.arc.feature.dex.ToolLink.BACKUP -> nav.navigate(Routes.VAULT)
                    xyz.goosegba.arc.feature.dex.ToolLink.SHOTS -> nav.navigate(Routes.SHOTS_ALL)
                    xyz.goosegba.arc.feature.dex.ToolLink.RECORDINGS -> nav.navigate(Routes.RECORDINGS)
                    xyz.goosegba.arc.feature.dex.ToolLink.NOTES -> nav.navigate(Routes.NOTES_ALL)
                    xyz.goosegba.arc.feature.dex.ToolLink.STORAGE -> nav.navigate(Routes.STORAGE)
                }
            })
        }
        for ((route, tool) in listOf(
            SettingsCatalogUi.TARGET_PAD to xyz.goosegba.arc.feature.dex.ControllerTool.PAD_TEST,
            SettingsCatalogUi.TARGET_STICK to xyz.goosegba.arc.feature.dex.ControllerTool.STICK_CAL,
        )) {
            composable(route) {
                val nav = GuardedNav(navController, it)
                DexScreen(onDone = { nav.popBackStack() }, settings = container.settings, controllerTool = tool)
            }
        }
        composable("studio") {
            val nav = GuardedNav(navController, it)
            xyz.goosegba.arc.feature.game.StudioScreen(container.settings, onBack = { nav.popBackStack() },
                editLayout = { family -> nav.navigate("editor/" + family.name) })
        }
        if (showDevTools) composable(Routes.MOCKRUN) { val nav = GuardedNav(navController, it); MockRunScreen(container, onBack = { nav.popBackStack() }) }
    }
}
}
