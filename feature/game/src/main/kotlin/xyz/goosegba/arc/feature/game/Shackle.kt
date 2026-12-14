// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import xyz.goosegba.arc.core.designsystem.LocalGaReduceMotion

/** Gold-orange metal (dark → light → highlight → mid) shared by the round-key clasp and the dial clamps. */
internal val LockMetal = listOf(Color(0xFF9C5A12), Color(0xFFF2A33A), Color(0xFFFFE0A0), Color(0xFFC8801F))
internal val LockRim = Color(0xFF241505)

/**
 * E3-C lock mark of a ROUND function key (ring items, rewind key) — owner's choice 2026-12-04 (scheme B of two compared
 * on the device): a metal arc clasp hugging the key's upper rim, its two ends and a centre latch set into the key's
 * frame, so the round key itself reads as the locked body. No lock case, keyhole, text badge or own background; it
 * stays inside the unlock hold ring's radius. Drawing only; never takes touches, never decides.
 *
 * [t]: 0 = gone, 1 = locked. Locking: the clasp fades in spread out and short, then closes onto the frame and grows
 * to its full span; unlocking runs it back (loosens, spreads, fades). Only the real state change drives it.
 */
fun DrawScope.drawKeyLock(center: Offset, radius: Float, t: Float) {
    if (t <= 0.001f) return
    val alpha = (t / 0.3f).coerceIn(0f, 1f)
    val closed = ((t - 0.3f) / 0.7f).coerceIn(0f, 1f)
    val c = 1f - (1f - closed) * (1f - closed)
    drawArcClasp(center, radius, c, alpha)
}

/** Restrained gold-orange for the clasp (less bright than [LockMetal]). */
private val SoftMetal = listOf(Color(0xFF8A5416), Color(0xFFE0952E), Color(0xFFF1C680), Color(0xFFB8781F))

private fun DrawScope.drawArcClasp(center: Offset, radius: Float, c: Float, alpha: Float) {
    val band = 3.2f * density
    // closed: the band's inner half lies on the key's frame (set into it); open: spread out by 6 dp
    val gapOut = 0.6f * density + (1f - c) * 6f * density
    val br = radius + gapOut // band centre radius
    val half = 30f + 12f * c // half span (degrees from the top)
    val rect = Rect(center.x - br, center.y - br, center.x + br, center.y + br)
    val brush = Brush.linearGradient(SoftMetal, Offset(center.x - br, center.y - br), Offset(center.x + br, center.y - br * 0.4f))
    drawArc(LockRim, -90f - half, 2f * half, false, rect.topLeft, rect.size, alpha = alpha * 0.8f, style = Stroke(band + 1.4f * density, cap = StrokeCap.Butt))
    drawArc(brush, -90f - half, 2f * half, false, rect.topLeft, rect.size, alpha = alpha, style = Stroke(band, cap = StrokeCap.Butt))
    // a fine highlight along the outer edge
    val hr = br + band * 0.28f
    drawArc(Color(0x88FFF3D6), -90f - half * 0.8f, half * 1.1f, false, Offset(center.x - hr, center.y - hr), Size(hr * 2f, hr * 2f), alpha = alpha, style = Stroke(band * 0.22f, cap = StrokeCap.Round))
    // the two ends and the centre latch reach into the key's frame (their inner ends pull in as it closes)
    val inner = radius - (0.5f + 2.2f * c) * density
    for (a in listOf(-half, half, 0f)) {
        val rad = Math.toRadians((a - 90f).toDouble())
        val dx = kotlin.math.cos(rad).toFloat(); val dy = kotlin.math.sin(rad).toFloat()
        val wTab = if (a == 0f) band * 0.55f else band * 0.95f
        val p0 = Offset(center.x + dx * (br + band / 2f), center.y + dy * (br + band / 2f))
        val p1 = Offset(center.x + dx * inner, center.y + dy * inner)
        drawLine(LockRim, p0, p1, strokeWidth = wTab + 1.2f * density, alpha = alpha * 0.8f)
        drawLine(brush, p0, p1, strokeWidth = wTab, alpha = alpha)
    }
}

/**
 * E3-C lock mark of the fast-forward dial: two gold clamps gripping the knob from both sides along the track (in the
 * dial's own horizontal frame; the caller rotates it for the upright dial). [knobX]/[cy] the knob centre, [u] 1 dp at
 * the dial's scale. t: 0 = gone, 1 = clamped; the jaws close in from outside while fading in, and open out on release.
 */
