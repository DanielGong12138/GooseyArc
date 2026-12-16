// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.foundation.gestures.detectTapGestures
import kotlinx.coroutines.flow.map
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalDensity
import xyz.goosegba.arc.core.data.storage.MediaResult
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import android.app.ActivityManager
import android.content.Context
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import xyz.goosegba.arc.feature.saves.SaveWriteGate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.engine.api.Buttons
import xyz.goosegba.arc.core.datastore.GamepadHub
import xyz.goosegba.arc.core.datastore.GamepadMapping
import xyz.goosegba.arc.core.datastore.GamepadState
import xyz.goosegba.arc.core.datastore.PadFunction
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialog
import xyz.goosegba.arc.core.designsystem.GaHintBar
import xyz.goosegba.arc.core.gamedata.GbaDetected
import xyz.goosegba.arc.core.gamedata.GbaSaveType
import xyz.goosegba.arc.core.gamedata.PrefsStore
import xyz.goosegba.arc.core.gamedata.SavRules
import xyz.goosegba.arc.core.gamedata.SlotInfo
import xyz.goosegba.arc.core.gamedata.SlotStore
import xyz.goosegba.arc.core.gamedata.StateCompat
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.SettingKeys
import xyz.goosegba.arc.engine.api.CoreCapability
import xyz.goosegba.arc.engine.api.CoreRegistry
import xyz.goosegba.arc.feature.saves.GbaSaveTypeSheet
import xyz.goosegba.arc.feature.saves.SaveManagerSheet
import xyz.goosegba.arc.feature.saves.SaveTarget
import xyz.goosegba.arc.feature.saves.compatText
import xyz.goosegba.arc.feature.saves.detectGbaSaveType
import xyz.goosegba.arc.feature.saves.gameData
import xyz.goosegba.arc.feature.saves.gbaTypeText
import xyz.goosegba.arc.feature.saves.problemText
import xyz.goosegba.arc.feature.saves.slotName

/** What the game screen is opened with. [contentId] = the game's stable content id; null for the bare MockCore run. */
data class GameLaunch(
    val contentId: String?,
    val title: String,
    val platform: Platform,
    val romSource: String?,
    /** Slot chosen in the library's save-state list (F-SLOT-02 "从游戏库读取会直接进入游戏"). */
    val startSlot: Int? = null,
    /** "从游戏内存档启动": skip the continue point once. */
    val skipResume: Boolean = false,
    val romBytes: Long = 0L,
)

// FC and NDS edit controls without leaving the running core.
internal fun editLayoutInGame(platform: Platform) = platform == Platform.FC || platform.filterGroup == Platform.NDS

private sealed interface Panel {
    data object Menu : Panel
    data object Saves : Panel
    data object Cheats : Panel
    data object MemSearch : Panel
    data object QuickSlots : Panel
    data object Filters : Panel
    data object Settings : Panel
    data object GbaType : Panel
    data object NdsLayout : Panel
    data object NdsStylus : Panel
    data object LayoutPresets : Panel
    /** E3-A quick-menu functions with their own page, and the quick menu's settings page. */
    data object Notes : Panel
    data object Feedback : Panel
    data object Translate : Panel
    data object Dex : Panel
    data object QuickSettings : Panel
    /** E3-C anti-mis-touch settings; [back] = where "‹" returns (in-game settings or the quick-menu page). */
    data class Guard(val back: Panel) : Panel
    /** E3-D auto-pause settings (from the in-game settings). */
    data object AutoPause : Panel
    /** E3-E timed pause and continuous-play reminder. */
    data object Timer : Panel
    data object InputDisplay : Panel
    /** E5-A performance display settings. */
    data object PerfDisplay : Panel
    data object RecBadge : Panel
    data object Motion : Panel
    data object Studio : Panel
    /** E3-I: choose another game (SWITCH) or draw one (RANDOM); the switch itself runs over the held game. */
    data object Switch : Panel
    data object Random : Panel
}

/**
 * E3-A: pages of other features the quick menu can open over the running (held) game. Null = not offered (the item is
 * not shown in the quick menu).
 */
class GameTools(
    val notes: (@Composable (onBack: () -> Unit) -> Unit)? = null,
    val dex: (@Composable (onBack: () -> Unit) -> Unit)? = null,
    /** E3-I (X-PLAY-06): the game picker; [current] is this game (never offered). [onPick] is called after the player confirmed. */
    val switcher: (@Composable (current: String, leaveNotice: String?, onPick: (GameSwitchTarget) -> Unit, onBack: () -> Unit) -> Unit)? = null,
    /** E3-I: random play (the drawn cartridge is shown first; nothing starts before the player confirms). */
    val random: (@Composable (current: String, leaveNotice: String?, onPick: (GameSwitchTarget) -> Unit, onBack: () -> Unit) -> Unit)? = null,
    /** E3-I: the library's insert animation for game [id]; [onDone] starts it, [onCancel] returns to the library. */
    val insert: (@Composable (id: String, onDone: () -> Unit, onCancel: () -> Unit) -> Unit)? = null,
    /** E3-I: replaces this screen by game [id]; called only after this session has fully ended. */
    val onSwitch: ((id: String) -> Unit)? = null,
    val feedback: (@Composable (onBack: () -> Unit) -> Unit)? = null,
)

private sealed interface Ask {
    data class Overwrite(val slot: Int) : Ask
    data class Load(val slot: Int) : Ask
    data object EnableRewind : Ask
    data object SingleHint : Ask
    /** Reset Game (D-103): "重置游戏？" before every reset while the confirmation is on. */
    data object Reset : Ask
}

/**
 * Game screen (batches 3–4): the original machine, the MockCore test picture inside its screen, the
 * virtual pad, and the full pause menu with save states, save management, backups, cheats, memory
 * search, filters, settings and rewind.
 *
 * MockCore is a development test core: it ignores the game file and draws a test pattern; every
 * snapshot or SAV it produces is marked as a test file and is never presented as a real game save.
 */
