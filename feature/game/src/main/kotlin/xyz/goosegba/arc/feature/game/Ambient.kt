// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlin.math.pow
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.isActive
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/*
 * E4-B (X-DISPLAY-02) dynamic ambient background — written for GooseyArc, no third-party or historic code or shader.
 * Source: only the current core frame of this device (no network, no upload, no download, no game-data parsing).
 *
 *  - COLOR "动态环境色": a few region averages of the picture, drawn as a tiny bitmap stretched with bilinear filtering
 *    (a smooth gradient), never a copy of the picture.
 *  - BLUR "柔化游戏背景": a low-resolution average grid of the picture (6 … 24 cells wide), stretched the same way and
 *    dimmed, so a second sharp picture never appears. No full-size blur pass at all.
 *  - GLOW "边缘氛围光": light outside each screen module, coloured by the part of the picture's edge nearest to it (24
 *    regions along the long edges, 18 along the short ones), fading out softly over the "光效范围". Rendered on the
 *    sampler thread into a coarse light field (one value per ~6 dp) and drawn stretched with bilinear filtering: no
 *    hard edge, no neon bar; the machine body, the picture and the keys stay as they are and stay on top.
 *
 * Cost: one `getPixels` of the frame per sample (about 2 … 5 per second, on a background thread, into a reused array),
 * a box average into a reused grid, a short colour transition, and for GLOW the light field (about 10 000 cells) while
 * colours move. The view only redraws while a transition runs. Paused, in the background or with an unchanged picture
 * nothing is sampled and nothing is drawn again. Very bright pictures are compressed (no white full-screen flash) and
 * every change is a smooth transition (no flicker on fast scene cuts).
 */

enum class AmbientMode(val key: String) {
    OFF("off"), COLOR("color"), BLUR("blur"), GLOW("glow");
    companion object { fun of(k: String?) = entries.firstOrNull { it.key == k } ?: OFF }
}

/** Parameters that really act in a mode (the settings show only these). */
enum class AmbientParam(val key: String) {
    STRENGTH("strength"), BRIGHTNESS("brightness"), SATURATION("saturation"), BLUR("blur"), RANGE("range"), SPEED("speed")
}

/** One effect's own parameters. Every mode keeps its own set, so switching A / B / C never loses an earlier choice. */
data class AmbientParams(
    /** 0 … 1: how much of the effect (COLOR / BLUR: over the dark base; GLOW: brightness and blending of the light only) */
    val strength: Float = 0.6f,
    /** -1 … +1 */
    val brightness: Float = -0.25f,
    /** 0 … 1.5 (1 = the picture's own saturation) */
    val saturation: Float = 0.85f,
    /** BLUR only, 0 … 1: 0 = 24 cells wide, 1 = 6 cells wide */
    val blur: Float = 0.6f,
    /** GLOW only, 0 … 1: how far the light reaches outward (16 … 120 dp), independent of [strength] */
    val range: Float = 0.55f,
    /** 0 … 1: how fast the colours follow the picture (sampling rate and transition time) */
    val speed: Float = 0.5f,
) {
    fun get(p: AmbientParam) = when (p) {
        AmbientParam.STRENGTH -> strength; AmbientParam.BRIGHTNESS -> brightness; AmbientParam.SATURATION -> saturation
        AmbientParam.BLUR -> blur; AmbientParam.RANGE -> range; AmbientParam.SPEED -> speed
    }
    fun with(p: AmbientParam, v: Float): AmbientParams {
        val c = v.coerceIn(AmbientConfig.RANGES.getValue(p))
        return when (p) {
            AmbientParam.STRENGTH -> copy(strength = c); AmbientParam.BRIGHTNESS -> copy(brightness = c); AmbientParam.SATURATION -> copy(saturation = c)
            AmbientParam.BLUR -> copy(blur = c); AmbientParam.RANGE -> copy(range = c); AmbientParam.SPEED -> copy(speed = c)
        }
    }
}

/**
 * The ambient choice of one background scope: the mode, plus the parameters the player set for each mode (missing =
 * that mode's defaults). Stored as `ambient.<scope>` JSON (v2); a v1 value (one flat parameter set) is read as the
 * parameters of its own mode.
 */
