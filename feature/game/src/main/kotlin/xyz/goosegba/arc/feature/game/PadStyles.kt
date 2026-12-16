// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.model.SettingKeys
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.engine.api.Buttons
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/*
 * Batch 6: the other seven D-pad styles and seven key styles (INPUT_SPEC §4.1 / §4.2, F-INP-02 / F-INP-03).
 * All drawings are new and original; names are neutral (D-031 item 6, E-19): no style copies or names a
 * commercial controller. The default GooseyArc disc and mechanical keys are drawn by VirtualPad.kt and are
 * unchanged. Every style uses the same motion as the default (PadMotion press depth, D-pad tilt), so the
 * accepted press / rebound animation (D-057) applies to all of them. The DS touch LCD can receive
 * a new stroke through transparent space between the four outlined direction keys.
 * Only the face keys (A, B, X, Y and keys added in the editor, D-058) change with the key style;
 * L / R, SELECT / START, ☰, ⇅, the rewind key and the fast-forward dial keep their accepted look.
 */

/** Stored value of SettingKeys.dpadStyle, in the order of INPUT_SPEC §4.1. */
enum class DpadStyle(val key: String) {
    CROSS("cross"), DISC("disc"), STICK("stick"), FACETED("faceted"), DISC_CROSS("disc_cross"),
    METAL("metal"), OUTLINE("outline"), GOOSEY("goosey");
    companion object { fun of(v: String?) = entries.firstOrNull { it.key == v } ?: GOOSEY }
}

/** Stored value of SettingKeys.abStyle, in the order of INPUT_SPEC §4.2. */
enum class KeyStyle(val key: String) {
    RUBBER("rubber"), RUBBER_CONCAVE("rubber_concave"), COLOR_LETTERS("letters"), SHAPES("shapes"),
    WARM_PAIR("warm"), PIXEL("pixel"), OUTLINE("outline"), GOOSEY("goosey");
    companion object { fun of(v: String?) = entries.firstOrNull { it.key == v } ?: GOOSEY }
}

data class PadSkin(val dpad: DpadStyle = DpadStyle.GOOSEY, val keys: KeyStyle = KeyStyle.GOOSEY)

internal fun PadSkin.displayedDpad(crossDpad: Boolean, glass: Boolean): DpadStyle? = when {
    glass -> null
    crossDpad -> DpadStyle.CROSS
    else -> dpad
}

/** The current D-pad and key style from the settings. */
@Composable
fun rememberPadSkin(settings: SettingsStore): PadSkin {
    val d by settings.string(SettingKeys.dpadStyle).collectAsState(initial = SettingKeys.dpadStyle.default)
    val k by settings.string(SettingKeys.abStyle).collectAsState(initial = SettingKeys.abStyle.default)
    return PadSkin(DpadStyle.of(d), KeyStyle.of(k))
}

private val ink = Color(0xFFE6E8EB)
private val idle = Color(0xFFB4BAC1)
private fun dk(c: Color, k: Float) = Color(c.red * k, c.green * k, c.blue * k, c.alpha)
private fun lt(c: Color, k: Float) = Color(c.red + (1 - c.red) * k, c.green + (1 - c.green) * k, c.blue + (1 - c.blue) * k, c.alpha)

// ---- D-pad styles -------------------------------------------------------------------------------------------

private val cardinals = listOf(0f to -1f, 0f to 1f, -1f to 0f, 1f to 0f)

/** Shared by the painter and the lower LCD. The outline straddles each rounded rectangle. */
internal class OutlineDpadGeometry(key: KeySlot, tilt: Offset, density: Float) {
    private val r = key.size.width / 2f
    private val center = key.center + tilt * r * DPAD_SHIFT * 0.5f
    val half = r * 0.34f
    val corner = half * 0.25f
    val stroke = 1.6f * density

    fun block(dx: Float, dy: Float) = center + Offset(dx, dy) * r * 0.58f

    fun contains(point: Offset): Boolean {
        val straight = half - corner
        val outer = corner + stroke * 0.5f
        return cardinals.any { (dx, dy) ->
            val delta = point - block(dx, dy)
            val x = (abs(delta.x) - straight).coerceAtLeast(0f)
            val y = (abs(delta.y) - straight).coerceAtLeast(0f)
            x * x + y * y <= outer * outer
        }
    }
}