@Composable
fun GameScreen(
    launch: GameLaunch,
    settings: SettingsStore,
    layouts: LayoutStore,
    onEditLayout: (LayoutFamily) -> Unit,
    onExit: () -> Unit,
    tools: GameTools = GameTools(),
    /** Core Phase 2: debug builds pass CoreRegistry.internal() (mGBA for GB / GBC / GBA files), release the default. */
    cores: CoreRegistry = CoreRegistry.default(),
) {
    val ctx = LocalContext.current
    val title = launch.title
    val platform = launch.platform
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val family = LayoutFamily.of(platform)
    val nds = platform.filterGroup == Platform.NDS
    // NDS: MockCore draws two different 256 × 192 test screens (composite 256 × 384). Not an NDS emulator.
    // E5-C: this game's audio output; released with the runtime, so a switched-to game never hears the previous one.
    // A real core (Core Phase 2, debug only) goes through the same output: its samples are read by the bridge (E5-C
    // capture) like MockCore's; the branch's own AAudio stream was removed when it was brought onto main (D-123 M-1).
    val gameAudio = remember { GameAudio() }
    // A real core runs a real game file (library entry with a ROM); demo entries and the test run stay on MockCore.
    // D-133: NDS files go to melonDS where the registry offers it (internal registry only; release: MockCore).
    val realCore = remember {
        if (launch.romSource == null) null
        else (cores.select(platform, launch.romBytes) as? xyz.goosegba.arc.engine.api.CoreSelection.Selected)?.core
            ?.takeIf { it.approval != xyz.goosegba.arc.engine.api.CoreApproval.TEST_ONLY }
    }
    if (realCore == null && (platform == Platform.FC || cores.testCore() == null)) {
        androidx.compose.runtime.LaunchedEffect(Unit) { onExit() }
        return
    }
    val data = remember { gameData(ctx, launch.contentId ?: "mockcore-run") }
    val runtime = remember {
        // D-124 M-8: this game's GBA save type (F-SAV-06 sheet) reaches the real core before the game is loaded; it is
        // read once here, so a change applies at the next start and never while the running game writes its save.
        if (realCore != null) GameRuntime(realCore, audio = gameAudio, options = gbaSaveTypeOption(platform, data))
        else GameRuntime(requireNotNull(cores.testCore()), audio = gameAudio, options = (if (nds) mapOf("mock.screens" to "2") else emptyMap()) + MockTestOptions.extra)
    }
    // Batch 6 layout presets (F-VID-07): per-game preset name and orientation; the orientation applies only while
    // this game runs and the global value comes back when it closes.
    var gamePreset by remember { mutableStateOf<String?>(null) }
    var gameOrientation by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { data.prefs.all() }.let { gamePreset = it[GameLayoutPresets.PRESET]; gameOrientation = it[GameLayoutPresets.ORIENTATION] }
    }
    // The game's own orientation is a request (OrientationRequests): the editor can override it while it is open, and
    // the global value comes back when the game closes.
    LaunchedEffect(gameOrientation) { OrientationRequests.game(GameLayoutPresets.requested(gameOrientation)) }
    DisposableEffect(Unit) { onDispose { OrientationRequests.game(null) } }
    KeepScreenOn() // F-RUN-06
    CartMotion(runtime) // D-126: cartridge tilt / gyro sensors
    val session = remember { GameSession(runtime, data, title, platform, launch.startSlot, launch.skipResume) }
    // Custom background (editor phase 3): resolved per platform and direction, decoded once, never read per frame.
    val customBg = rememberBackground(family, landscape)
    val target = remember { SaveTarget(data.contentId, title, platform, launch.romSource, data) }
    val scope = rememberCoroutineScope()
    val state by runtime.state.collectAsState()
    var hasFrame by remember { mutableStateOf(false) }
    LaunchedEffect(runtime) { runtime.frameNo.first { it > 0 }; hasFrame = true }
    var panel by remember { mutableStateOf<Panel?>(null) }
    val menuOpen = panel != null
    val liveTranslation = remember(runtime) { LiveTranslationState() }
    LiveModelLifetime(liveTranslation)
    // Keep the document result registered while Android pauses the game for its picker.
    val startLive = offerModel(liveTranslation::toggle)
    var ask by remember { mutableStateOf<Ask?>(null) }
    var hint by remember { mutableStateOf<String?>(null) }
    var sheetHint by remember { mutableStateOf<String?>(null) }
    var toast by remember { mutableStateOf<Pair<ByteArray, Int>?>(null) }
    var leaving by remember { mutableStateOf(false) }
    var savingExit by remember { mutableStateOf(false) }
    // ---- E3-I continuous game switching (X-PLAY-06, GameSwitch.kt): save → end play time → release → insert → new game --
    val switcher = remember { GameSwitcher() }
    var switchTarget by remember { mutableStateOf<GameSwitchTarget?>(null) }
    var switchPhase by remember { mutableStateOf<SwitchPhase?>(null) }
    /** The switch closed this session itself (the dispose then has nothing left to save or close). */
    val switchClosed = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    // ---- Reset Game (D-103, GameReset.kt): one reset at a time; the game is held while it runs or asks ----------------
    val resetGate = remember { ResetGate() }
    var resetPhase by remember { mutableStateOf<ResetPhase?>(null) }
    val resetConfirm by settings.bool(SettingKeys.resetConfirm).collectAsState(initial = true)
    // ---- E5-B performance mode (X-PERF-02): core priority, pacing and hints in the runtime; refresh request here ----
    val powerMode = rememberPowerMode(settings, runtime)
    // Phase 6 STUDIO (X-STUDIO-04 / 05): the body material of the current skin (null = the normal body)
    val skinLayer = rememberSkinLayer(settings, powerMode.option)
    val studioLook = rememberStudioLook(settings) // key and body stickers
    // ---- E5-C audio (X-AUDIO-01 / 02, F-AUD-01…04): one global volume and mute; fast-forward sound policy ----------
    // (in its own function: the GameScreen method is at the JVM 64 KB limit)
    val audioCtl = rememberGameAudioSettings(settings, gameAudio, data.prefs)
    rememberTurboRate(settings, runtime)
    val audioMuted by audioCtl.muted
    // ---- E3-A GooseyArc Quick Menu (X-PLAY-01) -----------------------------------------------------------
    val qmKey = QuickMenuConfig.key(family, landscape)
    val qmCfg by remember(qmKey) { settings.text(qmKey).map { s: String? -> QuickMenuConfig.fromJson(s) } }.collectAsState(initial = QuickMenuConfig())
    var quickOpen by remember { mutableStateOf(false) }
    // ---- E3-B quick save / quick load (X-PLAY-02): the default for all games, this game's own slots over it ------
    val qsDefault by remember { settings.text(QuickSlotConfig.KEY).map { s: String? -> QuickSlotConfig.fromJson(s) } }.collectAsState(initial = QuickSlotConfig())
    var qsGameVer by remember { mutableIntStateOf(0) }
    var qsGame by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(qsGameVer) { qsGame = withContext(Dispatchers.IO) { data.prefs.all() } }
    val qsCfg = QuickSlotConfig.resolve(qsDefault, qsGame[PrefsStore.QUICK_SAVE_SLOT], qsGame[PrefsStore.QUICK_LOAD_SLOT])
    // ---- E3-C anti-mis-touch (X-PLAY-03): default for all games, this game's own over it; unlocks live in this session only
    val gdDefault by remember { settings.text(GuardConfig.KEY).map { s: String? -> GuardConfig.fromJson(s) } }.collectAsState(initial = GuardConfig())
    var gdGameVer by remember { mutableIntStateOf(0) }
    var gdGame by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(gdGameVer) { gdGame = withContext(Dispatchers.IO) { data.prefs[GuardConfig.GAME_KEY] } }
    val guard = remember { QuickGuard() }
    /** Bumped on every unlock, so the drawing follows the guard's in-memory state. */
    var gdVer by remember { mutableIntStateOf(0) }
    guard.config = GuardConfig.resolve(gdDefault, gdGame)
    val gdUnlocked = remember(gdVer, guard.config) { guard.unlockedNow() }
    fun gdLocked(a: QuickAction) = guard.config.isLocked(a) && a !in gdUnlocked
    /** Controller hold on a locked quick-menu item (A held 1000 ms): its own clock, drawn like a touch hold. */
    val gpUnlock = remember { UnlockHold() }
    var gpUnlockJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var gpUnlockDraw by remember { mutableStateOf(UnlockState()) }
    /** The "撤销读档" chip: shown after a load that kept the progress before it. */
    var undoShown by remember { mutableIntStateOf(0) }
    var quickItems by remember { mutableStateOf<List<QuickAction>>(emptyList()) }
    var quickSel by remember { mutableIntStateOf(-1) }
    /** Hold & slide in progress: the finger that opened the menu is still down and steers the selection. */
    var quickSliding by remember { mutableStateOf(false) }
    var quickOrigin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    var quickSlide by remember { mutableStateOf(SlideSelector(8)) }
    var quickListSlide by remember { mutableStateOf(ListSlideSelector(8)) }
    val menuPress = remember { MenuKeyPress() }
    var menuTimer by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var menuLast by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val gpMenuPress = remember { MenuKeyPress() }
    var gpMenuTimer by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val gpQuickSel = remember { mutableStateOf(SlideSelector(8)) }
    val qVib = remember { vibrator(ctx) }
    val speedError = stringResource(R.string.speed_failed)
    val speeds = rememberSpeedControls(runtime, data.prefs) { hint = speedError }
    val selectedSpeed = speeds.config.percent
    // The existing physical-style fast switch retains its detents and animation.
    val speedIndex = FF_STOPS.indexOfLast { it * 100 <= selectedSpeed }.coerceAtLeast(0)
    var buttons by remember { mutableIntStateOf(0) }
    // Batch 6 controllers (F-PAD-01 / F-PAD-02): touch keys and controller keys are merged before they reach the core.
    var padBits by remember { mutableIntStateOf(0) }
    var gpBits by remember { mutableIntStateOf(0) }
    val gpState = remember(platform) { GamepadState(fcPorts = platform == Platform.FC) }
    // E3-H input display (read-only, X-INPUT-03): controller keys / stick directions as each device reports them,
    // the slots under a finger and the buttons the core really receives. Nothing here feeds the input.
    val live = remember { LiveInput() }
    /** Where the bars / prompts the input display steps aside from were last drawn (root px). */
    val idAvoid = remember { androidx.compose.runtime.mutableStateMapOf<String, androidx.compose.ui.geometry.Rect>() }
    fun avoidAt(k: String, r: androidx.compose.ui.geometry.Rect) { if (idAvoid[k] != r) idAvoid[k] = r }
    val idStored by remember(family, landscape) { settings.text(InputDisplayConfig.key(family, landscape)) }.collectAsState(initial = null)
    val idConfig = remember(idStored) { InputDisplayConfig.fromJson(idStored) }
    // E5-A (X-PERF-01): performance display, configured like the input display (per platform family and orientation)
    val pfStored by remember(family, landscape) { settings.text(PerfDisplayConfig.key(family, landscape)) }.collectAsState(initial = null)
    val pfConfig = remember(pfStored, family, landscape) { PerfDisplayConfig.fromJson(pfStored).forScreen(family, landscape) }
    /** Where the stage, the game picture, the test-core note and the input display were last drawn (root px), for the automatic place. */
    val pfAreas = remember { androidx.compose.runtime.mutableStateMapOf<String, androidx.compose.ui.geometry.Rect>() }
    fun pfAt(k: String, r: androidx.compose.ui.geometry.Rect) { if (pfAreas[k] != r) pfAreas[k] = r }
    // E4-A: picture scaling inside the screen area, per platform group and orientation (X-DISPLAY-01)
    val dispStored by remember(family, landscape) { settings.text(DisplayConfig.key(family, landscape)) }.collectAsState(initial = null)
    val dispSaved = remember(dispStored) { DisplayConfig.fromJson(dispStored) }
    // E4-C: while the strength slider moves, the picture follows it before the value is saved (finger lifted)
    var dispPreview by remember(family, landscape) { mutableStateOf<DisplayConfig?>(null) }
    // The preview gives way when the stored value arrives — our own save, or (E4-D) any other value written meanwhile
    // (another source, or an intermediate value never observed here), so a preview can never outlive a later write.
    var dispLastSave by remember(family, landscape) { mutableStateOf<DisplayConfig?>(null) }
    // E4-D: the store revision of that save. Any later write to the store ends the preview even when it puts back the
    // value seen before (A → B → A in one frame, invisible to the value comparison above).
    var dispLastRev by remember(family, landscape) { mutableStateOf(Long.MAX_VALUE) }
    val storeRev by settings.revision.collectAsState()
    LaunchedEffect(dispSaved, storeRev, dispLastRev) { if (dispPreview == dispSaved || dispSaved != dispLastSave || storeRev > dispLastRev) dispPreview = null }
    val choice = dispPreview ?: dispSaved
    // Only the private id is persisted. Recheck the content and shader permission
    // on a worker, and never flash the previous game's effect during a switch.
    val importId = choice.importedId
    val importRev by FilterImports.revision.collectAsState()
    val loaded by androidx.compose.runtime.produceState<Pair<String, ImportedEffect?>?>(null, importId, importRev) {
        value = null
        if (importId != null) value = importId to kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            FilterImports.load(ctx.applicationContext, importId)
        }
    }
    // Imported files do not travel with portable layout settings. Do not
    // mark a missing filter active on rotation, or discard the user's settings.
    val currentEffect = loaded?.second?.takeIf { it.id == importId }
    val dispConfig = if (importId != null && loaded?.first == importId && currentEffect == null)
        choice.withBuiltInFilter(DisplayFilter.RAW) else choice
    val savedEffect = currentEffect?.takeIf { it.id == dispSaved.importedId }
    // E5-E: recording (raw or with the saved filter and colour, as the screenshot)
    val rec = rememberRecording(settings, runtime, gameAudio, data.contentId, title, platform, { Triple(dispSaved.filter, dispSaved.strength, dispSaved.adj) }, savedEffect) { hint = it }
    val shotFiltered by settings.bool(SettingKeys.shotFiltered).collectAsState(initial = false)
    // E4-B: dynamic ambient background (the picture backgrounds' scopes and priority; default off).
    val ambKeys = remember(family, landscape) { AmbientConfig.keys(family, landscape) }
    val ambVals = ambKeys.map { k -> remember(k) { settings.text(k) }.collectAsState(initial = null).value }
    val ambient = remember(ambVals, family, landscape) { AmbientConfig.resolve(ambKeys.zip(ambVals).toMap(), family, landscape) }
    /** The screen areas of the current layout (before scaling), for the settings line; set where the picture is laid out. */
    var scaleAreas by remember { mutableStateOf<ScaleAreas?>(null) }
    // read by the input callbacks (installed once): while the display is off they skip every display write
    val idOn = rememberUpdatedState(idConfig.enabled)
    val stickLabel = stringResource(R.string.id_stick)
    /** Every submission of game buttons to the runtime goes through here; the display mirrors what was submitted. */
    fun submitButtons() {
        buttons = padBits or gpBits
        // A cancelled virtual tap must not fire on the next slow frame or release either FC controller.
        if (nds || platform == Platform.FC) runtime.setPadButtons(padBits, gpBits) else runtime.setButtons(buttons)
        if (idOn.value) live.core = runtime.requestedButtons
    }
    fun cancelNdsPad() {
        padBits = 0
        buttons = gpBits
        runtime.cancelPadButtons()
        if (idOn.value) live.core = runtime.requestedButtons
    }
    val padMap by settings.padMappingFor(family.name).collectAsState(initial = emptyMap()) // E6-C: per platform
    val holdRateNow by settings.int(SettingKeys.holdRate).collectAsState(initial = SettingKeys.holdRate.default)
    val holdEnabled by settings.bool(SettingKeys.holdBoost).collectAsState(initial = SettingKeys.holdBoost.default)
    val holdSlop = androidx.compose.ui.platform.LocalViewConfiguration.current.touchSlop
    val blank = remember(runtime) { BlankHold() }
    var blankPointer by remember(runtime) { mutableStateOf<Long?>(null) }
    var blankActive by remember(runtime) { mutableStateOf(false) }
    fun endBlank() { blank.clear(); blankPointer = null; blankActive = false }
    var slots by remember { mutableStateOf<List<SlotInfo>>(emptyList()) }
    var order by remember { mutableStateOf((0 until SlotStore.COUNT).toList()) }
    val cheatCount = session.cheatEdits.rows.collectAsState().value.size
    val searchState = remember { MemorySearchState() }
    // ---- NDS dual screen (F-NDS-01…06) ------------------------------------------------------------------
    var ndsConfig by remember(landscape) { mutableStateOf(NdsConfig(NdsScreens.defaultKind(landscape))) }
    // Snapshot on entry, not after a frame. Neither a rotation nor a change of
    // layout may copy a previous screen's custom positions into the new slot.
    var adjustEntry by remember(landscape, ndsConfig.kind) { mutableStateOf<Map<NdsScreen, NormScreen>?>(null) }
    val adjusting = adjustEntry != null
    var lidClosed by remember { mutableStateOf(false) }
    // BoxWithConstraints resolves the LCDs during layout. Pointer callbacks read
    // this single committed pair directly, even before the outer UI recomposes.
    var ndsSurface by remember(runtime, landscape) { mutableStateOf(ndsConfig to emptyMap<NdsScreen, ScreenRect?>()) }
    val ndsRects = ndsSurface.second
    // Batch 5 portrait presets (A–D): body, key places and chips, computed from the stage size. Null otherwise.
    var preset by remember(landscape) { mutableStateOf<NdsPortraitPresets.Geometry?>(null) }
    // Batch 5 presets: the in-game key editor of the current preset, and B's temporary "放大上屏" (never saved).
    var keyEditing by remember { mutableStateOf(false) }
    var enlarged by remember(landscape) { mutableStateOf(false) }
    val touchFirst by layouts.ndsTouchFirst.collectAsState(initial = false)
    val stylusDot by layouts.ndsStylusDot.collectAsState(initial = false)
    val stylusEdge by layouts.ndsStylusEdge.collectAsState(initial = true)
    val singleHintShown by layouts.ndsSingleHintShown.collectAsState(initial = true)
    // E4-E: picture-in-picture floating screen opacity (saved per game + orientation) and its temporary hiding (not
    // saved: a hidden floating screen comes back on rotation, game switch and when the game is opened again)
    var pipAlpha by remember(landscape) { mutableStateOf(NdsScreens.PIP_ALPHA_DEFAULT) }
    var pipHidden by remember(landscape) { mutableStateOf(false) }
    LaunchedEffect(landscape, nds) {
        if (nds) withContext(Dispatchers.IO) { data.prefs.all() }.let { p -> ndsConfig = NdsScreens.load(p, landscape); pipAlpha = NdsScreens.pipAlpha(p, landscape) }
    }
    fun saveNds(update: (MutableMap<String, String?>) -> Unit) {
        val m = HashMap<String, String?>(); update(m)
        scope.launch(Dispatchers.IO) { for ((k, v) in m) data.prefs.set(k, v) }
    }

    val storedLayout by layouts.layout(family, landscape).collectAsState(initial = PadLayout.default(family, landscape))
    val custom by layouts.isCustom(family, landscape).collectAsState(initial = false)
    // E3-F: the layout in use may be a single-hand or mirrored variant of this family and orientation (the original is
    // never changed by them). NDS portrait presets choose theirs below, with the preset's own keys.
    var viewPx by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val padCanvas = rememberLayoutCanvas(viewPx.width.toFloat(), viewPx.height.toFloat())
    // D-133 UI-D01 / UI-D02: a layout the player never saved is the default fitted to this view (keys clear of each other
    // and of the picture); a saved layout is used exactly as saved.
    val fitScreens = if (family == LayoutFamily.NDS) ndsRects.values.filterNotNull().takeIf { it.isNotEmpty() } else null
    val standardLayout = if (custom) storedLayout else remember(family, landscape, padCanvas, fitScreens, ndsRects[NdsScreen.BOTTOM]) { FittedLayouts.fitted(family, landscape, padCanvas, fitScreens, ndsRects[NdsScreen.BOTTOM]) }
    val familyVariant = rememberActiveVariant(settings, family, landscape, null)
    val safePair = remember(nds, landscape, ndsConfig, padCanvas, custom, familyVariant) {
        if (nds && landscape) FittedLayouts.sideBySide(padCanvas, ndsConfig, custom, familyVariant) else null
    }
    val layout = rememberVariantLayout(layouts, family, landscape, familyVariant, safePair?.keys ?: standardLayout, padCanvas,
        screens = if (family == LayoutFamily.NDS) ndsRects.values.filterNotNull() else emptyList())
    val opacitySaved by settings.int(SettingKeys.opacity).collectAsState(initial = SettingKeys.opacity.default)
    // Key opacity: while the in-game slider moves, the keys follow it before anything is saved; the value is saved
    // once, when the finger is lifted, and the preview gives way as soon as the stored value arrives (as the E4-C filters).
    var opacityPreview by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(opacitySaved) { if (opacityPreview == opacitySaved) opacityPreview = null }
    val opacity = opacityPreview ?: opacitySaved
    val padSkin = rememberPadSkin(settings)
    // Phase 6 MOTION (X-MOTION-01..05): tilt directions and the glass container (null = the normal D-pad)
    val motionCtl = rememberMotion(runtime, settings)
    val glassView = rememberGlassView(motionCtl, settings, runtime)
    val padPrefs = rememberPadPrefs(settings)
    val diagonal = padPrefs.diagonal
    val rumbleEnabled by settings.bool(SettingKeys.cartridgeRumble).collectAsState(initial = false)
    val rumbleStrength by settings.int(SettingKeys.vibrateLevel).collectAsState(initial = SettingKeys.vibrateLevel.default)
    LaunchedEffect(runtime, state, rumbleEnabled, rumbleStrength) {
        if (state == RuntimeState.Running && rumbleEnabled) {
            var next = 0L
            runtime.cartridgePulses.collect {
                val now = android.os.SystemClock.uptimeMillis()
                if (now >= next) {
                    next = now + 150L
                    qVib?.buzz(rumbleStrength, cartridge = true)
                }
            }
        }
    }
    val buttonAnimations by settings.bool(SettingKeys.buttonAnimations).collectAsState(initial = true)
    val reduceButtons by settings.bool(SettingKeys.reduceMotion).collectAsState(initial = false)
    val vibes by rememberVibeLevels(settings) // P6: game keys / function keys and the quick menu
    val showZones = padPrefs.showZones; val rewindOn = padPrefs.rewindOn; val rewindSeconds = padPrefs.rewindSeconds
    val slotsVersion by session.slotsVersion.collectAsState()
    val event by session.events.collectAsState()
    val savStatus by session.savStatus.collectAsState()

    DisposableEffect(Unit) {
        val start = scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            if (!GameSessions.awaitPreviousWriter(runtime, data.contentId)) return@launch
            session.prepare(realCore?.id)
            if (realCore == null) runtime.start() else {
                val context = ctx.applicationContext
                val source = launch.romSource!!
                runtime.startWithLoader { core -> loadRom(context, source, core, launch) }
            }
        }
        onDispose {
            start.cancel()
            // Never block the main thread here (it used to wait up to 1.5 s for the save, stalling the navigation
            // lifecycle while pages switch). Saving and closing finish in the background; the next game waits
            // for this session to close (GameRuntime session gate).
            if (!switchClosed.get()) GameSessions.finishInBackground(runtime, session, saveFirst = (!leaving || savingExit) && !start.isCancelled)
        }
    }
    // E1 (X-LIB-01/02): play time counts only while the core really runs (Running), after its first frame and while the
    // app is in the foreground (PlayClock); pause, background, menus, the editors, tool sheets and loading all stop it. MockCore and test runs are recorded apart and never counted.
    var play by remember { mutableStateOf<xyz.goosegba.arc.core.data.PlayStatsHub.Session?>(null) }
    // Loading lasts until the first core frame (the boot screen is shown until then): it is not play time.
    GameScreenPart { // REVIEW-GPQ-03: own method (ART compiles methods under 10,000 code units only)
        LaunchedEffect(state, hasFrame) {
            val info = runtime.info
            if (play == null && launch.contentId != null && info != null) play = xyz.goosegba.arc.core.data.PlayStatsHub.begin(launch.contentId, platform.name, info.id, info.isTestCore)
            play?.core(state == RuntimeState.Running)
            if (hasFrame) play?.firstFrame()
        }
        DisposableEffect(Unit) { onDispose { play?.end() } }
        LaunchedEffect(slotsVersion, panel) {
            withContext(Dispatchers.IO) {
                slots = data.slots.list(); order = data.slots.displayOrder(slots)
            }
        }
    }
    // ---- E3-D auto pause (X-PLAY-04): every reason the game is held, kept in one place (AutoPause.kt) -------------
    val apCfg by remember { settings.text(AutoPauseConfig.KEY).map { s: String? -> AutoPauseConfig.fromJson(s) } }.collectAsState(initial = AutoPauseConfig())
    val pc = remember { PauseController() }
    /** Bumped on every real change of [pc], so the screen follows it. */
    var pcVer by remember { mutableIntStateOf(0) }
    /** An interruption cleared by itself (auto mode): shown as a short note when hints are on. */
    var pcResumedBy by remember { mutableStateOf<PauseReason?>(null) }
    /** Closed while the game is held: game input reaching the screen then is dropped, so nothing is pressed on resume. */
    val inputGate = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    LaunchedEffect(apCfg) { pc.config = apCfg; pcVer++ }
    /** "暂停" from the quick menu: the player paused; only the player continues it (never resumed automatically). */
    val playerPaused = pcVer.let { pc.has(PauseReason.PLAYER) }
    // INPUT_SPEC §3.8 + E3-D ⑤: holding releases every key, touch, stylus and held fast-forward at once — in the event
    // itself, not a frame later (the frame clock stops in the background) — and stops the core (audio and play time follow).
    // ---- E3-G key lock (X-INPUT-02): chosen keys stay pressed while the game runs; never saved (KeyLock.kt) -------
    val keyLocks = remember { KeyLocks() }
    /** Bumped on every change of [keyLocks]. */
    var lockVer by remember { mutableIntStateOf(0) }
    /** The picker is open (the game is held as a page); [lockPick] is what is chosen so far. */
    var lockPicking by remember { mutableStateOf(false) }
    val lockPick = remember { KeyLocks() }
    var lockPickVer by remember { mutableIntStateOf(0) }
    fun releaseLocks(why: String): Boolean {
        if (!keyLocks.releaseAll()) return false
        lockVer++
        android.util.Log.i("GA-lock", "release all ($why)")
        return true
    }
    fun releaseStylus() = runtime.releaseTouch()
    fun holdNow() {
        inputGate.set(true)
        // every hold (pause, background, exit, core error, lost controller, menus) releases every key lock at once
        releaseLocks("hold")
        gpState.releaseAll(); live.clear(); gpBits = 0; padBits = 0; buttons = 0
        speeds.release()
        endBlank()
        submitButtons(); runtime.setTurbo(0); releaseStylus()
        runtime.pause()
    }
    // ---- E3-E timed pause + continuous-play reminder (X-PLAY-05): play time only, this session only (TimedPause.kt) --
    val ptCfg by remember { settings.text(PlayTimerConfig.KEY).map { s: String? -> PlayTimerConfig.fromJson(s) } }.collectAsState(initial = PlayTimerConfig())
    val playTimer = remember { PlayTimer() }
    val contPlay = remember { ContinuousPlay() }
    var timerEvent by remember { mutableStateOf<TimerEvent?>(null) }
    var remindHits by remember { mutableIntStateOf(0) }
    /** A reading for both counters; [running] = the game really runs from now on (after the first frame, nothing holds it). */
    fun timersTick(running: Boolean) {
        val now = android.os.SystemClock.elapsedRealtime()
        playTimer.tick(now, running, ptCfg.warn)?.let { timerEvent = it }
        if (contPlay.tick(now, running, ptCfg.remindMinutes)) remindHits++
    }
    fun pcApply(ch: PauseChange, r: PauseReason? = null) {
        if (ch == PauseChange.NONE) return
        pcVer++
        // the timers read the edge exactly: the segment up to a pause counts, the paused time does not
        if (ch == PauseChange.PAUSED) timersTick(false) else if (ch == PauseChange.RESUMED) timersTick(hasFrame)
        android.util.Log.i("GA-pause", "${r?.id ?: "page"} -> $ch reasons=" + pc.active().joinToString(",") { it.id } + " pages=" + pc.pages().joinToString(",") + " wait=${pc.awaitingContinue}")
        if (ch == PauseChange.PAUSED) holdNow()
        // the player sees coming back to the app or unlocking; a returned controller or sound is worth a short note
        if (ch == PauseChange.RESUMED && r != null && r.interrupt && r != PauseReason.BACKGROUND && r != PauseReason.SCREEN_LOCK) pcResumedBy = r
    }
    // The game is held while any panel is open (INPUT_SPEC §3.8) and while the NDS adjust editor covers both
    // screens: the player cannot see it then, so it must not run.
    // E3-A: also while the quick menu is open and while a confirmation is asked. E3-D: these are one "page" reason of
    // the controller; closing them brings back the state from before, never clearing another reason.
    val uiHold = savingExit || menuOpen || adjusting || keyEditing || quickOpen || ask != null || lockPicking || switchPhase != null || resetPhase != null
    LaunchedEffect(uiHold) { pcApply(if (uiHold) pc.openPage("ui") else pc.closePage("ui")) }
    val pcRunning = pcVer.let { pc.running }
    /** Held by something other than a page (player, background, lock, audio, controller, exit, error, waiting for "继续"). */
    val pcHeld = pcVer.let { pc.heldBeyondPages }
    val holdGame = uiHold || !pcRunning
    val mayBoost = holdEnabled && !holdGame && !gdLocked(QuickAction.SPEED) && !lidClosed && !speeds.manual
    val effectiveRate = speeds.config.effective(
        !holdGame && (speeds.padSlow || speeds.touchSlow),
        !holdGame && (speeds.padFast || mayBoost && blankActive), holdRateNow,
    )
    fun stopUi() {
        menuTimer?.cancel(); menuPress.cancel(); gpMenuTimer?.cancel(); gpMenuPress.cancel()
        quickOpen = false; quickSliding = false; quickSel = -1
    }
    // F-RUN-05 / SAVE_SPEC §2.1 ③ §4: background → pause, write the SAV and the continue point (once per real change:
    // a repeated stop writes nothing again). E3-D: the app's own lifecycle decides "background"; this page's lifecycle
    // only tells that another page of the app is on top (the layout editor) — a page, not an interruption.
    val entryLifecycle = LocalLifecycleOwner.current.lifecycle
    val inputView = androidx.compose.ui.platform.LocalView.current
    var padFocused by remember(inputView, nds) { mutableStateOf(!nds || inputView.hasWindowFocus()) }
    var padEpoch by remember(runtime) { mutableIntStateOf(0) }
    fun losePadFocus() {
        // Window focus can change without ON_PAUSE. Cancel synchronously even if
        // the frame clock stops, then discard the old pointer owners on re-entry.
        padFocused = false
        padEpoch++
        releaseStylus()
        cancelNdsPad()
        endBlank()
        speeds.touchSlow = false
    }
    val appLifecycle = remember(ctx) { ctx.lifecycleOwner()?.lifecycle } ?: entryLifecycle
    val microphone = if (nds && runtime.info?.isTestCore == false && CoreCapability.MICROPHONE in runtime.capabilities) {
        rememberNdsMic(runtime, entryLifecycle, !lidClosed && !holdGame && !leaving && state == RuntimeState.Running) {
            if (panel == Panel.Menu) sheetHint = it else hint = it
        }
    } else null
    val km = remember { ctx.getSystemService(android.app.KeyguardManager::class.java) }
    val power = remember { ctx.getSystemService(android.os.PowerManager::class.java) }
    val audioFocus = remember { GameAudioFocus(ctx) }
    fun unlocked() = power?.isInteractive != false && km?.isKeyguardLocked != true
    GameScreenPart { // REVIEW-GPQ-03: own method (ART compiles methods under 10,000 code units only)
        DisposableEffect(appLifecycle) {
            val obs = LifecycleEventObserver { _, e ->
                when (e) {
                    Lifecycle.Event.ON_STOP -> {
                        val hadQuick = quickOpen
                        stopUi(); play?.foreground(false); holdNow()
                        // the quick menu was open: it is closed now, so the game comes back paused by the player, never running
                        if (hadQuick) pcApply(pc.playerPause(), PauseReason.PLAYER)
                        val ch = pc.add(PauseReason.BACKGROUND)
                        pcApply(ch, PauseReason.BACKGROUND)
                        if (ch != PauseChange.NONE) scope.launch { session.flushSav(); session.writeResume() }
                    }
                    Lifecycle.Event.ON_START -> {
                        play?.foreground(true)
                        if (pc.has(PauseReason.SCREEN_LOCK) && unlocked()) pcApply(pc.clear(PauseReason.SCREEN_LOCK), PauseReason.SCREEN_LOCK)
                        if (pc.has(PauseReason.AUDIO_FOCUS) && audioFocus.request()) pcApply(pc.clear(PauseReason.AUDIO_FOCUS), PauseReason.AUDIO_FOCUS)
                        pcApply(pc.clear(PauseReason.BACKGROUND), PauseReason.BACKGROUND)
                    }
                    else -> Unit
                }
            }
            appLifecycle.addObserver(obs)
            onDispose { appLifecycle.removeObserver(obs) }
        }
        DisposableEffect(entryLifecycle, inputView, runtime) {
            val window = inputView.viewTreeObserver
            val focus = android.view.ViewTreeObserver.OnWindowFocusChangeListener { focused ->
                if (!focused) losePadFocus()
                else padFocused = entryLifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            }
            if (nds) window.addOnWindowFocusChangeListener(focus)
            val obs = LifecycleEventObserver { _, e ->
                when (e) {
                    // A translucent system panel can interrupt a stroke without stopping the Activity.
                    Lifecycle.Event.ON_PAUSE -> if (nds) losePadFocus() else releaseStylus()
                    Lifecycle.Event.ON_RESUME -> if (nds) padFocused = inputView.hasWindowFocus()
                    Lifecycle.Event.ON_STOP -> if (appLifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        stopUi(); holdNow(); pcApply(pc.openPage("away"))
                    }
                    Lifecycle.Event.ON_START -> pcApply(pc.closePage("away"))
                    else -> Unit
                }
            }
            entryLifecycle.addObserver(obs)
            onDispose {
                entryLifecycle.removeObserver(obs)
                if (nds && window.isAlive) window.removeOnWindowFocusChangeListener(focus)
            }
        }
        // E3-D screen lock: screen off holds the game until the device is unlocked (no permission: dynamic system broadcasts).
        DisposableEffect(Unit) {
            val r = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: Context?, i: android.content.Intent?) {
                    when (i?.action) {
                        android.content.Intent.ACTION_SCREEN_OFF -> { stopUi(); pcApply(pc.add(PauseReason.SCREEN_LOCK), PauseReason.SCREEN_LOCK) }
                        android.content.Intent.ACTION_SCREEN_ON -> if (unlocked()) pcApply(pc.clear(PauseReason.SCREEN_LOCK), PauseReason.SCREEN_LOCK)
                        android.content.Intent.ACTION_USER_PRESENT -> pcApply(pc.clear(PauseReason.SCREEN_LOCK), PauseReason.SCREEN_LOCK)
                    }
                }
            }
            val f = android.content.IntentFilter().apply {
                addAction(android.content.Intent.ACTION_SCREEN_OFF); addAction(android.content.Intent.ACTION_SCREEN_ON); addAction(android.content.Intent.ACTION_USER_PRESENT)
            }
            if (android.os.Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED) else ctx.registerReceiver(r, f)
            onDispose { runCatching { ctx.unregisterReceiver(r) } }
        }
        // E3-D audio focus (calls, alarms, other apps' sound): held while the setting is on; no phone permission.
        DisposableEffect(apCfg.audioFocus) {
            if (apCfg.audioFocus) {
                audioFocus.onChange = { lost -> pcApply(if (lost) pc.add(PauseReason.AUDIO_FOCUS) else pc.clear(PauseReason.AUDIO_FOCUS), PauseReason.AUDIO_FOCUS) }
                if (!audioFocus.request()) pcApply(pc.add(PauseReason.AUDIO_FOCUS), PauseReason.AUDIO_FOCUS)
            }
            onDispose { audioFocus.onChange = null; audioFocus.abandon() }
        }
        // E3-D physical controllers: losing the last one holds the game until one is connected again.
        DisposableEffect(Unit) {
            var lastPads = GamepadHub.pads.size
            val cb: (Int) -> Unit = { n ->
                // E3-G: a controller that goes away releases the key locks also when it does not pause the game
                if (n < lastPads) releaseLocks("gamepad gone")
                lastPads = n
                pcApply(pc.padsConnected(n), PauseReason.GAMEPAD)
            }
            GamepadHub.padsChanged = cb
            pcApply(pc.padsConnected(GamepadHub.pads.size), PauseReason.GAMEPAD)
            onDispose { if (GamepadHub.padsChanged === cb) GamepadHub.padsChanged = null }
        }
        LaunchedEffect(state) { if (state is RuntimeState.Failed) pcApply(pc.add(PauseReason.CORE_ERROR), PauseReason.CORE_ERROR) }
        // E3-G: the core not running (loading, restarting, failed, closed) never keeps a lock
        LaunchedEffect(state) { if (state != RuntimeState.Running) releaseLocks("core ${state::class.simpleName}") }
        LaunchedEffect(leaving, savingExit) { if (leaving && !savingExit) pcApply(pc.add(PauseReason.EXIT), PauseReason.EXIT) }
        // INPUT_SPEC §3.8 + SAVE_SPEC §2.1 ②: holding the game releases keys and touch and writes the SAV.
        LaunchedEffect(holdGame) { if (holdGame) { holdNow(); if (!leaving) session.flushSav() } }
        // Resume also follows every real change of the controller: a pause made inside an event (background, screen off)
        // and cleared before the next frame leaves holdGame false on both sides, and the core must still run again.
        LaunchedEffect(holdGame, pcVer) { if (!holdGame && !pc.ended) { inputGate.set(false); runtime.resume() } }
        LaunchedEffect(blankPointer, mayBoost, landscape) {
            val pointer = blankPointer ?: return@LaunchedEffect
            if (!mayBoost) { endBlank(); return@LaunchedEffect }
            kotlinx.coroutines.delay(300L)
            if (blankPointer == pointer && !inputGate.get()) blankActive = true
        }
        LaunchedEffect(effectiveRate, speeds.config.muteSlow) {
            runtime.muteSlow = speeds.config.muteSlow
            runtime.speedPercent = effectiveRate
        }
        LaunchedEffect(rewindOn, state) {
            if (state == RuntimeState.Running || state == RuntimeState.Paused) session.setRewind(rewindOn, availableMemory(ctx))
        }
    }
    // P6 §8.3: registered before the handlers below, so it only gets a back nothing else took (menu open, leaving)
    val backGuard = rememberBackGuard(session, { if (leaving) "leaving" else if (resetPhase != null) "reset" else if (switchPhase != null) "switch" else null }, { panel != null }, { panel = null })
    BackHandler(enabled = !menuOpen) { if (backGuard.allowClose("open menu")) { android.util.Log.i("GA-back", "game -> menu"); panel = Panel.Menu } }
    // P6 (c05, p6c05c): this handler's enabled flag follows the next composition; a back right after an item closed the
    // list still reached it and was swallowed. It now reads the live state: list already closed -> the full menu.
    BackHandler(enabled = quickOpen) {
        if (quickOpen) { android.util.Log.i("GA-back", "quick list close"); quickOpen = false; quickSliding = false; quickSel = -1 }
        else if (panel == null) { android.util.Log.i("GA-back", "quick list already closed -> menu"); panel = Panel.Menu }
    }

    // ---- texts of events ------------------------------------------------------------------------------
    val slotLabels = (0 until SlotStore.COUNT).map { slotName(it) }
    val et = rememberEventTexts() // P6 §8.3: moved out, GameScreen is at the JVM method limit
    val tQmTitle = stringResource(R.string.qm_title); val tQmSlide = stringResource(R.string.qm_hint_slide); val tQmTap = stringResource(R.string.qm_hint_tap)
    val tQmLocked = stringResource(R.string.qm_locked_hint); val tQmPaused = stringResource(R.string.qm_paused)
    val gdTexts = GuardTexts(tQmLocked, stringResource(R.string.qm_unlocking), stringResource(R.string.qm_unlocked_hint), stringResource(R.string.qm_locked_tag))
    val tGdBlocked = stringResource(R.string.gd_blocked); val tGdUnlocked = stringResource(R.string.gd_unlocked)
    val apTexts = rememberPauseTexts()
    GameScreenPart { // REVIEW-GPQ-03: own method (ART compiles methods under 10,000 code units only)
        LaunchedEffect(pcResumedBy) { pcResumedBy?.let { if (apCfg.hints) hint = apTexts.resumed(it); pcResumedBy = null } }
        val tTimerWarn = stringResource(R.string.tm_hint_warn); val tRemind = stringResource(R.string.tm_hint_remind)
        // E3-E: a reading every second (real time, off the UI clock), plus one at every pause / resume (pcApply)
        LaunchedEffect(Unit) {
            while (true) {
                withContext(Dispatchers.Default) { kotlinx.coroutines.delay(1_000) }
                timersTick(pc.running && hasFrame)
            }
        }
        LaunchedEffect(timerEvent) {
            when (timerEvent) {
                TimerEvent.EXPIRED -> pcApply(pc.add(PauseReason.TIMER), PauseReason.TIMER)
                TimerEvent.WARN -> hint = tTimerWarn
                null -> Unit
            }
            timerEvent = null
        }
        LaunchedEffect(remindHits) { if (remindHits > 0) hint = tRemind.format(ptCfg.remindMinutes) }
    }
    // Only the timer's own reason is removed: the player's pause, the background or a lost controller stay (D-092).
    fun timerContinue() { playTimer.cancel(); pcApply(pc.timerDone(), PauseReason.TIMER) }
    /** "再计时 N 分钟": the duration this round really started with (not the page's current choice). */
    fun timerAgain() { playTimer.restart(android.os.SystemClock.elapsedRealtime(), false); pcApply(pc.timerDone(), PauseReason.TIMER) }
    val timerCtl = TimerControls(
        view = { playTimer },
        start = { m -> playTimer.start(m, android.os.SystemClock.elapsedRealtime(), false); hint = null },
        restart = { playTimer.restart(android.os.SystemClock.elapsedRealtime(), false) },
        cancel = { playTimer.cancel(); pcApply(pc.timerDone(), PauseReason.TIMER) },
        startMs = { ms -> playTimer.startMs(ms, android.os.SystemClock.elapsedRealtime(), pc.running && hasFrame) },
    )
    DisposableEffect(Unit) { TimerHub.current = timerCtl; onDispose { if (TimerHub.current === timerCtl) TimerHub.current = null } }
    val qaLabels = QuickAction.entries.associateWith { stringResource(quickLabel(it)) }
    val density = LocalDensity.current
    val tShot = stringResource(R.string.pm_shot_saved)
    val tMuted = stringResource(R.string.au_muted); val tUnmuted = stringResource(R.string.au_unmuted)
    val tResetDone = stringResource(R.string.rg_done); val tResetUnsupported = stringResource(R.string.rg_unsupported)
    val tShotFail = stringResource(R.string.pm_shot_failed)
    val tShotGrant = stringResource(R.string.pm_shot_needs_grant)
    val tNoSav = stringResource(R.string.sv_m_no_sav)
    val tExported = stringResource(R.string.sv_m_exported)
    val tExportFail = stringResource(R.string.sv_m_export_failed)
    val tExitRetry = stringResource(R.string.pm_exit_retry)
    val tSavFailing = stringResource(R.string.pm_sav_failing)
    val tSavFailingSpace = stringResource(R.string.pm_sav_failing_space)
    val tSavRecovered = stringResource(R.string.pm_sav_recovered)
    val tCheatSaved = stringResource(R.string.ch_saved_inactive)
    val tCheatSavedOff = stringResource(R.string.ch_saved_off)
    val tMainTop = stringResource(R.string.nds_h_main_top); val tMainBottom = stringResource(R.string.nds_h_main_bottom)
    val tShowBottom = stringResource(R.string.nds_h_show_bottom); val tShowTop = stringResource(R.string.nds_h_show_top)
    val tMic = stringResource(R.string.nds_h_mic); val tLidClosed = stringResource(R.string.nds_h_lid_closed); val tLidOpen = stringResource(R.string.nds_h_lid_open)
    val tNoFlush = stringResource(R.string.nds_h_no_flush)
    val tEnlarged = stringResource(R.string.nds_h_enlarged)
    fun ndsEnlarge(on: Boolean) {
        // The lower screen disappears for the time being: any touch on it is released first.
        releaseStylus(); enlarged = on
        if (on) hint = tEnlarged
    }
    fun ndsSwap(inSheet: Boolean) {
        // Swapping moves the screens under the finger: let go of the touch first (X-NDS-P5), keep the session.
        releaseStylus(); enlarged = false
        // E4-E: while the floating screen is hidden the key shows it again (the swap itself waits for the next tap)
        if (ndsConfig.kind == NdsLayoutKind.PIP && pipHidden) { pipHidden = false; return }
        val c = ndsConfig.copy(swapped = !ndsConfig.swapped)
        ndsConfig = c // Keep the current layout, including changes still being saved.
        saveNds { it[NdsScreens.swapKey(landscape, c.kind)] = c.swapped.toString() }
        val msg = when (c.kind) {
            NdsLayoutKind.BIG_SMALL -> if (c.swapped) tMainBottom else tMainTop
            NdsLayoutKind.SINGLE -> if (c.swapped) tShowBottom else tShowTop
            else -> null
        }
        if (msg != null) { if (inSheet) sheetHint = msg else hint = msg }
    }
    fun ndsPick(k: NdsLayoutKind) {
        releaseStylus(); enlarged = false; pipHidden = false
        ndsConfig = NdsScreens.load(data.prefs.all() + (NdsScreens.kindKey(landscape) to k.name), landscape)
        saveNds { it[NdsScreens.kindKey(landscape)] = k.name }
        if (k == NdsLayoutKind.SINGLE && !singleHintShown) ask = Ask.SingleHint
    }
    fun ndsMic() {
        runtime.micBlow = true
        hint = tMic
        // Real time, off the UI (a composition delay can follow a test clock): the blow lasts 1.5 s of wall time.
        scope.launch(Dispatchers.Default) { kotlinx.coroutines.delay(1500); runtime.micBlow = false }
    }
    fun ndsLid() {
        lidClosed = !lidClosed
        runtime.lidClosed = lidClosed
        sheetHint = if (lidClosed) tLidClosed else tLidOpen
    }
    // NDS_SPEC §9: a core without a forced-flush interface would risk the NDS save — refuse to run it.
    GameScreenPart { // REVIEW-GPQ-03: own method (ART compiles methods under 10,000 code units only)
        LaunchedEffect(state) {
            if (nds && state == RuntimeState.Running && CoreCapability.FORCE_FLUSH !in runtime.capabilities) { hint = tNoFlush; leaving = true; onExit() }
        }
        val problemTexts = xyz.goosegba.arc.core.gamedata.StateProblem.entries.associateWith { problemText(it) }
        val compatOf: @Composable (StateCompat) -> String = { compatText(it, title) }
        var compatMsg by remember { mutableStateOf<StateCompat?>(null) }
        // D-125 §十三 (M8-NOTE-01): a snapshot made under an older GBA save type is never loaded without asking
        var typePrompt by remember { mutableStateOf<SaveEvent.OldSaveType?>(null) }
        val typeNames = GbaSaveType.entries.associateWith { gbaTypeText(it) }
        val keptName = stringResource(R.string.st_kept_name)
        val tKeptSlot = stringResource(R.string.st_kept_slot)
        val tKeptFile = stringResource(R.string.st_kept_file)
        val tResumedOld = stringResource(R.string.st_resumed_old)
        val tLoadedOld = stringResource(R.string.st_loaded_old)
        val tSavKept = stringResource(R.string.st_loaded_sav_kept)
        val tKeepOldFailed = stringResource(R.string.st_keep_old_failed)
        LaunchedEffect(typePrompt != null) { pcApply(if (typePrompt != null) pc.openPage("saveType") else pc.closePage("saveType")) }
        typePrompt?.let { p ->
            val now = typeNames[p.now] ?: ""; val old = typeNames[p.old] ?: ""
            if (p.slot == -2) GaDialog(
                stringResource(R.string.st_old_resume_title), stringResource(R.string.st_old_resume_text, now, old),
                stringResource(R.string.st_old_resume_continue), { typePrompt = null; scope.launch { session.resolveHeldResume(true, keptName) } },
                // dismiss (also back / outside) = the safe answer: the player's new type, the continue point kept
                stringResource(R.string.st_old_resume_new), { typePrompt = null; scope.launch { session.resolveHeldResume(false, keptName) } },
            ) else GaDialog(
                stringResource(R.string.st_old_slot_title), stringResource(R.string.st_old_slot_text, now, old),
                stringResource(R.string.st_old_slot_load), {
                    typePrompt = null
                    scope.launch { if (session.loadSlot(p.slot, protect = qsCfg.protectBeforeLoad, allowOldType = true) is SaveEvent.Loaded) panel = null }
                },
                stringResource(R.string.st_old_slot_cancel), { typePrompt = null },
            )
        }
        compatMsg?.let { c -> val m = compatOf(c); LaunchedEffect(c) { if (panel != null) sheetHint = m else hint = m; compatMsg = null } }

        LaunchedEffect(event) {
            val e = event ?: return@LaunchedEffect
            session.consumeEvent()
            val text: String? = when (e) {
                is SaveEvent.Saved -> { toast = e.thumbnail to e.slot; null }
                is SaveEvent.Loaded -> { if (e.undoable) undoShown++ else undoShown = 0
                    val base = (if (e.fromPrevious) et.tLoadedPrev else et.tLoaded).format(slotLabels[e.slot])
                    val typed = if (e.oldType != null) base + " " + tLoadedOld.format(typeNames[e.oldType] ?: "") else base
                    if (e.savKept) "$typed $tSavKept" else typed }
                SaveEvent.LoadUndone -> { undoShown = 0; et.tUndone }
                is SaveEvent.ProtectFailed -> if (e.noSpace) et.tProtectFailSpace else et.tProtectFail
                is SaveEvent.SlotEmpty -> when { e.slot == 0 -> et.tEmpty; e.slot < 0 -> et.tNoUndo; else -> et.tSlotEmpty.format(slotLabels.getOrElse(e.slot) { "" }) }
                is SaveEvent.LoadFailed -> et.tLoadFailed.format(problemTexts[e.problem])
                is SaveEvent.Incompatible -> { compatMsg = e.compat; null }
                is SaveEvent.SaveFailed -> if (e.noSpace) et.tSaveFailSpace else et.tSaveFail
                is SaveEvent.SlotLocked -> et.tSaveLocked.format(slotLabels[e.slot])
                SaveEvent.Unsupported -> et.tUnsupported
                is SaveEvent.Rewound -> et.tRewound.format((e.millis + 500) / 1000)
                SaveEvent.RewindTooShort -> et.tRewindShort
                is SaveEvent.ResumeFailed -> et.tResume.format(problemTexts[e.problem] ?: "")
                is SaveEvent.StartBackupFailed -> et.tStartBackup
                is SaveEvent.ReserveFailed -> et.tReserve
                is SaveEvent.OldSaveType -> { typePrompt = e; null }
                is SaveEvent.KeptOldContinuePoint -> if (e.slot >= 0) tKeptSlot.format(e.slot) else tKeptFile
                is SaveEvent.ResumedOldType -> tResumedOld.format(typeNames[e.type] ?: "")
                SaveEvent.KeepOldFailed -> tKeepOldFailed
            }
            if (text != null) { if (panel != null) sheetHint = text else hint = text }
        }
        LaunchedEffect(savStatus) {
            when (savStatus) {
                SavWriteStatus.FAILING -> hint = tSavFailing
                SavWriteStatus.FAILING_NO_SPACE -> hint = tSavFailingSpace
                SavWriteStatus.RECOVERED -> { hint = tSavRecovered; session.acknowledgeSavStatus() }
                SavWriteStatus.OK -> Unit
            }
        }
    }

    val exportSav = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) scope.launch {
            val ok = session.flushSav() && withContext(Dispatchers.IO) {
                try {
                    val bytes = data.sav.read() ?: return@withContext false
                    val type = GbaSaveType.parse(data.prefs[PrefsStore.GBA_SAVE_TYPE])
                    val det = if (platform.filterGroup == Platform.GBA) detectGbaSaveType(ctx, launch.romSource) else GbaDetected.NONE
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(SavRules.exportBytes(bytes, platform, data.sav.reportedSize(), type, det)) } != null
                } catch (_: java.io.IOException) {
                    false
                } catch (_: SecurityException) {
                    false
                }
            }
            sheetHint = if (ok) tExported else tExportFail
        }
    }

    /** E3-B: loads [slot] with this game's protection setting; closes the menu after a load. */
    fun loadNow(slot: Int) { scope.launch { if (session.loadSlot(slot, protect = qsCfg.protectBeforeLoad) is SaveEvent.Loaded) panel = null } }
    /**
     * E3-B one quick save for every entry (quick menu, pause menu, controller): the configured slot through the normal
     * slot save (a locked slot is refused by the vault, the replaced save stays as the slot's previous copy).
     */
    fun quickSave() { val slot = qsCfg.save; scope.launch { val r = session.saveSlot(slot); android.util.Log.i("GA-quick", "quickSave slot=$slot result=${r::class.simpleName}") } }
    /**
     * E3-B one quick load for every entry: checks the slot first (empty / other game / core / version → message, no
     * question), then asks unless the player turned the confirmation off.
     */
    fun quickLoad() {
        val slot = qsCfg.load
        val confirm = qsCfg.confirmLoad
        scope.launch {
            val problem = session.checkLoad(slot)
            android.util.Log.i("GA-quick", "quickLoad slot=$slot confirm=$confirm problem=$problem")
            if (problem != null) return@launch
            if (confirm) ask = Ask.Load(slot) else loadNow(slot)
        }
    }

    /** Runs one reset (D-103 order, GameSession.resetGame); a second call while one runs is refused. */
    fun runReset() {
        if (leaving || switchPhase != null || !resetGate.begin()) { android.util.Log.i("GA-reset", "refused: already resetting or leaving"); return }
        // hold first, synchronously: nothing pressed reaches the core from now on (keys, locks, turbo, touch, stylus, pad)
        holdNow(); undoShown = 0; toast = null; hint = null
        panel = null; quickOpen = false; quickSliding = false; quickSel = -1 // the quick menu closed itself before running
        resetPhase = ResetPhase.RUNNING
        android.util.Log.i("GA-reset", "start")
        scope.launch(Dispatchers.Main.immediate) {
            val r = try { session.resetGame() } catch (e: Throwable) { ResetOutcome.FAILED }
            android.util.Log.i("GA-reset", "outcome $r")
            resetGate.end()
            when (r) {
                ResetOutcome.OK -> {
                    // D-104: the old public continue point may still be there (sync pending / failed / no grant): say so
                    if (session.continuePointSyncRisk()) { android.util.Log.i("GA-reset", "sync risk shown"); resetPhase = ResetPhase.SYNC_RISK }
                    else { resetPhase = null; hint = tResetDone }
                }
                ResetOutcome.UNSUPPORTED -> { resetPhase = null; hint = tResetUnsupported }
                ResetOutcome.SAV_FAILED -> resetPhase = ResetPhase.SAV_FAILED
                ResetOutcome.FAILED -> resetPhase = ResetPhase.FAILED
                ResetOutcome.UNKNOWN -> resetPhase = ResetPhase.UNKNOWN
            }
        }
    }

    /**
     * Reset Game (D-103): the single entry for the pause menu, the quick menu (ring and list) and a controller key. The
     * quick menu and the controller have passed the anti-mis-touch check before they get here; the full menu is never
     * locked (D-089 ③). Every entry then asks the same question unless the player turned it off; none skips it.
     */
    fun requestReset() {
        if (leaving || switchPhase != null || resetPhase != null || resetGate.running || ask != null) {
            android.util.Log.i("GA-reset", "refused (leaving=$leaving switch=$switchPhase phase=$resetPhase busy=${resetGate.running} ask=$ask)"); return
        }
        android.util.Log.i("GA-reset", "request confirm=$resetConfirm")
        if (resetConfirm) ask = Ask.Reset else runReset()
    }
    // E5-C: the single mute entry (quick menu, compact list, controller through the ring, pause menu): one global value
    // X-MOTION-05 quick item: D-pad ↔ glass ball (mixed goes back to the D-pad); a device without a tilt sensor says so
    val tMtOn = stringResource(R.string.mt_toggled_on); val tMtOff = stringResource(R.string.mt_toggled_off); val tMtNone = stringResource(R.string.mt_unsupported)
    var motionAutoCal by remember { mutableStateOf(false) }
    fun motionToggle() {
        if (TiltSource.get(ctx).kind == TiltSource.Kind.NONE) { hint = tMtNone; return }
        val c = motionCtl.config
        val next = if (c.mode == xyz.goosegba.arc.core.model.MotionMode.DPAD) xyz.goosegba.arc.core.model.MotionMode.GLASS else xyz.goosegba.arc.core.model.MotionMode.DPAD
        scope.launch { settings.setText(xyz.goosegba.arc.core.model.MotionConfig.KEY, c.copy(mode = next).toJson()) }
        hint = if (next == xyz.goosegba.arc.core.model.MotionMode.DPAD) tMtOff else tMtOn
        // first time on: the calibration page opens and starts measuring the comfortable pose
        if (next != xyz.goosegba.arc.core.model.MotionMode.DPAD && !c.calibrated) { motionAutoCal = true; panel = Panel.Motion }
        android.util.Log.i("GA-motion", "toggle -> $next")
    }
    fun toggleMute(inMenu: Boolean = false) {
        val now = !audioMuted
        gameAudio.muted = now // heard at once; the stored value follows
        scope.launch { settings.setBool(SettingKeys.muted, now) }
        android.util.Log.i("GA-audio", "mute=$now")
        val msg = if (now) tMuted else tUnmuted
        if (inMenu) sheetHint = msg else hint = msg
    }
    fun act(a: PauseAction) {
        if (leaving) return
        when (a) {
            // E3-D: "继续游戏" is the player's explicit continue (clears a manual wait; refused while a system reason holds)
            PauseAction.Resume -> { pcApply(pc.playerContinue(), PauseReason.PLAYER); panel = null }
            PauseAction.QuickSave -> quickSave()
            PauseAction.QuickLoad -> quickLoad()
            PauseAction.Screenshot -> scope.launch {
                sheetHint = when (val r = saveScreenshot(runtime.frame(), data.contentId, title, platform, if (shotFiltered) dispSaved.filter else DisplayFilter.RAW, dispSaved.strength, runtime.screens, if (shotFiltered) dispSaved.adj else ColorAdjust(), if (shotFiltered) savedEffect else null)) {
                    is MediaResult.Saved -> tShot.format(r.shown)
                    is MediaResult.Failed -> if (r.needsGrant) tShotGrant else tShotFail
                }
            }
            is PauseAction.SaveSlot -> if (slots.getOrNull(a.slot)?.state != null || slots.firstOrNull { it.slot == a.slot }?.state != null) ask = Ask.Overwrite(a.slot) else scope.launch { session.saveSlot(a.slot) }
            is PauseAction.LoadSlot -> ask = Ask.Load(a.slot)
            PauseAction.Studio -> panel = Panel.Studio
            PauseAction.Translate -> panel = Panel.Translate
            PauseAction.Motion -> panel = Panel.Motion
            PauseAction.Guard -> panel = Panel.Guard(Panel.Menu)
            PauseAction.Notes -> panel = Panel.Notes
            PauseAction.Feedback -> panel = Panel.Feedback
            PauseAction.Cheats -> panel = Panel.Cheats
            PauseAction.Filters -> panel = Panel.Filters
            PauseAction.Layout -> if (editLayoutInGame(platform)) {
                panel = null
                keyEditing = true
            } else scope.launch {
                if (!session.flushSav()) { sheetHint = tExitRetry; return@launch }
                session.writeResume(); panel = null
                // Navigate on the main thread whatever dispatcher resumed us (lifecycle-safe, as in InsertAnimation).
                withContext(Dispatchers.Main.immediate) { onEditLayout(family) }
            }
            PauseAction.Settings -> panel = Panel.Settings
            PauseAction.LayoutPresets -> panel = Panel.LayoutPresets
            PauseAction.MemorySearch -> panel = Panel.MemSearch
            PauseAction.SaveManager -> panel = Panel.Saves
            PauseAction.ExportSav -> scope.launch {
                if (!session.flushSav()) sheetHint = tExitRetry
                else if (withContext(Dispatchers.IO) { data.sav.exists() }) exportSav.launch("$title.sav") else sheetHint = tNoSav
            }
            PauseAction.GbaSaveType -> panel = Panel.GbaType
            PauseAction.NdsLayout -> panel = Panel.NdsLayout
            PauseAction.NdsSwap -> ndsSwap(inSheet = true)
            PauseAction.NdsAdjust -> { panel = null; enlarged = false; adjustEntry = ndsConfig.custom }
            PauseAction.NdsMic -> { panel = null; ndsMic() }
            PauseAction.DeviceMic -> microphone?.toggle?.invoke()
            PauseAction.NdsLid -> ndsLid()
            PauseAction.Reset -> requestReset()
            PauseAction.Mute -> toggleMute(inMenu = true)
            PauseAction.Exit -> {
                if (resetGate.running) return
                // EXIT is terminal. Hold temporarily until the save succeeds, so a full disk
                // cannot silently throw away the pending SAV or prevent returning to play.
                savingExit = true
                leaving = true
                holdNow()
                scope.launch {
                    val terminal = session.coreStateUnknown || runtime.state.value is RuntimeState.Failed
                    val canLeave = terminal || session.saveAndLeave()
                    withContext(Dispatchers.Main.immediate) {
                        savingExit = false
                        if (canLeave || runtime.state.value is RuntimeState.Failed) onExit() else {
                            leaving = false
                            val message = if (session.savStatus.value == SavWriteStatus.FAILING_NO_SPACE) tSavFailingSpace else tExitRetry
                            if (panel != null) sheetHint = message else hint = message
                            if (!holdGame && pc.running && !pc.ended) { inputGate.set(false); runtime.resume() }
                        }
                    }
                }
            }
        }
    }

    // ---- E3-C the single anti-mis-touch check: every shortcut entry asks here right before running -------------
    fun guardAllows(a: QuickAction, src: GuardSource, toFast: Boolean = true): Boolean {
        val ok = if (a == QuickAction.SPEED) guard.allowsSpeed(toFast) else guard.allows(a)
        if (!ok) {
            android.util.Log.i("GA-guard", "refused ${a.id} from $src")
            if (!quickOpen) hint = tGdBlocked.format(qaLabels[a] ?: a.id)
        }
        return ok
    }
    fun guardUnlock(a: QuickAction, src: GuardSource) {
        if (!guard.config.isLocked(a)) return
        guard.unlock(a); gdVer++
        android.util.Log.i("GA-guard", "unlocked ${a.id} by $src (this session)")
        if (vibes.func > 0) qVib?.buzz(vibes.func)
    }

    // ---- E3-A quick menu -----------------------------------------------------------------------------------
    fun quickAvailable(a: QuickAction): Boolean = when (a) {
        QuickAction.QUICK_SAVE, QuickAction.QUICK_LOAD, QuickAction.REWIND -> CoreCapability.SAVESTATE in runtime.capabilities
        QuickAction.MUTE -> gameAudio.stats().state != AudioState.UNAVAILABLE // E5-C: offered while an output can play
        QuickAction.NOTES -> tools.notes != null && launch.contentId != null
        QuickAction.DEX -> tools.dex != null
        QuickAction.SWITCH -> tools.switcher != null && tools.onSwitch != null && launch.contentId != null
        QuickAction.RANDOM -> tools.random != null && tools.onSwitch != null && launch.contentId != null
        else -> a.ready
    }
    fun closeQuick() { quickOpen = false; quickSliding = false; quickSel = -1; gpUnlockJob?.cancel(); gpUnlock.cancel(); gpUnlockDraw = UnlockState() }
    fun openQuick(sliding: Boolean) {
        if (panel != null || adjusting || keyEditing || leaving || quickOpen || ask != null || lockPicking || switchPhase != null || resetPhase != null) return
        quickItems = qmCfg.shown(::quickAvailable)
        quickSel = -1
        quickSlide = SlideSelector(quickItems.size); quickListSlide = ListSlideSelector(quickItems.size); gpQuickSel.value = SlideSelector(quickItems.size)
        quickSliding = sliding && qmCfg.touch == RingTouch.SLIDE
        quickOrigin = menuLast
        pcApply(pc.playerContinue(), PauseReason.PLAYER)
        quickOpen = true
        if (vibes.func > 0) qVib?.buzz(vibes.func)
        android.util.Log.i("GA-quick", "open items=" + quickItems.joinToString(",") { it.id } + " sliding=$quickSliding style=${qmCfg.style} pos=${qmCfg.position} count=${qmCfg.count}")
    }
    fun runQuick(i: Int, src: GuardSource = if (qmCfg.style == RingStyle.LIST) GuardSource.LIST else GuardSource.RING) {
        val a = quickItems.getOrNull(i) ?: return
        // E3-C: a locked item never runs, whatever the entry (tap, slide release, controller); the menu stays open on it
        // with "已锁定 · 长按解除". Turning the speed back to normal is always allowed.
        if (!guardAllows(a, src, toFast = a != QuickAction.SPEED || selectedSpeed == 100 && !speeds.manual)) { quickSliding = false; quickSel = i; return }
        android.util.Log.i("GA-quick", "run ${a.id}")
        closeQuick()
        when (a) {
            QuickAction.QUICK_SAVE -> quickSave()
            QuickAction.QUICK_LOAD -> quickLoad() // checked, then confirmed by default (no accidental load)
            QuickAction.SCREENSHOT -> scope.launch {
                hint = when (val r = saveScreenshot(runtime.frame(), data.contentId, title, platform, if (shotFiltered) dispSaved.filter else DisplayFilter.RAW, dispSaved.strength, runtime.screens, if (shotFiltered) dispSaved.adj else ColorAdjust(), if (shotFiltered) savedEffect else null)) {
                    is MediaResult.Saved -> tShot.format(r.shown)
                    is MediaResult.Failed -> if (r.needsGrant) tShotGrant else tShotFail
                }
            }
            QuickAction.REWIND -> if (!rewindOn) ask = Ask.EnableRewind else scope.launch { session.rewind(rewindSeconds) }
            QuickAction.SPEED -> speeds.select(if (selectedSpeed != 100 || speeds.manual) 100 else holdRateNow.coerceIn(2, 16) * 100)
            QuickAction.FILTERS -> panel = Panel.Filters
            QuickAction.LAYOUT -> act(PauseAction.Layout)
            QuickAction.NOTES -> panel = Panel.Notes
            QuickAction.DEX -> panel = Panel.Dex
            QuickAction.PAUSE -> pcApply(pc.playerPause(), PauseReason.PLAYER)
            // the picker always starts empty: a released lock never comes back by itself
            QuickAction.KEY_LOCK -> { lockPick.releaseAll(); lockPickVer++; lockPicking = true; android.util.Log.i("GA-lock", "picker open") }
            QuickAction.FULL_MENU -> panel = Panel.Menu
            QuickAction.LIBRARY -> act(PauseAction.Exit)
            QuickAction.SWITCH -> panel = Panel.Switch
            QuickAction.RANDOM -> panel = Panel.Random
            QuickAction.MUTE -> toggleMute()
            QuickAction.RESET -> requestReset()
            QuickAction.RECORD -> rec.toggle()
            QuickAction.TILT -> motionToggle()
            QuickAction.RECALIBRATE -> { motionAutoCal = true; panel = Panel.Motion }
        }
    }

    // ---- E3-I switch: one at a time; the new game only after this session has fully ended -------------------------
    fun runSwitch() {
        // every phase and screen state is changed on the main thread, whatever thread the save or release resumed on
        scope.launch(Dispatchers.Main.immediate) {
            val end = switcher.run(object : SwitchSteps {
                override fun releaseInput() { holdNow(); undoShown = 0; toast = null; hint = null }
                override suspend fun save(): SwitchSave = session.saveForSwitch()
                // only after a successful save: a failed switch keeps play time, the timed pause and temporary unlocks
                override fun endPlay() { play?.end(); play = null; playTimer.cancel(); timerEvent = null; guard.resetSession(); gdVer++ }
                override suspend fun release(): Boolean {
                    leaving = true; switchClosed.set(true)
                    return GameSessions.finishNow(runtime, session)
                }
            }) { p -> switchPhase = p; android.util.Log.i("GA-switch", "phase ${p.name}" + if (p == SwitchPhase.SAVE_FAILED) " ${switcher.saveResult}" else "") }
            android.util.Log.i("GA-switch", "${launch.contentId} -> ${switchTarget?.id}: ${end.name}")
        }
    }
    fun beginSwitch(t: GameSwitchTarget) {
        if (leaving || t.id == launch.contentId || tools.onSwitch == null || !switcher.begin()) {
            android.util.Log.i("GA-switch", "refused ${t.id} (leaving=$leaving busy=${switcher.busy})"); return
        }
        panel = null; closeQuick()
        switchTarget = t; switchPhase = SwitchPhase.SAVING
        android.util.Log.i("GA-switch", "begin ${launch.contentId} -> ${t.id}")
        runSwitch()
    }
    fun retrySwitch() { if (switchPhase == SwitchPhase.SAVE_FAILED) { switchPhase = SwitchPhase.SAVING; runSwitch() } }
    fun cancelSwitch() { if (switcher.cancel()) { switchPhase = null; switchTarget = null; android.util.Log.i("GA-switch", "cancelled") } }
    fun quickSlideTo(x: Float, y: Float) {
        val d = density.density
        val dx = (x - quickOrigin.x) / d; val dy = (y - quickOrigin.y) / d
        val sel = if (qmCfg.style == RingStyle.RING) quickSlide.move(dx, dy)
            else quickListSlide.move(dy)
        if (sel != quickSel) { quickSel = sel; if (sel >= 0 && vibes.func > 0) qVib?.buzz(vibes.func) }
    }
    /**
     * The menu key / NDS menu chip (X-PLAY-01, D-088): released before 200 ms = full menu; held 200 ms = quick menu.
     * [t] is the input event's own monotonic time; the 200 ms timer runs on the UI clock (real time on a device).
     */
    fun menuGesture(phase: Int, x: Float, y: Float, t: Long) {
        when (phase) {
            0 -> {
                menuLast = androidx.compose.ui.geometry.Offset(x, y)
                menuPress.down(t)
                menuTimer?.cancel()
                menuTimer = scope.launch { kotlinx.coroutines.delay(MenuKeyPress.LONG_MS); if (menuPress.timerFired() == MenuKeyPress.Result.QUICK_MENU) openQuick(sliding = true) }
            }
            1 -> { menuLast = androidx.compose.ui.geometry.Offset(x, y); if (quickOpen && quickSliding) quickSlideTo(x, y) }
            2 -> {
                menuTimer?.cancel()
                when (menuPress.up(t)) {
                    MenuKeyPress.Result.FULL_MENU -> if (!quickOpen) panel = Panel.Menu
                    MenuKeyPress.Result.QUICK_MENU -> openQuick(sliding = false)
                    MenuKeyPress.Result.RELEASE_AFTER_QUICK -> if (quickOpen && quickSliding) {
                        // hold & slide ends: run the selected function once; released in the centre = stay open for taps
                        quickSliding = false
                        val s = quickSel
                        if (s >= 0) runQuick(s) else quickSel = -1
                    }
                    else -> Unit
                }
            }
            else -> { // cancelled by the system: nothing runs
                menuTimer?.cancel(); menuPress.cancel()
                if (quickOpen) { quickSliding = false; quickSel = -1 }
            }
        }
    }

    val showLiveControls = hasFrame && !holdGame && !leaving && !lidClosed && state == RuntimeState.Running
    Box(Modifier.fillMaxSize().background(Color.Black).onSizeChanged { viewPx = it }.onGloballyPositioned { pfAt("stage", it.boundsInRoot()) }.testTag("gameScreen")) {
      GameScreenPart { // REVIEW-GPQ-03: own method (ART compiles methods under 10,000 code units only)
          if (nds) {
            // NDS: no machine body; two screens in sunken wells on the plain background (S08-01…S08-09).
            BoxWithConstraints(Modifier.fillMaxSize().background(NdsBackground).testTag("ndsStage")) {
                skinLayer?.invoke() // STUDIO: the skin material under everything else (same layer rule as the machine body)
                BackgroundLayer(customBg) // layer 1 (editor phase 3); the preset body, screens and keys stay above it
                studioLook.decor?.invoke() // STUDIO-2 body stickers (the NDS screens are drawn above them)
                val d = LocalDensity.current.density
                val wpx = constraints.maxWidth.toFloat(); val hpx = constraints.maxHeight.toFloat()
                // The game is drawn under a notch / punch hole (full screen): presets keep clear of the cutout band.
                val cutout = WindowInsets.displayCutout
                val density = LocalDensity.current
                val cutTop = cutout.getTop(density).toFloat(); val cutBottom = cutout.getBottom(density).toFloat()
                val layoutDir = LocalLayoutDirection.current
                val cutLeft = cutout.getLeft(density, layoutDir).toFloat(); val cutRight = cutout.getRight(density, layoutDir).toFloat()
                val geo = remember(ndsConfig, wpx, hpx, d, landscape, cutTop, cutBottom) {
                    if (!landscape && NdsPortraitPresets.isPreset(ndsConfig.kind)) NdsPortraitPresets.geometry(ndsConfig.kind, ndsConfig.swapped, wpx, hpx, d, cutTop, cutBottom) else null
                }
                val showEnlarged = enlarged && geo != null && !adjusting && !keyEditing
                // E4-A: integer scaling refits each screen inside its layout rectangle; drawing and the lower-screen touch
                // mapping both use these rectangles. While the screens are being adjusted the layout rectangles are shown.
                // onSizeChanged supplies the pad's previous size during a split-window resize.
                // Both LCDs and the digitizer must use this layout pass's constraints immediately.
                val layoutRects = remember(ndsConfig, wpx, hpx, d, landscape, showEnlarged, cutTop, cutBottom, cutLeft, cutRight) {
                    NdsScreens.rects(ndsConfig, wpx, hpx, d, landscape, cutTop, cutBottom, cutLeft, cutRight).let { if (showEnlarged) NdsPortraitPresets.enlargedTop(it, wpx) else it }
                }
                val shown = remember(layoutRects, ndsConfig, adjusting, pipHidden) {
                    if (ndsConfig.kind == NdsLayoutKind.PIP && pipHidden && !adjusting) layoutRects + (NdsScreens.pipSub(ndsConfig) to null) else layoutRects
                }
                val rects = remember(shown, dispConfig, adjusting) {
                    if (adjusting) shown else DisplayFit.ndsRects(shown, dispConfig.scale, dispConfig.maxMultiple)
                }
                SideEffect { scaleAreas = ScaleAreas.nds(shown) }
                // Cancel the old stroke at the same layout change as the LCDs.
                // A later cancellation could otherwise discard the first new tap.
                val surface = remember(ndsConfig, rects) { ndsConfig to rects }
                DisposableEffect(runtime, rects, landscape) { onDispose { releaseStylus() } }
                SideEffect { ndsSurface = surface; preset = geo }
                if (ambient.on) {
                    val rim = 3f * d
                    // E4-E: in PIP only the main picture shapes the ambient background; the floating screen lies over the
                    // main picture, so a glow along its border would show as a spot over the game
                    val amb = if (ndsConfig.kind == NdsLayoutKind.PIP) rects + (NdsScreens.pipSub(ndsConfig) to null) else rects
                    AmbientLayer(
                        runtime, 2, ambient,
                        listOf(amb[NdsScreen.TOP]?.let { android.graphics.RectF(it.left, it.top, it.right, it.bottom) }, amb[NdsScreen.BOTTOM]?.let { android.graphics.RectF(it.left, it.top, it.right, it.bottom) }),
                        listOf(amb[NdsScreen.TOP]?.let { android.graphics.RectF(it.left - rim, it.top - rim, it.right + rim, it.bottom + rim) }, amb[NdsScreen.BOTTOM]?.let { android.graphics.RectF(it.left - rim, it.top - rim, it.right + rim, it.bottom + rim) }),
                        periodFactor = powerMode.ambientPeriodFactor,
                    )
                }
                geo?.let { NdsPresetBody(it, ndsConfig.kind, showLayoutName = !showEnlarged) }
                // Screen rectangles in window pixels, for the evidence scripts (tools/capture_nds_ui.sh); one line per change.
                LaunchedEffect(rects) { android.util.Log.i("GA-nds", "rects ${ndsConfig.kind} swapped=${ndsConfig.swapped}" + (if (showEnlarged) " enlarged" else "") + " " + rects.entries.joinToString(" ") { (k, r) -> "$k=" + (r?.let { "${it.left.toInt()},${it.top.toInt()},${it.right.toInt()},${it.bottom.toInt()}" } ?: "-") }) }
                AndroidView(
                    factory = { c -> DualScreenView(c, runtime) },
                    update = { v ->
                        v.drawFrames = hasFrame && !adjusting
                        val subA = if (ndsConfig.kind == NdsLayoutKind.PIP) pipAlpha / 100f else 1f
                        val sub = if (ndsConfig.kind == NdsLayoutKind.PIP) NdsScreens.pipSub(ndsConfig) else null
                        v.setScreens(rects[NdsScreen.TOP], rects[NdsScreen.BOTTOM], NdsScreens.drawOrder(ndsConfig),
                            if (sub == NdsScreen.TOP) subA else 1f, if (sub == NdsScreen.BOTTOM) subA else 1f, floating = sub)
                        v.setFilter(dispConfig.filter, dispConfig.strength, dispConfig.adj, currentEffect)
                    },
                    modifier = Modifier.fillMaxSize().graphicsLayer().testTag("ndsScreens"), // own layer: per-frame invalidation stays here
                    onRelease = { it.detach() },
                )
                if (showLiveControls) LiveTranslationLayer(runtime, settings, liveTranslation, rects)
                if (!hasFrame && !adjusting) {
                    // Dual boot screen until the first core frame: brand boot on the top screen, dark bottom screen.
                    rects[NdsScreen.TOP]?.let { r -> BootScreen(platform, Modifier.offset { IntOffset(r.left.roundToInt(), r.top.roundToInt()) }.size(with(LocalDensity.current) { r.width.toDp() }, with(LocalDensity.current) { r.height.toDp() }).testTag("ndsBoot")) }
                }
                // "显示触点" (stylus settings): a small ring where the finger is on the lower screen.
                if (stylusDot) runtime.touch.tip.collectAsState().value?.let {
                    StylusDot(androidx.compose.ui.geometry.Offset(it.x, it.y))
                }
                if (ndsConfig.kind == NdsLayoutKind.SINGLE && !adjusting) {
                    (rects[NdsScreen.TOP] ?: rects[NdsScreen.BOTTOM])?.let { r -> NdsSingleTag(r, bottomShown = rects[NdsScreen.TOP] == null) }
                }
                if (realCore == null) Text(
                    // Two lines as written in the string: the whole notice must stay readable (it is the MockCore label).
                    stringResource(R.string.game_banner), fontSize = 10.sp, lineHeight = 13.sp, color = GaColors.Accent, textAlign = TextAlign.Center, maxLines = 2,
                    // Clear of every NDS key: landscape at the top centre, portrait just under the screens.
                    // Presets: at the bottom edge, under every key.
                    modifier = (if (geo != null) Modifier.align(Alignment.TopCenter).padding(top = with(LocalDensity.current) { (geo.banner.y - 15f * d).coerceAtLeast(0f).toDp() })
                        // D-133: landscape at the top centre — the band under the screens now holds SELECT / START / ⇅ / ☰ / the dial
                        else if (landscape) Modifier.align(Alignment.TopCenter).padding(top = 4.dp)
                        else Modifier.align(Alignment.TopCenter).padding(top = with(LocalDensity.current) { (hpx * 0.612f).toDp() }))
                        .widthIn(max = 240.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xCC000000)).padding(horizontal = 6.dp, vertical = 3.dp)
                        .onGloballyPositioned { pfAt("banner", it.boundsInRoot()) }.testTag("mockBanner"),
                )
                (state as? RuntimeState.Failed)?.let {
                    FailedNote(it.code, Modifier.align(Alignment.Center))
                }
            }
          } else {
            Machine(
                platform, landscape, Modifier.fillMaxSize(), screen = layout.screen, background = customBg,
                ambient = if (ambient.on) { g ->
                    AmbientLayer(runtime, 1, ambient, listOf(android.graphics.RectF(g.screen.left, g.screen.top, g.screen.right, g.screen.bottom)), listOf(android.graphics.RectF(g.module.left, g.module.top, g.module.right, g.module.bottom)), periodFactor = powerMode.ambientPeriodFactor)
                } else null,
                ambientReplacesBody = ambient.mode != AmbientMode.GLOW,
                skin = skinLayer,
                decor = studioLook.decor,
            ) {
                if (!hasFrame) {
                    // The boot screen stays until the first core frame: no black gap (ANIMATION_REFERENCE §3.1 ⑦).
                    BootScreen(platform)
                } else {
                    // Core frames are drawn by a plain View invalidated straight from the core thread.
                    AndroidView(
                        factory = { c -> FrameView(c, runtime) },
                        update = { v -> v.scaleMode = dispConfig.scale; v.maxMultiple = dispConfig.maxMultiple; v.setFilter(dispConfig.filter, dispConfig.strength, dispConfig.adj, currentEffect) },
                        modifier = Modifier.fillMaxSize().onSizeChanged { sz ->
                            runtime.frame()?.let { b -> scaleAreas = ScaleAreas(listOf(null to ScreenRect(0f, 0f, sz.width.toFloat(), sz.height.toFloat())), b.width, b.height) }
                        }.onGloballyPositioned { pfAt("screen", it.boundsInRoot()) }.graphicsLayer().testTag("gameFrame"), // own layer: per-frame invalidation stays here
                        onRelease = { it.detach() },
                    )
                    if (showLiveControls) LiveTranslationLayer(runtime, settings, liveTranslation)
                }
                // Permanent label (top-right, clear of the fast-forward dial) while MockCore runs: MockCore is not an
                // emulator. A real core (Core Phase 2) runs the actual game, so the label is not shown.
                if (realCore == null) Text(
                    stringResource(R.string.game_banner), fontSize = 10.sp, lineHeight = 13.sp, color = GaColors.Accent, textAlign = TextAlign.End,
                    modifier = Modifier.align(Alignment.TopEnd).padding(top = 48.dp, end = 6.dp).widthIn(max = 150.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xCC000000)).padding(horizontal = 6.dp, vertical = 3.dp)
                        .onGloballyPositioned { pfAt("banner", it.boundsInRoot()) }.testTag("mockBanner"),
                )
                (state as? RuntimeState.Failed)?.let {
                    FailedNote(it.code, Modifier.align(Alignment.Center))
                }
            }
          }
      }
        val swapText = ndsSwapName(NdsScreens.swapLabel(ndsConfig, pipHidden))
        val presetNow = if (nds) preset else null
        // Each preset has its own saved keys (X-NDS-P7) on top of its default places for this view.
        val presetDefaults = remember(presetNow?.keys) { presetNow?.let { PadLayout(it.keys) } }
        val presetKeys by remember(ndsConfig.kind, presetDefaults) {
            presetDefaults?.let { layouts.presetLayout(ndsConfig.kind, it) } ?: kotlinx.coroutines.flow.flowOf(null)
        }.collectAsState(initial = presetDefaults)
        val presetVariant = rememberActiveVariant(settings, family, landscape, if (presetNow != null) ndsConfig.kind else null)
        val padLayout = presetDefaults?.let { d ->
            rememberVariantLayout(layouts, family, landscape, presetVariant, presetKeys ?: d, padCanvas, ndsConfig.kind, presetNow, ndsRects.values.filterNotNull())
        } ?: layout
        SideEffect { PadTestHook.shown = padLayout } // D-133: instrumented tests press the keys where they are drawn
        DisposableEffect(Unit) { onDispose { PadTestHook.shown = null } }
        val showEnlargedNow = enlarged && presetNow != null
        // E3-G: the keys of this layout as lock targets; any change of the layout (rotation, variant, preset) releases them.
        val lockRefs = remember(padLayout, family) {
            padLayout.keys.keys.filter { !(family.twoButton && (it == PadKey.L || it == PadKey.R)) && !(family != LayoutFamily.NDS && (it == PadKey.X || it == PadKey.Y || it == PadKey.SWAP)) }
                .map { KeySlotRef(it.name, it, null) } + padLayout.custom.map { KeySlotRef(it.id, null, it) }
        }
        LaunchedEffect(padLayout, landscape) { releaseLocks("layout"); if (lockPicking) { lockPick.releaseAll(); lockPickVer++ } }
        val padHidden = (if (platform == Platform.FC && !session.canSaveStates || nds && !rewindOn) setOf(PadKey.REWIND) else emptySet()) + (if (presetNow != null) setOf(PadKey.MENU) else emptySet()) +
            (if (showEnlargedNow) setOf(PadKey.SWAP) else emptySet())
        val targetSize = androidx.compose.ui.platform.LocalViewConfiguration.current.minimumTouchTargetSize
        val chipDensity = LocalDensity.current.density
        val chips = remember(presetNow, showEnlargedNow, viewPx, chipDensity, targetSize, ndsRects, padLayout, padHidden) {
            if (presetNow == null || viewPx.width == 0 || viewPx.height == 0) emptyList() else {
                val keys = resolveSlots(padLayout, family, landscape, viewPx.width.toFloat(), viewPx.height.toFloat(),
                    chipDensity, 1f, padHidden, ndsRects.values.filterNotNull())
                fitNdsChips(presetNow, showEnlargedNow, ndsRects[NdsScreen.BOTTOM], keys, viewPx.width, viewPx.height,
                    chipDensity, maxOf(48f, targetSize.width.value, targetSize.height.value) * chipDensity)
            }
        }
        GameScreenPart { // REVIEW-GPQ-03: own method (ART compiles methods under 10,000 code units only)
            VirtualPad(
                layout = padLayout, family = family, platform = platform, landscape = landscape,
                buttonAnimations = buttonAnimations && !reduceButtons,
                opacity = opacity / 100f, diagonal = diagonal, vibrate = vibes.game, vibrateFunc = vibes.func,
                speedIndex = speedIndex, showHitZones = showZones, enabled = padFocused && !menuOpen && !adjusting && !keyEditing && !pcHeld,
                hiddenKeys = padHidden,
                menuCapture = quickOpen || playerPaused,
                crossDpad = presetNow != null && (padLayout.cross ?: presetNow.crossDpad),
                skin = padSkin,
                glass = glassView,
                keyStickers = studioLook.keyStickers,
                dpadTouch = motionCtl.configState.value.mode != xyz.goosegba.arc.core.model.MotionMode.GLASS,
                screens = if (nds) ndsRects.values.filterNotNull() else emptyList(),
                swapLabel = swapText,
                lockedKeys = setOfNotNull(PadKey.REWIND.takeIf { gdLocked(QuickAction.REWIND) }, PadKey.FF.takeIf { gdLocked(QuickAction.SPEED) }),
                ffMax = if (gdLocked(QuickAction.SPEED)) speedIndex else FF_STOPS.size - 1,
                locks = lockVer.let { keyLocks.locked.toSet() },
                live = !holdGame,
                lockPick = if (lockPicking) lockPickVer.let { lockPick.locked.toSet() } else null,
                events = PadEvents(
                    onButtons = { b -> padBits = if (inputGate.get() || !padFocused) 0 else b; submitButtons() },
                    onTurbo = { t -> runtime.setTurbo(if (inputGate.get() || !padFocused) 0 else t); if (idOn.value) live.core = runtime.requestedButtons },
                    onMenu = { panel = Panel.Menu },
                    onMenuGesture = { p, x, y, t -> menuGesture(p, x, y, t) },
                    onRewind = { if (guardAllows(QuickAction.REWIND, GuardSource.PAD_KEY)) { if (!rewindOn) ask = Ask.EnableRewind else scope.launch { session.rewind(rewindSeconds) } } },
                    onSpeed = { i -> if (i <= speedIndex || guardAllows(QuickAction.SPEED, GuardSource.FF_SWITCH)) speeds.select(FF_STOPS[i] * 100) },
                    onLocked = { k -> if (k == PadKey.FF) guardAllows(QuickAction.SPEED, GuardSource.FF_SWITCH) },
                    onSwap = { ndsSwap(inSheet = false) },
                    // E3-G: a new touch on a locked key releases it (the finger then holds it until it lifts)
                    onLockTouched = { id ->
                        val changed = if (id == "DPAD") KeyLocks.DIRS.keys.map { keyLocks.unlock(it) }.any { it } else keyLocks.unlock(id)
                        if (changed) { lockVer++; android.util.Log.i("GA-lock", "released $id by touch") }
                    },
                    onLockPick = { id -> lockPick.toggle(id); lockPickVer++; android.util.Log.i("GA-lock", "pick " + lockPick.locked.joinToString(",")) },
                    onTouchState = if (idConfig.enabled) ({ f, d -> live.fingers = f; live.dirs = d }) else null,
                    // F-NDS-04: a finger that lands on no key inside the visible lower screen becomes the stylus;
                    // it keeps control when it slides off the screen (coordinates clamp to the edge).
                    // "触控笔设置": with "沿边缘继续" off, sliding off the lower screen lets go instead.
                    preferStylus = { pos, keys ->
                        val (ndsNow, rectsNow) = ndsSurface
                        nds && NdsScreens.screenAt(ndsNow, rectsNow, pos.x, pos.y) == NdsScreen.BOTTOM &&
                            preferLowerTouch(keys, pos, touchFirst,
                                motionCtl.configState.value.mode != xyz.goosegba.arc.core.model.MotionMode.GLASS, landscape)
                    },
                    onFreePointer = { id, x, y, phase, tool ->
                        val (ndsNow, rectsNow) = ndsSurface
                        val lowerScreen = phase == 0 && nds && NdsScreens.screenAt(ndsNow, rectsNow, x, y) == NdsScreen.BOTTOM
                        if (phase == 0 && padFocused && !lowerScreen && holdEnabled && !holdGame && !inputGate.get() &&
                            !gdLocked(QuickAction.SPEED) && blank.begin(id, x, y)) blankPointer = id
                        if (blank.release(id, x, y, phase.coerceAtMost(2), holdSlop)) endBlank()
                        if (nds && padFocused && !inputGate.get() && (runtime.info == null || CoreCapability.TOUCH in runtime.capabilities)) {
                            runtime.touch.dispatch(id, phase, x, y, ndsNow, rectsNow, stylusEdge, ndsDragSlop(tool, holdSlop))
                        }
                    },
                ).apply {
                    if (nds) inputEpoch = padEpoch
                    if (nds || platform == Platform.FC) onCancelInput = ::cancelNdsPad
                },
            )
        }
        GameScreenPart { // REVIEW-GPQ-03: own method (ART compiles methods under 10,000 code units only)
            // Preset pills (☰ 菜单, ▱ 屏幕布局, …) above the pad so their touches never reach it.
            if (presetNow != null && !adjusting && !keyEditing) {
                NdsPresetChips(
                    chips,
                    onMenu = { panel = Panel.Menu }, onLayout = { panel = Panel.NdsLayout },
                    onEnlarge = { ndsEnlarge(!enlarged) }, onStylus = { panel = Panel.NdsStylus },
                    onMenuGesture = { p, x, y, t -> menuGesture(p, x, y, t) },
                )
            }
            if (nds && adjusting) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val wpx = constraints.maxWidth.toFloat(); val hpx = constraints.maxHeight.toFloat()
                    NdsAdjustOverlay(
                        ndsRects, wpx, hpx,
                        onChange = { scr, n ->
                            val slot = NdsScreens.slotOf(ndsConfig, scr)
                            ndsConfig = ndsConfig.copy(custom = ndsConfig.custom + (slot to n))
                            saveNds { it[NdsScreens.posKey(landscape, ndsConfig.kind, slot)] = n.encode() }
                        },
                        order = NdsScreens.drawOrder(ndsConfig),
                        clampOf = { scr, n -> NdsScreens.clampFor(ndsConfig, scr, n, wpx, hpx, landscape) },
                        subOf = if (ndsConfig.kind == NdsLayoutKind.PIP) NdsScreens.pipSub(ndsConfig) else null,
                        onReset = {
                            val k = ndsConfig.kind
                            ndsConfig = ndsConfig.copy(custom = emptyMap())
                            saveNds { m -> for (scr in NdsScreen.entries) m[NdsScreens.posKey(landscape, k, scr)] = null }
                        },
                        onDone = { adjustEntry = null },
                        onCancel = {
                            val k = ndsConfig.kind; val back = adjustEntry
                            if (back != null) {
                                ndsConfig = ndsConfig.copy(custom = back)
                                saveNds { m -> for (scr in NdsScreen.entries) m[NdsScreens.posKey(landscape, k, scr)] = back[scr]?.encode() }
                            }
                            adjustEntry = null
                        },
                        // Linked editors: from the screens straight to this layout's keys (presets: in the game; the
                        // original layouts keep their key editor page).
                        onKeys = { adjustEntry = null; keyEditing = true },
                    )
                }
                BackHandler { adjustEntry = null }
            }
            val presetEdit = preset
            // Editor upgrade phase 2: every NDS layout (original and portrait presets) is edited inside the game (held),
            // with its two screens as independent edit objects. Saving writes the same per-game positions as the
            // dual-screen adjust, so the touch mapping of the lower screen follows at once.
            if (nds && keyEditing) BoxWithConstraints(Modifier.fillMaxSize()) {
                val dd = LocalDensity.current.density
                val ew = constraints.maxWidth.toFloat(); val eh = constraints.maxHeight.toFloat()
                val co = WindowInsets.displayCutout
                val dens = LocalDensity.current; val dir = LocalLayoutDirection.current
                val defaults = NdsScreens.defaults(ndsConfig.kind, ndsConfig.swapped, ew, eh, dd, landscape,
                    co.getTop(dens).toFloat(), co.getBottom(dens).toFloat(), co.getLeft(dens, dir).toFloat(), co.getRight(dens, dir).toFloat())
                LayoutEditorScreen(
                    family, settings, layouts, onClose = { keyEditing = false },
                    preset = presetEdit?.let { PresetEditTarget(ndsConfig.kind, it, ndsRects, onScreens = { keyEditing = false; adjustEntry = ndsConfig.custom }) },
                    ndsScreens = NdsScreenEditTarget(ndsRects, defaults,
                        viewport = androidx.compose.ui.unit.IntSize(constraints.maxWidth, constraints.maxHeight),
                        onSave = { changed ->
                            val original = ndsConfig
                            val next = NdsScreens.applyEdits(original, changed, defaults, ew, eh, landscape)
                            if (next != original) {
                                ndsConfig = next
                                saveNds { p ->
                                    for (slot in NdsScreen.entries) if (original.custom[slot] != next.custom[slot]) {
                                        p[NdsScreens.posKey(landscape, original.kind, slot)] = next.custom[slot]?.encode()
                                    }
                                }
                            }
                        }, swapped = ndsConfig.swapped,
                        order = NdsScreens.drawOrder(ndsConfig),
                        widthRange = { scr -> NdsScreens.pipWidthRange(ndsConfig, scr, landscape)?.let { (it.start * ew)..(it.endInclusive * ew) } },
                        subOf = if (ndsConfig.kind == NdsLayoutKind.PIP) NdsScreens.pipSub(ndsConfig) else null,
                        pipAlpha = if (ndsConfig.kind == NdsLayoutKind.PIP) pipAlpha else null,
                        onPipAlpha = { a -> pipAlpha = a; saveNds { it[NdsScreens.pipAlphaKey(landscape)] = if (a == NdsScreens.PIP_ALPHA_DEFAULT) null else a.toString() } }),
                    ndsKind = ndsConfig.kind,
                )
            } else if (keyEditing && platform == Platform.FC) {
                LayoutEditorScreen(family, settings, layouts, onClose = { keyEditing = false })
            }
        }
        GameScreenPart { // REVIEW-GPQ-03: own method (ART compiles methods under 10,000 code units only)
            // E3-A quick menu over everything of the game (opening / closing animation; input only while open).
            val qAnim = remember { androidx.compose.animation.core.Animatable(0f) }
            val reduceMotion = xyz.goosegba.arc.core.designsystem.LocalGaReduceMotion.current
            LaunchedEffect(quickOpen) {
                val to = if (quickOpen) 1f else 0f
                if (reduceMotion) qAnim.snapTo(to) else qAnim.animateTo(to, androidx.compose.animation.core.tween(if (quickOpen) 180 else 140))
            }
            if (quickOpen || qAnim.value > 0f) BoxWithConstraints(Modifier.fillMaxSize()) {
                val dd = LocalDensity.current.density
                val mk = if (presetNow != null) presetNow.chips.firstOrNull { it.id == "menu" }?.center
                    else resolveSlots(padLayout, family, landscape, constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat(), dd, opacity / 100f, padHidden, if (nds) ndsRects.values.filterNotNull() else emptyList())
                        .firstOrNull { it.key == PadKey.MENU }?.center
                QuickMenuOverlay(
                    qmCfg, quickItems.map { RingItem(it.id, it.icon, qaLabels[it] ?: it.id, locked = gdLocked(it), unlocked = it in gdUnlocked) }, quickSel,
                    tQmTitle, if (quickSliding) tQmSlide else tQmTap, tQmLocked, mk, qAnim.value, interactive = quickOpen,
                    onPick = { if (!quickSliding) runQuick(it) }, onClose = { if (!quickSliding) closeQuick() },
                    guardTexts = gdTexts, extUnlock = gpUnlockDraw,
                    // the unlocking press changes the protection only: the item stays selected and runs on a new pick
                    onUnlock = { i -> if (!quickSliding) quickItems.getOrNull(i)?.let { guardUnlock(it, if (qmCfg.style == RingStyle.LIST) GuardSource.LIST else GuardSource.RING) }; quickSel = i },
                )
            }
        }
        // E3-H: the input display, above the game and the pad and below the pause dim (E3-D / E3-E notes cover it like the
        // game); bars and prompts drawn later stay on top and the panel steps aside from them (its saved place unchanged).
        // It takes no touches: no pointer input anywhere in it.
        // bars and prompts shown now: the panels and the recording badge step aside from them (their saved places unchanged)
        val barAvoid: () -> List<AvoidArea> = {
            listOfNotNull(
                idAvoid["bar"].takeIf { !keyLocks.isEmpty && !uiHold }, idAvoid["undo"].takeIf { undoShown > 0 && panel == null },
                idAvoid["toast"].takeIf { toast != null }, idAvoid["hint"].takeIf { hint != null },
            ).map { AvoidArea(it.left, it.top, it.right, it.bottom) }
        }
        LaunchedEffect(idConfig.enabled) { if (!idConfig.enabled) live.clear() }
        GameScreenPart { // REVIEW-GPQ-03: own method (ART compiles methods under 10,000 code units only)
            if (idConfig.enabled && !menuOpen && !quickOpen && !lockPicking && !keyEditing && !adjusting) {
                val locksShown = lockVer.let { keyLocks.locked.toSet() }
                InputDisplayOverlay(
                    idConfig,
                    snap = {
                        // X-MOTION-05: the tilt directions as their own source; they join the core input only without other directions
                        val mo = if (motionCtl.configState.value.mode == xyz.goosegba.arc.core.model.MotionMode.DPAD) null else MotionController.toButtons(motionCtl.bits)
                        val core = if (mo != null && live.core and GameRuntime.DIRS == 0) live.core or mo else live.core
                        InputSnapshot(touchEntries(lockRefs, live.fingers, live.dirs, locksShown), live.pad.entries.sortedBy { it.key }.map { it.value }, core, motion = mo)
                    },
                    family = family,
                    avoid = barAvoid,
                    onBounds = { pfAt("inputDisplay", it) },
                    modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(6.dp),
                )
            }
        }
        // D-113 自动避让 obstacles of the layout shown (keys as resolved, preset pills, NDS touch / floating screen, the game
        // picture lightly, the test-core note), shared by the performance display and the recording badge (P6 §7.2).
        val pfDensity = LocalDensity.current.density
        val layoutObstacles: () -> List<PerfObstacle> = {
            val st = pfAreas["stage"]; val ox = st?.left ?: 0f; val oy = st?.top ?: 0f
            val sw = st?.width ?: viewPx.width.toFloat(); val sh = st?.height ?: viewPx.height.toFloat()
            fun ob(l: Float, t: Float, r: Float, b: Float, wt: Float) = PerfObstacle(AvoidArea(l + ox, t + oy, r + ox, b + oy), wt)
            fun root(r: androidx.compose.ui.geometry.Rect, wt: Float) = PerfObstacle(AvoidArea(r.left, r.top, r.right, r.bottom), wt)
            val screens = if (nds) ndsRects.values.filterNotNull() else emptyList()
            buildList {
                if (sw > 0f && sh > 0f) for (k in resolveSlots(padLayout, family, landscape, sw, sh, pfDensity, opacity / 100f, padHidden, screens)) {
                    val r = k.rect; add(ob(r.left, r.top, r.right, r.bottom, PerfAutoPlace.KEY))
                }
                chips.forEach { c -> add(ob(c.center.x - c.width / 2, c.center.y - c.height / 2, c.center.x + c.width / 2, c.center.y + c.height / 2, PerfAutoPlace.KEY)) }
                if (nds) {
                    val sub = if (ndsConfig.kind == NdsLayoutKind.PIP) NdsScreens.pipSub(ndsConfig) else null
                    for ((k, r) in ndsRects) if (r != null) { if (k == NdsScreen.BOTTOM || k == sub) add(ob(r.left, r.top, r.right, r.bottom, PerfAutoPlace.KEY)) else addAll(PerfAutoPlace.picture(ob(r.left, r.top, r.right, r.bottom, 0f).area)) }
                } else pfAreas["screen"]?.let { addAll(PerfAutoPlace.picture(root(it, 0f).area)) }
                pfAreas["banner"]?.let { add(root(it, PerfAutoPlace.NOTE)) }
            }
        }
        // E5-A: the performance display, same layer rules as the input display. It samples only while it is shown and the
        // game runs (paused, menus open, in the background: no sampling at all); a sample recomposes the panel alone.
        val pfShown = pfConfig.enabled && !menuOpen && !quickOpen && !lockPicking && !keyEditing && !adjusting
        GameScreenPart {
            if (showLiveControls) SpeedPad(
                controls = speeds, rate = effectiveRate, opacity = opacity / 100f,
                canSlow = { guardAllows(QuickAction.SPEED, GuardSource.PAD_KEY) },
                onNormal = { endBlank(); speeds.select(100) },
                onBounds = { pfAt("speed", it) },
            ) {
                val panels = listOfNotNull(
                    pfAreas["perfDisplay"]?.takeIf { pfShown },
                    pfAreas["inputDisplay"]?.takeIf { idConfig.enabled },
                    pfAreas["livePower"], pfAreas["liveCompare"]?.takeIf { liveTranslation.enabled },
                ).map { AvoidArea(it.left, it.top, it.right, it.bottom) }
                layoutObstacles() + (barAvoid() + panels).map { PerfObstacle(it, PerfAutoPlace.KEY) }
            }
        }
        GameScreenPart {
            if (showLiveControls) {
                LiveTranslationOverlay(liveTranslation, settings, landscape, startLive,
                    buttonAnimations = buttonAnimations && !reduceButtons, opacity = opacity / 100f, onBounds = ::pfAt) {
                    val displays = listOfNotNull(
                        pfAreas["perfDisplay"]?.takeIf { pfShown },
                        pfAreas["inputDisplay"]?.takeIf { idConfig.enabled },
                    ).map { AvoidArea(it.left, it.top, it.right, it.bottom) }
                    layoutObstacles() + (barAvoid() + displays).map { PerfObstacle(it, PerfAutoPlace.KEY) }
                }
            }
        }
        GameScreenPart { // REVIEW-GPQ-03: own method (ART compiles methods under 10,000 code units only)
            GamePerfDisplay(
                runtime, pfConfig, pfShown, state == RuntimeState.Running, barAvoid,
                // D-113 自动避让: keys (as resolved for this layout), preset pills, the NDS touch screen and floating screen,
                // the input display and the test-core note; the game picture only lightly. Read in the layout phase.
                PerfAutoContext(family, landscape, obstacles = {
                    layoutObstacles() + listOfNotNull(pfAreas["inputDisplay"]?.takeIf { idConfig.enabled }?.let { PerfObstacle(AvoidArea(it.left, it.top, it.right, it.bottom), PerfAutoPlace.KEY) })
                }, picture = { if (nds) null else pfAreas["screen"]?.let { AvoidArea(it.left, it.top, it.right, it.bottom) } }),
                onBounds = { pfAt("perfDisplay", it) },
            )
            // E3-D: the paused note. The player's own pause keeps its E3-A look; an automatic one says why and what is needed.
            if (pcHeld && !uiHold && !pc.ended) PausedNote(
                pc.active(), pc.awaitingContinue, pc.cause, apTexts,
                extra = if (pc.has(PauseReason.TIMER)) ({ TimerNoteActions((playTimer.totalMs / 60_000).toInt().coerceAtLeast(1), ::timerContinue, ::timerAgain) }) else null,
                onTap = {
                    // the time is up: a tap anywhere is "继续游戏" (the timer ends)
                    if (pc.has(PauseReason.TIMER)) { timerContinue(); return@PausedNote }
                    if (pc.has(PauseReason.AUDIO_FOCUS) && audioFocus.request()) pcApply(pc.clear(PauseReason.AUDIO_FOCUS), PauseReason.AUDIO_FOCUS)
                    if (pc.has(PauseReason.SCREEN_LOCK) && unlocked()) pcApply(pc.clear(PauseReason.SCREEN_LOCK), PauseReason.SCREEN_LOCK)
                    val ch = pc.playerContinue()
                    pcApply(ch, PauseReason.PLAYER)
                    if (ch == PauseChange.NONE && apCfg.hints) pc.blockers().firstOrNull()?.let { hint = apTexts.blocked(it) }
                },
            )
            // E3-G: the picker's bar, or the bar of the keys held now with "全部解除" (above the pad: its touches never reach it)
            if (lockPicking) {
                val chosen = lockPickVer.let { lockPick.locked.map { lockLabel(it, lockRefs) } }
                KeyLockPickerBar(
                    chosen,
                    onCancel = { lockPicking = false; android.util.Log.i("GA-lock", "picker cancel") },
                    onLock = {
                        keyLocks.set(lockPick.locked.toList(), KeyLocks.targets(lockRefs)); lockVer++
                        lockPicking = false
                        android.util.Log.i("GA-lock", "locked " + keyLocks.locked.joinToString(","))
                    },
                    modifier = Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 8.dp, start = 12.dp, end = 12.dp),
                )
                BackHandler { lockPicking = false }
            } else if (lockVer.let { !keyLocks.isEmpty } && !uiHold) {
                NdsTouchOverlay(if (nds) layoutObstacles else null, top = 6.dp) {
                    KeyLockBar(
                        keyLocks.locked.map { lockLabel(it, lockRefs) },
                        onReleaseAll = { releaseLocks("bar") },
                        modifier = Modifier.onGloballyPositioned { avoidAt("bar", it.boundsInRoot()) },
                    )
                }
            }
            // One-way placement priority. Never measure an overlay against itself.
            fun saveObstacles(includeUndo: Boolean): (() -> List<PerfObstacle>)? = if (!nds) null else ({
                layoutObstacles() + listOfNotNull(
                    idAvoid["bar"].takeIf { !keyLocks.isEmpty && !uiHold && !lockPicking },
                    idAvoid["undo"].takeIf { includeUndo && undoShown > 0 && panel == null },
                ).map { PerfObstacle(AvoidArea(it.left, it.top, it.right, it.bottom), PerfAutoPlace.KEY) }
            })
            if (undoShown > 0 && panel == null) UndoLoadChip(
                undoShown, et.tUndo,
                onUndo = { undoShown = 0; scope.launch { session.undoLoad() } },
                onGone = { undoShown = 0 },
                onBounds = { avoidAt("undo", it) },
                ndsObstacles = saveObstacles(false),
            )
            toast?.let { (thumb, slot) ->
                SavedToast(
                    thumb, slotLabels[slot],
                    onTap = { toast = null; panel = Panel.Menu },
                    onGone = { toast = null },
                    onBounds = { avoidAt("toast", it) },
                    ndsObstacles = saveObstacles(true),
                )
            }
            if (leaving && switchPhase == null) {
                Text(
                    stringResource(if (platform == Platform.FC && !session.canSaveStates) R.string.fc_leaving else R.string.pm_leaving), fontSize = 14.sp, color = GaColors.Ink,
                    modifier = Modifier.align(Alignment.Center).clip(RoundedCornerShape(20.dp)).background(Color(0xCC000000)).padding(horizontal = 18.dp, vertical = 10.dp).testTag("leaving"),
                )
            }
            // P6 §7.2: the badge keeps clear of keys, the touch screen and the panels shown; it steps aside from bars and prompts
            GameRecordingBadge(rec, settings, family, landscape, layoutObstacles, barAvoid,
                panels = { listOfNotNull(
                    pfAreas["inputDisplay"]?.takeIf { idConfig.enabled }, pfAreas["perfDisplay"]?.takeIf { pfShown },
                    pfAreas["livePower"]?.takeIf { showLiveControls },
                    pfAreas["speed"]?.takeIf { showLiveControls && (speeds.config.showButton || speeds.manual) },
                    pfAreas["liveCompare"]?.takeIf { showLiveControls && liveTranslation.enabled },
                ) })
            GaHintBar(hint, onGone = { hint = null }, onBounds = { avoidAt("hint", it) })
            // E3-I: the switch covers everything; the insert animation starts only once this session has fully ended
            switchPhase?.let { ph ->
                val t = switchTarget
                if (ph == SwitchPhase.INSERTING && t != null) {
                    val ins = tools.insert
                    if (ins != null) ins(t.id, { tools.onSwitch?.invoke(t.id) }, onExit) else LaunchedEffect(t.id) { tools.onSwitch?.invoke(t.id) }
                } else {
                    SwitchProgress(ph, title, t?.title.orEmpty(), switcher.saveResult, onRetry = ::retrySwitch, onContinue = ::cancelSwitch, onLibrary = onExit, fc = platform == Platform.FC && !session.canSaveStates)
                }
            }
        }
    }
    GameScreenPart { // REVIEW-GPQ-03: own method (ART compiles methods under 10,000 code units only)
        BackHandler(enabled = switchPhase != null) { if (switchPhase == SwitchPhase.SAVE_FAILED) cancelSwitch() }
        // Reset Game: while it runs the whole screen is covered (no tap, no back, no menu reaches the game or the library)
        GameScreenPart { // REVIEW-GPQ-03: own method (ART compiles methods under 10,000 code units only)
            when (resetPhase) {
                null -> Unit
                ResetPhase.RUNNING -> {
                    Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }.testTag("resetRunning")) {
                        Text(
                            stringResource(R.string.rg_running), fontSize = 14.sp, color = GaColors.Ink,
                            modifier = Modifier.align(Alignment.Center).clip(RoundedCornerShape(20.dp)).background(Color(0xCC000000)).padding(horizontal = 18.dp, vertical = 10.dp),
                        )
                    }
                    BackHandler { backRefusedDuringReset() }
                }
                ResetPhase.SAV_FAILED -> GaDialog(
                    stringResource(R.string.rg_sav_title), stringResource(R.string.rg_sav_text), stringResource(R.string.rg_retry),
                    { resetPhase = null; runReset() }, stringResource(R.string.rg_continue), { resetPhase = null },
                )
                ResetPhase.FAILED -> xyz.goosegba.arc.core.designsystem.GaDialogFrame(
                    stringResource(R.string.rg_fail_title),
                    listOf(
                        xyz.goosegba.arc.core.designsystem.DialogButton(stringResource(R.string.rg_exit), tag = "resetExit") { resetPhase = null; act(PauseAction.Exit) },
                        xyz.goosegba.arc.core.designsystem.DialogButton(stringResource(R.string.rg_retry), tag = "resetRetry") { resetPhase = null; runReset() },
                        xyz.goosegba.arc.core.designsystem.DialogButton(stringResource(R.string.rg_continue), tag = "dialogConfirm") { resetPhase = null },
                    ),
                    onDismiss = { resetPhase = null }, tag = "resetFailed",
                ) { Text(stringResource(R.string.rg_fail_text), fontSize = 16.sp, lineHeight = 23.sp, color = GaColors.Ink) }
                // D-104: the reset began and did not finish cleanly. Nothing is written any more; the only way on is a safe exit
                // (the SAV, save states, backups and the continue point from before the reset stay as they were).
                ResetPhase.UNKNOWN -> {
                    xyz.goosegba.arc.core.designsystem.GaDialogFrame(
                        stringResource(R.string.rg_unknown_title),
                        listOf(xyz.goosegba.arc.core.designsystem.DialogButton(stringResource(R.string.rg_exit), tag = "resetExit") { act(PauseAction.Exit) }),
                        onDismiss = { }, tag = "resetUnknown",
                    ) { Text(stringResource(R.string.rg_unknown_text), fontSize = 16.sp, lineHeight = 23.sp, color = GaColors.Ink) }
                    BackHandler { backRefusedDuringReset() }
                }
                ResetPhase.SYNC_RISK -> xyz.goosegba.arc.core.designsystem.GaDialogFrame(
                    stringResource(R.string.rg_sync_title),
                    listOf(xyz.goosegba.arc.core.designsystem.DialogButton(stringResource(R.string.nds_single_ok), tag = "dialogConfirm") { resetPhase = null }),
                    onDismiss = { resetPhase = null }, tag = "resetSyncRisk",
                ) { Text(stringResource(R.string.rg_sync_text), fontSize = 16.sp, lineHeight = 23.sp, color = GaColors.Ink) }
            }
        }

        // Controller events (MainActivity → GamepadHub). While a menu, the dual-screen editor or the key editor is open the
        // handler returns false, so the controller moves focus through the menu instead of reaching the game (INPUT_SPEC §6.3).
        val gpHold by rememberUpdatedState(holdGame)
        val gpMap by rememberUpdatedState(padMap)
        val gpRate by rememberUpdatedState(holdRateNow)
        val gpAct by rememberUpdatedState<(PauseAction) -> Unit>({ a -> act(a) })
        val gpQuick by rememberUpdatedState(quickOpen)
        val gpQuickItems by rememberUpdatedState(quickItems.size)
        val gpQuickStep by rememberUpdatedState<(Int) -> Unit>({ dir ->
            val n = quickItems.size
            if (n > 0) {
                quickSel = if (quickSel < 0) (if (dir > 0) 0 else n - 1) else (quickSel + dir + n) % n; if (vibes.func > 0) qVib?.buzz(vibes.func)
                if (gpUnlock.move(quickSel) == UnlockHold.Result.CANCELLED) { gpUnlockJob?.cancel(); gpUnlockDraw = UnlockState() }
            }
        })
        val gpQuickRun by rememberUpdatedState<() -> Unit>({ if (quickSel >= 0) runQuick(quickSel, GuardSource.CONTROLLER) })
        /** E3-C: A pressed on the selected item. Locked = start the separate 1000 ms hold (never runs); else run it. */
        val gpQuickA by rememberUpdatedState<(Boolean, Long) -> Unit>({ down, t ->
            val i = quickSel
            val a = quickItems.getOrNull(i)
            if (down) {
                if (a != null && gdLocked(a)) {
                    gpUnlock.down(t, i, locked = true)
                    gpUnlockJob?.cancel()
                    gpUnlockDraw = UnlockState(i, 0f)
                    val t0 = android.os.SystemClock.uptimeMillis()
                    gpUnlockJob = scope.launch {
                        val decide = launch { kotlinx.coroutines.delay(UnlockHold.HOLD_MS); if (gpUnlock.timerFired() == UnlockHold.Result.UNLOCKED) { gpUnlockDraw = UnlockState(); guardUnlock(a, GuardSource.CONTROLLER); quickSel = i } }
                        while (decide.isActive) { gpUnlockDraw = UnlockState(i, ((android.os.SystemClock.uptimeMillis() - t0).toFloat() / UnlockHold.HOLD_MS).coerceIn(0f, 1f)); kotlinx.coroutines.delay(16) }
                    }
                } else if (i >= 0) runQuick(i, GuardSource.CONTROLLER)
            } else if (gpUnlock.active) {
                val r = gpUnlock.up(t)
                gpUnlockJob?.cancel(); gpUnlockDraw = UnlockState()
                if (r == UnlockHold.Result.UNLOCKED && a != null) { guardUnlock(a, GuardSource.CONTROLLER); quickSel = i } // late timer: a full hold
                else if (a != null) runQuick(i, GuardSource.CONTROLLER) // a short press on a locked item: refused, shows why
            }
        })
        val gpQuickClose by rememberUpdatedState<() -> Unit>({ closeQuick() })
        val gpQuickAim by rememberUpdatedState<(Float, Float) -> Unit>({ x, y ->
            val s = gpQuickSel.value.move(x * 40f, y * 40f)
            if (s >= 0 && s != quickSel) {
                quickSel = s; if (vibes.func > 0) qVib?.buzz(vibes.func)
                if (gpUnlock.move(s) == UnlockHold.Result.CANCELLED) { gpUnlockJob?.cancel(); gpUnlockDraw = UnlockState() }
            }
        })
        val gpGuard by rememberUpdatedState<(QuickAction, Boolean) -> Boolean>({ a, toFast -> guardAllows(a, GuardSource.CONTROLLER, toFast) })
        val gpMenuDown by rememberUpdatedState<(Long) -> Unit>({ t ->
            gpMenuPress.down(t)
            gpMenuTimer?.cancel()
            gpMenuTimer = scope.launch { kotlinx.coroutines.delay(MenuKeyPress.LONG_MS); if (gpMenuPress.timerFired() == MenuKeyPress.Result.QUICK_MENU) openQuick(sliding = false) }
        })
        val gpMenuUp by rememberUpdatedState<(Long) -> Unit>({ t ->
            gpMenuTimer?.cancel()
            when (gpMenuPress.up(t)) {
                MenuKeyPress.Result.FULL_MENU -> if (!quickOpen && panel == null) panel = Panel.Menu
                MenuKeyPress.Result.QUICK_MENU -> openQuick(sliding = false)
                else -> Unit
            }
        })
        DisposableEffect(Unit) {
            fun push() {
                gpBits = gpState.buttons(::padFunctionBits)
                if (inputGate.get()) gpBits = 0
                submitButtons()
            }
            val onKey: (android.view.KeyEvent) -> Boolean = handler@{ e ->
                // E3-A: the open quick menu takes the controller: directions turn the selection, A runs, B / menu close.
                if (gpQuick && GamepadMapping.isControllerSource(e.source) && e.deviceId != android.view.KeyCharacterMap.VIRTUAL_KEYBOARD) {
                    val f = GamepadMapping.resolve(e.keyCode, gpMap, nds) ?: return@handler true
                    if (f == PadFunction.A && e.action == android.view.KeyEvent.ACTION_UP) gpQuickA(false, e.eventTime)
                    if (e.action == android.view.KeyEvent.ACTION_DOWN && e.repeatCount == 0) when (f) {
                        PadFunction.RIGHT, PadFunction.DOWN -> gpQuickStep(1)
                        PadFunction.LEFT, PadFunction.UP -> gpQuickStep(-1)
                        PadFunction.A -> gpQuickA(true, e.eventTime)
                        PadFunction.B, PadFunction.MENU -> gpQuickClose()
                        else -> Unit
                    }
                    if (f == PadFunction.MENU && e.action == android.view.KeyEvent.ACTION_UP) gpMenuPress.cancel()
                    return@handler true
                }
                if (gpHold || !GamepadMapping.isControllerSource(e.source) || e.deviceId == android.view.KeyCharacterMap.VIRTUAL_KEYBOARD) return@handler false
                val f = GamepadMapping.resolve(e.keyCode, gpMap, nds) ?: return@handler false
                val down = when (e.action) { android.view.KeyEvent.ACTION_DOWN -> true; android.view.KeyEvent.ACTION_UP -> false; else -> return@handler true }
                if (f.game) {
                    gpState.key(e.deviceId, f, down, e.keyCode); push()
                    if (idOn.value) {
                        val k = "${e.deviceId}:k${e.keyCode}"
                        if (down) { if (k !in live.pad) live.pad[k] = PadEntry(e.deviceId, GamepadMapping.keyName(e.keyCode), padFunctionBits(f)) } else live.pad.remove(k)
                    }
                }
                else if (down && e.repeatCount == 0) when (f) {
                    // E3-C: mapped function keys go through the same anti-mis-touch check as the quick menu
                    PadFunction.QUICK_SAVE -> if (gpGuard(QuickAction.QUICK_SAVE, true)) gpAct(PauseAction.QuickSave)
                    PadFunction.QUICK_LOAD -> if (gpGuard(QuickAction.QUICK_LOAD, true)) gpAct(PauseAction.QuickLoad)
                    PadFunction.RESET -> if (gpGuard(QuickAction.RESET, true)) gpAct(PauseAction.Reset)
                    PadFunction.MENU -> gpMenuDown(e.eventTime) // X-PLAY-01: tap = full menu on release, hold 200 ms = quick menu
                    PadFunction.HOLD_FAST, PadFunction.HOLD_SLOW -> if (!speeds.manual && gpGuard(QuickAction.SPEED, true)) {
                        gpState.key(e.deviceId, f, true, e.keyCode)
                        if (f == PadFunction.HOLD_FAST) speeds.padFast = true else speeds.padSlow = true
                    }
                    PadFunction.TOGGLE_FAST -> if (speeds.config.percent > 100) speeds.select(100)
                        else if (gpGuard(QuickAction.SPEED, true)) speeds.select(gpRate.coerceIn(2, 16) * 100)
                    PadFunction.TOGGLE_SLOW -> if (speeds.config.percent < 100 || gpGuard(QuickAction.SPEED, true)) speeds.slowToggle()
                    PadFunction.NORMAL_SPEED -> { endBlank(); speeds.select(100) }
                    PadFunction.STEP_FRAME -> if (speeds.manual || gpGuard(QuickAction.SPEED, true)) speeds.step()
                    else -> Unit
                } else if (!down && (f == PadFunction.HOLD_FAST || f == PadFunction.HOLD_SLOW)) {
                    gpState.key(e.deviceId, f, false, e.keyCode)
                    if (f !in gpState.held()) {
                        if (f == PadFunction.HOLD_FAST) speeds.padFast = false else speeds.padSlow = false
                    }
                } else if (!down && f == PadFunction.MENU) gpMenuUp(e.eventTime)
                true
            }
            val onMotion: (android.view.MotionEvent) -> Boolean = handler@{ e ->
                if (gpQuick && e.source and android.view.InputDevice.SOURCE_JOYSTICK == android.view.InputDevice.SOURCE_JOYSTICK && e.action == android.view.MotionEvent.ACTION_MOVE) {
                    val x = e.getAxisValue(android.view.MotionEvent.AXIS_X); val y = e.getAxisValue(android.view.MotionEvent.AXIS_Y)
                    if (kotlin.math.hypot(x, y) > 0.6f) gpQuickAim(x, y)
                    return@handler true
                }
                if (gpHold || e.source and android.view.InputDevice.SOURCE_JOYSTICK != android.view.InputDevice.SOURCE_JOYSTICK || e.action != android.view.MotionEvent.ACTION_MOVE) return@handler false
                val flat = e.device?.getMotionRange(android.view.MotionEvent.AXIS_X, e.source)?.flat ?: 0f
                val dirs = GamepadMapping.axisDirections(
                    e.getAxisValue(android.view.MotionEvent.AXIS_X), e.getAxisValue(android.view.MotionEvent.AXIS_Y),
                    e.getAxisValue(android.view.MotionEvent.AXIS_HAT_X), e.getAxisValue(android.view.MotionEvent.AXIS_HAT_Y), flat,
                )
                gpState.axes(e.deviceId, dirs)
                // E3-H: stick / hat directions of this device (map written only when they change)
                if (idOn.value) {
                    val pre = "${e.deviceId}:s"
                    val want = dirs.associate { d -> pre + d.name to PadEntry(e.deviceId, "$stickLabel ${buttonNames(padFunctionBits(d))}", padFunctionBits(d)) }
                    val have = live.pad.keys.filter { it.startsWith(pre) }
                    if (have.toSet() != want.keys) { have.forEach { live.pad.remove(it) }; live.pad.putAll(want) }
                }
                push(); true
            }
            val onGone: (Int, Boolean) -> Unit = { id, keepPort ->
                gpState.release(id, keepPort)
                if (PadFunction.HOLD_FAST !in gpState.held()) speeds.padFast = false
                if (PadFunction.HOLD_SLOW !in gpState.held()) speeds.padSlow = false
                live.pad.keys.filter { it.startsWith("$id:") }.forEach { live.pad.remove(it) }
                push()
            }
            GamepadHub.game = onKey; GamepadHub.motion = onMotion; GamepadHub.deviceGone = onGone
            onDispose {
                if (GamepadHub.game === onKey) GamepadHub.game = null
                if (GamepadHub.motion === onMotion) GamepadHub.motion = null
                if (GamepadHub.deviceGone === onGone) GamepadHub.deviceGone = null
            }
        }

        val layoutName = if (nds) ndsLayoutName(ndsConfig.kind) else presetName(gamePreset) ?: stringResource(if (custom) R.string.pm_layout_custom else if (landscape) R.string.pm_layout_land else R.string.pm_layout_port)
        val isTest = runtime.info?.isTestCore ?: true
        GameScreenPart { // REVIEW-GPQ-03: own method (ART compiles methods under 10,000 code units only)
            when (val p = panel) {
                null -> Unit
                Panel.Menu -> {
                    PauseMenu(
                    title, stringResource(R.string.pm_sub, platform.shortName, layoutName),
                    if (runtime.info?.isTestCore == true) stringResource(R.string.pm_mock_note) else null,
                    platform, slots, order, cheatCount, sheetHint, { sheetHint = null },
                    ndsSwapLabel = ndsSwapName(NdsScreens.swapLabel(ndsConfig, pipHidden)), ndsLidClosed = lidClosed,
                    onUndoLoad = if (nds && undoShown > 0 && session.canUndoLoad) ({
                        undoShown = 0
                        scope.launch { session.undoLoad() }
                    }) else null,
                    muted = if (gameAudio.stats().state == AudioState.UNAVAILABLE) null else audioMuted,
                    onReorder = { o -> order = o; scope.launch(Dispatchers.IO) { data.slots.setOrder(o) } },
                    onAction = { action -> qVib?.buzz(vibes.func); act(action) }, onDismiss = { if (backGuard.allowClose("pause menu")) panel = null },
                    caps = if (platform == Platform.FC && !session.hasBatteryRam) runtime.capabilities - CoreCapability.SAVE_RAM
                        else runtime.info?.let { runtime.capabilities },
                    deviceMic = microphone?.enabled,
                    speedContent = {
                        SpeedPanel(speeds, onSpeed = { rate ->
                            if (rate == 100 || rate in 101..selectedSpeed || guardAllows(QuickAction.SPEED, GuardSource.FF_SWITCH)) speeds.select(rate)
                            else sheetHint = tGdBlocked.format(qaLabels[QuickAction.SPEED])
                        }, onFrameMode = {
                            if (speeds.manual || guardAllows(QuickAction.SPEED, GuardSource.FF_SWITCH)) {
                                speeds.stepMode(!speeds.manual)
                                act(PauseAction.Resume)
                            } else sheetHint = tGdBlocked.format(qaLabels[QuickAction.SPEED])
                        })
                    },
                    onRewind = {
                        if (!guardAllows(QuickAction.REWIND, GuardSource.PAD_KEY)) sheetHint = tGdBlocked.format(qaLabels[QuickAction.REWIND])
                        else if (!rewindOn) ask = Ask.EnableRewind
                        else { act(PauseAction.Resume); scope.launch { session.rewind(rewindSeconds) } }
                    },
                    recording = rec.busy,
                    onRecord = {
                        if (guardAllows(QuickAction.RECORD, GuardSource.PAD_KEY)) {
                            act(PauseAction.Resume)
                            rec.toggle()
                        } else sheetHint = tGdBlocked.format(qaLabels[QuickAction.RECORD])
                    },
                    hasNotes = quickAvailable(QuickAction.NOTES),
                    testTools = runtime.info?.isTestCore == true,
                    )
                    if (microphone != null) microphone.dialog()
                }
                Panel.Saves -> SaveManagerSheet(target, running = true, flushSav = { session.flushSav() }, onChanged = { session.bumpSlots() }, onDismiss = { panel = Panel.Menu })
                Panel.Cheats -> CheatsScreen(
                    title, session.cheatEdits, CoreCapability.CHEATS in runtime.capabilities, onMemorySearch = { panel = Panel.MemSearch }, onClose = { panel = null },
                    kind = session.cheatKind, checkProgram = session::checkCheat,
                    status = session.cheatStatus.collectAsState().value,
                )
                Panel.MemSearch -> MemorySearchSheet(
                    searchState, isTest, platform, read = { session.readSearchMemory() }, checkProgram = session::checkCheat,
                    onSaveCheat = { c ->
                        session.cheatEdits.add(c).also {
                            if (it == CheatSave.SAVED) sheetHint = if (CoreCapability.CHEATS in runtime.capabilities) tCheatSavedOff else tCheatSaved
                        }
                    },
                    onBackToGame = { panel = null }, onDismiss = { panel = Panel.Menu },
                )
                Panel.Filters -> FilterSheet(
                    onDismiss = { dispPreview = null; panel = Panel.Menu }, config = dispConfig, scaleAreas = scaleAreas,
                    previewFrame = runtime.frame(), previewScreens = runtime.screens,
                    onSave = { patch ->
                        // shown at once; written as a change of only its own fields to the value stored at that moment
                        val c = patch(dispConfig)
                        dispPreview = c; dispLastSave = c; dispLastRev = Long.MAX_VALUE
                        scope.launch {
                            val (json, rev) = settings.updateText(DisplayConfig.key(family, landscape)) { old -> patch(DisplayConfig.fromJson(old)).toJson() }
                            if (dispPreview == c) {
                                // something else was stored meanwhile: the written value is not the one shown — show what is stored
                                if (DisplayConfig.fromJson(json) != c) dispPreview = null else dispLastRev = rev
                            }
                        }
                    },
                    onPreview = { c -> dispPreview = c; dispLastRev = Long.MAX_VALUE },
                    shotFiltered = shotFiltered, onShotFiltered = { v -> scope.launch { settings.setBool(SettingKeys.shotFiltered, v) } },
                )
                Panel.Settings -> {
                    val info = runtime.info
                    InGameSettingsSheet(
                        settings,
                        coreLine = listOf(info?.name ?: "MockCore", info?.licenseSpdx ?: "", info?.version ?: "").filter { it.isNotEmpty() }.joinToString(" · ") +
                            if (isTest) " · " + stringResource(R.string.pm_mock_short) else "",
                        rewindLine = rewindLine(session, rewindOn, rewindSeconds),
                        onDismiss = { panel = Panel.Menu },
                        onOpacityPreview = { v -> opacityPreview = v },
                        onOpacitySave = { v -> opacityPreview = v; scope.launch { settings.setInt(SettingKeys.opacity, v) } },
                        onQuickMenu = { panel = Panel.QuickSettings },
                        onQuickSlots = if (CoreCapability.SAVESTATE in runtime.capabilities) ({ panel = Panel.QuickSlots }) else null,
                        onGuard = { panel = Panel.Guard(Panel.Settings) },
                        onAutoPause = { panel = Panel.AutoPause },
                        onTimer = { panel = Panel.Timer },
                        onInputDisplay = { panel = Panel.InputDisplay },
                        onPerfDisplay = { panel = Panel.PerfDisplay },
                        onRecBadge = { panel = Panel.RecBadge },
                        onMotion = { panel = Panel.Motion },
                        onStudio = { panel = Panel.Studio },
                        runtime = runtime,
                        audio = gameAudio,
                        gameVolume = audioCtl.game,
                        // NDS keeps the key layout editor and the dual-screen items under "设置" (the NDS grid has no "布局", S08-12).
                        ndsRows = if (!nds) null else NdsSettingsRows(
                            onLayout = { panel = Panel.NdsLayout },
                            onAdjust = { panel = null; enlarged = false; adjustEntry = ndsConfig.custom },
                            onKeys = { panel = null; keyEditing = true },
                            onStylus = { panel = Panel.NdsStylus },
                        ),
                    )
                }
                Panel.LayoutPresets -> {
                    val switched = stringResource(R.string.lp_switched)
                    val resetDone = stringResource(R.string.lp_reset_done)
                    val names = mapOf(GameLayoutPresets.COMFORT_PORTRAIT to stringResource(R.string.lp_comfort), GameLayoutPresets.IMMERSIVE_LANDSCAPE to stringResource(R.string.lp_immersive))
                    LayoutPresetSheet(
                        title, gamePreset,
                        onPick = { id ->
                            panel = Panel.Menu
                            scope.launch {
                                val land = withContext(Dispatchers.IO) { GameLayoutPresets.apply(data.prefs, id) }
                                if (land != null) {
                                    layouts.reset(family, land)
                                    gamePreset = id; gameOrientation = if (land) "landscape" else "portrait"
                                    sheetHint = switched.format(names[id] ?: id)
                                }
                            }
                        },
                        onReset = {
                            panel = Panel.Menu
                            scope.launch {
                                withContext(Dispatchers.IO) { GameLayoutPresets.reset(data.prefs) }
                                layouts.reset(family, landscape)
                                gamePreset = null; gameOrientation = null
                                sheetHint = resetDone
                            }
                        },
                        onEditKeys = { act(PauseAction.Layout) },
                        onDismiss = { panel = Panel.Menu },
                    )
                }
                Panel.GbaType -> GbaSaveTypeSheet(target, onDismiss = { panel = Panel.Menu }, flushSav = { session.flushSav() })
                Panel.Feedback -> {
                    val screen = tools.feedback
                    if (screen != null) screen { panel = Panel.Menu } else LaunchedEffect(Unit) { panel = Panel.Menu }
                }
                Panel.Notes -> { val n = tools.notes; if (n != null) n { panel = null } else LaunchedEffect(Unit) { panel = null } }
                Panel.Translate -> AssistPage(runtime, nds, settings, { panel = Panel.Menu }, { panel = null }, live = liveTranslation)
                Panel.Dex -> { val d = tools.dex; if (d != null) ProvideGameAssist(runtime, nds, settings, liveTranslation) { d { panel = null } } else LaunchedEffect(Unit) { panel = null } }
                Panel.Switch, Panel.Random -> {
                    val picker = if (p == Panel.Switch) tools.switcher else tools.random
                    val id = launch.contentId
                    if (picker != null && id != null) {
                        val notice = fcLeaveNotice(platform, session.canSaveStates, session.hasBatteryRam)?.let { stringResource(it) }
                        picker(id, notice, ::beginSwitch) { panel = null }
                    } else LaunchedEffect(Unit) { panel = null }
                }
                // the settings sub-pages live in their own function: GameScreen had reached the JVM's 64 KB method limit
                // (MethodTooLargeException, run p6mo-a16-12100101)
                Panel.QuickSlots, Panel.QuickSettings, is Panel.Guard, Panel.Timer, Panel.InputDisplay, Panel.PerfDisplay, Panel.RecBadge,
                Panel.Studio, Panel.Motion, Panel.AutoPause -> GameSettingsSubPanel(
                    p, settings, data, slotLabels, family, landscape, timerCtl, platform, motionAutoCal,
                    pauseNow = { PauseNow(pc.active(), pc.awaitingContinue, pc.pages()) }, apTexts = apTexts,
                    go = { panel = it }, onSlotsChanged = { qsGameVer++ }, onGuardChanged = { gdGameVer++ }, onMotionAutoCalDone = { motionAutoCal = false },
                )
                Panel.NdsLayout -> NdsLayoutSheet(
                    ndsConfig,
                    pip = PipControls(
                        pipAlpha, pipHidden,
                        onAlpha = { a -> pipAlpha = a },
                        onAlphaDone = { a -> pipAlpha = a; saveNds { it[NdsScreens.pipAlphaKey(landscape)] = if (a == NdsScreens.PIP_ALPHA_DEFAULT) null else a.toString() } },
                        onHidden = { h -> if (h) releaseStylus(); pipHidden = h },
                    ),
                    onPick = { k -> panel = null; ndsPick(k) },
                    onSwap = { panel = null; ndsSwap(inSheet = false) },
                    onAdjust = { panel = null; enlarged = false; adjustEntry = ndsConfig.custom },
                    onDismiss = { panel = Panel.Menu },
                    landscape = landscape,
                )
                Panel.NdsStylus -> NdsStylusSheet(stylusDot, stylusEdge, touchFirst, onFirst = { v -> scope.launch { layouts.setNdsTouchFirst(v) } }, onDot = { v -> scope.launch { layouts.setNdsStylusDot(v) } }, onEdge = { v -> scope.launch { layouts.setNdsStylusEdge(v) } }, onDismiss = { panel = null })
            }
        }

        GameScreenPart { // REVIEW-GPQ-03: own method (ART compiles methods under 10,000 code units only)
            when (val a = ask) {
                null -> Unit
                is Ask.Overwrite -> GaDialog(
                    stringResource(R.string.pm_q_overwrite, slotLabels[a.slot]), stringResource(R.string.pm_q_overwrite_text), stringResource(R.string.pm_overwrite),
                    { ask = null; scope.launch { session.saveSlot(a.slot) } }, stringResource(R.string.sv_cancel), { ask = null },
                )
                is Ask.Load -> GaDialog(
                    stringResource(R.string.pm_q_load, slotLabels[a.slot]), stringResource(R.string.pm_q_load_text), stringResource(R.string.sv_load),
                    { ask = null; loadNow(a.slot) }, stringResource(R.string.sv_cancel), { ask = null },
                )
                Ask.SingleHint -> GaDialog(
                    stringResource(R.string.nds_single_title), stringResource(R.string.nds_single_text), stringResource(R.string.nds_single_ok),
                    { ask = null; scope.launch { layouts.setNdsSingleHintShown() } }, null, { ask = null; scope.launch { layouts.setNdsSingleHintShown() } },
                )
                Ask.Reset -> GaDialog(
                    stringResource(R.string.rg_q_title), stringResource(R.string.rg_q_text), stringResource(R.string.rg_q_confirm),
                    { ask = null; runReset() }, stringResource(R.string.sv_cancel), { ask = null }, danger = true,
                )
                Ask.EnableRewind -> GaDialog(
                    stringResource(R.string.pm_q_rewind), stringResource(R.string.pm_q_rewind_text), stringResource(R.string.pm_rewind_on),
                    { ask = null; scope.launch { settings.setBool(SettingKeys.rewindEnabled, true) } }, stringResource(R.string.pm_rewind_not_now), { ask = null },
                )
            }
        }
    }
}

