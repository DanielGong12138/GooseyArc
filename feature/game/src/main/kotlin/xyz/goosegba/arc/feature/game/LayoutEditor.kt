// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.res.Configuration
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.designsystem.DialogButton
import xyz.goosegba.arc.core.designsystem.GaBottomSheet
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.designsystem.GaHintBar
import xyz.goosegba.arc.core.designsystem.GaOverlay
import xyz.goosegba.arc.core.designsystem.SheetAction
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.SettingKeys
import xyz.goosegba.arc.engine.api.Buttons
import kotlin.math.roundToInt

/*
 * Button-layout editor (INPUT_SPEC §5, UI_VISUAL_REFERENCE §5.3, ANIMATION_REFERENCE §8; S05-11).
 * Same machine and keys as the game; inside the screen the brand picture (the confirmed brand assets,
 * D-036) replaces the restricted legacy background (R-02). A scrollable toolbar at the top (movable to
 * the bottom with ⇅) holds the original actions. The page opens without a transition (A-13).
 */

private val ROUND_FACE = setOf(PadKey.A, PadKey.B, PadKey.X, PadKey.Y)

/**
 * Batch 5 (X-NDS-P7): editing the keys of one NDS portrait preset, opened inside the game (the session keeps
 * its state, the game is held). The preset body and the current screens are drawn under the keys; the
 * result is saved for this preset only; "调整双屏" switches to the dual-screen editor.
 */
class PresetEditTarget(
    val kind: NdsLayoutKind,
    /** The preset for the current view, in px. */
    val geometry: NdsPortraitPresets.Geometry,
    /** The screens as they are now (including any adjusted position). */
    val screens: Map<NdsScreen, ScreenRect?>,
    val onScreens: () -> Unit,
) {
    val defaults get() = PadLayout(geometry.keys)
}

/**
 * Editor upgrade (X-EDIT-06): the two NDS screens as independent edit objects, when the editor is opened inside a game
 * (positions are stored per game, orientation and layout, like the dual-screen adjust). [defaults] are the layout's own
 * places (for size percentages and reset); [onSave] receives only edited LCDs in [viewport] px (null = reset).
 */
class NdsScreenEditTarget(
    val current: Map<NdsScreen, ScreenRect?>,
    val defaults: Map<NdsScreen, ScreenRect?>,
    val onSave: (Map<NdsScreen, ScreenRect?>) -> Unit,
    /** Swap state of this layout (written to exported layout files). */
    val swapped: Boolean = false,
    /** E4-E: drawing order, bottom-most first; the top-most screen is hit first (PIP: the floating screen). */
    val order: List<NdsScreen> = listOf(NdsScreen.TOP, NdsScreen.BOTTOM),
    /** E4-E: allowed width of a screen in px (PIP limits), null = the editor's own limits. */
    val widthRange: (NdsScreen) -> ClosedFloatingPointRange<Float>? = { null },
    /** E4-E: the floating screen in PIP (drawn on top with the accent frame and named 副屏), null otherwise. */
    val subOf: NdsScreen? = null,
    /** E4-E: the stored floating-screen opacity of PIP (exported, replaced by an import on save); null for other layouts. */
    val pipAlpha: Int? = null,
    val onPipAlpha: (Int) -> Unit = {},
    val viewport: IntSize = IntSize.Zero,
)

// Preserve the exact edit and its viewport. A fold or split-screen resize can
// deliver the new constraints before the game publishes its new LCD rectangles.
// Reproject from the original, never from a previous, possibly clamped preview.
internal class NdsEditorDraft private constructor(private val changes: Map<NdsScreen, Edit>) {
    constructor() : this(emptyMap())
    private data class Edit(val rect: ScreenRect?, val size: IntSize)
    val dirty get() = changes.isNotEmpty()

    fun edit(target: NdsScreenEditTarget, screen: NdsScreen, rect: ScreenRect): NdsEditorDraft {
        if (target.viewport.width <= 0 || target.viewport.height <= 0) return this
        if (rect == target.current[screen]) return NdsEditorDraft(changes - screen)
        val change = Edit(rect.takeUnless { it == target.defaults[screen] }, target.viewport)
        return NdsEditorDraft(changes + (screen to change))
    }

    fun pending(target: NdsScreenEditTarget): Map<NdsScreen, ScreenRect?> {
        val size = target.viewport
        if (!dirty || size.width <= 0 || size.height <= 0) return emptyMap()
        return changes.mapValues { (_, edit) ->
            val rect = edit.rect ?: return@mapValues null
            if (size == edit.size) return@mapValues rect
            // Round only after projecting. An intermediate .3f gives 450.00003
            // instead of 450 px and can shift the central digitizer cell by one.
            val x = size.width.toDouble() / edit.size.width
            val y = size.height.toDouble() / edit.size.height
            fitted(size, (rect.cx * x).toFloat(), (rect.cy * y).toFloat(), (rect.width * x).toFloat())
        }
    }

    fun preview(target: NdsScreenEditTarget): Map<NdsScreen, ScreenRect?> = if (!dirty) target.current
        else target.current + pending(target).mapValues { (screen, rect) -> rect ?: target.defaults[screen] }

    companion object {
        // Integer slider percentages can round above the largest 4:3 rectangle.
        fun fitted(size: IntSize, cx: Float, cy: Float, width: Float): ScreenRect {
            val w = minOf(width, size.width.toFloat(), size.height * 4f / 3f)
            val h = minOf(w * .75f, size.height.toFloat())
            return ScreenRect((cx - w / 2).coerceIn(0f, size.width - w),
                (cy - h / 2).coerceIn(0f, size.height - h), w, h)
        }
    }
}

/** What waits for the "unsaved changes" answer (editor phase 3): a direction switch or an import. */
private sealed interface Guarded {
    data class Switch(val landscape: Boolean) : Guarded
    data object Import : Guarded
    /** E3-F: another layout of this family / direction (original, left hand, right hand, mirrored). */
    data class Variant(val v: LayoutVariant) : Guarded
}

/** E3-F mirror preview: the layout before mirroring and the chosen options (nothing is stored until the player saves). */
private data class MirrorDraft(val original: PadLayout, val only: Set<String>?, val picture: Boolean, val showOriginal: Boolean = false)

private const val SCREEN_MAIN = "screen:main"
private const val SCREEN_TOP = "screen:top"
private const val SCREEN_BOTTOM = "screen:bottom"
private fun keyOfId(id: String) = PadKey.entries.firstOrNull { it.name == id }
private fun ndsId(s: NdsScreen) = if (s == NdsScreen.TOP) SCREEN_TOP else SCREEN_BOTTOM
private fun ndsOf(id: String) = when (id) { SCREEN_TOP -> NdsScreen.TOP; SCREEN_BOTTOM -> NdsScreen.BOTTOM; else -> null }

/** Size limits of a game picture in the editor, as a percentage of its default width. */
private const val SCREEN_MIN_PERCENT = 40

