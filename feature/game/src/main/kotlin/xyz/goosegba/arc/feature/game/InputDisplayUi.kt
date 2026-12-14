// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaOverlay
import xyz.goosegba.arc.core.designsystem.SliderRow
import xyz.goosegba.arc.core.designsystem.SwitchRow
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.engine.api.Buttons
import kotlin.math.roundToInt

private val ComboTint = Color(0xFFB39DFF)
private val TurboTint = Color(0xFFFF9F43)
private val PadTint = Color(0xFF7CC4FF)
private val CoreOn = Color(0xFF7BE07B)

/**
 * The live input panel over the game (E3-H). Drawing only: it has no touch handling at all, so every touch passes to
 * the keys and the lower screen below it, and it never changes the input. Placed by [cfg] (clamped to the area).
 */
/**
 * The live input of the game screen, written only while the display is on and only when something changes:
 * [fingers] / [dirs] from the pad, [pad] = controller keys and stick directions per device as the device reports them,
 * [core] = the button mask last submitted to the runtime for the core (after every gate: a pause, a menu or a closed
 * input gate submits 0). It is what the core will read on its next frame — not a proof that a core consumed it.
 * Only the overlay reads these, so a change recomposes the overlay alone.
 */
@Stable
class LiveInput {
    var fingers by mutableStateOf<Set<String>>(emptySet())
    var dirs by mutableIntStateOf(0)
    val pad = mutableStateMapOf<String, PadEntry>()
    var core by mutableIntStateOf(0)
    fun clear() { if (fingers.isNotEmpty()) fingers = emptySet(); dirs = 0; if (pad.isNotEmpty()) pad.clear(); core = 0 }
}

/** Test probe (E3-H performance checks): how often the live panel was composed. Never read by the app. */
object InputDisplayStats { @Volatile @JvmField var compositions = 0 }

/**
 * The live panel over the game. [snap] is read here (not by the caller) so input changes recompose this panel only.
 * [avoid] = areas (root px) of bars and prompts shown now: the panel steps aside without changing its saved place.
 * No pointer input anywhere: every touch goes through to the pad and the NDS lower screen below.
 */
@Composable
fun InputDisplayOverlay(
    cfg: InputDisplayConfig, snap: () -> InputSnapshot, family: LayoutFamily, avoid: () -> List<AvoidArea> = { emptyList() },
    /** Where the panel is drawn (root px), for the performance display's automatic place (E5-A). */
    onBounds: ((androidx.compose.ui.geometry.Rect) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxSize().testTag("inputDisplayLayer")) {
        var size by remember { mutableStateOf(IntSize.Zero) }
        var origin by remember { mutableStateOf(Offset.Zero) }
        val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
        val gap = 6f * LocalDensity.current.density
        val local = avoid().map { AvoidArea(it.l - origin.x, it.t - origin.y, it.r - origin.x, it.b - origin.y) }
        val (px, py) = placePanel(cfg, w, h, size.width * cfg.scale, size.height * cfg.scale, local, gap)
        Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() })
        val s = snap()
        SideEffect { InputDisplayStats.compositions++ }
        InputPanel(
            s, family, cfg.sources,
            Modifier.offset { IntOffset(px.roundToInt(), py.roundToInt()) }.onSizeChanged { size = it }
                .graphicsLayer(scaleX = cfg.scale, scaleY = cfg.scale, alpha = cfg.alpha, transformOrigin = TransformOrigin(0f, 0f))
                .let { m -> if (onBounds == null) m else m.onGloballyPositioned { onBounds(it.boundsInRoot()) } },
        )
    }
}

