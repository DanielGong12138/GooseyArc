// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.designsystem.GaBottomSheet
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.SheetAction
import xyz.goosegba.arc.core.i18n.R
import kotlin.math.max
import kotlin.math.roundToInt

/** NDS page background (no machine body, S08-01…S08-09): vertical #232A33 → #171C22, measured. */
val NdsBackground = Brush.verticalGradient(listOf(Color(0xFF232A33), Color(0xFF1E252B), Color(0xFF171C22)))

@Composable
fun ndsLayoutName(k: NdsLayoutKind) = stringResource(
    when (k) {
        NdsLayoutKind.STACKED -> R.string.nds_l_stacked
        NdsLayoutKind.BIG_SMALL -> R.string.nds_l_big_small
        NdsLayoutKind.SIDE_BY_SIDE -> R.string.nds_l_side
        NdsLayoutKind.SINGLE -> R.string.nds_l_single
        NdsLayoutKind.PORTRAIT_BALANCED -> R.string.nds_p_balanced
        NdsLayoutKind.PORTRAIT_TOUCH_FOCUS -> R.string.nds_p_touch
        NdsLayoutKind.PORTRAIT_FULL_WIDTH -> R.string.nds_p_full
        NdsLayoutKind.PORTRAIT_CLASSIC_HANDHELD -> R.string.nds_p_classic
        NdsLayoutKind.PORTRAIT_CLASSIC_EQUAL -> R.string.nds_p_classic_eq
        NdsLayoutKind.PIP -> R.string.nds_l_pip
    },
)

@Composable
fun ndsSwapName(l: NdsScreens.SwapLabel) = stringResource(
    when (l) {
        NdsScreens.SwapLabel.EXCHANGE -> R.string.nds_swap_exchange
        NdsScreens.SwapLabel.SWITCH_MAIN -> R.string.nds_swap_main
        NdsScreens.SwapLabel.SHOW_BOTTOM -> R.string.nds_swap_show_bottom
        NdsScreens.SwapLabel.SHOW_TOP -> R.string.nds_swap_show_top
        NdsScreens.SwapLabel.PIP_SWAP -> R.string.nds_swap_pip
        NdsScreens.SwapLabel.PIP_SHOW -> R.string.nds_pip_show
    },
)

/**
 * "双屏布局" panel (S08-10): four layouts with a ✓ on the current one, then the ⇅ row and "调整双屏".
 * In portrait the four batch-5 presets follow the original four (marked "竖屏专属"); landscape is unchanged.
 */
/** E4-E: the floating screen's opacity (percent; preview while dragging, saved on release) and its temporary hiding. */
class PipControls(
    val alpha: Int, val hidden: Boolean,
    val onAlpha: (Int) -> Unit, val onAlphaDone: (Int) -> Unit, val onHidden: (Boolean) -> Unit,
)

@Composable
fun NdsLayoutSheet(config: NdsConfig, onPick: (NdsLayoutKind) -> Unit, onSwap: () -> Unit, onAdjust: () -> Unit, onDismiss: () -> Unit, landscape: Boolean = true, pip: PipControls? = null) {
    val rows = listOf(NdsLayoutKind.STACKED, NdsLayoutKind.BIG_SMALL, NdsLayoutKind.SIDE_BY_SIDE, NdsLayoutKind.SINGLE) +
        (if (landscape) emptyList() else listOf(
            NdsLayoutKind.PORTRAIT_BALANCED, NdsLayoutKind.PORTRAIT_TOUCH_FOCUS, NdsLayoutKind.PORTRAIT_FULL_WIDTH, NdsLayoutKind.PORTRAIT_CLASSIC_HANDHELD,
        )) + listOf(NdsLayoutKind.PIP)
    // the eight standard layouts (the retired D2 is not offered, D-073), then E4-E picture-in-picture in both orientations
    val swap = NdsScreens.swapLabel(config, pip?.hidden == true)
    val isPip = config.kind == NdsLayoutKind.PIP && pip != null
    GaBottomSheet(
        stringResource(R.string.nds_layout_title), null,
        rows.map { k -> SheetAction(if (k == config.kind) "✓" else "", ndsLayoutName(k), null, accent = k == config.kind, tag = "ndsLayout_${k.name}") { onPick(k) } } +
            SheetAction("⇅", ndsSwapName(swap), null, tag = "ndsLayoutSwap", onClick = onSwap) +
            SheetAction("▧", stringResource(R.string.pm_nds_adjust), null, tag = "ndsLayoutAdjust", onClick = onAdjust),
        onDismiss, tag = "ndsLayoutSheet",
        extra = if (!isPip) null else { _ -> PipSection(pip!!) },
    )
}

