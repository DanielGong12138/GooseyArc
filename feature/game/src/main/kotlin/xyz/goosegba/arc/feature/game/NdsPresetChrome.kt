// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.designsystem.BrandLockup
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.Wordmark
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Platform
import kotlin.math.roundToInt

/*
 * Body and labels of the batch-5 portrait presets (NdsPortraitPresets). All drawn in code, original
 * GooseyArc shapes and colours: no picture from the reference sheets, no third-party artwork, no console
 * maker's logo or outline. Colours follow DESIGN_TOKENS (dark body, sunken wells, NDS accent #A594F5).
 */

private val ShellTop = Color(0xFF343B46)
private val ShellBottom = Color(0xFF242A33)
private val ShellEdge = Color(0xFF4A5360)
private val HoleDark = Color(0xFF0F1318)
private val Muted = Color(0xFF8B95A1)

/** Under the screens: D's two-part body, hinge, speaker grilles and embossed wordmark; A–C's header row. */
@Composable
fun NdsPresetBody(g: NdsPortraitPresets.Geometry, kind: NdsLayoutKind, showLayoutName: Boolean = true) {
    val d = LocalDensity.current.density
    Canvas(Modifier.fillMaxSize().graphicsLayer().testTag("ndsPresetBody")) { // static body, own cached layer
        for ((i, s) in g.shells.withIndex()) {
            val corner = CornerRadius(22f * d)
            // Soft drop shadow, matte body with a light top edge, thin outline.
            drawRoundRect(Color.Black.copy(alpha = 0.35f), Offset(s.left, s.top + 4f * d), Size(s.width, s.height), corner)
            drawRoundRect(Brush.verticalGradient(listOf(ShellTop, ShellBottom), s.top, s.bottom), Offset(s.left, s.top), Size(s.width, s.height), corner)
            drawRoundRect(Color.White.copy(alpha = 0.05f), Offset(s.left + 2f * d, s.top + 2f * d), Size(s.width - 4f * d, s.height * 0.45f), CornerRadius(20f * d))
            drawRoundRect(ShellEdge, Offset(s.left, s.top), Size(s.width, s.height), corner, style = Stroke(1.2f * d))
            // A fine chamfer line inside the edge of the lower body: a second, GooseyArc-specific outline.
            if (i == 1) drawRoundRect(Color.Black.copy(alpha = 0.25f), Offset(s.left + 6f * d, s.top + 6f * d), Size(s.width - 12f * d, s.height - 12f * d), CornerRadius(17f * d), style = Stroke(1f * d))
        }
        g.hinge?.let { h -> drawHinge(h.left, h.top, h.width, h.height, d) }
        for (c in g.speakers) drawGrille(c, d)
    }
    // Debossed brand wordmark under the lower screen (D): the unified Wordmark asset in three tints —
    // dark upper-left edge, light lower-right edge, body-colour face.
    g.emboss?.let { e ->
        val wordW = 92.dp
        val wPx = 92f * d; val hPx = wPx * 0.16f
        for ((dx, tint) in listOf(-0.8f to Color.Black.copy(alpha = 0.55f), 0.8f to Color.White.copy(alpha = 0.10f), 0f to Color(0xFF2A3039))) {
            Wordmark(wordW, Modifier.offset { IntOffset((e.x - wPx / 2f + dx * d).roundToInt(), (e.y - hPx / 2f + dx * d).roundToInt()) }, tint = tint)
        }
    }
    // Brand row: in the header (A–C) or inside the upper body (D).
    val brandTop = g.header?.let { it.center.y } ?: g.shells.firstOrNull()?.let { it.top + 20f * d }
    if (brandTop != null) {
        val left = g.shells.firstOrNull()?.left?.plus(18f * d) ?: (16f * d)
        Row(
            Modifier.offset { IntOffset(left.roundToInt(), (brandTop - 11f * d).roundToInt()) }.height(22.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BrandLockup(markHeight = 20.dp, wordWidth = 80.dp)
            Text(
                "NDS", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = GaColors.platformAccent(Platform.NDS),
                modifier = Modifier.clip(RoundedCornerShape(5.dp)).background(GaColors.platformAccent(Platform.NDS).copy(alpha = 0.16f)).padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
    }
    if (showLayoutName) g.header?.let { h ->
        // Between the brand row (left) and the menu pill (right) only, one line: longer names (English) shorten
        // with an ellipsis instead of running into the NDS badge (found on the English Android 16 run).
        Box(
            Modifier.fillMaxWidth().offset { IntOffset(0, (h.center.y - 9f * d).roundToInt()) }.padding(start = 168.dp, end = 88.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Text(ndsLayoutName(kind), fontSize = 12.sp, color = Muted, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.testTag("ndsPresetName"))
        }
    }
}

/** Hinge bar between the two bodies: a dark knurled cylinder with two collars (visual only, no touch area). */
private fun DrawScope.drawHinge(x: Float, y: Float, w: Float, h: Float, d: Float) {
    val r = CornerRadius(h / 2f)
    drawRoundRect(Color.Black.copy(alpha = 0.4f), Offset(x, y + 2f * d), Size(w, h), r)
    drawRoundRect(Brush.verticalGradient(listOf(Color(0xFF1A1F26), Color(0xFF454D58), Color(0xFF2A3038), Color(0xFF151A20)), y, y + h), Offset(x, y), Size(w, h), r)
    // Knurling: short vertical ribs along the bar.
    var rx = x + h
    while (rx < x + w - h) {
        drawLine(Color.White.copy(alpha = 0.06f), Offset(rx, y + h * 0.22f), Offset(rx, y + h * 0.78f), 1f * d)
        rx += 5f * d
    }
    // Two collars, a third of the way in from each end.
    for (cx in listOf(x + w * 0.30f, x + w * 0.70f)) {
        drawRoundRect(Brush.verticalGradient(listOf(Color(0xFF2B323B), Color(0xFF5A6370), Color(0xFF232931)), y, y + h), Offset(cx - 5f * d, y - 1f * d), Size(10f * d, h + 2f * d), CornerRadius(3f * d))
    }
    drawRoundRect(Color(0xFF59626E), Offset(x, y), Size(w, h), r, style = Stroke(1f * d))
}

/** Speaker grille: 3 × 5 drilled holes with a lit lower lip. */
private fun DrawScope.drawGrille(c: Offset, d: Float) {
    val step = 7f * d
    for (row in -2..2) for (col in -1..1) {
        val p = c + Offset(col * step, row * step)
        drawCircle(Color.White.copy(alpha = 0.07f), 2.1f * d, p + Offset(0f, 0.8f * d))
        drawCircle(HoleDark, 2f * d, p)
    }
}

/**
 * Above the pad: the tappable pills (☰ 菜单, ▱ 屏幕布局, 放大上屏, 触控笔设置) and the info chip
 * "下屏：直接触控". They sit on top of the virtual pad so their own touches never reach it.
 * While B's upper screen is enlarged, "放大上屏" (now under the picture) gives way to "恢复双屏" in the header.
 */
@Composable
fun NdsPresetChips(
    g: NdsPortraitPresets.Geometry, enlarged: Boolean,
    onMenu: () -> Unit, onLayout: () -> Unit, onEnlarge: () -> Unit, onStylus: () -> Unit,
    /** E3-A (X-PLAY-01): the menu chip as a gesture, like the menu key (phase 0 down, 1 move, 2 up, 3 cancelled; px in this box). */
    onMenuGesture: ((phase: Int, x: Float, y: Float, t: Long) -> Unit)? = null,
) {
    val d = LocalDensity.current.density
    val chips = if (!enlarged) g.chips else g.chips.filter { it.id != "enlarge" } +
        listOfNotNull(g.header?.let { h -> NdsPortraitPresets.Chip("restore", h.center, 104f * d, 30f * d) })
    for (c in chips) {
        val label = stringResource(
            when (c.id) {
                "menu" -> R.string.nds_c_menu
                "layout" -> R.string.nds_c_layout
                "touchInfo" -> R.string.nds_c_touch
                "stylus" -> R.string.nds_c_stylus
                "restore" -> R.string.nds_c_restore
                else -> R.string.nds_c_enlarge
            },
        )
        val shape = RoundedCornerShape(14.dp)
        var m = Modifier
            .offset { IntOffset((c.center.x - c.width / 2f).roundToInt(), (c.center.y - c.height / 2f).roundToInt()) }
            .size((c.width / d).dp, (c.height / d).dp)
            .clip(shape)
            .testTag("ndsPresetChip_${c.id}")
        m = if (c.info) m.background(Color(0x66141B23)).border(1.dp, Color(0xFF2B333D), shape)
        else if (c.id == "restore") m.background(GaColors.platformAccent(Platform.NDS).copy(alpha = 0.22f)).border(1.dp, GaColors.platformAccent(Platform.NDS), shape).clickable { onEnlarge() }
        else if (c.id == "menu" && onMenuGesture != null) {
            val ox = c.center.x - c.width / 2f; val oy = c.center.y - c.height / 2f
            m.background(Color(0xFF1C2530)).border(1.dp, Color(0xFF333B45), shape).pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    onMenuGesture(0, down.position.x + ox, down.position.y + oy, down.uptimeMillis)
                    var ended = false
                    try {
                        while (true) {
                            val e = awaitPointerEvent()
                            val ch = e.changes.firstOrNull { it.id == down.id } ?: continue
                            val cancelled = !ch.pressed && ch.isConsumed // ACTION_CANCEL arrives as an already consumed release
                            ch.consume()
                            if (!ch.pressed) { ended = true; onMenuGesture(if (cancelled) 3 else 2, ch.position.x + ox, ch.position.y + oy, ch.uptimeMillis); break }
                            onMenuGesture(1, ch.position.x + ox, ch.position.y + oy, ch.uptimeMillis)
                        }
                    } finally { if (!ended) onMenuGesture(3, 0f, 0f, 0L) }
                }
            }
        }
        else m.background(Color(0xFF1C2530)).border(1.dp, Color(0xFF333B45), shape).clickable {
            when (c.id) { "menu" -> onMenu(); "layout" -> onLayout(); "stylus" -> onStylus(); else -> onEnlarge() }
        }
        Box(m, contentAlignment = Alignment.Center) {
            Text(label, fontSize = 11.sp, color = if (c.info) Muted else Color(0xFFE6E8EB), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp))
        }
    }
}

/** "显示触点": a thin ring in the NDS accent where the stylus finger is on the lower screen. */
@Composable
fun StylusDot(p: Offset) {
    val d = LocalDensity.current.density
    Canvas(Modifier.fillMaxSize().testTag("ndsStylusDot")) {
        drawCircle(Color.Black.copy(alpha = 0.45f), 9f * d, p, style = Stroke(3.5f * d))
        drawCircle(GaColors.platformAccent(Platform.NDS), 9f * d, p, style = Stroke(2f * d))
    }
}

/** "触控笔设置" (X-NDS-P2 quick action, also under 设置 for every NDS layout). */
@Composable
fun NdsStylusSheet(dot: Boolean, edge: Boolean, first: Boolean, onFirst: (Boolean) -> Unit, onDot: (Boolean) -> Unit, onEdge: (Boolean) -> Unit, onDismiss: () -> Unit) {
    xyz.goosegba.arc.core.designsystem.GaBottomSheet(
        stringResource(R.string.nds_stylus_title), null, emptyList(), onDismiss, tag = "ndsStylusSheet",
    ) {
        Box(Modifier.testTag("ndsTouchFirstRow")) { xyz.goosegba.arc.core.designsystem.SwitchRow(stringResource(R.string.nds_touch_first), stringResource(R.string.nds_touch_first_hint), first, onFirst) }
        Box(Modifier.testTag("ndsStylusDotRow")) { xyz.goosegba.arc.core.designsystem.SwitchRow(stringResource(R.string.nds_stylus_dot), null, dot, onDot) }
        Box(Modifier.testTag("ndsStylusEdgeRow")) { xyz.goosegba.arc.core.designsystem.SwitchRow(stringResource(R.string.nds_stylus_edge), null, edge, onEdge) }
    }
}