/** Draws [style] (never GOOSEY / CROSS, which VirtualPad draws itself). */
internal fun DrawScope.drawDpadStyle(style: DpadStyle, k: KeySlot, motion: PadMotion?, platform: Platform, a: Float) {
    val c = k.center
    val r = k.size.width / 2f
    val tilt = motion?.tilt?.value ?: Offset.Zero
    val dirs = motion?.dpadDirs ?: 0
    val hot = GaColors.platformAccent(platform)
    val off = Offset(tilt.x, tilt.y) * r * DPAD_SHIFT
    fun on(dx: Float, dy: Float) = when {
        dy < 0 -> dirs and Buttons.UP != 0
        dy > 0 -> dirs and Buttons.DOWN != 0
        dx < 0 -> dirs and Buttons.LEFT != 0
        else -> dirs and Buttons.RIGHT != 0
    }
    fun triangle(center: Offset, dx: Float, dy: Float, len: Float, half: Float, color: Color) {
        val tip = center + Offset(dx, dy) * len
        val back = center + Offset(dx, dy) * (len * 0.45f)
        val p = Offset(-dy, dx) * half
        drawPath(Path().apply { moveTo(tip.x, tip.y); lineTo(back.x + p.x, back.y + p.y); lineTo(back.x - p.x, back.y - p.y); close() }, color)
    }
    when (style) {
        DpadStyle.DISC -> {
            // Plain disc: one raised round plate, four small arrows, no well, no grain.
            drawCircle(Color.Black.copy(alpha = 0.45f * a), radius = r * 0.94f, center = c - off * 0.5f + Offset(0f, r * 0.05f))
            val cc = c + off
            drawCircle(Brush.verticalGradient(listOf(Color(0xFF3E444C), Color(0xFF262B31)), cc.y - r, cc.y + r), radius = r * 0.92f, center = cc, alpha = a)
            drawCircle(Color.White.copy(alpha = 0.07f * a), radius = r * 0.92f, center = cc, style = Stroke(1.2f * density))
            for ((dx, dy) in cardinals) triangle(cc + Offset(dx, dy) * r * 0.30f, dx, dy, r * 0.42f, r * 0.13f, (if (on(dx, dy)) hot else idle).copy(alpha = a))
        }
        DpadStyle.STICK -> {
            // Stick: a round base with a gate ring; the ball top moves with the finger (larger travel).
            drawCircle(Color(0xFF15191E).copy(alpha = a), radius = r * 0.98f, center = c)
            drawCircle(Color(0xFF2E343B).copy(alpha = a), radius = r * 0.80f, center = c, style = Stroke(r * 0.05f))
            for ((dx, dy) in cardinals) drawCircle((if (on(dx, dy)) hot else Color(0xFF4A5159)).copy(alpha = a), radius = r * 0.045f, center = c + Offset(dx, dy) * r * 0.88f)
            val ball = c + Offset(tilt.x, tilt.y) * r * 0.42f
            drawLine(Color(0xFF0E1114).copy(alpha = a), c, ball, strokeWidth = r * 0.16f, cap = StrokeCap.Round)
            drawCircle(Color.Black.copy(alpha = 0.4f * a), radius = r * 0.40f, center = ball + Offset(r * 0.04f, r * 0.08f))
            val any = dirs != 0
            val top = if (any) dk(hot, 0.85f) else Color(0xFF4C535C)
            drawCircle(Brush.radialGradient(listOf(lt(top, 0.35f), top, dk(top, 0.6f)), center = ball - Offset(r * 0.12f, r * 0.14f), radius = r * 0.5f), radius = r * 0.38f, center = ball, alpha = a)
        }
        DpadStyle.FACETED, DpadStyle.METAL -> {
            // Sunken base; the disc is cut into a centre square, four direction blocks and four corner blocks,
            // each with its own shade (light from the upper left). METAL uses cooler, brighter tones and a sheen.
            val metal = style == DpadStyle.METAL
            drawCircle(Color(0xFF0D1116).copy(alpha = a), radius = r * 1.02f, center = c)
            drawCircle(Color(0xFF1E242B).copy(alpha = a), radius = r * 0.98f, center = c, style = Stroke(r * 0.04f))
            val cc = c + off * 0.8f
            val disc = r * 0.88f
            val s = disc * 0.36f // half size of the centre square
            // the blocks are clipped to the disc (no square corners outside the well)
            clipPath(Path().apply { addOval(androidx.compose.ui.geometry.Rect(cc, disc)) }) {
                fun block(x0: Float, y0: Float, x1: Float, y1: Float, shadeK: Float, lit: Boolean) {
                    val base = if (metal) Color(0xFF8C96A2) else Color(0xFF3C434B)
                    val col = if (lit) dk(hot, 0.9f) else dk(base, shadeK)
                    drawRect(col.copy(alpha = a), Offset(cc.x + x0, cc.y + y0), Size(x1 - x0, y1 - y0))
                }
                block(-s, -disc, s, -s, 1.0f, on(0f, -1f))
                block(-s, s, s, disc, 0.62f, on(0f, 1f))
                block(-disc, -s, -s, s, 0.86f, on(-1f, 0f))
                block(s, -s, disc, s, 0.70f, on(1f, 0f))
                block(-disc, -disc, -s, -s, 0.95f, false)
                block(s, -disc, disc, -s, 0.80f, false)
                block(-disc, s, -s, disc, 0.72f, false)
                block(s, s, disc, disc, 0.55f, false)
                block(-s, -s, s, s, 0.80f, false)
                val seam = Color.Black.copy(alpha = 0.55f * a)
                for (v in listOf(-s, s)) {
                    drawLine(seam, Offset(cc.x + v, cc.y - disc), Offset(cc.x + v, cc.y + disc), strokeWidth = 1.4f * density)
                    drawLine(seam, Offset(cc.x - disc, cc.y + v), Offset(cc.x + disc, cc.y + v), strokeWidth = 1.4f * density)
                }
            }
            if (metal) drawCircle(Brush.linearGradient(listOf(Color.White.copy(alpha = 0.22f * a), Color.Transparent, Color.White.copy(alpha = 0.10f * a)), cc - Offset(disc, disc), cc + Offset(disc, disc)), radius = disc, center = cc)
            drawCircle(Color.White.copy(alpha = (if (metal) 0.25f else 0.08f) * a), radius = disc, center = cc, style = Stroke(1.2f * density))
            for ((dx, dy) in cardinals) triangle(cc + Offset(dx, dy) * disc * 0.50f, dx, dy, disc * 0.30f, disc * 0.11f, (if (metal) Color(0xFF20262D) else ink).copy(alpha = a * 0.85f))
        }
        DpadStyle.DISC_CROSS -> {
            // Disc with a raised cross on top and four recessed corners.
            drawCircle(Color.Black.copy(alpha = 0.45f * a), radius = r * 0.95f, center = c + Offset(0f, r * 0.05f))
            drawCircle(Brush.radialGradient(listOf(Color(0xFF353B42), Color(0xFF22272D)), center = c - Offset(r * 0.3f, r * 0.3f), radius = r * 1.4f), radius = r * 0.94f, center = c, alpha = a)
            for ((dx, dy) in listOf(-1f to -1f, 1f to -1f, -1f to 1f, 1f to 1f)) drawCircle(Color(0xFF15191E).copy(alpha = a), radius = r * 0.16f, center = c + Offset(dx, dy) * r * 0.48f)
            val cc = c + off
            val arm = r * 0.76f; val w = r * 0.46f
            val cr = CornerRadius(w * 0.2f)
            drawRoundRect(Color.Black.copy(alpha = 0.4f * a), Offset(cc.x - arm, cc.y - w / 2 + r * 0.05f), Size(arm * 2, w), cr)
            drawRoundRect(Color.Black.copy(alpha = 0.4f * a), Offset(cc.x - w / 2, cc.y - arm + r * 0.05f), Size(w, arm * 2), cr)
            val body = Brush.verticalGradient(listOf(Color(0xFF4A515A), Color(0xFF2C3238)), cc.y - arm, cc.y + arm)
            drawRoundRect(body, Offset(cc.x - arm, cc.y - w / 2), Size(arm * 2, w), cr, alpha = a)
            drawRoundRect(body, Offset(cc.x - w / 2, cc.y - arm), Size(w, arm * 2), cr, alpha = a)
            for ((dx, dy) in cardinals) triangle(cc + Offset(dx, dy) * arm * 0.52f, dx, dy, arm * 0.34f, w * 0.20f, (if (on(dx, dy)) hot else idle).copy(alpha = a))
        }
        DpadStyle.OUTLINE -> {
            // Four outlined squares around a centre gap, translucent fill and white outline.
            val shape = OutlineDpadGeometry(k, tilt, density)
            val s = shape.half
            val corner = CornerRadius(shape.corner)
            for ((dx, dy) in cardinals) {
                val ctr = shape.block(dx, dy)
                val lit = on(dx, dy)
                drawRoundRect((if (lit) hot.copy(alpha = 0.55f) else Color.Black.copy(alpha = 0.28f)).copy(alpha = (if (lit) 0.55f else 0.28f) * a), ctr - Offset(s, s), Size(s * 2, s * 2), corner)
                drawRoundRect(Color.White.copy(alpha = 0.85f * a), ctr - Offset(s, s), Size(s * 2, s * 2), corner, style = Stroke(shape.stroke))
                triangle(ctr - Offset(dx, dy) * s * 0.3f, dx, dy, s * 0.9f, s * 0.35f, Color.White.copy(alpha = 0.9f * a))
            }
        }
        DpadStyle.CROSS, DpadStyle.GOOSEY -> Unit
    }
}