/** The panel itself: touch and controller sources (physical → mapped), then the buttons the core receives. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InputPanel(snap: InputSnapshot, family: LayoutFamily, sources: Boolean, modifier: Modifier = Modifier) {
    Column(
        modifier.widthIn(min = 200.dp, max = 300.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xE60E141C))
            .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 8.dp)
            .testTag("inputDisplay").semantics { contentDescription = "core=${snap.core};touch=${snap.touchBits};pad=${snap.padBits}" + (snap.motion?.let { ";motion=$it" } ?: "") },
    ) {
        if (sources) {
            SourceRow(stringResource(R.string.id_touch), "idTouch") {
                if (snap.touch.isEmpty()) Dash()
                for (e in snap.touch) TouchChip(e, snap.core)
            }
            SourceRow(stringResource(R.string.id_pad), "idPad") {
                if (snap.pad.isEmpty()) Dash()
                for (e in snap.pad) Chip(padKeyLabel(e.raw), buttonNames(e.bits), PadTint, null, false, tag = "idChip_${e.raw}")
            }
            // X-MOTION-05: the tilt directions as their own source (shown only in the tilt modes)
            snap.motion?.let { m ->
                SourceRow(stringResource(R.string.id_motion), "idMotion") {
                    if (m == 0) Dash() else Chip("⟲", buttonNames(m), PadTint, null, false, tag = "idMotionChip")
                }
            }
            Box(Modifier.padding(vertical = 4.dp).fillMaxWidth().height(1.dp).background(Color(0x22FFFFFF)))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.id_core), fontSize = 10.sp, color = GaColors.Muted, modifier = Modifier.width(34.dp))
            DirCross(snap.core)
            Spacer(Modifier.width(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.testTag("idCore")) {
                for ((name, bit) in coreButtons(family)) {
                    val on = snap.core and bit != 0
                    Box(
                        Modifier.clip(RoundedCornerShape(5.dp)).background(if (on) CoreOn else Color(0xFF232C37)).padding(horizontal = 4.dp, vertical = 2.dp)
                            .testTag("idCore_$name" + if (on) "_on" else ""),
                        contentAlignment = Alignment.Center,
                    ) { Text(name, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = if (on) Color(0xFF0B2A0B) else GaColors.Faint) }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceRow(label: String, tag: String, content: @Composable () -> Unit) {
    Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.Top) {
        Text(label, fontSize = 10.sp, color = GaColors.Muted, modifier = Modifier.width(34.dp).padding(top = 2.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.testTag(tag)) { content() }
    }
}

@Composable
private fun Dash() = Text("—", fontSize = 10.sp, color = GaColors.Faint)

@Composable
private fun TouchChip(e: TouchEntry, core: Int) {
    val tint = when (e.kind) { TouchKind.COMBO -> ComboTint; TouchKind.TURBO -> TurboTint; else -> GaColors.Ink }
    val mapped = buttonNames(e.bits)
    val badge = when (e.kind) { TouchKind.COMBO -> stringResource(R.string.id_combo); TouchKind.TURBO -> stringResource(R.string.id_turbo); else -> null }
    // P6: a turbo key's dot is lit while its turbo runs (the core pulses it up to 30 times a second on the emulated frame
    // clock; a panel sampled at the display rate cannot show that pulse frame by frame)
    val pulse = e.kind == TouchKind.TURBO && core and e.bits != 0
    Chip(e.label, if (mapped == e.label) null else mapped, tint, badge, e.locked, pulse = if (e.kind == TouchKind.TURBO) pulse else null, tag = "idChip_${e.id}")
}

@Composable
private fun Chip(physical: String, mapped: String?, tint: Color, badge: String?, locked: Boolean, pulse: Boolean? = null, tag: String = "idChip_$physical") {
    Row(
        Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xFF1C2530))
            .border(1.dp, if (locked) HoldTeal else tint.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (locked) Text("⇓", fontSize = 9.sp, color = HoldTeal, modifier = Modifier.padding(end = 2.dp))
        Text(physical, fontSize = 10.sp, color = tint, fontWeight = FontWeight.Bold)
        if (mapped != null && mapped.isNotEmpty()) Text(" → $mapped", fontSize = 10.sp, color = GaColors.Ink)
        if (badge != null) Text(" $badge", fontSize = 8.sp, color = tint)
        if (pulse != null) Box(Modifier.padding(start = 3.dp).size(6.dp).clip(CircleShape).background(if (pulse) TurboTint else Color(0xFF3A4350)))
    }
}

/** Small cross of the four directions the core receives. */
@Composable
private fun DirCross(core: Int) {
    Canvas(Modifier.size(22.dp).testTag("idDir")) {
        val u = size.width / 3f
        fun cell(cx: Int, cy: Int, on: Boolean) = drawRoundRect(if (on) CoreOn else Color(0xFF2B3542), topLeft = Offset(cx * u + 1f, cy * u + 1f), size = androidx.compose.ui.geometry.Size(u - 2f, u - 2f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(2f * density))
        cell(1, 0, core and Buttons.UP != 0); cell(1, 2, core and Buttons.DOWN != 0)
        cell(0, 1, core and Buttons.LEFT != 0); cell(2, 1, core and Buttons.RIGHT != 0)
        cell(1, 1, false)
    }
}

/** A fixed example for the settings page and its position editor (no game input is read there). */
fun sampleSnapshot(family: LayoutFamily): InputSnapshot = InputSnapshot(
    touch = listOf(
        TouchEntry(KeyLocks.DPAD_RIGHT, "→", TouchKind.DIRECTION, Buttons.RIGHT, finger = true, locked = false),
        TouchEntry("c1", "A+B", TouchKind.COMBO, Buttons.A or Buttons.B, finger = true, locked = false),
        TouchEntry("t1", "连A", TouchKind.TURBO, Buttons.A, finger = false, locked = true),
    ),
    pad = listOf(PadEntry(1, if (family == LayoutFamily.GB) "BUTTON_START" else "BUTTON_L1", if (family == LayoutFamily.GB) Buttons.START else Buttons.L)),
    core = Buttons.RIGHT or Buttons.A or Buttons.B or (if (family == LayoutFamily.GB) Buttons.START else Buttons.L),
)

/**
 * E3-H settings (X-INPUT-03): one configuration per platform family and orientation — on / off, source rows, size,
 * opacity, position (drag editor), restore default — with a live example of the panel. Stored in the portable settings.
 */
@Composable
fun InputDisplaySettingsScreen(settings: SettingsStore, family: LayoutFamily, landscape: Boolean, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var fam by remember { mutableStateOf(family) }
    var land by remember { mutableStateOf(landscape) }
    val key = InputDisplayConfig.key(fam, land)
    val stored by remember(key) { settings.text(key) }.collectAsState(initial = null)
    val cfg = InputDisplayConfig.fromJson(stored)
    fun save(c: InputDisplayConfig) { scope.launch { settings.setText(key, c.toJson()) } }
    var scale by remember(key, cfg.scale) { mutableFloatStateOf(cfg.scale) }
    var alpha by remember(key, cfg.alpha) { mutableFloatStateOf(cfg.alpha) }
    var placing by remember { mutableStateOf(false) }
    BackHandler(enabled = !placing) { onBack() }
    Box(Modifier.fillMaxSize().background(GaColors.Bg).pointerInput(Unit) { detectTapGestures { } }.testTag("inputDisplaySettings")) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
            OverlaySettingsHeader(stringResource(R.string.id_entry), "idBack", onBack)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IdSeg(listOf(stringResource(R.string.qms_landscape), stringResource(R.string.qms_portrait)), if (land) 0 else 1, "idOrient") { land = it == 0 }
                IdSeg(listOf("GBA", "GB / GBC", "NDS"), when (fam) { LayoutFamily.GBA -> 0; LayoutFamily.GB -> 1; else -> 2 }, "idFamily") {
                    fam = when (it) { 0 -> LayoutFamily.GBA; 1 -> LayoutFamily.GB; else -> LayoutFamily.NDS }
                }
            }
            Spacer(Modifier.height(8.dp))
            Box(Modifier.testTag("idEnabled")) { SwitchRow(stringResource(R.string.id_on), null, cfg.enabled) { save(cfg.copy(enabled = it)) } }
            Box(Modifier.testTag("idSources")) { SwitchRow(stringResource(R.string.id_sources), null, cfg.sources) { save(cfg.copy(sources = it)) } }
            SliderRow(stringResource(R.string.id_size), "${(scale * 100).roundToInt()}%", scale, InputDisplayConfig.SCALES, 8, { scale = (it * 10).roundToInt() / 10f }) { save(cfg.copy(scale = scale)) }
            SliderRow(stringResource(R.string.id_alpha), "${(alpha * 100).roundToInt()}%", alpha, InputDisplayConfig.ALPHAS, 6, { alpha = (it * 10).roundToInt() / 10f }) { save(cfg.copy(alpha = alpha)) }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                Text(stringResource(R.string.id_position) + " ›", fontSize = 14.sp, color = GaColors.Accent, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { placing = true }.padding(8.dp).testTag("idPlace"))
                Spacer(Modifier.weight(1f))
                Text(stringResource(R.string.id_reset), fontSize = 14.sp, color = GaColors.Accent, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { scope.launch { settings.setText(key, null) } }.padding(8.dp).testTag("idReset"))
            }
            Text(stringResource(R.string.id_example), fontSize = 12.sp, color = GaColors.Muted, modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 6.dp))
            Box(Modifier.graphicsLayer(scaleX = scale, scaleY = scale, alpha = alpha, transformOrigin = TransformOrigin(0f, 0f))) {
                InputPanel(sampleSnapshot(fam), fam, cfg.sources)
            }
            Spacer(Modifier.height(160.dp))
        }
        if (placing) InputDisplayPlacer(cfg.copy(scale = scale, alpha = alpha), fam,
            onDone = { x, y -> save(cfg.copy(x = x, y = y, scale = scale, alpha = alpha)); placing = false }, onCancel = { placing = false })
    }
}

