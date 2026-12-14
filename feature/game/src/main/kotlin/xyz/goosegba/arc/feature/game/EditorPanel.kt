// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.text.drawText
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding

import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.LocalGaReduceMotion
import xyz.goosegba.arc.core.i18n.R

/*
 * Batch 6 editor upgrade (X-EDIT-01…): the floating editor panel at the top centre of the layout editor.
 * Structure reference: owner-supplied screenshots of another game's key editor (title, exit / reset / save,
 * size / opacity sliders, 4-way nudge, a tab handle under the panel). Nothing of that game is used: colours are
 * GooseyArc tokens, the arrows and the handle are drawn here, there is no military / vehicle decoration.
 *
 * The panel is an overlay: it never takes layout space from the canvas below, so expanding or collapsing it
 * cannot move a key or a screen. In collapsed states only the small strip / handle receives touches.
 */

/**
 * How much of the panel is shown. The owner chose (2026-12-01, D-079) the collapsed state that keeps only the triangle
 * handle at the top centre; the title-strip variant shown in the phase-1 previews is not used.
 */
enum class PanelMode { EXPANDED, HANDLE }

/** What the canvas has selected; drives the title line and which parameters are offered. */
data class EditTarget(
    /** Shown after "当前选中：", e.g. "A 键", "圆盘方向键", "NDS 上屏". */
    val name: String,
    /** Size in percent of the default (keys 50–200 %, screens their own range). */
    val sizePercent: Int,
    /** Opacity percent, or null when the object has no opacity (game screens). */
    val opacityPercent: Int?,
    val sizeRange: IntRange = 50..200,
    /** The object can be turned (the fast-forward dial: horizontal / upright). */
    val rotatable: Boolean = false,
    /** An added key (button / turbo / combo): it can be renamed (owner 2026-12-02); the original keys cannot. */
    val renamable: Boolean = false,
)

data class EditorPanelState(
    /** "布局方案 · 横屏" / "布局方案 · 竖屏": the direction being edited; a tap opens the layout scheme menu (editor phase 3). */
    val title: String,
    /** Subtitle, e.g. "GBA · 横屏" or "NDS · 双屏满宽". */
    val subtitle: String,
    val target: EditTarget?,
    val unsaved: Boolean,
    val mode: PanelMode,
)

class EditorPanelActions(
    val onExit: () -> Unit,
    val onReset: () -> Unit,
    val onSave: () -> Unit,
    val onSize: (Int) -> Unit,
    val onOpacity: (Int) -> Unit,
    /** One nudge step (dx, dy in -1 / 0 / 1); called repeatedly while an arrow is held. */
    val onNudge: (Int, Int) -> Unit,
    val onMode: (PanelMode) -> Unit,
    val onPreset: () -> Unit,
    val onMore: () -> Unit,
    /** "＋ 添加按键" under the opacity slider (owner, editor phase 3); the same picker as "更多设置 → 加按键". */
    val onAddKey: () -> Unit = {},
    /** The rotate key in the middle of the nudge cross (owner, editor phase 3). */
    val onRotate: () -> Unit = {},
    /** "改名" for the selected added key (owner 2026-12-02). */
    val onRename: () -> Unit = {},
)

private val PanelFill = GaColors.Tray.copy(alpha = 0.94f)
private val PanelEdge = Color(0xFF3B4552)
private val ButtonFill = GaColors.Surface2
private val ButtonEdge = Color(0xFF34404E)

/**
 * Floating panel + handle. Place inside a full-size Box over the editor canvas, aligned TopCenter.
 * Width follows the screen: about 46 % of a landscape screen (min 420 dp, max 560 dp), full width minus margins
 * in portrait (max 520 dp), so long English labels never squeeze the action buttons (batch-5 lesson).
 */