// ---- key styles ---------------------------------------------------------------------------------------------

/** Face colours of the colour-letter style: four original colours from the GooseyArc palette (not a controller's). */
private val letterColours = mapOf("A" to Color(0xFFE0922E), "B" to Color(0xFF3D9E8C), "X" to Color(0xFF7A6CC8), "Y" to Color(0xFF4F8FD6))
/** Shape marks of the shape style (no letters): A ◆, B ●, X ★, Y ✚ — an original set. */
private val shapeMarks = mapOf("A" to "◆", "B" to "●", "X" to "★", "Y" to "✚")

// Both the painter and the NDS lower LCD use these steps. The top highlight
// extends a pixel to the left of the first row. The shadow is not a button.
private val pixelRows = intArrayOf(2, 4, 5, 5, 5, 4, 2)

private inline fun pixelCap(center: Offset, unit: Float, row: (Offset, Size, Boolean) -> Unit) {
    for (i in pixelRows.indices) {
        val half = pixelRows[i] * unit
        row(Offset(center.x - half, center.y + (i - 3) * unit - unit / 2), Size(half * 2, unit), false)
    }
    row(Offset(center.x - 3 * unit, center.y - 3.5f * unit), Size(3 * unit, unit), true)
}

private fun pixelCenter(center: Offset, radius: Float, depth: Float) =
    center + Offset(0f, radius * 0.05f * depth.coerceIn(-0.25f, 1f))