/** The in-game settings sub-pages (split out of [GameScreen], which had reached the JVM method size limit). */
@Composable
private fun GameSettingsSubPanel(
    p: Panel, settings: SettingsStore, data: xyz.goosegba.arc.core.gamedata.GameDataStore, slotLabels: List<String>, family: LayoutFamily, landscape: Boolean,
    timerCtl: TimerControls, platform: Platform, motionAutoCal: Boolean, pauseNow: () -> PauseNow, apTexts: PauseTexts,
    go: (Panel?) -> Unit, onSlotsChanged: () -> Unit, onGuardChanged: () -> Unit, onMotionAutoCalDone: () -> Unit,
) {
    when (p) {
        Panel.QuickSlots -> QuickSlotsSheet(settings, data, slotLabels, onChanged = onSlotsChanged, onDismiss = { go(Panel.Settings) })
        Panel.QuickSettings -> QuickMenuSettingsScreen(settings, family, landscape, onBack = { go(Panel.Settings) }, onGuard = { go(Panel.Guard(Panel.QuickSettings)) })
        is Panel.Guard -> GuardSettingsScreen(settings, data, onChanged = onGuardChanged, onBack = { go(p.back) })
        Panel.Timer -> TimerSettingsScreen(settings, timerCtl, onBack = { go(Panel.Settings) })
        Panel.InputDisplay -> InputDisplaySettingsScreen(settings, family, landscape, onBack = { go(Panel.Settings) })
        Panel.PerfDisplay -> PerfDisplaySettingsScreen(settings, family, landscape, onBack = { go(Panel.Settings) })
        Panel.RecBadge -> RecBadgeSettingsScreen(settings, family, landscape, onBack = { go(Panel.Settings) })
        Panel.Studio -> StudioScreen(settings, onBack = { go(Panel.Settings) }, initialFamily = family)
        Panel.Motion -> MotionSettingsScreen(settings, platform, autoCalibrate = motionAutoCal, onBack = { val q = motionAutoCal; onMotionAutoCalDone(); go(if (q) null else Panel.Settings) })
        Panel.AutoPause -> AutoPauseSettingsScreen(settings, pauseNow(), apTexts, onBack = { go(Panel.Settings) })
        else -> Unit
    }
}