data class AmbientConfig(
    val mode: AmbientMode = AmbientMode.OFF,
    val sets: Map<AmbientMode, AmbientParams> = emptyMap(),
) {
    val on get() = mode != AmbientMode.OFF
    /** The parameters in force (the current mode's). */
    val params: AmbientParams get() = paramsOf(mode)
    fun paramsOf(m: AmbientMode): AmbientParams = sets[m] ?: DEFAULTS.getValue(m)
    fun withParams(m: AmbientMode, p: AmbientParams) = copy(sets = if (p == DEFAULTS.getValue(m)) sets - m else sets + (m to p))
    /** "恢复默认参数": only this mode's parameters; the mode itself and the other modes' parameters stay. */
    fun resetParams(m: AmbientMode) = copy(sets = sets - m)
    fun isDefault(m: AmbientMode) = paramsOf(m) == DEFAULTS.getValue(m)
    val strength get() = params.strength
    val brightness get() = params.brightness
    val saturation get() = params.saturation
    val blur get() = params.blur
    val range get() = params.range
    val speed get() = params.speed

    fun toJson(): String = buildString {
        append("{\"v\":2,\"mode\":\"").append(mode.key).append('"')
        for (m in EFFECTS) {
            val p = sets[m] ?: continue
            append(",\"").append(m.key).append("\":{")
            append(PARAMS.getValue(m).joinToString(",") { "\"${it.key}\":${r(p.get(it))}" })
            append('}')
        }
        append('}')
    }

    companion object {
        val EFFECTS = listOf(AmbientMode.COLOR, AmbientMode.BLUR, AmbientMode.GLOW)
        val PARAMS = mapOf(
            AmbientMode.OFF to emptyList(),
            AmbientMode.COLOR to listOf(AmbientParam.STRENGTH, AmbientParam.BRIGHTNESS, AmbientParam.SATURATION, AmbientParam.SPEED),
            AmbientMode.BLUR to listOf(AmbientParam.STRENGTH, AmbientParam.BRIGHTNESS, AmbientParam.SATURATION, AmbientParam.BLUR, AmbientParam.SPEED),
            AmbientMode.GLOW to listOf(AmbientParam.STRENGTH, AmbientParam.RANGE, AmbientParam.BRIGHTNESS, AmbientParam.SATURATION, AmbientParam.SPEED),
        )
        val RANGES = mapOf(
            AmbientParam.STRENGTH to 0f..1f, AmbientParam.BRIGHTNESS to -1f..1f, AmbientParam.SATURATION to 0f..1.5f,
            AmbientParam.BLUR to 0f..1f, AmbientParam.RANGE to 0f..1f, AmbientParam.SPEED to 0f..1f,
        )
        /**
         * Defaults chosen from the previews (E4-B). GLOW: strength 60 % → 72 % (owner: +10 … 15 points), reach
         * 16 + 104 × 0.55 ≈ 73 dp (was 14 + 46 × 0.6 ≈ 42 dp), brightness -10 % (was -25 %), saturation 90 %.
         */
        val DEFAULTS = mapOf(
            AmbientMode.OFF to AmbientParams(),
            AmbientMode.COLOR to AmbientParams(strength = 0.6f, brightness = -0.25f, saturation = 0.85f, speed = 0.5f),
            AmbientMode.BLUR to AmbientParams(strength = 0.6f, brightness = -0.3f, saturation = 0.85f, blur = 0.6f, speed = 0.5f),
            AmbientMode.GLOW to AmbientParams(strength = 0.72f, brightness = -0.1f, saturation = 0.9f, range = 0.55f, speed = 0.5f),
        )
        private fun r(f: Float) = "%.3f".format(java.util.Locale.ROOT, f)
        /** Settings key per background scope (same scopes and priority as the picture backgrounds). */
        fun key(scope: BgScope) = "ambient.${scope.key}"
        private fun num(s: String, name: String): Float? =
            Regex("\"$name\"\\s*:\\s*(-?[0-9.]+)").find(s)?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it.isFinite() }
        private fun paramsFrom(s: String, m: AmbientMode): AmbientParams {
            var p = DEFAULTS.getValue(m)
            for (k in AmbientParam.entries) num(s, k.key)?.let { p = p.with(k, it) }
            return p
        }
        /** Never fails: anything missing or unknown falls back to the default (off, default parameters). */
        fun fromJson(s: String?): AmbientConfig {
            if (s.isNullOrBlank()) return AmbientConfig()
            val mode = AmbientMode.of(Regex("\"mode\"\\s*:\\s*\"([a-z]+)\"").find(s)?.groupValues?.get(1))
            val v2 = Regex("\"v\"\\s*:\\s*2\\b").containsMatchIn(s)
            var c = AmbientConfig(mode)
            if (v2) {
                for (m in EFFECTS) {
                    val body = Regex("\"${m.key}\"\\s*:\\s*\\{([^}]*)\\}").find(s)?.groupValues?.get(1) ?: continue
                    c = c.withParams(m, paramsFrom(body, m))
                }
            } else if (mode != AmbientMode.OFF) {
                c = c.withParams(mode, paramsFrom(s, mode)) // v1: one flat set, belonging to its own mode
            }
            return c
        }
        /** The config in effect: platform + direction, platform, all + direction, all (first one set). */
        fun resolve(values: Map<String, String?>, family: LayoutFamily, landscape: Boolean): AmbientConfig =
            BgScope.chain(family, landscape).firstNotNullOfOrNull { s -> values[key(s)]?.takeIf { it.isNotBlank() } }?.let { fromJson(it) } ?: AmbientConfig()
        fun keys(family: LayoutFamily, landscape: Boolean) = BgScope.chain(family, landscape).map { key(it) }

        /** GLOW reach in dp for a range value. */
        fun reachDp(range: Float) = 16f + 104f * range.coerceIn(0f, 1f)
        /** GLOW peak opacity for a strength value. */
        fun glowAlpha(strength: Float) = (0.30f + 0.70f * strength.coerceIn(0f, 1f)).coerceAtMost(0.92f)
        /** Bright-picture compression of one sampled colour (luma above 170 rises at 35 %): no white full-screen flash. */
        fun compress(r: Float, g: Float, b: Float, out: FloatArray, at: Int) {
            val l = 0.299f * r + 0.587f * g + 0.114f * b
            val k = if (l > 170f) (170f + (l - 170f) * 0.35f) / l else 1f
            out[at] = r * k; out[at + 1] = g * k; out[at + 2] = b * k
        }
    }
}

