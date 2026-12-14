// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import xyz.goosegba.arc.core.designsystem.ImageMemory
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.model.SettingKeys
import xyz.goosegba.arc.core.model.SkinMaterial
import xyz.goosegba.arc.core.model.SkinScheme
import xyz.goosegba.arc.core.model.TiltMath
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * X-STUDIO-04 / 05: the two original procedural body materials. They are drawn only in the body layer of [Machine]
 * (under the screen module, the game picture and the keys): the game picture, the keys and their touch areas never
 * move or change. Layer rule (STUDIO_MOTION_PLAN §3.7): an ambient mode that replaces the body > the player's custom
 * background picture > the skin material > the default body; the edge glow stays above all. Nothing is overwritten:
 * the hidden layers stay saved, and the Studio page says which one is shown.
 */

/** Settings key of the current skin scheme (SkinScheme text; null = the normal body). */
const val SKIN_KEY = "skinScheme"

/** Parameters with their defaults and ranges (stored in [SkinScheme.params]). */
object SkinParams {
    // Holographic
    const val HUE = "hue"; const val GLOSS = "gloss"; const val IRIS = "iris"; const val RANGE = "range"; const val SENS = "sens"; const val DYNAMIC = "dynamic"
    // Crystal Core
    const val SHELL = "shell"; const val SHELL_ALPHA = "shellAlpha"; const val BOARD = "board"; const val INNER = "inner"; const val PARALLAX = "parallax"; const val GLARE = "glare"
    val HOLO_DEFAULT = mapOf(HUE to 200f, GLOSS to 0.6f, IRIS to 0.55f, RANGE to 0.6f, SENS to 1f, DYNAMIC to 1f)
    val CRYSTAL_DEFAULT = mapOf(SHELL to 0f, SHELL_ALPHA to 0.45f, BOARD to 0f, INNER to 1f, PARALLAX to 0.6f, GLARE to 0.5f, DYNAMIC to 1f)
    val RANGES = mapOf(HUE to 0f..360f, GLOSS to 0f..1f, IRIS to 0f..1f, RANGE to 0f..1f, SENS to 0.5f..2f, DYNAMIC to 0f..1f,
        SHELL to 0f..4f, SHELL_ALPHA to 0.15f..0.85f, BOARD to 0f..3f, INNER to 0.5f..1.5f, PARALLAX to 0f..1f, GLARE to 0f..1f)
    fun get(s: SkinScheme, k: String): Float {
        val d = (if (s.material == SkinMaterial.CRYSTAL) CRYSTAL_DEFAULT else HOLO_DEFAULT)[k] ?: 0f
        val r = RANGES[k] ?: return d
        return (s.params[k] ?: d).coerceIn(r.start, r.endInclusive)
    }
    /** Crystal shell colours (cold blue, emerald, amber, amethyst, smoke) and board colours. */
    val SHELLS = listOf(Color(0xFF7FC8FF), Color(0xFF6FE0B0), Color(0xFFFFC46B), Color(0xFFC79BFF), Color(0xFFB8BEC8))
    val BOARDS = listOf(Color(0xFF0F3B2A), Color(0xFF0E2A4A), Color(0xFF16181C), Color(0xFF2A1640))
}

/**
 * Tilt for the skins: the shared sensor at UI rate, smoothed, relative to a neutral that slowly follows the way the
 * phone is held (so the sheen reacts to changes, sitting or lying). Separate from the tilt control's calibration.
 */
class SkinTilt {
    var x by mutableFloatStateOf(0f) // -1..1 (roll)
    var y by mutableFloatStateOf(0f) // -1..1 (pitch)
    private var nx = Float.NaN; private var ny = Float.NaN
    private var sx = 0f; private var sy = 0f; private var lastNs = 0L
    var frames = 0L; private set