@Composable
private fun rewindLine(session: GameSession, on: Boolean, keySeconds: Int): String? {
    val rec = session.runtime.rewind
    // off: the switch itself says so
    if (!on || rec == null) return null
    val max = rec.policy.maxSeconds(rec.lastSnapshotBytes)
    val line = stringResource(R.string.gs_rewind_eval_real, max)
    // the memory budget keeps less than one press of the rewind key: say what is really reachable (the cap stays)
    return if (rec.lastSnapshotBytes > 0 && max < keySeconds) line + stringResource(R.string.gs_rewind_eval_short, keySeconds, max) else line
}

/** D-124 M-8: the per-game GBA save type as the mGBA option "gba.saveType" (nothing for AUTO and other platforms). */
fun gbaSaveTypeOption(platform: Platform, data: xyz.goosegba.arc.core.gamedata.GameDataStore): Map<String, String> {
    if (platform.filterGroup != Platform.GBA) return emptyMap()
    val t = runCatching { xyz.goosegba.arc.core.gamedata.GbaSaveType.parse(data.prefs[xyz.goosegba.arc.core.gamedata.PrefsStore.GBA_SAVE_TYPE]) }
        .getOrDefault(xyz.goosegba.arc.core.gamedata.GbaSaveType.AUTO)
    return GbaSaveTypeOption.of(t)?.let { mapOf("gba.saveType" to it) } ?: emptyMap()
}