/** Drag the example panel to where it should sit; saved as fractions of the usable screen (the game clamps the same way). */
@Composable
private fun InputDisplayPlacer(cfg: InputDisplayConfig, family: LayoutFamily, onDone: (Float, Float) -> Unit, onCancel: () -> Unit) {
    BackHandler { onCancel() }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF0B0F14)).windowInsetsPadding(WindowInsets.safeDrawing).testTag("idPlacer")) {
        val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
        var size by remember { mutableStateOf(IntSize.Zero) }
        var pos by remember { mutableStateOf<Offset?>(null) }
        val pw = size.width * cfg.scale; val ph = size.height * cfg.scale
        val p = pos ?: placePanel(cfg, w, h, pw, ph).let { Offset(it.first, it.second) }
        Text(stringResource(R.string.id_place_hint), fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.align(Alignment.Center))
        Box(
            Modifier.offset { IntOffset(p.x.roundToInt(), p.y.roundToInt()) }.onSizeChanged { size = it }
                .graphicsLayer(scaleX = cfg.scale, scaleY = cfg.scale, alpha = cfg.alpha, transformOrigin = TransformOrigin(0f, 0f))
                .border(1.dp, GaColors.Accent, RoundedCornerShape(12.dp))
                .pointerInput(w, h, pw, ph) { detectDragGestures { c, drag -> c.consume(); val cur = pos ?: p; pos = Offset((cur.x + drag.x).coerceIn(0f, maxOf(0f, w - pw)), (cur.y + drag.y).coerceIn(0f, maxOf(0f, h - ph))) } }
                .testTag("idPlacePanel"),
        ) { InputPanel(sampleSnapshot(family), family, cfg.sources) }
        Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PlaceBtn(stringResource(R.string.kl_cancel), "idPlaceCancel", false, onCancel)
            PlaceBtn(stringResource(R.string.id_place_done), "idPlaceDone", true) { val q = pos ?: p; onDone(if (w > 0) q.x / w else cfg.x, if (h > 0) q.y / h else cfg.y) }
        }
    }
}