/** Where the GLOW light goes: view size, the screen modules (view px), light reach and field cell (px). Immutable. */
class GlowSpec(val w: Int, val h: Int, val modules: List<RectF?>, val reach: Float, val cell: Float) {
    val fw = maxOf(1, kotlin.math.ceil(w / cell).toInt())
    val fh = maxOf(1, kotlin.math.ceil(h / cell).toInt())
    override fun equals(other: Any?) = other is GlowSpec && other.w == w && other.h == h && other.modules == modules && other.reach == reach && other.cell == cell
    override fun hashCode() = ((w * 31 + h) * 31 + modules.hashCode()) * 31 + reach.hashCode()
}

/**
 * Samples the running core's picture and keeps the colours the view draws. One per game session (a new game starts
 * from the neutral base, never from the previous game's colours). [screens] = 2 for NDS (frame = top over bottom; the
 * index is the screen's identity — TOP 0, BOTTOM 1 — never its place, so a swap moves the colours with the screens).
 */
class AmbientSampler(private val runtime: GameRuntime, private val screens: Int) {
    companion object {
        const val GW = 24; const val GH = 18            // analysis grid per screen
        val BASE = android.graphics.Color.rgb(0x17, 0x1C, 0x22) // the dark body tone everything starts from
    }
    @Volatile var config = AmbientConfig()
    @Volatile var reduceMotion = false
    /** Set by the screen: only sample while the game is shown and the app is in front. */
    @Volatile var visible = false
    /** Called (any thread) when the drawn colours changed. */
    @Volatile var onChange: (() -> Unit)? = null
    /** GLOW geometry, set by the view. */
    @Volatile var glowSpec: GlowSpec? = null
    /** Device tests: the picture rectangles the view drew last (index = screen identity). */
    @Volatile var drawnPictures: List<RectF?> = emptyList()

    private val lock = ReentrantLock()
    private var pixels = IntArray(0)
    private val tmp = FloatArray(3)
    private val target = Array(screens) { FloatArray(GW * GH * 3) }
    private val shown = Array(screens) { FloatArray(GW * GH * 3).also { fillBase(it) } }
    private var lastFrames = -1L
    private var lastSample = 0L
    private var hasTarget = false
    // GLOW light field: rendered into back, swapped into front under the lock
    private var glowBack = IntArray(0)
    private var glowFront = IntArray(0)
    private var glowFrontSpec: GlowSpec? = null
    @Volatile private var glowDirty = true
    @Volatile var glowGeneration = 0; private set
    private val rims = Array(screens) { Array(4) { FloatArray(maxOf(GW, GH) * 3) } } // top, bottom, left, right
    private val rimRaw = FloatArray(maxOf(GW, GH) * 3)