    /** One step at [ns] toward [t] (absolute tilt, degrees; null = no data → ease back to the centre). Returns true if it moved. */
    fun step(t: TiltMath.Tilt?, ns: Long, sens: Float): Boolean {
        val dt = if (lastNs == 0L) 0.016f else ((ns - lastNs) / 1e9f).coerceIn(0f, 0.1f)
        lastNs = ns
        if (t != null) {
            if (nx.isNaN()) { nx = t.roll; ny = t.pitch }
            val follow = 1f - exp(-dt / 3f) // neutral drifts toward the current pose over ~3 s
            nx += (t.roll - nx) * follow; ny += (t.pitch - ny) * follow
        }
        val tx = if (t == null) 0f else ((t.roll - nx) / 30f * sens).coerceIn(-1f, 1f)
        val ty = if (t == null) 0f else ((t.pitch - ny) / 30f * sens).coerceIn(-1f, 1f)
        val a = 1f - exp(-dt / 0.12f)
        sx += (tx - sx) * a; sy += (ty - sy) * a
        val moved = abs(sx - x) > 0.002f || abs(sy - y) > 0.002f
        if (moved) { x = sx; y = sy; frames++ }
        return moved
    }
}

private fun hsv(h: Float, s: Float, v: Float, a: Float = 1f) = Color.hsv(((h % 360f) + 360f) % 360f, s.coerceIn(0f, 1f), v.coerceIn(0f, 1f), a.coerceIn(0f, 1f))

/** Holographic body: dark metal base in the chosen hue, flowing rainbow bands and a soft highlight that follow the tilt. */
fun DrawScope.drawHolo(s: SkinScheme, tilt: SkinTilt?) {
    val hue = SkinParams.get(s, SkinParams.HUE); val gloss = SkinParams.get(s, SkinParams.GLOSS)
    val iris = SkinParams.get(s, SkinParams.IRIS); val range = SkinParams.get(s, SkinParams.RANGE)
    val tx = tilt?.x ?: 0f; val ty = tilt?.y ?: 0f
    val w = size.width; val h = size.height
    // metal base
    drawRect(Brush.linearGradient(listOf(hsv(hue, 0.35f, 0.22f), hsv(hue + 20f, 0.25f, 0.42f), hsv(hue - 15f, 0.3f, 0.18f)), start = Offset(0f, 0f), end = Offset(w, h)))
    // rainbow bands: angle and phase move with the tilt (continuous, no flashing)
    val shift = (tx * 0.5f + ty * 0.3f) * range
    val ang = 35f + tx * 25f * range
    rotate(ang, pivot = Offset(w / 2, h / 2)) {
        val span = max(w, h) * 1.6f
        val bands = (0..6).map { i -> hsv(hue + i * 55f + shift * 180f, 0.55f, 0.95f, iris * 0.38f) }
        drawRect(Brush.linearGradient(bands + bands.first(), start = Offset(w / 2 - span / 2 + shift * span * 0.4f, 0f), end = Offset(w / 2 + span / 2 + shift * span * 0.4f, 0f)),
            topLeft = Offset(w / 2 - span, h / 2 - span), size = Size(span * 2, span * 2))
    }
    // fine brushed texture (procedural, very faint)
    val step = 6f * density
    var yy = -w
    while (yy < h) { drawLine(Color.White.copy(alpha = 0.025f), Offset(0f, yy), Offset(w, yy + w * 0.35f), strokeWidth = 1f); yy += step }
    // highlight: the light seems fixed while the phone turns, so it travels against the tilt
    val hc = Offset(w * (0.5f - tx * 0.45f * (0.4f + range)), h * (0.35f - ty * 0.45f * (0.4f + range)))
    drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.5f * gloss), Color.White.copy(alpha = 0.12f * gloss), Color.Transparent), center = hc, radius = max(w, h) * 0.45f), radius = max(w, h) * 0.45f, center = hc)
}