/** GbaSaveType → value of the mGBA adapter's "gba.saveType" option (cores/mgba/src/main/cpp/mgba_core.c). */
object GbaSaveTypeOption {
    fun of(t: xyz.goosegba.arc.core.gamedata.GbaSaveType): String? = when (t) {
        xyz.goosegba.arc.core.gamedata.GbaSaveType.AUTO -> null
        xyz.goosegba.arc.core.gamedata.GbaSaveType.SRAM_32K -> "sram"
        xyz.goosegba.arc.core.gamedata.GbaSaveType.SRAM_64K -> "sram512"
        xyz.goosegba.arc.core.gamedata.GbaSaveType.FLASH_64K -> "flash512"
        xyz.goosegba.arc.core.gamedata.GbaSaveType.FLASH_128K -> "flash1m"
        xyz.goosegba.arc.core.gamedata.GbaSaveType.EEPROM_8K -> "eeprom"
        xyz.goosegba.arc.core.gamedata.GbaSaveType.EEPROM_512 -> "eeprom512"
    }
}

private fun availableMemory(ctx: Context): Long {
    val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    return ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem
}

/** Finishes sessions after their screen is gone, off the main thread (D-048). */
object GameSessions {
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default)

    internal suspend fun awaitPreviousWriter(runtime: GameRuntime, id: String): Boolean {
        // Wait before ownership changes, temp-file cleanup or reading the opening SAV. A hung
        // predecessor must still lead to the existing "restart required" state.
        while (SaveWriteGate.isBusy(id)) {
            if (GameRuntime.releaseBlocked) {
                runtime.fail(GameRuntime.RELEASE_BLOCKED)
                return false
            }
            kotlinx.coroutines.withTimeoutOrNull(200) { SaveWriteGate.await(id) }
        }
        return true
    }

    private suspend fun release(runtime: GameRuntime, session: GameSession, done: () -> Unit): Boolean {
        suspend fun drain() {
            try { session.closeAndDrain() } finally { done() }
        }
        val ended = runtime.close()
        if (ended) drain() else scope.launch(Dispatchers.IO) {
            // A timeout refuses the switch but must not let a later writer touch the old files.
            runtime.awaitWorkerExit()
            drain()
        }
        return ended
    }

    fun finishInBackground(runtime: GameRuntime, session: GameSession, saveFirst: Boolean) {
        val done = SaveWriteGate.begin(session.data.contentId)
        scope.launch {
            try {
                if (saveFirst) kotlinx.coroutines.withTimeoutOrNull(3000) { session.flushSav(); session.writeResume() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                java.util.logging.Logger.getLogger("GA-save").warning("Exit save failed: " + e.javaClass.simpleName)
            } finally {
                release(runtime, session, done)
            }
        }
    }

    /**
     * E3-I: ends the session now and waits for it (the switch goes on only after the old core has really stopped and its
     * single-session gate is free). The caller has already saved. True = the core thread ended.
     */
    suspend fun finishNow(runtime: GameRuntime, session: GameSession): Boolean {
        val done = SaveWriteGate.begin(session.data.contentId)
        // Runs in this object's scope: leaving the screen while it runs never stops a half-done release.
        val job = scope.async {
            val ended = release(runtime, session, done)
            if (ended && GameSwitchProbe.failRelease) GameRuntime.probeHoldGate(true)
            ended && !GameSwitchProbe.failRelease
        }
        return job.await()
    }
}