    @Volatile var samples = 0; private set
    @Volatile var skippedSamples = 0; private set
    @Volatile var lastSampleMs = 0.0; private set
    @Volatile var maxSampleMs = 0.0; private set
    @Volatile private var sampleNanos = 0L
    val avgSampleMs get() = if (samples == 0) 0.0 else sampleNanos / 1e6 / samples
    @Volatile var glowRenders = 0; private set
    @Volatile var lastGlowMs = 0.0; private set
    @Volatile var maxGlowMs = 0.0; private set
    @Volatile private var glowNanos = 0L
    val avgGlowMs get() = if (glowRenders == 0) 0.0 else glowNanos / 1e6 / glowRenders
    /** True while the shown colours are still the neutral start (device test: a new game never inherits colours). */
    val isBase: Boolean get() = lock.withLock { !hasTarget }
    /** Device tests: average shown colour of screen [s]. */
    fun meanColor(s: Int) = average(s, 0, 0, GW, GH)

    private fun fillBase(a: FloatArray) {
        val r = android.graphics.Color.red(BASE).toFloat(); val g = android.graphics.Color.green(BASE).toFloat(); val b = android.graphics.Color.blue(BASE).toFloat()
        for (i in a.indices step 3) { a[i] = r; a[i + 1] = g; a[i + 2] = b }
    }

    /**
     * Sampling period: 250 ms at the default speed (4 per second, the owner's baseline), 375 ms at the slowest and
     * 167 ms at the fastest (250 · 1.5^(1 − 2·speed)); 2 s with reduce-motion.
     */
    private fun periodMs() = periodFactor * if (reduceMotion) 2_000L else (250f * 1.5f.pow(1f - 2f * config.speed)).toLong()
    /** E5-B: the power saver samples half as often (2); the background stays on and looks the same. */
    @Volatile var periodFactor = 1
    /** Transition: 300 … 1800 ms by speed; with reduce-motion a short fixed fade (no animation, but no jump either). */
    private fun transitionMs() = if (reduceMotion) 400f else 1_800f - 1_500f * config.speed

    /**
     * One tick of the worker (background thread): samples when due and the picture changed, then moves the shown colours
     * toward the target, and renders the GLOW light while they move. Returns how long to wait before the next tick.
     */
    fun tick(): Long {
        if (!visible || !config.on) return 250L
        val now = SystemClock.uptimeMillis()
        val running = runtime.state.value == RuntimeState.Running
        if (now - lastSample >= periodMs()) {
            lastSample = now
            val frames = runtime.framesRun
            if (frames != lastFrames && running) { lastFrames = frames; sample() } else skippedSamples++
        }
        var moving = false
        if (hasTarget) {
            val t = transitionMs()
            val k = if (t <= 0f) 1f else (66f / t).coerceIn(0.02f, 1f)
            lock.withLock {
                for (s in 0 until screens) {
                    val a = shown[s]; val b = target[s]
                    for (i in a.indices) { val d = b[i] - a[i]; if (kotlin.math.abs(d) > 0.6f) { a[i] += d * k; moving = true } else a[i] = b[i] }
                }
            }
        }
        var redraw = moving
        if (config.mode == AmbientMode.GLOW) {
            val spec = glowSpec
            if (spec != null && (moving || glowDirty || spec != glowFrontSpec)) { renderGlow(spec); redraw = true }
        }
        if (redraw) onChange?.invoke()
        // a transition always steps every 33 ms (its step size assumes it), also one finishing after a pause
        if (moving) return 33L
        if (!running) return 250L // paused: keep the last look, do almost nothing
        // wake up in time for the next sample, so the period is kept and not rounded up to the next idle tick
        return minOf(120L, (lastSample + periodMs() - SystemClock.uptimeMillis()).coerceAtLeast(10L))
    }