/** Crystal Core layers, generated once per size and colour (never per frame), with a margin so parallax shows no edge. */
class CrystalArt(val w: Int, val h: Int, val board: Int, val margin: Float) {
    val boardLayer: ImageBitmap
    val partsLayer: ImageBitmap
    val frameLayer: ImageBitmap

    init {
        val mw = (w * (1 + 2 * margin)).roundToInt().coerceAtLeast(1); val mh = (h * (1 + 2 * margin)).roundToInt().coerceAtLeast(1)
        val rnd = java.util.Random(0x6A0C0DEL + board)
        val base = SkinParams.BOARDS[board.coerceIn(0, SkinParams.BOARDS.size - 1)]
        val unit = min(mw, mh) / 60f
        // 1 board + traces + pads
        boardLayer = Bitmap.createBitmap(mw, mh, Bitmap.Config.ARGB_8888).also { b ->
            val c = android.graphics.Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
            c.drawColor(base.toArgb())
            p.color = Color(0xFFC9A24A).copy(alpha = 0.55f).toArgb(); p.strokeWidth = unit * 0.35f; p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
            repeat(70) {
                var x = rnd.nextFloat() * mw; var y = rnd.nextFloat() * mh
                val path = android.graphics.Path(); path.moveTo(x, y)
                repeat(3 + rnd.nextInt(3)) {
                    val len = unit * (4 + rnd.nextInt(14)); when (rnd.nextInt(4)) { 0 -> x += len; 1 -> y += len; 2 -> { x += len * 0.7f; y += len * 0.7f }; else -> { x += len * 0.7f; y -= len * 0.7f } }
                    path.lineTo(x, y)
                }
                c.drawPath(path, p)
                p.style = Paint.Style.FILL; c.drawCircle(x, y, unit * 0.55f, p); p.style = Paint.Style.STROKE
            }
            p.style = Paint.Style.FILL; p.color = Color(0x33FFFFFF).toArgb()
            for (i in 0 until 160) c.drawCircle(rnd.nextFloat() * mw, rnd.nextFloat() * mh, unit * 0.18f, p) // vias
        }.asImageBitmap()
        // 2 parts: chips with pins and fictional GooseyArc marks, capacitors, a crystal
        partsLayer = Bitmap.createBitmap(mw, mh, Bitmap.Config.ARGB_8888).also { b ->
            val c = android.graphics.Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color(0x99E6E9EE).toArgb(); textSize = unit * 1.6f; typeface = Typeface.MONOSPACE }
            val marks = listOf("GA-01", "GOOSE CORE", "GA-7X", "ARC-2", "GA-MEM")
            repeat(7) { i ->
                val cw = unit * (7 + rnd.nextInt(8)); val ch = unit * (5 + rnd.nextInt(6))
                val x = rnd.nextFloat() * (mw - cw); val y = rnd.nextFloat() * (mh - ch)
                p.color = Color(0xFF9AA3AD).toArgb()
                val pins = (cw / (unit * 1.2f)).toInt()
                for (k in 0 until pins) { val px = x + unit * 0.6f + k * unit * 1.2f; c.drawRect(px, y - unit * 0.7f, px + unit * 0.5f, y, p); c.drawRect(px, y + ch, px + unit * 0.5f, y + ch + unit * 0.7f, p) }
                p.color = Color(0xFF1B1D21).toArgb(); c.drawRoundRect(RectF(x, y, x + cw, y + ch), unit * 0.5f, unit * 0.5f, p)
                p.color = Color(0x22FFFFFF).toArgb(); c.drawRoundRect(RectF(x + unit * 0.4f, y + unit * 0.4f, x + cw - unit * 0.4f, y + ch * 0.45f), unit * 0.4f, unit * 0.4f, p)
                c.drawText(marks[i % marks.size], x + unit, y + ch * 0.75f, txt)
            }
            repeat(14) {
                val x = rnd.nextFloat() * mw; val y = rnd.nextFloat() * mh; val r = unit * (0.9f + rnd.nextFloat())
                p.color = Color(0xFF2F5D8A).toArgb(); c.drawCircle(x, y, r, p)
                p.color = Color(0x55FFFFFF).toArgb(); c.drawCircle(x - r * 0.3f, y - r * 0.3f, r * 0.35f, p)
            }
        }.asImageBitmap()
        // 3 structure: an inner frame with screw posts (closest to the shell)
        frameLayer = Bitmap.createBitmap(mw, mh, Bitmap.Config.ARGB_8888).also { b ->
            val c = android.graphics.Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.style = Paint.Style.STROKE; p.strokeWidth = unit * 1.4f; p.color = Color(0x66C8CDD4).toArgb()
            val inset = unit * 6 + margin * min(mw, mh)
            c.drawRoundRect(RectF(inset, inset, mw - inset, mh - inset), unit * 4, unit * 4, p)
            p.style = Paint.Style.FILL
            for ((sx, sy) in listOf(inset to inset, mw - inset to inset, inset to mh - inset, mw - inset to mh - inset)) {
                p.color = Color(0xFF8E959E).toArgb(); c.drawCircle(sx, sy, unit * 1.8f, p)
                p.color = Color(0xFF3A3F46).toArgb(); c.drawRect(sx - unit * 1.1f, sy - unit * 0.22f, sx + unit * 1.1f, sy + unit * 0.22f, p); c.drawRect(sx - unit * 0.22f, sy - unit * 1.1f, sx + unit * 0.22f, sy + unit * 1.1f, p)
            }
        }.asImageBitmap()
    }

    companion object { const val MARGIN = 0.06f }
}