@Composable
fun FloatingEditorPanel(state: EditorPanelState, actions: EditorPanelActions, modifier: Modifier = Modifier) {
    val win = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    val dens = androidx.compose.ui.platform.LocalDensity.current.density
    val wDp = win.width / dens; val hDp = win.height / dens
    val landscape = wDp > hDp
    val panelW = if (landscape) (wDp * 0.46f).coerceIn(420f, 560f) else (wDp - 24f).coerceAtMost(520f)
    val reduce = LocalGaReduceMotion.current
    val ms = if (reduce) 0 else 180
    val expanded = state.mode == PanelMode.EXPANDED
    val arrow by animateFloatAsState(if (expanded) 0f else 180f, tween(ms), label = "handleArrow")
    Column(
        // Collapsed, the handle sits flush with the top edge (no margin) so it covers as little of the canvas as possible.
        modifier.windowInsetsPadding(WindowInsets.displayCutout).padding(top = if (expanded) 6.dp else 0.dp).testTag("editorPanelRoot"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(ms)) + expandVertically(tween(ms), expandFrom = Alignment.Top),
            exit = fadeOut(tween(ms)) + shrinkVertically(tween(ms), shrinkTowards = Alignment.Top),
        ) {
            Column(
                Modifier.width(panelW.dp)
                    .shadow(10.dp, RoundedCornerShape(14.dp), clip = false)
                    .clip(RoundedCornerShape(14.dp)).background(PanelFill).border(1.dp, PanelEdge, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag("editorPanel"),
            ) {
                TitleRow(state, actions, compact = false)
                AnimatedVisibility(
                    visible = expanded,
                    enter = fadeIn(tween(ms)) + expandVertically(tween(ms), expandFrom = Alignment.Top),
                    exit = fadeOut(tween(ms)) + shrinkVertically(tween(ms), shrinkTowards = Alignment.Top),
                ) { ExpandedBody(state, actions) }
            }
        }
        Handle(expanded, arrow) { actions.onMode(if (expanded) PanelMode.HANDLE else PanelMode.EXPANDED) }
    }
}

@Composable
private fun TitleRow(state: EditorPanelState, actions: EditorPanelActions, compact: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = if (compact) Modifier else Modifier.fillMaxWidth()) {
        // The title is the layout scheme entry: "布局方案 · 横屏 ▾" opens 竖屏 / 横屏 / 导入 (no extra toolbar on the canvas).
        Row(
            Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = actions.onPreset).padding(end = 4.dp).testTag("epPreset"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(state.title, color = GaColors.Ink, fontSize = if (compact) 14.sp else 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Spacer(Modifier.width(5.dp))
            Canvas(Modifier.size(width = 10.dp, height = 6.dp)) {
                val w = size.width; val h = size.height
                drawPath(Path().apply { moveTo(0f, 0f); lineTo(w, 0f); lineTo(w / 2f, h); close() }, GaColors.Muted)
            }
        }
        if (state.unsaved) {
            Spacer(Modifier.width(6.dp))
            Box(Modifier.size(7.dp).clip(RoundedCornerShape(50)).background(GaColors.Accent).testTag("epUnsaved"))
            if (compact) Text(" " + stringResource(R.string.ep_unsaved), color = GaColors.Accent, fontSize = 12.sp, maxLines = 1)
        }
        Spacer(if (compact) Modifier.width(12.dp) else Modifier.weight(1f).widthIn(min = 8.dp))
        Text(state.subtitle, color = GaColors.Muted, fontSize = if (compact) 12.sp else 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = (if (compact) Modifier else Modifier.weight(1f, fill = false)).testTag("epSubtitle"))
    }
}

@Composable
private fun ExpandedBody(state: EditorPanelState, actions: EditorPanelActions) {
    Column {
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            ActionButton(stringResource(R.string.ep_exit), "epExit", Modifier.weight(1f), onClick = actions.onExit)
            ActionButton(stringResource(R.string.ep_reset), "epReset", Modifier.weight(1f), onClick = actions.onReset)
            ActionButton(stringResource(R.string.ep_save), "epSave", Modifier.weight(1f), primary = true, onClick = actions.onSave)
        }
        Spacer(Modifier.height(8.dp))
        val t = state.target
        Text(
            if (t == null) stringResource(R.string.ep_none) else stringResource(R.string.ep_selected, t.name),
            color = if (t == null) GaColors.Muted else GaColors.Accent, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("epSelected"),
        )
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                ParamSlider(stringResource(R.string.ep_size, t?.sizePercent ?: 100), t?.sizePercent ?: 100, t?.sizeRange ?: 50..200, enabled = t != null, tag = "epSize", onChange = actions.onSize)
                if (t == null || t.opacityPercent != null) {
                    // "透明度" is shown as transparency (owner): the higher, the more see-through. The layout keeps
                    // storing opacity, so transparency = 100 - opacity here only.
                    val clear = 100 - (t?.opacityPercent ?: 100)
                    ParamSlider(stringResource(R.string.ep_opacity, clear), clear, 0..100, enabled = t != null, tag = "epOpacity", onChange = { actions.onOpacity(100 - it) })
                } else {
                    Text(stringResource(R.string.ep_no_opacity), color = GaColors.Faint, fontSize = 12.sp, modifier = Modifier.padding(vertical = 10.dp).testTag("epNoOpacity"))
                }
                // "＋ 添加按键" is always available; "改名" only while an added key is selected
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        Modifier.padding(top = 6.dp).heightIn(min = 36.dp).clip(RoundedCornerShape(9.dp)).background(ButtonFill)
                            .border(1.dp, ButtonEdge, RoundedCornerShape(9.dp)).clickable(role = Role.Button, onClick = actions.onAddKey)
                            .padding(horizontal = 14.dp).testTag("epAddKey"),
                        contentAlignment = Alignment.Center,
                    ) { Text(stringResource(R.string.ep_add_key), color = GaColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1) }
                    if (t?.renamable == true) Box(
                        Modifier.padding(top = 6.dp).heightIn(min = 36.dp).clip(RoundedCornerShape(9.dp)).background(ButtonFill)
                            .border(1.dp, ButtonEdge, RoundedCornerShape(9.dp)).clickable(role = Role.Button, onClick = actions.onRename)
                            .padding(horizontal = 14.dp).testTag("epRename"),
                        contentAlignment = Alignment.Center,
                    ) { Text(stringResource(R.string.ep_rename), color = GaColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1) }
                }
            }
            Spacer(Modifier.width(10.dp))
            NudgePad(enabled = t != null, onNudge = actions.onNudge, rotatable = t?.rotatable == true, onRotate = actions.onRotate)
        }
        Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.End) {
            Text(
                stringResource(R.string.ep_more) + "  ›", color = GaColors.Muted, fontSize = 13.sp,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = actions.onMore).padding(horizontal = 8.dp, vertical = 6.dp).testTag("epMore"),
            )
        }
    }
}