@OptIn(ExperimentalComposeUiApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun LayoutEditorScreen(
    initialFamily: LayoutFamily,
    settings: SettingsStore,
    layouts: LayoutStore,
    onClose: () -> Unit,
    preset: PresetEditTarget? = null,
    /** In-game NDS editing: the two screens can be selected, moved and resized (null elsewhere). */
    ndsScreens: NdsScreenEditTarget? = null,
    /** NDS layout shown in the title ("布局方案 ⑤ · NDS · 双屏满宽"); null outside NDS. */
    ndsKind: NdsLayoutKind? = preset?.kind,
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var family by remember { mutableStateOf(initialFamily) }
    val platform = family.platform
    val scope = rememberCoroutineScope()
    val opacity by settings.int(SettingKeys.opacity).collectAsState(initial = SettingKeys.opacity.default)
    val padSkin = rememberPadSkin(settings)
    val gridOn by layouts.gridOn.collectAsState(initial = false)
    val reduceMotion by settings.bool(SettingKeys.reduceMotion).collectAsState(initial = false)
    var work by remember { mutableStateOf<PadLayout?>(null) }
    /** Per object: centre before it was enlarged against an edge, and the centre the last resize left it at. */
    var homes by remember(ndsScreens?.viewport) { mutableStateOf(mapOf<String, Pair<Offset, Offset>>()) }
    var saved by remember { mutableStateOf<PadLayout?>(null) }
    val ndsSession = remember(landscape, ndsKind, ndsScreens?.swapped) { Any() }
    val activeSession by rememberUpdatedState(ndsSession)
    var ndsDraft by remember(ndsSession) { mutableStateOf(NdsEditorDraft()) }
    val ndsLatest by rememberUpdatedState(ndsScreens)
    fun ndsWork() = ndsLatest?.let { ndsDraft.preview(it) }.orEmpty()
    var alphaWork by remember(ndsSession, ndsScreens?.pipAlpha) { mutableStateOf(ndsScreens?.pipAlpha) }
    var alphaSaved by remember(ndsSession, ndsScreens?.pipAlpha) { mutableStateOf(ndsScreens?.pipAlpha) }
    var selected by remember { mutableStateOf<String?>(null) }
    /** id of the added key being renamed (owner 2026-12-02) */
    var renaming by remember { mutableStateOf<String?>(null) }
    var panelMode by remember { mutableStateOf(PanelMode.EXPANDED) }
    var more by remember { mutableStateOf(false) }
    var confirmExit by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<String?>(null) }
    var sheet by remember { mutableStateOf<CustomKind?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    var canvas by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    // Editor phase 3: layout scheme menu (竖屏 / 横屏 / 导入), the unsaved-changes guard before a switch or an import,
    // and the import flow: parsed file -> (direction asked when the file has none) -> direction switch -> preview draft
    // -> nothing is stored until the player saves.
    var schemeMenu by remember { mutableStateOf(false) }
    var guard by remember { mutableStateOf<Guarded?>(null) }
    var pendingImport by remember { mutableStateOf<LayoutFile.Result.Ok?>(null) }
    var importTarget by remember { mutableStateOf<Boolean?>(null) }
    var importPreview by remember { mutableStateOf<LayoutFile.Result.Ok?>(null) }
    var importError by remember { mutableStateOf<String?>(null) }
    var bgPage by remember { mutableStateOf(false) }
    // E3-F: which layout of this family / direction is edited (and used), the mirror preview and its undo.
    var variant by remember { mutableStateOf<LayoutVariant?>(null) }
    var variantFor by remember { mutableStateOf<String?>(null) }
    var standardNow by remember { mutableStateOf<PadLayout?>(null) }
    var mirror by remember { mutableStateOf<MirrorDraft?>(null) }
    var mirrorPick by remember { mutableStateOf<String?>(null) }
    var undoOriginal by remember { mutableStateOf<PadLayout?>(null) }
    var confirmReplace by remember { mutableStateOf(false) }
    // the editor fills the window: until its canvas is measured (it is drawn once a layout is loaded) the window is used
    val win = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    val edCanvas = if (canvas.width > 0) rememberLayoutCanvas(canvas.width.toFloat(), canvas.height.toFloat()) else rememberLayoutCanvas(win.width.toFloat(), win.height.toFloat())
    val edCanvasNow by rememberUpdatedState(edCanvas)
    val mirrorSaved by remember(family, landscape, preset?.kind) {
        if (preset != null) layouts.presetVariantSaved(preset.kind, LayoutVariant.MIRROR) else layouts.variantSaved(family, landscape, LayoutVariant.MIRROR)
    }.collectAsState(initial = false)
    // Unsaved draft of this layout, kept across an Activity re-creation (process death, system-driven re-creation).
    var draft by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    // Which layout (family / direction / preset) the stored copy was last loaded for: an import waits for it, so the
    // (asynchronous) load after a direction switch can never overwrite the imported draft.
    var loadedFor by remember { mutableStateOf<String?>(null) }
    val ctx = LocalContext.current
    // The editor owns the direction while it is open: it starts locked to the direction it was opened in, a scheme choice
    // switches it, and closing the editor hands control back to the game / global rule (the setting is never written).
    val entryLandscape = remember { landscape }
    DisposableEffect(Unit) {
        if (OrientationRequests.editor.value == null) OrientationRequests.editor(entryLandscape)
        onDispose { OrientationRequests.editor(null) }
    }
    val msgExported = stringResource(R.string.ed_exported)
    val msgExportFail = stringResource(R.string.ed_export_failed)
    val msgImported = stringResource(R.string.ed_imported)
    val msgUnreadable = stringResource(R.string.ed_import_unreadable)
    val errUnreadable = stringResource(R.string.ep_import_err_unreadable)
    val errFamily = stringResource(R.string.ep_import_err_family)
    val errNew = stringResource(R.string.ep_import_err_new)
    fun familyName(f: String) = when (f) { "GB" -> "GB / GBC"; else -> f }
    fun exportTo(uri: Uri) = scope.launch {
        val s = saved ?: work ?: return@launch
        val vw = canvas.width.toFloat(); val vh = canvas.height.toFloat()
        val nds = if (ndsScreens != null && vw > 0f && vh > 0f) LayoutFile.NdsPart(
            ndsKind, ndsScreens.swapped,
            ndsScreens.current.mapNotNull { (k, r) -> r?.let { k to NdsScreens.toNorm(it, vw, vh) } }.toMap(),
            alphaSaved,
        ) else null
        val ok = withContext(Dispatchers.IO) {
            val bgs = Backgrounds.get(ctx).state.value
            // only a background set for exactly this platform and direction travels with the layout (by local id)
            val ref = bgs.assign[BgScope(family, landscape).key]?.let { p -> bgs.image(p.id)?.let { LayoutFile.BgRef(it.id, it.name) } }
            runCatching { ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(LayoutFile.encode(family, landscape, s, preset?.kind ?: ndsKind, nds, ref, variant ?: LayoutVariant.STANDARD).toByteArray()) } }.isSuccess
        }
        hint = if (ok) msgExported else msgExportFail
    }
    fun importFrom(uri: Uri) = scope.launch {
        val text = withContext(Dispatchers.IO) {
            runCatching {
                ctx.contentResolver.openInputStream(uri)!!.use { ins ->
                    val b = ins.readNBytesCompat(LayoutFile.MAX_BYTES + 1)
                    if (b.size > LayoutFile.MAX_BYTES) null else b.toString(Charsets.UTF_8)
                }
            }.getOrNull()
        }
        when (val r = LayoutFile.decode(text, family)) {
            is LayoutFile.Result.Ok -> { pendingImport = r; importTarget = r.landscape }
            is LayoutFile.Result.WrongFamily -> importError = errFamily.format(familyName(r.family), familyName(family.name))
            is LayoutFile.Result.TooNew -> importError = errNew.format(r.version)
            LayoutFile.Result.Unreadable -> importError = errUnreadable
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> if (uri != null) exportTo(uri) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) importFrom(uri) }

    GameScreenPart { // REVIEW-GPQ-03: own method (ART compiles methods under 10,000 code units only)
        fun keyScreensNow(): List<ScreenRect> = if (ndsScreens != null) ndsWork().values.filterNotNull() else preset?.screens?.values?.filterNotNull() ?: emptyList()
        LaunchedEffect(family, landscape, preset?.kind, variant) {
            val defaults = preset?.defaults ?: PadLayout.default(family, landscape)
            // E3-F: the layout in use for this family / direction (read again when they change; kept while it is the same)
            val slot = ActiveLayouts.slot(family, landscape, preset?.kind)
            val v = variant.takeIf { variantFor == slot } ?: (ActiveLayouts.decode(settings.text(ActiveLayouts.KEY).first())[slot] ?: LayoutVariant.STANDARD)
            // a new slot (direction / preset changed): adopt its layout choice. When that changes [variant] this effect is
            // restarted with it; when it is the same variant nothing restarts it, so it loads now (E3-F regression fix).
            if (variant != v || variantFor != slot) { val restart = variant != v; variantFor = slot; variant = v; if (restart) return@LaunchedEffect }
            // D-133 UI-D01 / UI-D02: a layout never saved opens as the default fitted to this view (as the game shows it)
            val std = if (preset != null) layouts.presetLayout(preset.kind, preset.defaults).first()
                else if (layouts.isCustom(family, landscape).first()) layouts.layout(family, landscape).first()
                else FittedLayouts.fitted(family, landscape, kotlinx.coroutines.withTimeoutOrNull(3_000) { androidx.compose.runtime.snapshotFlow { edCanvasNow }.first { it.w > 0f && (it.w > it.h) == landscape } } ?: edCanvasNow,
                    keyScreensNow().takeIf { it.isNotEmpty() }, if (ndsScreens != null) ndsWork()[NdsScreen.BOTTOM] else null)
            standardNow = std
            PadTestHook.editorStd = Triple(family, landscape, std)
            val l = if (v == LayoutVariant.STANDARD) std else
                (if (preset != null) layouts.presetVariantLayout(preset.kind, v, defaults).first() else layouts.variantLayout(family, landscape, v).first())
                    ?: builtVariant(family, landscape, v, std, (kotlinx.coroutines.withTimeoutOrNull(3_000) { androidx.compose.runtime.snapshotFlow { edCanvasNow }.first { it.w > 0f && (it.w > it.h) == landscape } } ?: edCanvasNow), preset?.kind, preset?.geometry, keyScreensNow()) ?: std
            val key = "${family.name}/$landscape/${preset?.kind?.name}/${v.name}"
            val restored = draft?.takeIf { it.startsWith(key + "\n") }?.let { PadLayout.fromJson(it.substringAfter('\n'), defaults) }
            saved = l; work = restored ?: l
            mirror = null; undoOriginal = null
            // a selection that does not exist in this layout is dropped
            selected = null
            homes = emptyMap()
            loadedFor = "${family.name}/$landscape/${preset?.kind?.name}"
        }
    }
    val hidden = if (preset != null) setOf(PadKey.MENU) else emptySet()
    val layout = work ?: return
    val unsaved = layout != saved || ndsDraft.dirty || alphaWork != alphaSaved
    SideEffect { draft = if (layout != saved) "${family.name}/$landscape/${preset?.kind?.name}/${variant?.name}\n" + layout.toJson() else null }
    fun requestExit() { if (unsaved) confirmExit = true else onClose() }
    BackHandler { if (more) more = false else if (schemeMenu) schemeMenu = false else if (mirror != null) { work = mirror!!.original; mirror = null } else requestExit() }
    val msgSelect = stringResource(R.string.ed_select_first)
    val msgOnlyCustom = stringResource(R.string.ed_only_custom)
    val msgSaved = stringResource(R.string.ed_saved)
    val msgSaveFirst = stringResource(R.string.ep_save_first)
    val msgMirrorSaved = stringResource(R.string.ep_mirror_saved)
    val msgMirrorReplaced = stringResource(R.string.ep_mirror_replaced)
    val msgMirrorRestored = stringResource(R.string.ep_mirror_restored)
    val msgNoOneHand = stringResource(R.string.ep_variant_unsupported)
    val turboPrefix = stringResource(R.string.ed_turbo_prefix)
    val dens = androidx.compose.ui.platform.LocalDensity.current
    val d = dens.density
    val cutTop = WindowInsets.displayCutout.getTop(dens).toFloat()
    val viewport = ndsScreens?.viewport ?: canvas
    val w = viewport.width.toFloat(); val h = viewport.height.toFloat()

    fun update(f: (PadLayout) -> PadLayout) { work = f(work ?: return) }

    // ---- E3-F mirror: positions only, on the editor's real canvas (cutout band); the original is kept for cancel ------
    fun mirrored(m: MirrorDraft) = LayoutMirror.mirror(m.original, landscape, edCanvas, m.only, m.picture && family != LayoutFamily.NDS)
    fun startMirror() {
        val o = work ?: return
        mirrorPick = selected?.takeIf { id -> keyOfId(id) != null || o.custom.any { it.id == id } }
        val m = MirrorDraft(o, null, false)
        mirror = m; work = mirrored(m); selected = null
    }
    fun setMirror(m: MirrorDraft) { mirror = m; work = if (m.showOriginal) m.original else mirrored(m) }

    // ---- edit objects: keys (PadKey name or custom id) and pictures -------------------------------------------------
    val keyScreens: List<ScreenRect> = if (ndsScreens != null) ndsWork().values.filterNotNull() else preset?.screens?.values?.filterNotNull() ?: emptyList()
    fun slots(l: PadLayout = work ?: layout) = if (w <= 0f) emptyList() else resolveSlots(l, family, landscape, w, h, d, opacity / 100f, hidden, keyScreens)
    fun mainDefault() = machineGeometry(w, h, d, platform, landscape, cutTop = cutTop).screen
    fun mainRect(l: PadLayout = work ?: layout) = machineGeometry(w, h, d, platform, landscape, cutTop = cutTop, screen = l.screen).screen
    /** Editable pictures as rectangles in px: the GB / GBA picture, or the two NDS screens when a game supplied them. */
    fun pictures(): Map<String, androidx.compose.ui.geometry.Rect> = when {
        w <= 0f -> emptyMap()
        family != LayoutFamily.NDS -> mapOf(SCREEN_MAIN to mainRect())
        // in drawing order (bottom-most first), so a hit test from the end finds the top-most picture (E4-E PIP)
        ndsScreens != null -> ndsWork().let { screens -> ndsScreens.order.mapNotNull { s -> screens[s]?.let { ndsId(s) to androidx.compose.ui.geometry.Rect(it.left, it.top, it.right, it.bottom) } }.toMap() }
        else -> emptyMap()
    }
    fun defaultWidth(id: String): Float = when (id) {
        SCREEN_MAIN -> mainDefault().width
        else -> ndsOf(id)?.let { ndsScreens?.defaults?.get(it)?.width } ?: 1f
    }
    fun hit(p: Offset): String? {
        val k = slots().filter { it.rect.inflate(10f * d).contains(p) }.minByOrNull { (it.center - p).getDistance() }?.id
        return k ?: pictures().entries.lastOrNull { it.value.contains(p) }?.key
    }
    fun keyOf(id: String) = keyOfId(id)
    fun placementOf(l: PadLayout, id: String): Placement? = keyOf(id)?.let { l.keys[it] } ?: l.custom.firstOrNull { it.id == id }?.place
    fun withPlacement(l: PadLayout, id: String, p: Placement): PadLayout {
        val k = keyOf(id)
        return if (k != null) l.copy(keys = l.keys + (k to p)) else l.copy(custom = l.custom.map { if (it.id == id) it.copy(place = p) else it })
    }
    fun halfSize(id: String, scale: Float): Pair<Float, Float> {
        val (bw, bh) = keyOf(id)?.let { PadSizes.of(it, landscape) } ?: PadSizes.custom(landscape)
        val upright = keyOf(id) == PadKey.FF && placementOf(work ?: layout, id)?.vertical == true
        return if (upright) bh * d * scale / 2f to bw * d * scale / 2f else bw * d * scale / 2f to bh * d * scale / 2f
    }
    /** Moves an object so that its centre is [c] (px), clamped inside the view; grid snapping as in the original editor. */
    fun moveTo(id: String, c: Offset, snap: Boolean) {
        val grid = 16f * d
        fun snapped(v: Float, lo: Float, hi: Float): Float {
            var x = v.coerceIn(lo, hi)
            if (snap && gridOn) { val g = (x / grid).roundToInt() * grid; if (kotlin.math.abs(g - x) < grid * 0.3f) x = g.coerceIn(lo, hi) }
            return x
        }
        when {
            id == SCREEN_MAIN -> {
                val r = mainRect()
                val nx = snapped(c.x, r.width / 2f, w - r.width / 2f); val ny = snapped(c.y, r.height / 2f, h - r.height / 2f)
                update { it.copy(screen = NormScreen(nx / w, ny / h, r.width / w)) }
            }
            ndsOf(id) != null && ndsScreens != null -> {
                val s = ndsOf(id)!!; val old = ndsWork()[s] ?: return
                val r = NdsEditorDraft.fitted(viewport, old.cx, old.cy, old.width)
                val nx = snapped(c.x, r.width / 2f, w - r.width / 2f); val ny = snapped(c.y, r.height / 2f, h - r.height / 2f)
                ndsDraft = ndsDraft.edit(ndsScreens, s, ScreenRect(nx - r.width / 2f, ny - r.height / 2f, r.width, r.height))
            }
            else -> {
                val p = placementOf(work ?: layout, id) ?: return
                val (hx, hy) = halfSize(id, p.scale)
                update { l -> withPlacement(l, id, p.copy(cx = snapped(c.x, hx, w - hx) / w, cy = snapped(c.y, hy, h - hy) / h)) }
            }
        }
    }
    fun centreOf(id: String): Offset? = pictures()[id]?.center ?: slots().firstOrNull { it.id == id }?.center
    fun sizePercent(id: String): Int = when {
        pictures().containsKey(id) -> ((pictures().getValue(id).width / defaultWidth(id)) * 100f).roundToInt()
        else -> ((placementOf(work ?: layout, id)?.scale ?: 1f) * 100f).roundToInt()
    }
    fun sizeRange(id: String): IntRange = if (pictures().containsKey(id)) {
        val r = pictures().getValue(id); val dw = defaultWidth(id); val aspect = r.width / r.height
        val fit = ((minOf(w, h * aspect) / dw) * 100f).roundToInt()
        val pip = ndsOf(id)?.let { ndsScreens?.widthRange?.invoke(it) }
        if (pip == null) SCREEN_MIN_PERCENT..fit.coerceAtLeast(SCREEN_MIN_PERCENT + 1)
        else {
            // E4-E PIP: the screen's own width limits (px), still wholly inside the view
            val lo = kotlin.math.ceil(pip.start / dw * 100f).toInt(); val hi = minOf(fit, (pip.endInclusive / dw * 100f).toInt())
            lo..hi.coerceAtLeast(lo + 1)
        }
    } else (PadLayout.MIN_SCALE * 100).roundToInt()..(PadLayout.MAX_SCALE * 100).roundToInt()
    fun resize(id: String, pct: Float) {
        val range = sizeRange(id)
        val v = pct.coerceIn(range.first.toFloat(), range.last.toFloat())
        when {
            id == SCREEN_MAIN -> { val c = mainRect().center; update { it.copy(screen = NormScreen(c.x / w, c.y / h, mainDefault().width * v / 100f / w)) } }
            ndsOf(id) != null && ndsScreens != null -> {
                val s = ndsOf(id)!!; val r = ndsWork()[s] ?: return
                val next = NdsEditorDraft.fitted(viewport, r.cx, r.cy, defaultWidth(id) * v / 100f)
                ndsDraft = ndsDraft.edit(ndsScreens, s, next)
            }
            else -> {
                val p = placementOf(work ?: layout, id) ?: return
                update { l -> withPlacement(l, id, p.copy(scale = v / 100f)) }
            }
        }
    }
    /**
     * Resizes around the object's centre; the range is clamped. Near an edge a larger object is pushed inward only as far
     * as needed, and its "home" centre is remembered: making it smaller again (gesture or slider) brings it back there, so
     * resizing never makes an object drift. The home is used only while the object is still where the last resize left
     * it; any move (drag, nudge, reset, import) starts a new one.
     */
    fun setSizePercent(id: String, pct: Float) {
        val before = centreOf(id)
        val home = homes[id]?.takeIf { before != null && (it.second - before).getDistance() < 0.5f }?.first ?: before
        resize(id, pct)
        if (home != null) {
            moveTo(id, home, snap = false)
            centreOf(id)?.let { homes = homes + (id to (home to it)) }
        }
    }
    /** Turns the fast-forward dial between horizontal and upright, around its centre (kept on screen). */
    fun rotate(id: String) {
        if (keyOf(id) != PadKey.FF) return
        val p = placementOf(work ?: layout, id) ?: return
        val c = centreOf(id)
        update { l -> withPlacement(l, id, p.copy(vertical = !p.vertical)) }
        homes = homes - id
        c?.let { moveTo(id, it, snap = false) }
    }
    fun opacityPercent(id: String): Int? = when {
        pictures().containsKey(id) -> null
        keyOf(id) == PadKey.FF -> (((layout.ffAlpha ?: layout.keys[PadKey.FF]?.alpha) ?: opacity / 100f) * 100f).roundToInt()
        else -> (((placementOf(work ?: layout, id)?.alpha) ?: opacity / 100f) * 100f).roundToInt()
    }
    fun setOpacity(id: String, pct: Int) {
        val a = (pct / 100f).coerceIn(0f, 1f)
        if (keyOf(id) == PadKey.FF) { update { it.copy(ffAlpha = a) }; return }
        val p = placementOf(work ?: layout, id) ?: return
        update { l -> withPlacement(l, id, p.copy(alpha = a)) }
    }
    fun nudge(id: String, dx: Int, dy: Int) { centreOf(id)?.let { moveTo(id, it + Offset(dx * d, dy * d), snap = false) } }

    // names for "当前选中：…"
    val nameDpad = stringResource(when (padSkin.dpad) {
        DpadStyle.CROSS -> R.string.dpad_cross; DpadStyle.DISC -> R.string.dpad_disc; DpadStyle.STICK -> R.string.dpad_stick
        DpadStyle.FACETED -> R.string.dpad_faceted; DpadStyle.DISC_CROSS -> R.string.dpad_disc_cross; DpadStyle.METAL -> R.string.dpad_metal
        DpadStyle.OUTLINE -> R.string.dpad_outline; DpadStyle.GOOSEY -> R.string.dpad_goosey
    })
    val names = mapOf(
        PadKey.FF.name to stringResource(R.string.ep_ff), PadKey.REWIND.name to stringResource(R.string.ep_rewind),
        PadKey.MENU.name to stringResource(R.string.ep_menu), PadKey.SWAP.name to stringResource(R.string.ep_swap),
        PadKey.L.name to stringResource(R.string.ep_shoulder, "L"), PadKey.R.name to stringResource(R.string.ep_shoulder, "R"),
        PadKey.DPAD.name to nameDpad,
        SCREEN_MAIN to stringResource(R.string.ep_game_screen), SCREEN_TOP to stringResource(R.string.ep_nds_top), SCREEN_BOTTOM to stringResource(R.string.ep_nds_bottom),
    )
    val fmtKey = stringResource(R.string.ep_key, "%s"); val fmtTurbo = stringResource(R.string.ep_turbo, "%s"); val fmtCombo = stringResource(R.string.ep_combo, "%s")
    fun autoName(c: CustomKey): String =
        when (c.kind) { CustomKind.TURBO -> fmtTurbo.format(c.label.removePrefix(turboPrefix)); CustomKind.COMBO -> fmtCombo.format(c.label); CustomKind.BUTTON -> fmtKey.format(c.label) }
    // a renamed key shows its name and, after it, what it does
    fun nameOf(id: String): String = names[id] ?: keyOf(id)?.let { fmtKey.format(it.label) } ?: layout.custom.firstOrNull { it.id == id }?.let { c ->
        c.name?.let { "「$it」 · ${autoName(c)}" } ?: autoName(c)
    } ?: id

    suspend fun persist() {
        val l = work ?: return
        // Only what changed is written: editing the NDS screens leaves the key layout untouched (and vice versa).
        if (l != saved) {
            when (val v = variant ?: LayoutVariant.STANDARD) {
                LayoutVariant.STANDARD -> if (preset != null) layouts.savePreset(preset.kind, l) else layouts.save(family, landscape, l)
                else -> if (preset != null) layouts.savePresetVariant(preset.kind, v, l) else layouts.saveVariant(family, landscape, v, l)
            }
            saved = l
        }
        // Saving key positions can suspend while a rotation changes the active
        // screen slots. Only a resize within the same session can reuse the draft.
        if (ndsScreens != null && ndsSession !== activeSession) return
        if (ndsDraft.dirty) ndsLatest?.let { target ->
            val pending = ndsDraft.pending(target)
            if (pending.isNotEmpty()) {
                target.onSave(pending)
                ndsDraft = NdsEditorDraft()
            }
        }
        if (ndsScreens != null && alphaWork != alphaSaved) { alphaWork?.let { ndsScreens.onPipAlpha(it) }; alphaSaved = alphaWork }
    }
    GameScreenPart { // REVIEW-GPQ-03: own method (ART compiles methods under 10,000 code units only)
        fun save() = scope.launch {
            // an imported layout that names a background present on this device uses it for this platform and direction
            importPreview?.background?.let { ref ->
                val bs = Backgrounds.get(ctx); val sc = BgScope(family, landscape)
                if (bs.state.value.image(ref.id) != null) bs.assign(sc, bs.state.value.assign[sc.key]?.takeIf { it.id == ref.id } ?: BgPlacement(ref.id))
            }
            persist(); importPreview = null; hint = msgSaved
        }
        fun discard() { work = saved; ndsDraft = NdsEditorDraft(); alphaWork = alphaSaved; importPreview = null; selected = null; mirror = null }
        fun openImport() {
            LayoutFileTestHook.importUri?.let { importFrom(it) } ?: importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
        /** Switches the edited direction (the page is not rebuilt when it is already that direction). */
        fun switchTo(l: Boolean) { if (l != landscape) { selected = null; OrientationRequests.editor(l) } }
        fun pickVariant(v: LayoutVariant) {
            selected = null; mirror = null
            scope.launch { setActiveVariant(settings, family, landscape, preset?.kind, v) }
            variant = v
        }
        fun perform(g: Guarded) = when (g) { is Guarded.Switch -> switchTo(g.landscape); Guarded.Import -> openImport(); is Guarded.Variant -> pickVariant(g.v) }
        fun guarded(g: Guarded) {
            if (g is Guarded.Switch && g.landscape == landscape) return
            if (g is Guarded.Variant && g.v == variant) return
            if (unsaved) guard = g else perform(g)
        }
        // A parsed import becomes the draft once the editor shows its direction (after an automatic switch if needed).
        LaunchedEffect(pendingImport, importTarget, landscape, loadedFor, viewport) {
            val r = pendingImport ?: return@LaunchedEffect
            val target = importTarget ?: return@LaunchedEffect
            if (target != landscape) { switchTo(target); return@LaunchedEffect }
            if (loadedFor != "${family.name}/$landscape/${preset?.kind?.name}" || w <= 0 || h <= 0) return@LaunchedEffect
            mirror = null
            work = PadLayout.fromJson(r.json, preset?.defaults ?: PadLayout.default(family, landscape))
            val n = r.nds
            // E4-E: PIP places are not applied to the eight standard layouts nor theirs to PIP (the standard layouts keep
            // their import as before). Keep saved positions in their original slots across swaps.
            val pipMismatch = n != null && n.kind != null && ((n.kind == NdsLayoutKind.PIP) != (ndsKind == NdsLayoutKind.PIP))
            if (ndsScreens != null && n != null && n.screens.isNotEmpty() && !pipMismatch) {
                val roles = if (ndsKind != NdsLayoutKind.SINGLE && n.swapped != ndsScreens.swapped) n.screens.mapKeys { (k, _) -> NdsScreens.other(k) } else n.screens
                for ((k, v) in roles) ndsDraft = ndsDraft.edit(ndsScreens, k, NdsScreens.fromNorm(v, w, h))
            }
            if (ndsScreens?.pipAlpha != null && n?.pipAlpha != null && n.kind == NdsLayoutKind.PIP) alphaWork = n.pipAlpha
            selected = null; homes = emptyMap()
            importPreview = r; pendingImport = null; importTarget = null
        }
        // The gesture handler lives across compositions: it reaches the current layout through these.
        val gHit by rememberUpdatedState<(Offset) -> String?>({ hit(it) })
        val gCentre by rememberUpdatedState<(String) -> Offset?>({ centreOf(it) })
        val gMove by rememberUpdatedState<(String, Offset) -> Unit>({ id, c -> moveTo(id, c, snap = true) })
        val gSize by rememberUpdatedState<(String) -> Int>({ sizePercent(it) })
        val gSetSize by rememberUpdatedState<(String, Float) -> Unit>({ id, v -> setSizePercent(id, v) })

        Box(Modifier.fillMaxSize().background(Color.Black).testTag("layoutEditor")) {
            val customBg = rememberBackground(family, landscape)
            if (preset == null) Machine(platform, landscape, Modifier.fillMaxSize(), screen = if (family == LayoutFamily.NDS) null else layout.screen, background = customBg) { BootScreen(platform) }
            else Box(Modifier.fillMaxSize().background(NdsBackground)) { BackgroundLayer(customBg); NdsPresetBody(preset.geometry, preset.kind) }
            if (ndsScreens != null) PresetEditorScreens(ndsWork(), ndsScreens.order, ndsScreens.subOf)
            else if (preset != null) PresetEditorScreens(preset.screens)
            val measurer = rememberTextMeasurer(16)
            Canvas(
                Modifier.fillMaxSize().onSizeChanged { canvas = it }.testTag("editorCanvas")
                    // Unified gestures (X-EDIT-04): one finger selects / moves, two fingers resize the selected object around its
                    // centre. The object is locked when the second finger lands, until every finger is up; lifting one finger
                    // ends the resize without moving anything (no jump). Nothing here reaches a core.
                    // A finger landing does not select yet: a pinch always resizes the object already selected, wherever the
                    // two fingers are (also both on the picture or on another key).
                    // One finger selects on tap or once it moves the object.
                    .pointerInput(family, landscape, ndsScreens?.viewport) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val hitId = gHit(down.position)
                            val before = selected
                            val startCentre = hitId?.let { gCentre(it) }
                            var moved = false
                            var pinch = false
                            var pinchOver = false
                            var target: String? = null
                            var startDist = 1f
                            var startPct = 100f
                            while (true) {
                                val ev = awaitPointerEvent()
                                val pressed = ev.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break
                                if (pressed.size >= 2 && !pinchOver) {
                                    val a = pressed[0].position; val b = pressed[1].position
                                    if (!pinch) {
                                        pinch = true
                                        // Owner (editor phase 3): once something is selected, two fingers anywhere resize it.
                                        // Only with nothing selected do the fingers pick the object (both on one, else the first).
                                        val second = gHit(b)
                                        target = before ?: (if (hitId != null && hitId == second) hitId else hitId ?: second ?: gHit((a + b) / 2f))
                                        selected = target
                                        startDist = (a - b).getDistance().coerceAtLeast(1f)
                                        startPct = target?.let { gSize(it).toFloat() } ?: 100f
                                    } else target?.let { gSetSize(it, startPct * (a - b).getDistance() / startDist) }
                                    ev.changes.forEach { it.consume() }
                                } else if (pressed.size == 1) {
                                    if (pinch) pinchOver = true // the remaining finger does nothing until a new gesture
                                    else if (hitId != null && startCentre != null) {
                                        val c = pressed[0]
                                        val total = c.position - down.position
                                        if (moved || total.getDistance() > viewConfiguration.touchSlop) {
                                            if (!moved) selected = hitId
                                            moved = true
                                            gMove(hitId, startCentre + total)
                                        }
                                        c.consume()
                                    }
                                }
                            }
                            if (!pinch) selected = hitId // a tap or a drag selects what is under the finger; a tap on empty space clears
                        }
                    },
            ) {
                if (gridOn) {
                    val g = 16f * density
                    var i = 0
                    var x = 0f
                    while (x < size.width) { drawLine(Color.White.copy(alpha = if (i % 4 == 0) 0.10f else 0.04f), Offset(x, 0f), Offset(x, size.height)); x += g; i++ }
                    i = 0
                    var y = 0f
                    while (y < size.height) { drawLine(Color.White.copy(alpha = if (i % 4 == 0) 0.10f else 0.04f), Offset(0f, y), Offset(size.width, y)); y += g; i++ }
                    val dash = PathEffect.dashPathEffect(floatArrayOf(10f * density, 6f * density))
                    drawLine(GaColors.Accent, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), strokeWidth = 1.5f * density, pathEffect = dash)
                    drawLine(GaColors.Accent, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = 1.5f * density, pathEffect = dash)
                }
                val ss = slots()
                val cross = layout.cross ?: (preset?.geometry?.crossDpad == true)
                for (s in ss) drawKey(s, null, measurer, platform, landscape, crossDpad = cross, skin = padSkin)
                val sel = selected
                if (sel != null) {
                    val pic = pictures()[sel]
                    val label = "${sizePercent(sel)}%"
                    if (pic != null) drawSelection(pic, round = false, label = label, m = measurer)
                    else ss.firstOrNull { it.id == sel }?.let { drawSelection(it.rect, it.round, label, measurer) }
                }
            }

            val sel = selected?.takeIf { pictures().containsKey(it) || slots().any { s -> s.id == it } }
            val subtitle = (if (family == LayoutFamily.NDS && ndsKind != null) "NDS · " + ndsLayoutName(ndsKind)
                else platform.shortName + " · " + stringResource(if (landscape) R.string.ep_land else R.string.ep_port)) +
                (variant?.takeIf { it != LayoutVariant.STANDARD }?.let { " · " + variantName(it) } ?: "")
            val title = stringResource(if (landscape) R.string.ep_scheme_land else R.string.ep_scheme_port)
            // E3-F: the mirror preview is its own step: the panel steps aside and the preview bar takes the top
            if (mirror == null) androidx.compose.runtime.CompositionLocalProvider(xyz.goosegba.arc.core.designsystem.LocalGaReduceMotion provides reduceMotion) {
                FloatingEditorPanel(
                    EditorPanelState(
                        title, subtitle,
                        sel?.let { EditTarget(nameOf(it), sizePercent(it), opacityPercent(it), sizeRange(it), rotatable = keyOf(it) == PadKey.FF, renamable = layout.custom.any { c -> c.id == it }) },
                        unsaved, panelMode,
                    ),
                    EditorPanelActions(
                        onExit = { requestExit() }, onReset = { confirmReset = true }, onSave = { save() },
                        onSize = { v -> sel?.let { setSizePercent(it, v.toFloat()) } },
                        onOpacity = { v -> sel?.let { setOpacity(it, v) } },
                        onNudge = { dx, dy -> sel?.let { nudge(it, dx, dy) } },
                        onMode = { panelMode = it }, onPreset = { schemeMenu = true }, onMore = { more = true },
                        onAddKey = { sheet = CustomKind.BUTTON },
                        onRotate = { sel?.let { rotate(it) } },
                        onRename = { sel?.takeIf { s -> layout.custom.any { it.id == s } }?.let { renaming = it } },
                    ),
                    Modifier.align(Alignment.TopCenter),
                )
            }
            mirror?.let { m ->
                MirrorPreviewBar(
                    MirrorDraftUi(m.only, m.picture, m.showOriginal), pickName = mirrorPick?.let { nameOf(it) }, pictureOption = family != LayoutFamily.NDS, canSaveNew = variant != LayoutVariant.MIRROR,
                    onChange = { u -> setMirror(m.copy(only = if (u.only != null) setOfNotNull(mirrorPick) else null, picture = u.picture, showOriginal = u.showOriginal)) },
                    onCancel = { work = m.original; mirror = null },
                    onReplace = { confirmReplace = true },
                    onSaveNew = {
                        val mir = mirrored(m)
                        scope.launch {
                            if (preset != null) layouts.savePresetVariant(preset.kind, LayoutVariant.MIRROR, mir) else layouts.saveVariant(family, landscape, LayoutVariant.MIRROR, mir)
                            work = m.original; mirror = null
                            pickVariant(LayoutVariant.MIRROR)
                            hint = msgMirrorSaved
                        }
                    },
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                )
            }
            importPreview?.let { r ->
                val missing = r.background?.takeIf { Backgrounds.get(ctx).state.value.image(it.id) == null }
                ImportPreviewBar(r, preset?.kind ?: ndsKind, missing, onCancel = { discard() }, onSave = { save() }, Modifier.align(Alignment.BottomCenter))
            }
            GaHintBar(hint, onGone = { hint = null })
        }

        if (schemeMenu) {
            val cur = stringResource(R.string.ep_scheme_current)
            GaBottomSheet(
                stringResource(R.string.ep_scheme_title), null,
                listOf(
                    SheetAction("▯", stringResource(R.string.ep_scheme_port), if (!landscape) cur else null, accent = !landscape, tag = "schemePort") { schemeMenu = false; guarded(Guarded.Switch(false)) },
                    SheetAction("▭", stringResource(R.string.ep_scheme_land), if (landscape) cur else null, accent = landscape, tag = "schemeLand") { schemeMenu = false; guarded(Guarded.Switch(true)) },
                    SheetAction("⇩", stringResource(R.string.ep_scheme_import), null, tag = "schemeImport") { schemeMenu = false; guarded(Guarded.Import) },
                ) + variantActions(
                    current = variant ?: LayoutVariant.STANDARD, mirrorSaved = mirrorSaved, oneHand = OneHandLayouts.supports(preset?.kind),
                    canUndo = undoOriginal != null, inMirror = mirror != null,
                    onPick = { v ->
                        schemeMenu = false
                        if ((v == LayoutVariant.LEFT || v == LayoutVariant.RIGHT) && !OneHandLayouts.supports(preset?.kind)) hint = msgNoOneHand else guarded(Guarded.Variant(v))
                    },
                    onMirror = { schemeMenu = false; if (mirror == null) startMirror() },
                    onUndo = { schemeMenu = false; undoOriginal?.let { work = it; undoOriginal = null; hint = msgMirrorRestored } },
                ),
                onDismiss = { schemeMenu = false }, tag = "schemeMenu",
            )
        }
        renaming?.let { id ->
            val key = layout.custom.firstOrNull { it.id == id }
            if (key == null) { renaming = null } else {
                // only the display name changes: kind, bits (mapping / combo / turbo) and label stay as they are
                fun setName(n: String?) { update { l -> l.copy(custom = l.custom.map { if (it.id == id) it.copy(name = n) else it }) }; renaming = null }
                androidx.compose.runtime.key(id) {
                    RenameBar(key.name ?: "", autoName(key), onCancel = { renaming = null }, onDefault = { setName(null) }, onConfirm = { setName(it) })
                }
            }
        }
        guard?.let { g ->
            val sw = g is Guarded.Switch
            GaDialogFrame(
                stringResource(R.string.ep_exit_title),
                listOf(
                    DialogButton(stringResource(R.string.ed_cancel), tag = "guardCancel") { guard = null },
                    DialogButton(stringResource(if (sw) R.string.ep_guard_discard_switch else R.string.ep_guard_discard_import), danger = true, tag = "guardDiscard") { guard = null; discard(); perform(g) },
                    DialogButton(stringResource(if (sw) R.string.ep_guard_save_switch else R.string.ep_guard_save_import), tag = "guardSave") { guard = null; scope.launch { persist(); importPreview = null; perform(g) } },
                ),
                onDismiss = { guard = null }, tag = "editorGuard",
            ) { Text(stringResource(if (sw) R.string.ep_guard_body_switch else R.string.ep_guard_body_import), fontSize = 16.sp, color = GaColors.Ink) }
        }
        importError?.let { msg ->
            GaDialogFrame(
                stringResource(R.string.ep_import_error_title),
                listOf(DialogButton(stringResource(R.string.ep_ok), tag = "importErrorOk") { importError = null }),
                onDismiss = { importError = null }, tag = "importError",
            ) { Text(msg, fontSize = 16.sp, color = GaColors.Ink) }
        }
        if (pendingImport != null && importTarget == null) {
            GaBottomSheet(
                stringResource(R.string.ep_import_ask_title), null,
                listOf(
                    SheetAction("▯", stringResource(R.string.ed_port), null, tag = "importAskPort") { importTarget = false },
                    SheetAction("▭", stringResource(R.string.ed_land), null, tag = "importAskLand") { importTarget = true },
                ),
                onDismiss = { pendingImport = null }, tag = "importAsk",
            )
        }

        // "更多设置": every original toolbar action, unchanged (tags kept), grouped in one sheet.
        if (more) {
            GaBottomSheet(stringResource(R.string.ep_more), null, emptyList(), onDismiss = { more = false }, tag = "editorMore", hint = hint, onHintGone = { hint = null }) {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()).testTag("editorBar")) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (preset != null) ToolButton(stringResource(R.string.pm_nds_adjust), "edScreens") { more = false; preset.onScreens() }
                        if (preset != null) {
                            val cross = layout.cross ?: preset.geometry.crossDpad
                            ToolButton(stringResource(if (cross) R.string.ed_dpad_cross else R.string.ed_dpad_disc), "edDpadStyle") { update { it.copy(cross = !cross) } }
                        }
                        ToolButton(stringResource(R.string.ed_grid), "edGrid", on = gridOn) { scope.launch { layouts.setGrid(!gridOn) } }
                        ToolButton(stringResource(R.string.ep_background), "edBackground") { more = false; bgPage = true }
                        ToolButton(stringResource(R.string.ed_add), "edAdd") { more = false; sheet = CustomKind.BUTTON }
                        ToolButton(stringResource(R.string.ed_turbo), "edTurbo") { more = false; sheet = CustomKind.TURBO }
                        ToolButton(stringResource(R.string.ed_combo), "edCombo") { more = false; sheet = CustomKind.COMBO }
                        ToolButton(stringResource(R.string.ed_delete), "edDelete") {
                            val s = selected
                            when {
                                s == null -> hint = msgSelect
                                layout.custom.none { it.id == s } -> hint = msgOnlyCustom
                                else -> { update { it.copy(custom = it.custom.filterNot { c -> c.id == s }) }; selected = null }
                            }
                        }
                        ToolButton(stringResource(R.string.ed_smaller), "edSmaller") { selected?.let { setSizePercent(it, sizePercent(it) - 10f) } ?: run { hint = msgSelect } }
                        ToolButton(stringResource(R.string.ed_bigger), "edBigger") { selected?.let { setSizePercent(it, sizePercent(it) + 10f) } ?: run { hint = msgSelect } }
                        ToolButton(stringResource(R.string.ed_alpha_less), "edAlphaLess") { selected?.let { id -> opacityPercent(id)?.let { setOpacity(id, it - 10) } } ?: run { hint = msgSelect } }
                        ToolButton(stringResource(R.string.ed_alpha_more), "edAlphaMore") { selected?.let { id -> opacityPercent(id)?.let { setOpacity(id, it + 10) } } ?: run { hint = msgSelect } }
                        ToolButton(stringResource(R.string.ed_space_less), "edSpaceLess") { update { it.copy(faceSpacing = (it.faceSpacing - 0.05f).coerceIn(PadLayout.MIN_SPACING, PadLayout.MAX_SPACING)) } }
                        ToolButton(stringResource(R.string.ed_space_more), "edSpaceMore") { update { it.copy(faceSpacing = (it.faceSpacing + 0.05f).coerceIn(PadLayout.MIN_SPACING, PadLayout.MAX_SPACING)) } }
                        ToolButton(stringResource(R.string.ed_reset), "edReset") { more = false; confirmReset = true }
                        ToolButton(stringResource(R.string.ed_export), "edExport") {
                            LayoutFileTestHook.exportUri?.let { exportTo(it) } ?: exportLauncher.launch(LayoutFile.DEFAULT_NAME)
                        }
                        ToolButton(stringResource(R.string.ed_import), "edImport") { more = false; guarded(Guarded.Import) }
                        if (preset == null && ndsScreens == null) ToolButton(stringResource(R.string.ed_family, platform.shortName), "edFamily") {
                            if (unsaved) hint = msgSaveFirst else family = LayoutFamily.entries[(family.ordinal + 1) % LayoutFamily.entries.size]
                        }
                    }
                }
            }
        }
    }

    GameScreenPart { // REVIEW-GPQ-03: own method (ART compiles methods under 10,000 code units only)
        if (confirmExit) {
            GaDialogFrame(
                stringResource(R.string.ep_exit_title),
                listOf(
                    DialogButton(stringResource(R.string.ep_exit_keep), tag = "exitKeep") { confirmExit = false },
                    DialogButton(stringResource(R.string.ep_exit_discard), danger = true, tag = "exitDiscard") { confirmExit = false; onClose() },
                    DialogButton(stringResource(R.string.ep_exit_save), tag = "exitSave") { confirmExit = false; scope.launch { persist(); onClose() } },
                ),
                onDismiss = { confirmExit = false }, tag = "editorExitConfirm",
            ) { Text(stringResource(R.string.ep_exit_body), fontSize = 16.sp, color = GaColors.Ink) }
        }

        sheet?.let { kind ->
            val choices = listOf("A" to Buttons.A, "B" to Buttons.B, "L" to Buttons.L, "R" to Buttons.R, "SELECT" to Buttons.SELECT, "START" to Buttons.START)
            fun add(label: String, bits: Int, k: CustomKind) {
                val id = "c" + System.currentTimeMillis().toString(36)
                update { it.copy(custom = it.custom + CustomKey(id, k, bits, label, Placement(0.5f, 0.5f))) }
                selected = id
                sheet = null
            }
            when (kind) {
                CustomKind.BUTTON -> GaBottomSheet(
                    stringResource(R.string.ed_pick_key), null,
                    choices.map { (l, b) -> SheetAction("＋", l, null, tag = "edAdd_$l") { add(l, b, CustomKind.BUTTON) } } + listOf(
                        SheetAction("◫", stringResource(R.string.qa_qs), null, enabled = false) {},
                        SheetAction("◫", stringResource(R.string.qa_ql), null, enabled = false) {},
                    ),
                    onDismiss = { sheet = null }, tag = "edAddSheet",
                )
                CustomKind.TURBO -> GaBottomSheet(
                    stringResource(R.string.ed_pick_turbo), null,
                    choices.map { (l, b) -> SheetAction("⟳", turboPrefix + l, null, tag = "edTurbo_$l") { add(turboPrefix + l, b, CustomKind.TURBO) } },
                    onDismiss = { sheet = null }, tag = "edTurboSheet",
                )
                CustomKind.COMBO -> ComboPicker(
                    onAdd = { picked -> add(picked.joinToString("+") { it.first }, picked.fold(0) { acc, p -> acc or p.second }, CustomKind.COMBO) },
                    onDismiss = { sheet = null },
                )
            }
        }
        if (bgPage) {
            // The background page for this platform and direction, over the editor (the draft stays as it is).
            Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }) {
                BackgroundsScreen(settings, BgScope(family, landscape), onBack = { bgPage = false })
            }
        }
        if (confirmReplace) {
            GaDialogFrame(
                stringResource(R.string.ep_mirror_replace_title),
                listOf(
                    DialogButton(stringResource(R.string.ed_cancel), tag = "dialogCancel") { confirmReplace = false },
                    DialogButton(stringResource(R.string.ep_mirror_replace_ok), tag = "dialogConfirm") {
                        confirmReplace = false
                        val m = mirror
                        scope.launch {
                            if (m != null) { work = mirrored(m); undoOriginal = m.original }
                            persist(); mirror = null; hint = msgMirrorReplaced
                        }
                    },
                ),
                onDismiss = { confirmReplace = false }, tag = "mirrorReplace",
            ) { Text(stringResource(R.string.ep_mirror_replace_body), fontSize = 16.sp, color = GaColors.Ink) }
        }
        if (confirmReset) {
            GaDialogFrame(
                stringResource(R.string.ed_reset_title),
                listOf(
                    DialogButton(stringResource(R.string.ed_cancel), tag = "dialogCancel") { confirmReset = false },
                    DialogButton(stringResource(R.string.ed_reset), tag = "dialogConfirm") {
                        // Only this editing scope: this layout (with its picture place) and, in a game, this layout's NDS screens.
                        val std = preset?.defaults ?: FittedLayouts.fitted(family, landscape, edCanvas, keyScreens.takeIf { it.isNotEmpty() }, if (ndsScreens != null) ndsWork()[NdsScreen.BOTTOM] else null)
                        // a single-hand layout goes back to the one built for this screen; a mirrored one to the mirror of the original
                        work = when (val v = variant ?: LayoutVariant.STANDARD) {
                            LayoutVariant.STANDARD -> std
                            LayoutVariant.MIRROR -> LayoutMirror.mirror(standardNow ?: std, landscape, edCanvas)
                            else -> builtVariant(family, landscape, v, standardNow ?: std, edCanvas, preset?.kind, preset?.geometry, keyScreens) ?: std
                        }
                        if (ndsScreens != null) {
                            ndsDraft = NdsEditorDraft()
                            for ((s, r) in ndsScreens.defaults) if (r != null) ndsDraft = ndsDraft.edit(ndsScreens, s, r)
                        }
                        selected = null; confirmReset = false
                    },
                ),
                onDismiss = { confirmReset = false }, tag = "editorReset",
            ) {
                Text(stringResource(R.string.ed_reset_body, if (preset != null) ndsLayoutName(preset.kind) else stringResource(if (landscape) R.string.ed_land else R.string.ed_port), platform.shortName), fontSize = 16.sp, color = GaColors.Ink)
            }
        }
    }
}