/** Crystal Core body: three cached depths shifted by different amounts, a fixed tinted shell and a moving glare. */
fun DrawScope.drawCrystal(s: SkinScheme, art: CrystalArt, tilt: SkinTilt?) {
    val tx = tilt?.x ?: 0f; val ty = tilt?.y ?: 0f
    val par = SkinParams.get(s, SkinParams.PARALLAX); val inner = SkinParams.get(s, SkinParams.INNER)
    val m = CrystalArt.MARGIN
    fun layer(img: ImageBitmap, depth: Float, alpha: Float) {
        // never more than the margin, so no blank edge shows
        val dx = (tx * depth * par * m * size.width).coerceIn(-m * size.width, m * size.width)
        val dy = (ty * depth * par * m * size.height).coerceIn(-m * size.height, m * size.height)
        drawImage(img, srcOffset = IntOffset.Zero, srcSize = IntSize(img.width, img.height),
            dstOffset = IntOffset((-m * size.width + dx).roundToInt(), (-m * size.height + dy).roundToInt()),
            dstSize = IntSize((size.width * (1 + 2 * m)).roundToInt(), (size.height * (1 + 2 * m)).roundToInt()), alpha = alpha.coerceIn(0f, 1f))
    }
    layer(art.boardLayer, 0.35f, 1f)
    layer(art.partsLayer, 0.7f, 0.85f * inner)
    layer(art.frameLayer, 1f, 0.9f)
    if (inner < 1f) drawRect(Color.Black.copy(alpha = (1f - inner) * 0.6f))
    // shell: fixed tint, a soft vignette, and a glare that moves with the tilt
    val shell = SkinParams.SHELLS[SkinParams.get(s, SkinParams.SHELL).roundToInt().coerceIn(0, SkinParams.SHELLS.size - 1)]
    drawRect(shell.copy(alpha = SkinParams.get(s, SkinParams.SHELL_ALPHA) * 0.55f))
    drawRect(Brush.radialGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.35f)), center = center, radius = max(size.width, size.height) * 0.75f))
    val glare = SkinParams.get(s, SkinParams.GLARE)
    val gx = size.width * (0.3f - tx * 0.4f); val gy = size.height * (0.2f - ty * 0.4f)
    rotate(-28f, pivot = Offset(gx, gy)) {
        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.22f * glare), Color.Transparent), startY = gy - size.height * 0.08f, endY = gy + size.height * 0.08f),
            topLeft = Offset(gx - size.width, gy - size.height * 0.08f), size = Size(size.width * 2, size.height * 0.16f))
    }
}