fun DrawScope.drawDialClamps(knobX: Float, cy: Float, u: Float, t: Float) {
    if (t <= 0.001f) return
    val alpha = (t / 0.4f).coerceIn(0f, 1f)
    val closed = ((t - 0.2f) / 0.8f).coerceIn(0f, 1f)
    val c = 1f - (1f - closed) * (1f - closed)
    val gap = 0.6f * u + (1f - c) * 7f * u // from the knob's side
    val kw = 16f * u
    val h = 14f * u // shorter than the knob (22.9 dp): the numbers beside it stay clear
    val bw = 3.2f * u // clamp body
    val jaw = 3.4f * u // jaws reaching over the knob edge
    for (side in listOf(-1f, 1f)) {
        val inner = knobX + side * (kw / 2f + gap)
        val outer = inner + side * bw
        val l = minOf(inner, outer); val top = cy - h / 2f
        val body = Path().apply {
            // a "[" (left) or "]" (right): body plus two short jaws pointing at the knob
            moveTo(outer, top); lineTo(inner - side * jaw, top); lineTo(inner - side * jaw, top + 2.2f * u); lineTo(inner, top + 2.2f * u)
            lineTo(inner, top + h - 2.2f * u); lineTo(inner - side * jaw, top + h - 2.2f * u); lineTo(inner - side * jaw, top + h); lineTo(outer, top + h); close()
        }
        drawPath(body, LockRim, alpha = alpha * 0.9f, style = Stroke(1.4f * u))
        drawPath(body, Brush.horizontalGradient(if (side < 0) LockMetal else LockMetal.reversed(), l - jaw, l + bw + jaw), alpha = alpha)
        // highlight along the outer face and a screw on the body
        drawLine(Color(0xCCFFF6DD), Offset(outer - side * 0.7f * u, top + 1.2f * u), Offset(outer - side * 0.7f * u, top + h - 1.2f * u), strokeWidth = 0.8f * u, alpha = alpha)
        drawCircle(Color(0xFF7A4610), radius = 0.9f * u, center = Offset((inner + outer) / 2f, cy), alpha = alpha)
    }
}

/** The lock state 0…1 following [locked]: 220 ms mechanical lock / unlock, a direct switch with reduced motion. */
@Composable
fun animateShackle(locked: Boolean): State<Float> {
    val reduce = LocalGaReduceMotion.current
    return animateFloatAsState(if (locked) 1f else 0f, if (reduce) snap() else tween(220), label = "shackle")
}

/** The list's flat lock state: a plain fade (200 ms), a direct switch with reduced motion. */
@Composable
fun animateFade(on: Boolean): State<Float> {
    val reduce = LocalGaReduceMotion.current
    return animateFloatAsState(if (on) 1f else 0f, if (reduce) snap() else tween(200), label = "lockFade")
}

/**
 * A plain line padlock for the settings page (owner 2026-12-03: settings stress clear information, not mechanics):
 * closed = the shackle down in the body; open = the shackle raised with its right leg out of the body.
 */
@Composable
fun LineLockIcon(locked: Boolean, color: Color, size: Dp = 22.dp) {
    val reduce = LocalGaReduceMotion.current
    val t = animateFloatAsState(if (locked) 1f else 0f, if (reduce) snap() else tween(180), label = "lineLock")
    Canvas(Modifier.size(size).testTag(if (locked) "lockIconClosed" else "lockIconOpen")) {
        val w = this.size.width; val h = this.size.height; val sw = 1.8.dp.toPx()
        val bodyTop = h * 0.46f
        drawRoundRect(color, Offset(w * 0.18f, bodyTop), Size(w * 0.64f, h * 0.46f), CornerRadius(w * 0.08f), style = Stroke(sw))
        drawCircle(color, radius = sw * 0.75f, center = Offset(w / 2f, bodyTop + h * 0.21f))
        val r = w * 0.19f
        val lift = (1f - t.value) * h * 0.14f
        val p = Path().apply {
            moveTo(w / 2f - r, bodyTop)
            lineTo(w / 2f - r, h * 0.30f - lift)
            arcTo(Rect(w / 2f - r, h * 0.30f - lift - r, w / 2f + r, h * 0.30f - lift + r), 180f, 180f, false)
            // closed: the right leg goes down into the body; open: it stops short, above the body
            lineTo(w / 2f + r, if (t.value > 0.5f) bodyTop else h * 0.30f - lift + h * 0.04f)
        }
        drawPath(p, color, style = Stroke(sw, cap = StrokeCap.Round))
    }
}