@Composable
private fun ActionButton(text: String, tag: String, modifier: Modifier, primary: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(9.dp))
            .background(if (primary) GaColors.Accent else ButtonFill)
            .border(1.dp, if (primary) Color(0xFFC9852C) else ButtonEdge, RoundedCornerShape(9.dp))
            .clickable(role = Role.Button, onClick = onClick).testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (primary) GaColors.OnAccent else GaColors.Ink, fontSize = 15.sp, fontWeight = if (primary) FontWeight.Bold else FontWeight.Medium, maxLines = 1) }
}

@Composable
private fun ParamSlider(label: String, value: Int, range: IntRange, enabled: Boolean, tag: String, onChange: (Int) -> Unit) {
    Column {
        Text(label, color = if (enabled) GaColors.Ink else GaColors.Faint, fontSize = 13.sp, maxLines = 1, modifier = Modifier.testTag("${tag}Label"))
        Slider(
            value = value.toFloat().coerceIn(range.first.toFloat(), range.last.toFloat()), onValueChange = { onChange(it.toInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(), enabled = enabled,
            colors = SliderDefaults.colors(thumbColor = GaColors.Ink, activeTrackColor = GaColors.Accent, inactiveTrackColor = Color(0xFF4A5563)),
            modifier = Modifier.height(30.dp).testTag(tag),
        )
    }
}

/** Four separate nudge keys in a cross; a tap moves one step, holding repeats (after 350 ms, every 50 ms). */
@Composable
private fun NudgePad(enabled: Boolean, onNudge: (Int, Int) -> Unit, rotatable: Boolean = false, onRotate: () -> Unit = {}) {
    Box(Modifier.size(112.dp).testTag("epNudge")) {
        // Centre: rotate — shown only while the fast-forward dial is selected (owner); nothing there for other objects.
        if (rotatable) Box(
            Modifier.align(Alignment.Center).size(36.dp).clip(RoundedCornerShape(8.dp)).background(ButtonFill)
                .border(1.dp, GaColors.Accent.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                .clickable(role = Role.Button, onClick = onRotate).testTag("epRotate"),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(16.dp)) {
                val ink = GaColors.Ink
                val r = size.minDimension * 0.38f
                drawArc(ink, startAngle = -60f, sweepAngle = 270f, useCenter = false, topLeft = center - Offset(r, r), size = androidx.compose.ui.geometry.Size(r * 2, r * 2), style = Stroke(1.8f * density, cap = StrokeCap.Round))
                // arrow head at the end of the arc (pointing clockwise)
                val end = center + Offset(r * kotlin.math.cos(Math.toRadians(210.0)).toFloat(), r * kotlin.math.sin(Math.toRadians(210.0)).toFloat())
                drawPath(Path().apply { moveTo(end.x - 3.2f * density, end.y - 1.0f * density); lineTo(end.x + 1.8f * density, end.y - 2.6f * density); lineTo(end.x + 0.6f * density, end.y + 2.6f * density); close() }, ink)
            }
        }
        NudgeKey(0, -1, enabled, Modifier.align(Alignment.TopCenter), "epUp", onNudge)
        NudgeKey(0, 1, enabled, Modifier.align(Alignment.BottomCenter), "epDown", onNudge)
        NudgeKey(-1, 0, enabled, Modifier.align(Alignment.CenterStart), "epLeft", onNudge)
        NudgeKey(1, 0, enabled, Modifier.align(Alignment.CenterEnd), "epRight", onNudge)
    }
}

@Composable
private fun NudgeKey(dx: Int, dy: Int, enabled: Boolean, modifier: Modifier, tag: String, onNudge: (Int, Int) -> Unit) {
    val nudge by rememberUpdatedState(onNudge)
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(held) {
        if (!held) return@LaunchedEffect
        nudge(dx, dy)
        delay(350)
        while (true) { nudge(dx, dy); delay(50) }
    }
    Box(
        modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(if (held) Color(0xFF2C3947) else ButtonFill)
            .border(1.dp, if (held) GaColors.Accent else ButtonEdge, RoundedCornerShape(8.dp))
            .then(if (enabled) Modifier.pointerInput(Unit) { awaitEachGesture { awaitFirstDown(); held = true; do { val e = awaitPointerEvent() } while (e.changes.any { it.pressed }); held = false } } else Modifier)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(14.dp)) {
            val ink = if (enabled) GaColors.Ink else GaColors.Faint
            val w = size.width; val h = size.height
            val p = Path().apply {
                when {
                    dy < 0 -> { moveTo(w / 2, h * 0.15f); lineTo(w * 0.9f, h * 0.8f); lineTo(w * 0.1f, h * 0.8f) }
                    dy > 0 -> { moveTo(w / 2, h * 0.85f); lineTo(w * 0.9f, h * 0.2f); lineTo(w * 0.1f, h * 0.2f) }
                    dx < 0 -> { moveTo(w * 0.15f, h / 2); lineTo(w * 0.8f, h * 0.1f); lineTo(w * 0.8f, h * 0.9f) }
                    else -> { moveTo(w * 0.85f, h / 2); lineTo(w * 0.2f, h * 0.1f); lineTo(w * 0.2f, h * 0.9f) }
                }
                close()
            }
            drawPath(p, ink)
        }
    }
}

/**
 * The handle: a trapezoid tab joined to the panel's lower edge, with a drawn chevron (up = collapse, down = expand).
 * Collapsed it is a compact 64 × 16 dp tab at the very top (editor phase 3, owner: solve the overlap with the landscape
 * fast-forward dial in the editor itself, never by moving the dial): the dial's centre and most of its area stay free,
 * so it can be tapped, dragged and pinched directly.
 */
@Composable
private fun Handle(expanded: Boolean, arrowDeg: Float, onClick: () -> Unit) {
    val tab = remember {
        GenericShape { s, _ ->
            moveTo(0f, 0f); lineTo(s.width, 0f); lineTo(s.width * 0.80f, s.height); lineTo(s.width * 0.20f, s.height); close()
        }
    }
    Box(
        Modifier.size(width = if (expanded) 76.dp else 64.dp, height = if (expanded) 22.dp else 16.dp).clip(tab).background(PanelFill)
            .clickable(role = Role.Button, onClick = onClick).testTag(if (expanded) "epCollapse" else "epExpand"),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(width = if (expanded) 20.dp else 16.dp, height = if (expanded) 10.dp else 7.dp).rotate(arrowDeg)) {
            val w = size.width; val h = size.height
            drawLine(GaColors.Ink, Offset(w * 0.08f, h * 0.85f), Offset(w / 2, h * 0.15f), strokeWidth = 2.4f * density, cap = StrokeCap.Round)
            drawLine(GaColors.Ink, Offset(w / 2, h * 0.15f), Offset(w * 0.92f, h * 0.85f), strokeWidth = 2.4f * density, cap = StrokeCap.Round)
        }
    }
}