    private fun sample() {
        val f = runtime.frame() ?: return
        val t0 = SystemClock.elapsedRealtimeNanos()
        val w = f.width; val h = f.height
        if (pixels.size != w * h) pixels = IntArray(w * h)
        runCatching { f.getPixels(pixels, 0, w, 0, 0, w, h) }.onFailure { return }
        val sh = h / screens
        var changed = false
        for (s in 0 until screens) {
            val out = target[s]
            for (gy in 0 until GH) for (gx in 0 until GW) {
                val x0 = gx * w / GW; val x1 = maxOf(x0 + 1, (gx + 1) * w / GW)
                val y0 = s * sh + gy * sh / GH; val y1 = maxOf(y0 + 1, s * sh + (gy + 1) * sh / GH)
                var r = 0L; var g = 0L; var b = 0L; var n = 0
                var y = y0
                while (y < y1) { var x = x0; val row = y * w; while (x < x1) { val p = pixels[row + x]; r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF; n++; x += 2 }; y += 2 }
                if (n == 0) n = 1
                val i = (gy * GW + gx) * 3
                AmbientConfig.compress(r.toFloat() / n, g.toFloat() / n, b.toFloat() / n, tmp, 0)
                if (kotlin.math.abs(out[i] - tmp[0]) + kotlin.math.abs(out[i + 1] - tmp[1]) + kotlin.math.abs(out[i + 2] - tmp[2]) > 1.5f) changed = true
                out[i] = tmp[0]; out[i + 1] = tmp[1]; out[i + 2] = tmp[2]
            }
        }
        lock.withLock { hasTarget = true }
        samples++
        val ns = SystemClock.elapsedRealtimeNanos() - t0
        sampleNanos += ns
        lastSampleMs = ns / 1e6
        if (lastSampleMs > maxSampleMs) maxSampleMs = lastSampleMs
        if (!changed) skippedSamples++
    }

    /** Average of the shown grid over cells [x0, x1) × [y0, y1) of screen [s], as ARGB. */
    fun average(s: Int, x0: Int, y0: Int, x1: Int, y1: Int): Int = lock.withLock {
        val a = shown[s.coerceIn(0, screens - 1)]
        var r = 0f; var g = 0f; var b = 0f; var n = 0
        for (y in y0 until y1) for (x in x0 until x1) { val i = (y * GW + x) * 3; r += a[i]; g += a[i + 1]; b += a[i + 2]; n++ }
        if (n == 0) BASE else android.graphics.Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
    }

    /** Fills [out] (cw × ch pixels) with the shown grid of screen [s] averaged down to cw × ch cells. */
    fun downsample(s: Int, cw: Int, ch: Int, out: IntArray) {
        for (cy in 0 until ch) for (cx in 0 until cw) out[cy * cw + cx] = average(s, cx * GW / cw, cy * GH / ch, maxOf(cx * GW / cw + 1, (cx + 1) * GW / cw), maxOf(cy * GH / ch + 1, (cy + 1) * GH / ch))
    }

    /** The edge colours of each screen: the outer 3 cells averaged inward, then smoothed 1-2-1 along the edge. */
    private fun buildRims() {
        lock.withLock {
            for (s in 0 until screens) {
                val a = shown[s]
                for (side in 0 until 4) {
                    val n = if (side < 2) GW else GH
                    for (i in 0 until n) for (c in 0 until 3) {
                        var sum = 0f
                        for (d in 0 until 3) {
                            val cellIndex = when (side) { 0 -> d * GW + i; 1 -> (GH - 1 - d) * GW + i; 2 -> i * GW + d; else -> i * GW + GW - 1 - d }
                            sum += a[cellIndex * 3 + c]
                        }
                        rimRaw[i * 3 + c] = sum / 3f
                    }
                    val out = rims[s][side]
                    for (i in 0 until n) for (c in 0 until 3) {
                        val l = rimRaw[maxOf(0, i - 1) * 3 + c]; val m = rimRaw[i * 3 + c]; val r = rimRaw[minOf(n - 1, i + 1) * 3 + c]
                        out[i * 3 + c] = (l + 2f * m + r) / 4f
                    }
                }
            }
        }
    }

    /** Linear read along one rim at position t (0 … 1). */
    private fun rim(s: Int, side: Int, t: Float, c: Int): Float {
        val n = if (side < 2) GW else GH
        val x = t.coerceIn(0f, 1f) * (n - 1); val i = x.toInt().coerceAtMost(n - 2); val f = x - i
        val a = rims[s][side]
        return a[i * 3 + c] * (1f - f) + a[(i + 1) * 3 + c] * f
    }