internal fun pixelCapContains(key: KeySlot, depth: Float, point: Offset): Boolean {
    val radius = key.size.minDimension / 2f
    pixelCap(pixelCenter(key.center, radius, depth), radius * 0.18f) { start, size, _ ->
        if (point.x >= start.x && point.x < start.x + size.width &&
            point.y >= start.y && point.y < start.y + size.height) return true
    }
    return false
}

// NDS pen arbitration follows the animated cap, including its outline but not its drop shadow.
private const val FACE_STROKE_DP = 1.8f

private fun KeyStyle.capRadius(r: Float, pc: Float) = when (this) {
    KeyStyle.RUBBER, KeyStyle.RUBBER_CONCAVE -> r * (0.90f + 0.04f * pc.coerceAtLeast(0f))
    KeyStyle.OUTLINE -> r * (0.88f - 0.03f * pc.coerceAtLeast(0f))
    else -> r * (0.90f - 0.04f * pc)
}

private fun KeyStyle.capCenter(c: Offset, r: Float, pc: Float) = when (this) {
    KeyStyle.RUBBER, KeyStyle.RUBBER_CONCAVE -> c + Offset(0f, r * 0.06f * pc.coerceAtLeast(0f))
    KeyStyle.OUTLINE -> c
    else -> pixelCenter(c, r, pc)
}