/** E4-E: "画中画副屏" — opacity ("副屏不透明度", 100 % = fully opaque) of the floating screen and hide / show (shown only while PIP is the layout). */
@Composable
private fun PipSection(p: PipControls) {
    var drag by remember { mutableStateOf<Int?>(null) }
    val shown = drag ?: p.alpha
    Text(stringResource(R.string.nds_pip_section), fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.padding(top = 4.dp).testTag("pipSection"))
    Box(Modifier.testTag("pipAlpha")) {
        xyz.goosegba.arc.core.designsystem.SliderRow(
            stringResource(R.string.nds_pip_alpha), "$shown%", shown.toFloat(), NdsScreens.PIP_ALPHA_MIN.toFloat()..100f, 0,
            { v -> val n = v.roundToInt(); drag = n; p.onAlpha(n) },
            ends = stringResource(R.string.nds_pip_alpha_lo) to stringResource(R.string.nds_pip_alpha_hi),
        ) { val n = drag ?: return@SliderRow; drag = null; p.onAlphaDone(n) }
    }
    // "恢复默认": back to 100 % (fully opaque); the stored value is removed
    xyz.goosegba.arc.core.designsystem.PillButton(
        stringResource(R.string.nds_pip_alpha_reset), { drag = null; p.onAlpha(NdsScreens.PIP_ALPHA_DEFAULT); p.onAlphaDone(NdsScreens.PIP_ALPHA_DEFAULT) },
        enabled = shown != NdsScreens.PIP_ALPHA_DEFAULT, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("pipAlphaReset"),
    )
    Box(Modifier.testTag("pipHide")) {
        xyz.goosegba.arc.core.designsystem.SwitchRow(stringResource(R.string.nds_pip_hide), stringResource(R.string.nds_pip_hide_d), p.hidden) { h -> p.onHidden(h) }
    }
}

/** "当前：上屏 / 下屏" tag in the visible screen's top-left corner (S08-04). */
@Composable
fun NdsSingleTag(r: ScreenRect, bottomShown: Boolean) {
    val d = LocalDensity.current
    Text(
        stringResource(if (bottomShown) R.string.nds_current_bottom else R.string.nds_current_top),
        fontSize = 13.sp, color = Color(0xFFE9EAEC),
        modifier = Modifier.offset { IntOffset((r.left + 12 * d.density).roundToInt(), (r.top + 12 * d.density).roundToInt()) }
            .clip(RoundedCornerShape(12.dp)).background(Color(0xD9505660)).padding(horizontal = 10.dp, vertical = 4.dp).testTag("ndsSingleTag"),
    )
}

// Keep edits transient until the last finger lifts normally. The platform
// delivers cancellation as consumed releases, or cancels the coroutine if
// the window, layout or input node changed during this gesture.
internal suspend fun AwaitPointerEventScope.trackNdsEdit(
    down: PointerInputChange, initial: ScreenRect, resizing: Boolean, viewW: Float, viewH: Float,
    clamp: (NormScreen) -> NormScreen, preview: (ScreenRect) -> Unit, save: (NormScreen) -> Unit,
) {
    down.consume()
    var last = down.position
    var current = initial
    var pinch: Pair<Float, Float>? = null
    var committed = false
    try {
        while (true) {
            val changes = awaitPointerEvent().changes
            if (changes.any { it.previousPressed && !it.pressed && it.isConsumed }) return
            val pressed = changes.filter { it.pressed }
            if (pressed.isEmpty()) {
                if (current != initial && changes.any { it.previousPressed }) {
                    save(NdsScreens.toNorm(current, viewW, viewH))
                    committed = true
                }
                return
            }
            val r = current
            val norm = if (pressed.size >= 2 || pinch != null) {
                // After a pinch the remaining finger waits for a new gesture.
                changes.forEach { it.consume() }
                if (pressed.size < 2) continue
                val distance = (pressed[0].position - pressed[1].position).getDistance()
                val start = pinch ?: (distance to r.width).also { pinch = it }
                if (start.first <= 1f || distance == start.first && current == initial) continue
                NormScreen(r.cx / viewW, r.cy / viewH, start.second * distance / start.first / viewW)
            } else {
                val c = pressed.firstOrNull { it.id == down.id } ?: return
                c.consume()
                if (c.position == last) continue
                val delta = c.position - last
                last = c.position
                if (resizing) {
                    val w = max(c.position.x - r.left, (c.position.y - r.top) * 4f / 3f)
                    val cw = w.coerceIn(NdsScreens.MIN_W * viewW, NdsScreens.MAX_W * viewW)
                    NormScreen((r.left + cw / 2f) / viewW, (r.top + cw * 3f / 8f) / viewH, cw / viewW)
                } else NormScreen((r.cx + delta.x) / viewW, (r.cy + delta.y) / viewH, r.width / viewW)
            }
            current = NdsScreens.fromNorm(clamp(norm), viewW, viewH)
            preview(current)
        }
    } finally {
        if (!committed && current != initial) preview(initial)
    }
}