/**
 * Editor-only selection mark: dashed accent ring (round keys) or frame, a light tint and the size label.
 * No corner grips (owner, editor phase 3): once an object is selected, two fingers placed anywhere on the canvas resize
 * it, so nothing may suggest that only two corners can be pulled.
 */
fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSelection(rect: androidx.compose.ui.geometry.Rect, round: Boolean, label: String?, m: androidx.compose.ui.text.TextMeasurer) {
    val pad = 6f * density
    val r = rect.inflate(pad)
    val dash = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(9f * density, 6f * density))
    val stroke = Stroke(2.2f * density, pathEffect = dash)
    if (round) {
        drawCircle(GaColors.Accent.copy(alpha = 0.10f), radius = r.width / 2f, center = r.center)
        drawCircle(GaColors.Accent, radius = r.width / 2f, center = r.center, style = stroke)
    } else {
        drawRect(GaColors.Accent.copy(alpha = 0.10f), r.topLeft, r.size)
        drawRect(GaColors.Accent, r.topLeft, r.size, style = stroke)
    }
    if (label != null) {
        val t = m.measure(label, androidx.compose.ui.text.TextStyle(color = GaColors.Accent, fontSize = (12f).sp, fontWeight = FontWeight.Bold))
        drawText(t, topLeft = Offset(r.center.x - t.size.width / 2f, r.bottom + 4f * density))
    }
}