@Composable
private fun ToolButton(text: String, tag: String, on: Boolean = false, primary: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(8.dp))
            .background(if (primary) GaColors.Accent else if (on) Color(0xFF3A4350) else Color(0xFF59606A).copy(alpha = 0.55f))
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 14.dp).testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (primary) GaColors.OnAccent else if (on) GaColors.Accent else GaColors.Ink, fontSize = 15.sp, maxLines = 1) }
}

/** "加组合键": choose at least two of A, B, L, R, SELECT, START, ↑ ↓ ← → (INPUT_SPEC §5). */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ComboPicker(onAdd: (List<Pair<String, Int>>) -> Unit, onDismiss: () -> Unit) {
    val all = listOf("A" to Buttons.A, "B" to Buttons.B, "L" to Buttons.L, "R" to Buttons.R, "SELECT" to Buttons.SELECT, "START" to Buttons.START,
        "↑" to Buttons.UP, "↓" to Buttons.DOWN, "←" to Buttons.LEFT, "→" to Buttons.RIGHT)
    val picked = remember { mutableStateListOf<Pair<String, Int>>() }
    GaDialogFrame(
        stringResource(R.string.ed_pick_combo),
        listOf(
            DialogButton(stringResource(R.string.ed_cancel), tag = "dialogCancel", onClick = onDismiss),
            DialogButton(stringResource(R.string.ed_combo_add), tag = "dialogConfirm") { if (picked.size >= 2) onAdd(picked.toList()) },
        ),
        onDismiss = onDismiss, tag = "comboPicker",
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (c in all) {
                val on = c in picked
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(if (on) GaColors.Accent else GaColors.Surface2)
                        .clickable { if (on) picked.remove(c) else picked.add(c) }.padding(horizontal = 14.dp, vertical = 8.dp).testTag("combo_${c.first}"),
                ) { Text(c.first, color = if (on) GaColors.OnAccent else GaColors.Ink, fontSize = 15.sp) }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (picked.size < 2) Text(stringResource(R.string.ed_combo_need2), fontSize = 13.sp, color = GaColors.Muted)
    }
}