/**
 * "调整双屏" (F-NDS-03, S08-13 / S08-14, A-20): each visible screen becomes a light-grey block with a
 * "上屏 · 49%" tag and a purple corner handle; drag a block to move it, drag the handle to resize
 * (4:3 kept, 15–100 % of the width, centre stays on screen). Each change is saved on release.
 * The floating bar has "重置" (back to the layout's default) and "完成".
 */
@Composable
fun NdsAdjustOverlay(
    rects: Map<NdsScreen, ScreenRect?>,
    viewW: Float,
    viewH: Float,
    onChange: (NdsScreen, NormScreen) -> Unit,
    onReset: () -> Unit,
    onDone: () -> Unit,
    /** Straight to the key editor of this layout (batch 5: linked editors). */
    onKeys: (() -> Unit)? = null,
    /** E4-E: "取消" — back to the places the screens had when the adjust was opened. */
    onCancel: (() -> Unit)? = null,
    /** E4-E: drawing order, bottom-most first (the top-most screen takes the finger first). */
    order: List<NdsScreen> = listOf(NdsScreen.TOP, NdsScreen.BOTTOM),
    /** E4-E: the limits of each screen (PIP: the floating screen stays wholly inside, within its size range). */
    clampOf: (NdsScreen, NormScreen) -> NormScreen = { _, n -> NdsScreens.clamp(n) },
    /** E4-E: the floating screen in PIP (labelled 副屏), null for the other layouts. */
    subOf: NdsScreen? = null,
) {
    val d = LocalDensity.current.density
    var live by remember(rects, viewW, viewH) { mutableStateOf(rects) }
    val change by rememberUpdatedState(onChange)
    val handle = 25.6f * d // S08-14: 67 px
    Box(Modifier.fillMaxSize().testTag("ndsAdjust")) {
        Canvas(
            Modifier.fillMaxSize().pointerInput(rects, viewW, viewH, order, handle) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val p = down.position
                    // Top-most first (the reverse of the drawing order).
                    val hitOrder = order.reversed()
                    var target: NdsScreen? = null
                    var resizing = false
                    for (s in hitOrder) {
                        val r = live[s] ?: continue
                        if (p.x in (r.right - handle * 1.4f)..(r.right + handle * 0.4f) && p.y in (r.bottom - handle * 1.4f)..(r.bottom + handle * 0.4f)) { target = s; resizing = true; break }
                    }
                    if (target == null) for (s in hitOrder) { val r = live[s] ?: continue; if (r.contains(p.x, p.y)) { target = s; break } }
                    val s = target ?: return@awaitEachGesture
                    val initial = live[s] ?: return@awaitEachGesture
                    trackNdsEdit(down, initial, resizing, viewW, viewH,
                        clamp = { clampOf(s, it) },
                        preview = { live = live + (s to it) },
                        save = { change(s, it) },
                    )
                }
            },
        ) {
            for (s in order) {
                val r = live[s] ?: continue
                drawRect(if (s == subOf) Color(0xFFBFC4CC) else Color(0xFFD9D9D9), Offset(r.left, r.top), Size(r.width, r.height))
                drawRect(if (s == subOf) GaColors.Accent else Color(0xFF0D1116), Offset(r.left, r.top), Size(r.width, r.height), style = Stroke((if (s == subOf) 3f else 1.5f) * d))
                // Purple resize handle with a ↖↘ arrow (S08-14).
                val hl = Offset(r.right - handle - 2 * d, r.bottom - handle - 2 * d)
                drawRoundRect(GaColors.platformAccent(xyz.goosegba.arc.core.model.Platform.NDS), hl, Size(handle, handle), CornerRadius(4 * d))
                val a = hl + Offset(handle * 0.24f, handle * 0.24f); val b = hl + Offset(handle * 0.76f, handle * 0.76f)
                val ink = Color(0xFF15181F); val sw = 2.4f * d; val tip = handle * 0.22f
                drawLine(ink, a, b, sw, StrokeCap.Round)
                drawLine(ink, a, a + Offset(tip, 0f), sw, StrokeCap.Round); drawLine(ink, a, a + Offset(0f, tip), sw, StrokeCap.Round)
                drawLine(ink, b, b - Offset(tip, 0f), sw, StrokeCap.Round); drawLine(ink, b, b - Offset(0f, tip), sw, StrokeCap.Round)
            }
        }
        for (s in order) {
            val r = live[s] ?: continue
            val role = when { subOf == null -> ""; s == subOf -> stringResource(R.string.nds_pip_sub) + " · "; else -> stringResource(R.string.nds_pip_main) + " · " }
            Text(
                role + stringResource(if (s == NdsScreen.TOP) R.string.nds_top_pct else R.string.nds_bottom_pct, NdsScreens.percent(r, viewW)),
                fontSize = 15.sp, color = Color(0xFFF3EFE4),
                modifier = Modifier.offset { IntOffset((r.left + 12 * d).roundToInt(), (r.top + 10 * d).roundToInt()) }
                    .clip(RoundedCornerShape(12.dp)).background(Color(0xF0202833)).padding(horizontal = 9.dp, vertical = 4.dp)
                    .testTag(if (s == NdsScreen.TOP) "ndsAdjustTop" else "ndsAdjustBottom"),
            )
        }
        // Floating bar (S08-14): hint · 重置 · 完成 (orange).
        Row(
            // Inside the screen with a margin; the buttons are measured first and the hint takes what is left (it
            // wraps), so a long hint (English) can never squeeze 完成 out of reach (found on the Android 16 run).
            Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = 14.dp).clip(RoundedCornerShape(24.dp)).background(Color(0xF0141B23))
                .padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp).testTag("ndsAdjustBar"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.nds_adjust_hint), fontSize = 14.sp, color = GaColors.Ink, maxLines = 2, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(4.dp))
            if (onKeys != null) Text(
                stringResource(R.string.nds_keys), fontSize = 15.sp, color = GaColors.Ink,
                modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(Color(0xFF1C2530)).border(1.dp, Color(0xFF333B45), RoundedCornerShape(20.dp))
                    .clickable(onClick = onKeys).padding(horizontal = 16.dp, vertical = 8.dp).testTag("ndsAdjustKeys"),
            )
            if (onCancel != null) Text(
                stringResource(R.string.nds_cancel), fontSize = 15.sp, color = GaColors.Ink,
                modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(Color(0xFF1C2530)).border(1.dp, Color(0xFF333B45), RoundedCornerShape(20.dp))
                    .clickable(onClick = onCancel).padding(horizontal = 16.dp, vertical = 8.dp).testTag("ndsAdjustCancel"),
            )
            Text(
                stringResource(R.string.nds_reset), fontSize = 15.sp, color = GaColors.Ink,
                modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(Color(0xFF1C2530)).border(1.dp, Color(0xFF333B45), RoundedCornerShape(20.dp))
                    .clickable(onClick = onReset).padding(horizontal = 16.dp, vertical = 8.dp).testTag("ndsAdjustReset"),
            )
            Text(
                stringResource(R.string.nds_done), fontSize = 15.sp, fontWeight = FontWeight.Medium, color = GaColors.OnAccent,
                modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(GaColors.Accent).clickable(onClick = onDone)
                    .padding(horizontal = 16.dp, vertical = 8.dp).testTag("ndsAdjustDone"),
            )
        }
    }
}