    /** The GLOW light field for [spec]: per cell, the light of every screen module it is near, softly fading out. */
    private fun renderGlow(spec: GlowSpec) {
        val t0 = SystemClock.elapsedRealtimeNanos()
        buildRims()
        val n = spec.fw * spec.fh
        if (glowBack.size != n) glowBack = IntArray(n)
        val alpha = AmbientConfig.glowAlpha(config.strength)
        val reach = spec.reach
        for (j in 0 until spec.fh) {
            val y = (j + 0.5f) * spec.cell
            for (i in 0 until spec.fw) {
                val x = (i + 0.5f) * spec.cell
                var keep = 1f; var wr = 0f; var wg = 0f; var wb = 0f; var wsum = 0f
                for (s in spec.modules.indices) {
                    val m = spec.modules[s] ?: continue
                    if (s >= screens) continue
                    if (x >= m.left && x <= m.right && y >= m.top && y <= m.bottom) { wsum = 0f; break } // inside a module: no light
                    val cx = x.coerceIn(m.left, m.right); val cy = y.coerceIn(m.top, m.bottom)
                    val dx = x - cx; val dy = y - cy
                    val d = kotlin.math.sqrt(dx * dx + dy * dy)
                    if (d >= reach) continue
                    val f = 1f - d / reach
                    val a = alpha * f * f // soft start at the module, natural fall to zero at the reach
                    // nearest edge point → which edge(s) and where along it; corners blend the two edges by angle
                    val u = if (m.width() > 0f) (cx - m.left) / m.width() else 0.5f
                    val v = if (m.height() > 0f) (cy - m.top) / m.height() else 0.5f
                    val ax = kotlin.math.abs(dx); val ay = kotlin.math.abs(dy)
                    val hs = if (dy < 0f) 0 else 1; val vs = if (dx < 0f) 2 else 3
                    for (c in 0 until 3) {
                        val col = when {
                            ay > 0f && ax > 0f -> (rim(s, hs, u, c) * ay + rim(s, vs, v, c) * ax) / (ax + ay)
                            ay > 0f -> rim(s, hs, u, c)
                            else -> rim(s, vs, v, c)
                        }
                        when (c) { 0 -> wr += col * a; 1 -> wg += col * a; else -> wb += col * a }
                    }
                    wsum += a
                    keep *= (1f - a)
                }
                glowBack[j * spec.fw + i] = if (wsum <= 0f) 0 else {
                    val outA = (1f - keep).coerceIn(0f, 0.92f)
                    android.graphics.Color.argb((outA * 255f).toInt(), (wr / wsum).toInt().coerceIn(0, 255), (wg / wsum).toInt().coerceIn(0, 255), (wb / wsum).toInt().coerceIn(0, 255))
                }
            }
        }
        lock.withLock {
            val t = glowFront; glowFront = glowBack; glowBack = if (t.size == n) t else IntArray(n)
            glowFrontSpec = spec; glowDirty = false; glowGeneration++
        }
        glowRenders++
        val ns = SystemClock.elapsedRealtimeNanos() - t0
        glowNanos += ns
        lastGlowMs = ns / 1e6
        if (lastGlowMs > maxGlowMs) maxGlowMs = lastGlowMs
    }

    /** Copies the current light field into a bitmap of its size (reusing [into] when it fits); null if none yet. */
    fun copyGlow(into: Bitmap?, make: (GlowSpec) -> Bitmap): Pair<GlowSpec, Bitmap>? = lock.withLock {
        val spec = glowFrontSpec ?: return null
        if (glowFront.size != spec.fw * spec.fh) return null
        val b = if (into != null && into.width == spec.fw && into.height == spec.fh && !into.isRecycled) into else make(spec)
        b.setPixels(glowFront, 0, spec.fw, 0, 0, spec.fw, spec.fh)
        spec to b
    }

    /** A parameter or geometry change: render the light again on the next tick. */
    fun invalidateGlow() { glowDirty = true }
}

/**
 * Draws the ambient effect for one machine (GB / GBC / GBA: one picture; NDS: one per screen). A plain View like
 * FrameView: it is invalidated by the sampler only while colours move, never by Compose recomposition. It takes no
 * touch (not clickable, not focusable): keys, the picture and the NDS lower screen keep every touch.
 */