@Composable
internal fun PlaceBtn(text: String, tag: String, primary: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(10.dp)).background(if (primary) GaColors.Accent else Color(0xFF59606A).copy(alpha = 0.55f))
            .clickable(onClick = onClick).padding(horizontal = 18.dp).testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Text(text, fontSize = 14.sp, color = if (primary) GaColors.OnAccent else GaColors.Ink, fontWeight = if (primary) FontWeight.Bold else FontWeight.Normal) }
}

@Composable
internal fun IdSeg(items: List<String>, sel: Int, tag: String, onPick: (Int) -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xFF10141A)).border(1.dp, GaOverlay.Edge, RoundedCornerShape(10.dp)).padding(3.dp).testTag(tag)) {
        items.forEachIndexed { i, t ->
            Box(Modifier.clip(RoundedCornerShape(8.dp)).background(if (i == sel) GaColors.Accent else Color.Transparent).clickable { onPick(i) }.heightIn(min = 36.dp).padding(horizontal = 14.dp, vertical = 8.dp).testTag("${tag}_$i"), contentAlignment = Alignment.Center) {
                Text(t, fontSize = 13.sp, color = if (i == sel) GaColors.OnAccent else GaColors.Ink, fontWeight = if (i == sel) FontWeight.Bold else FontWeight.Normal)
            }
        }
    }
}

@Composable
internal fun OverlaySettingsHeader(title: String, tag: String, onBack: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onBack).testTag(tag),
            contentAlignment = Alignment.Center) {
            Text("‹", fontSize = 26.sp, color = GaColors.Ink)
        }
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink, modifier = Modifier.weight(1f))
    }
}