/** The two screens under the preset key editor: dark wells with their names, so keys can be kept off them. */
@Composable
private fun PresetEditorScreens(screens: Map<NdsScreen, ScreenRect?>, order: List<NdsScreen> = listOf(NdsScreen.TOP, NdsScreen.BOTTOM), subOf: NdsScreen? = null) {
    val d = androidx.compose.ui.platform.LocalDensity.current.density
    Canvas(Modifier.fillMaxSize()) {
        for (s in order) {
            val r = screens[s] ?: continue
            drawRect(Color(0xFF0B0F14), Offset(r.left, r.top), androidx.compose.ui.geometry.Size(r.width, r.height))
            // E4-E: the floating screen keeps its accent frame in the editor too
            drawRect(if (s == subOf) GaColors.Accent else Color(0xFF3A4350), Offset(r.left, r.top), androidx.compose.ui.geometry.Size(r.width, r.height),
                style = androidx.compose.ui.graphics.drawscope.Stroke((if (s == subOf) 2f else 1.5f) * d))
        }
    }
    for (s in order) {
        val r = screens[s] ?: continue
        val role = when { subOf == null -> ""; s == subOf -> stringResource(R.string.nds_pip_sub) + " · "; else -> stringResource(R.string.nds_pip_main) + " · " }
        Text(
            role + stringResource(if (s == NdsScreen.TOP) R.string.ep_nds_top else R.string.ep_nds_bottom), fontSize = 13.sp, color = GaColors.Muted,
            modifier = Modifier.offset { androidx.compose.ui.unit.IntOffset((r.left + 12 * d).roundToInt(), (r.top + 10 * d).roundToInt()) },
        )
    }
}