@SuppressLint("ViewConstructor")
class AmbientView(context: Context) : View(context) {
    var sampler: AmbientSampler? = null
        set(v) { field?.onChange = null; field = v; v?.onChange = { postInvalidateOnAnimation() }; v?.drawnPictures = pictures; pushSpec(); invalidate() }
    var config = AmbientConfig()
        set(v) { if (field != v) { field = v; paintFilter(); pushSpec(); sampler?.invalidateGlow(); invalidate() } }
    /** Picture rectangles (view px), index = screen identity; GLOW lights around [modules] (the screen modules) instead. */
    var pictures: List<RectF?> = emptyList()
        set(v) { if (field != v) { field = v; sampler?.drawnPictures = v; invalidate() } }
    var modules: List<RectF?> = emptyList()
        set(v) { if (field != v) { field = v; pushSpec(); invalidate() } }

    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val basePaint = Paint().apply { color = AmbientSampler.BASE }
    private var cells = IntArray(0)
    /** One working bitmap per screen (at most two), replaced when its size changes (X-GPQ-03: never one per size seen). */
    private val cellBitmaps = arrayOfNulls<Bitmap>(SCREENS)
    private companion object { const val SCREENS = 2 } // NDS: two screens; GB / GBC / GBA: one
    private var glowBitmap: Bitmap? = null
    private val src = Rect(); private val dst = RectF()
    @Volatile var draws = 0; private set

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = false; isFocusable = false
    }

    private fun paintFilter() {
        val m = ColorMatrix().apply { setSaturation(config.saturation) }
        val b = config.brightness
        val (s, t) = if (b < 0f) (1f + b * 0.85f) to 0f else (1f - b * 0.5f) to (255f * b * 0.5f)
        m.postConcat(ColorMatrix(floatArrayOf(s, 0f, 0f, 0f, t, 0f, s, 0f, 0f, t, 0f, 0f, s, 0f, t, 0f, 0f, 0f, 1f, 0f)))
        bmpPaint.colorFilter = ColorMatrixColorFilter(m)
    }
    init { paintFilter() }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { pushSpec() }

    private fun pushSpec() {
        val sm = sampler ?: return
        if (config.mode != AmbientMode.GLOW || width == 0 || height == 0) { sm.glowSpec = null; return }
        val d = resources.displayMetrics.density
        val spec = GlowSpec(width, height, modules.map { it?.let(::RectF) }, AmbientConfig.reachDp(config.range) * d, 6f * d)
        if (sm.glowSpec != spec) { sm.glowSpec = spec; sm.invalidateGlow() }
    }

    /** A reused bitmap per screen: created once per size, then only its pixels change. Called from onDraw only. */
    private fun cellBitmap(s: Int, cw: Int, ch: Int): Bitmap {
        val i = s.coerceIn(0, SCREENS - 1)
        val old = cellBitmaps[i]
        if (old != null && !old.isRecycled && old.width == cw && old.height == ch) return old
        old?.recycle() // the previous size is no longer drawn (same thread)
        return Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888).also { cellBitmaps[i] = it }
    }

    fun release() {
        sampler = null
        for (i in cellBitmaps.indices) { cellBitmaps[i]?.recycle(); cellBitmaps[i] = null }
        glowBitmap?.recycle(); glowBitmap = null
    }

    override fun onDraw(canvas: Canvas) {
        val sm = sampler ?: return
        if (!config.on || pictures.all { it == null }) return
        draws++
        when (config.mode) {
            AmbientMode.COLOR, AmbientMode.BLUR -> {
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), basePaint)
                bmpPaint.alpha = (255 * (0.35f + 0.65f * config.strength)).toInt()
                for ((s, area) in split()) {
                    val land = area.width() >= area.height()
                    val (cw, ch) = if (config.mode == AmbientMode.COLOR) (if (land) 3 to 2 else 2 to 3)
                        else { val n = (24 - 18 * config.blur).toInt().coerceIn(6, 24); if (land) n to maxOf(2, n * 3 / 4) else maxOf(2, n * 3 / 4) to n }
                    if (cells.size < cw * ch) cells = IntArray(cw * ch)
                    sm.downsample(s, cw, ch, cells)
                    val b = cellBitmap(s, cw, ch)
                    b.setPixels(cells, 0, cw, 0, 0, cw, ch)
                    src.set(0, 0, cw, ch)
                    // half a cell beyond the area: bilinear filtering then blends from cell centres, without hard edges
                    val hx = area.width() / cw / 2f; val hy = area.height() / ch / 2f
                    dst.set(area.left - hx, area.top - hy, area.right + hx, area.bottom + hy)
                    canvas.save(); canvas.clipRect(area); canvas.drawBitmap(b, src, dst, bmpPaint); canvas.restore()
                }
            }
            AmbientMode.GLOW -> {
                val (spec, b) = sm.copyGlow(glowBitmap) { s -> glowBitmap?.recycle(); Bitmap.createBitmap(s.fw, s.fh, Bitmap.Config.ARGB_8888) } ?: return
                glowBitmap = b
                bmpPaint.alpha = 255
                src.set(0, 0, spec.fw, spec.fh)
                dst.set(0f, 0f, spec.fw * spec.cell, spec.fh * spec.cell) // cell centres at (i + 0.5) × cell, as rendered
                canvas.drawBitmap(b, src, dst, bmpPaint)
            }
            AmbientMode.OFF -> {}
        }
    }

    /** COLOR / BLUR areas: one screen fills the view; NDS splits the view between the two screens (left / right or top / bottom) where they really are. */
    private fun split(): List<Pair<Int, RectF>> {
        val w = width.toFloat(); val h = height.toFloat()
        val a = pictures.getOrNull(0); val b = pictures.getOrNull(1)
        if (a == null || b == null) return listOf((if (a == null && b != null) 1 else 0) to RectF(0f, 0f, w, h))
        return if (kotlin.math.abs(a.centerX() - b.centerX()) >= kotlin.math.abs(a.centerY() - b.centerY())) {
            val mid = (a.centerX() + b.centerX()) / 2f
            if (a.centerX() <= b.centerX()) listOf(0 to RectF(0f, 0f, mid, h), 1 to RectF(mid, 0f, w, h)) else listOf(1 to RectF(0f, 0f, mid, h), 0 to RectF(mid, 0f, w, h))
        } else {
            val mid = (a.centerY() + b.centerY()) / 2f
            if (a.centerY() <= b.centerY()) listOf(0 to RectF(0f, 0f, w, mid), 1 to RectF(0f, mid, w, h)) else listOf(1 to RectF(0f, 0f, w, mid), 0 to RectF(0f, mid, w, h))
        }
    }
}