internal fun KeyStyle.capContains(key: KeySlot, depth: Float, point: Offset, density: Float): Boolean {
    if (this == KeyStyle.PIXEL) return pixelCapContains(key, depth, point)
    if (this == KeyStyle.GOOSEY) return true // keep the full well in the default skin
    val r = key.size.minDimension / 2f
    val pc = depth.coerceIn(-0.25f, 1f)
    val rim = if (this == KeyStyle.OUTLINE) FACE_STROKE_DP * density / 2f else 0f
    return (point - capCenter(key.center, r, pc)).getDistance() <= capRadius(r, pc) + rim
}

/** Draws a face key (A / B / X / Y / added key) in [style] (never GOOSEY). [p] = press depth from PadMotion. */
internal fun DrawScope.drawStyledKey(style: KeyStyle, k: KeySlot, p: Float, a: Float, m: TextMeasurer, label: String, platform: Platform) {
    val r = min(k.size.width, k.size.height) / 2f
    val c = k.center
    val pc = p.coerceIn(-0.25f, 1f)
    val down = pc.coerceAtLeast(0f)
    val accent = GaColors.platformAccent(platform)
    fun text(t: String, color: Color, sizeK: Float, family: FontFamily? = null, weight: FontWeight = FontWeight.Bold, at: Offset = c) {
        val fit = if (t.length <= 1) 1f else (1.8f / t.length).coerceIn(0.5f, 0.85f)
        val lay = fitText(m, t, TextStyle(color = color, fontSize = (r * sizeK * fit / density / fontScale).sp, fontWeight = weight, fontFamily = family), r * 1.62f)
        drawText(lay, topLeft = at - Offset(lay.size.width / 2f, lay.size.height / 2f))
    }
    when (style) {
        KeyStyle.RUBBER, KeyStyle.RUBBER_CONCAVE -> {
            // Soft rubber key: matte, no well; when pressed it sinks and flattens (wider, lower highlight).
            val concave = style == KeyStyle.RUBBER_CONCAVE
            drawCircle(Color.Black.copy(alpha = 0.5f * a * (1f - down * 0.7f)), radius = r * 0.92f, center = c + Offset(0f, r * 0.10f * (1f - down)))
            val cr = style.capRadius(r, pc)
            val cc = style.capCenter(c, r, pc)
            val base = Color(0xFF3A4048)
            val face = pressedFace(base, pc)
            if (concave) {
                drawCircle(face.copy(alpha = a), radius = cr, center = cc)
                drawCircle(Brush.radialGradient(listOf(dk(face, 0.75f), face), center = cc + Offset(0f, -cr * 0.15f), radius = cr * 0.8f), radius = cr * 0.72f, center = cc, alpha = a)
            } else {
                drawCircle(Brush.radialGradient(listOf(lt(face, 0.22f * (1f - down)), face, dk(face, 0.7f)), center = cc - Offset(cr * 0.25f, cr * 0.35f), radius = cr * 1.4f), radius = cr, center = cc, alpha = a)
            }
            text(label, pressedFace(ink, pc * 0.6f).copy(alpha = a), 1.0f, at = cc)
        }
        KeyStyle.COLOR_LETTERS -> {
            // Glossy plastic round key in one of four original colours; added keys use the platform colour.
            val base = letterColours[label] ?: dk(accent, 0.8f)
            drawCircle(Color.Black.copy(alpha = 0.45f * a * (1f - down)), radius = r * 0.92f, center = c + Offset(0f, r * 0.09f * (1f - pc)))
            val cr = style.capRadius(r, pc)
            val cc = style.capCenter(c, r, pc)
            val face = pressedFace(base, pc)
            drawCircle(Brush.radialGradient(listOf(lt(face, 0.3f * (1f - down)), face, dk(face, 0.65f)), center = cc - Offset(cr * 0.3f, cr * 0.35f), radius = cr * 1.5f), radius = cr, center = cc, alpha = a)
            drawCircle(Color.White.copy(alpha = 0.35f * a * (1f - down)), radius = cr * 0.85f, center = cc, style = Stroke(cr * 0.06f))
            text(label, Color.White.copy(alpha = a), 1.0f, at = cc)
        }
        KeyStyle.SHAPES -> {
            val cr = style.capRadius(r, pc)
            val cc = style.capCenter(c, r, pc)
            drawCircle(Color.Black.copy(alpha = 0.45f * a * (1f - down)), radius = r * 0.92f, center = c + Offset(0f, r * 0.09f * (1f - pc)))
            drawCircle(Brush.radialGradient(listOf(Color(0xFF3A4048), pressedFace(Color(0xFF262B31), pc)), center = cc - Offset(cr * 0.3f, cr * 0.3f), radius = cr * 1.4f), radius = cr, center = cc, alpha = a)
            val mark = shapeMarks[label]
            if (mark != null) text(mark, (if (label == "A") accent else ink).copy(alpha = a * (1f - 0.3f * down)), 0.95f, at = cc)
            else text(label, ink.copy(alpha = a), 1.0f, at = cc)
        }
        KeyStyle.WARM_PAIR -> {
            // Two warm original colours: A coral, B amber; other keys warm grey. Flat face with a rim.
            val base = when (label) { "A" -> Color(0xFFD9573F); "B" -> Color(0xFFE5A93B); else -> Color(0xFF6E6259) }
            val cr = style.capRadius(r, pc)
            val cc = style.capCenter(c, r, pc)
            drawCircle(Color.Black.copy(alpha = 0.45f * a * (1f - down)), radius = r * 0.92f, center = c + Offset(0f, r * 0.09f * (1f - pc)))
            drawCircle(dk(pressedFace(base, pc), 0.72f).copy(alpha = a), radius = cr, center = cc)
            drawCircle(pressedFace(base, pc).copy(alpha = a), radius = cr * 0.86f, center = cc - Offset(0f, cr * 0.04f * (1f - down)))
            text(label, Color(0xFF231A14).copy(alpha = a), 0.95f, at = cc)
        }
        KeyStyle.PIXEL -> {
            // Pixel style: a stepped octagon of square "pixels" with a monospace label.
            val u = r * 0.18f
            val cc = pixelCenter(c, r, pc)
            val face = pressedFace(Color(0xFF3E4650), pc)
            val shadow = Color.Black.copy(alpha = 0.5f * a * (1f - down))
            pixelCap(cc, u) { start, size, highlight ->
                if (!highlight) drawRect(shadow, start + Offset(u * 0.3f, u * 0.5f * (1f - down)), size)
                drawRect((if (highlight) lt(face, 0.25f * (1f - down)) else face).copy(alpha = a), start, size)
            }
            text(label, (if (label == "A") accent else ink).copy(alpha = a), 0.95f, FontFamily.Monospace, at = cc)
        }
        KeyStyle.OUTLINE -> {
            // Translucent fill with a white outline, label inside; pressed: fills with the platform colour.
            val cr = style.capRadius(r, pc)
            drawCircle((if (down > 0.1f) accent.copy(alpha = 0.45f) else Color.Black.copy(alpha = 0.28f)).let { it.copy(alpha = it.alpha * a) }, radius = cr, center = c)
            drawCircle(Color.White.copy(alpha = 0.88f * a), radius = cr, center = c, style = Stroke(FACE_STROKE_DP * density))
            text(label, Color.White.copy(alpha = a), 0.95f, weight = FontWeight.Medium)
        }
        KeyStyle.GOOSEY -> Unit
    }
}

/** Cross arms helper kept for possible reuse; unit circle direction for an index 0..7 (45° steps). */
internal fun dir8(i: Int): Offset { val t = Math.toRadians(i * 45.0); return Offset(cos(t).toFloat(), sin(t).toFloat()) }

@Suppress("unused") private val joinRound = StrokeJoin.Round