/** Game buttons of a controller function (INPUT_SPEC §6.1). Function keys (save, load, speed, menu) have none. */
internal fun padFunctionBits(f: PadFunction): Int = when (f) {
    PadFunction.UP -> Buttons.UP; PadFunction.DOWN -> Buttons.DOWN; PadFunction.LEFT -> Buttons.LEFT; PadFunction.RIGHT -> Buttons.RIGHT
    PadFunction.A -> Buttons.A; PadFunction.B -> Buttons.B; PadFunction.L -> Buttons.L; PadFunction.R -> Buttons.R
    PadFunction.START -> Buttons.START; PadFunction.SELECT -> Buttons.SELECT; PadFunction.X -> Buttons.X; PadFunction.Y -> Buttons.Y
    else -> 0
}

/** The core failed to start. E3-I "restart needed" (an earlier core never ended) is a readable note over the boot screen. */
@Composable
private fun FailedNote(code: Int, modifier: Modifier) {
    if (code == GameRuntime.RELEASE_BLOCKED) Text(
        stringResource(R.string.sw_restart_needed), color = GaColors.Danger, fontSize = 15.sp, textAlign = TextAlign.Center,
        modifier = modifier.padding(horizontal = 24.dp).widthIn(max = 420.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xE6000000)).padding(horizontal = 14.dp, vertical = 10.dp).testTag("gameFailed"),
    ) else Text(stringResource(R.string.game_failed, code), color = GaColors.Danger, modifier = modifier.testTag("gameFailed"))
}