/**
 * The ambient layer of the game screen. Nothing exists while the mode is off: turning it off releases the view, its
 * small bitmaps and the sampler. Sampling only while the app is in front (STARTED) and the game runs.
 */
@androidx.compose.runtime.Composable
fun AmbientLayer(
    runtime: GameRuntime, screens: Int, config: AmbientConfig, pictures: List<RectF?>, modules: List<RectF?>,
    modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier,
    periodFactor: Int = 1,
) {
    if (!config.on) return
    val reduceMotion = xyz.goosegba.arc.core.designsystem.LocalGaReduceMotion.current
    val sampler = androidx.compose.runtime.remember(runtime, screens) { AmbientSampler(runtime, screens) }
    androidx.compose.runtime.SideEffect { sampler.config = config; sampler.reduceMotion = reduceMotion; sampler.periodFactor = periodFactor }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner, sampler) {
        val o = androidx.lifecycle.LifecycleEventObserver { src, _ -> sampler.visible = src.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o); sampler.visible = false }
    }
    androidx.compose.runtime.LaunchedEffect(sampler) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { while (kotlinx.coroutines.currentCoroutineContext().isActive) kotlinx.coroutines.delay(sampler.tick()) }
    }
    androidx.compose.runtime.SideEffect { AmbientDebug.active = sampler }
    androidx.compose.ui.viewinterop.AndroidView(
        factory = { c -> AmbientView(c) },
        update = { v -> v.sampler = sampler; v.config = config; v.pictures = pictures; v.modules = modules },
        onRelease = { it.release(); if (AmbientDebug.active === sampler) AmbientDebug.active = null },
        modifier = modifier.then(androidx.compose.ui.Modifier.fillMaxSize().graphicsLayer().testTag("ambientLayer")),
    )
}

/** Device tests and the performance probe: the sampler of the ambient layer on screen, if any. */
object AmbientDebug { @Volatile var active: AmbientSampler? = null }