/** Import preview (editor phase 3): the imported layout is only a draft until "保存"; "取消导入" restores what is stored. */
@Composable
private fun ImportPreviewBar(r: LayoutFile.Result.Ok, current: NdsLayoutKind?, missingBg: LayoutFile.BgRef?, onCancel: () -> Unit, onSave: () -> Unit, modifier: Modifier) {
    Column(
        modifier.padding(bottom = 14.dp).clip(RoundedCornerShape(12.dp)).background(GaColors.Tray.copy(alpha = 0.94f))
            .border(1.dp, GaColors.Accent, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 8.dp).testTag("importPreview"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.ep_import_preview), color = GaColors.Accent, fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        if (r.preset != null && r.preset != current) Text(stringResource(R.string.ep_import_preview_preset, ndsLayoutName(r.preset)), color = GaColors.Muted, fontSize = 12.sp)
        if (missingBg != null) Text(stringResource(R.string.bg_layout_missing, missingBg.name), color = GaColors.Muted, fontSize = 12.sp, modifier = Modifier.widthIn(max = 420.dp).testTag("importBgMissing"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            ToolButton(stringResource(R.string.ep_import_cancel), "importCancel", onClick = onCancel)
            ToolButton(stringResource(R.string.ep_save), "importSave", primary = true, onClick = onSave)
        }
    }
}

/** Reads at most [limit] bytes (InputStream.readNBytes is API 33+). */
private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (out.size() < limit) {
        val n = read(buf, 0, minOf(buf.size, limit - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}