/**
 * The skin material layer for [Machine]: reads the stored scheme, runs the skin tilt (shared sensor, UI rate) only when
 * the dynamic effect is on and motion is not reduced, and redraws only when the tilt moved. Visual rate by power mode:
 * performance every frame, balanced about 30 Hz, saver about 15 Hz. Returns null when no material is chosen.
 */
@Composable
fun rememberSkinLayer(settings: SettingsStore, powerOption: String): (@Composable () -> Unit)? {
    val ctx = LocalContext.current
    val text by remember(settings) { settings.text(SKIN_KEY) }.collectAsState(initial = null)
    val scheme = remember(text) { runCatching { text?.let { SkinScheme.parse(it) } }.getOrNull() }
    if (scheme == null || scheme.material == SkinMaterial.NONE) return null
    val reduce by settings.bool(SettingKeys.reduceMotion).collectAsState(initial = false)
    val dynamic = SkinParams.get(scheme, SkinParams.DYNAMIC) > 0.5f && !reduce
    val tilt = remember { SkinTilt() }
    val source = remember { TiltSource.get(ctx) }
    if (dynamic && source.kind != TiltSource.Kind.NONE) {
        DisposableEffect(source) { val sub = source.subscribe(TiltSource.Rate.UI); onDispose { sub.close() } }
        LaunchedEffect(source, powerOption, scheme) {
            val gap = when (powerOption) { "performance" -> 0L; "saver" -> 66L; else -> 33L }
            val sens = SkinParams.get(scheme, SkinParams.SENS)
            var still = 0
            while (isActive) {
                withFrameNanos { }
                val sm = source.latest.value
                val t = if (sm != null && source.valid()) TiltMath.tiltOf(sm.up) else null
                val moved = tilt.step(t, SystemClock.elapsedRealtimeNanos(), sens)
                still = if (moved) 0 else still + 1
                // nothing moving: check less often (no redraw happens without a change anyway)
                if (still > 30) delay(100) else if (gap > 0) delay(gap)
            }
        }
    }
    return {
        when (scheme.material) {
            SkinMaterial.HOLO -> Canvas(Modifier.fillMaxSize().testTag("skinHolo")) { drawHolo(scheme, if (dynamic) tilt else null) }
            SkinMaterial.CRYSTAL -> {
                val board = SkinParams.get(scheme, SkinParams.BOARD).roundToInt()
                androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
                    val w = constraints.maxWidth; val h = constraints.maxHeight
                    // X-GPQ-03: the three generated layers are dropped when the UI is hidden and rebuilt on the next draw
                    val holder = remember { CrystalHolder() }
                    DisposableEffect(holder) {
                        val l: (Int) -> Unit = { level -> if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) holder.art = null }
                        ImageMemory.addTrimListener(l)
                        onDispose { ImageMemory.removeTrimListener(l); holder.art = null }
                    }
                    if (w > 0 && h > 0) Canvas(Modifier.fillMaxSize().testTag("skinCrystal")) {
                        val k = (w.toLong() shl 40) or (h.toLong() shl 16) or board.toLong()
                        val art = holder.art?.takeIf { holder.key == k } ?: CrystalArt(w, h, board, CrystalArt.MARGIN).also { holder.art = it; holder.key = k }
                        drawCrystal(scheme, art, if (dynamic) tilt else null)
                    }
                }
            }
            SkinMaterial.NONE -> Unit
        }
    }
}

/** Crystal Core layers of one size; released by the memory trim (X-GPQ-03). Touched on the main thread only. */
private class CrystalHolder { var art: CrystalArt? = null; var key = 0L }
