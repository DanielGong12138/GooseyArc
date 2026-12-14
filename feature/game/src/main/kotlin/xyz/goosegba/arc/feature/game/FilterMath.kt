// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * E4-C (X-DISPLAY-03) original display filters — the arithmetic only. Written for this project from first principles and
 * the general formulas named below; no shader or filter source from any earlier project or third party was looked at or
 * copied. Registered one by one in `compliance/filters/FILTER_REGISTER.md`.
 *
 * Status: formal (D-105). The owner approved all ten modes and the single rendering path "CPU colour tables + GPU
 * pattern" (no AGSL); drawn by [FilterPipe], chosen in the in-game "画面设置" ([DisplayConfig]).
 *
 * Every filter is split into three independent parts, so each part can run where it is cheapest:
 *  1. colour   — a per-pixel colour map on the core's native frame (240 × 160 / 256 × 384): a 3 × 3 matrix with offset,
 *                then one 256-entry curve per channel, then (optionally) a palette chosen by luma. Built once into
 *                tables when the filter or its strength changes; per pixel it is a few integer operations.
 *  2. smoothing — how native pixels become screen pixels: nearest (sharp), "sharp pixels" (nearest to the largest whole
 *                multiple, then a short linear blend only on the pixel seams), or "soft" (a stronger blend).
 *  3. pattern  — a light overlay aligned to the native pixel grid on screen (grid lines or row shading), drawn after the
 *                picture; it does not change the frame.
 * Strength s (0…1) acts on every part a filter has: it mixes the filtered colour with the original colour
 * (out = raw + s·(filtered − raw)), lays the smoothed picture over the sharp one with opacity s, and scales the pattern's
 * opacity. s = 0 is exactly the original picture, s = 1 the full algorithm.
 *
 * E4-D adds a colour adjustment ([ColorAdjust]) in front of step 1, in the same tables: 色温 → 亮度 → 对比度 →
 * 饱和度 / 灰阶 → Gamma → filter colour → sampling → pattern. The filter strength then mixes from the adjusted colour.
 */
enum class Smoothing { NEAREST, SHARP, SOFT }
enum class Pattern { NONE, GRID, ROWS }

/**
 * The ten display modes. [key] is the stable id stored in settings (never renamed with the display name: "pea" is shown
 * as 四阶绿 / Four-level green, "pocket" as 四阶灰 / Four-level grey). [defaultPercent] is the strength used the first time
 * a filter is chosen (owner's suggestion, D-105); each filter then keeps its own strength.
 */
enum class DisplayFilter(val key: String, val defaultPercent: Int, val smoothing: Smoothing = Smoothing.NEAREST, val pattern: Pattern = Pattern.NONE) {
    RAW("raw", 100), CLEAR("clear", 70), CRISP("crisp", 100, Smoothing.SHARP), PAPER("paper", 70), NIGHT("night", 60),
    LATTICE("lattice", 60, pattern = Pattern.GRID), SOFT("soft", 70, Smoothing.SOFT), CRT("crt", 65, pattern = Pattern.ROWS),
    PEA("pea", 100), POCKET("pocket", 100);

    /** The one filter marked "推荐" (never on by default: the default is [RAW]). */
    val recommended get() = this == CLEAR
    /** RAW has no strength; every other filter's strength changes its picture (see [FilterMath.preScale] for CRISP). */
    val hasStrength get() = this != RAW

    companion object { fun of(key: String?) = entries.firstOrNull { it.key == key } ?: RAW }
}

/**
 * E4-D (X-DISPLAY-04) colour adjustment of the displayed picture, every value −100…100 with 0 = unchanged, plus a
 * greyscale switch. Applied before the filter colour, in the fixed order 色温 → 亮度 → 对比度 → 饱和度 (灰阶) → Gamma;
 * then the E4-C filter colour, sampling and pattern follow as before. Only the screen picture changes: the core frame,
 * raw screenshots, save-state thumbnails and the ambient background keep the original colours.
 */
data class ColorAdjust(
    val temperature: Int = 0, val brightness: Int = 0, val contrast: Int = 0, val saturation: Int = 0, val gamma: Int = 0,
    val grey: Boolean = false,
) {
    val neutral get() = temperature == 0 && brightness == 0 && contrast == 0 && saturation == 0 && gamma == 0 && !grey
    /** Every value inside −100…100. */
    fun clamped() = ColorAdjust(c(temperature), c(brightness), c(contrast), c(saturation), c(gamma), grey)
    fun with(p: AdjustParam, v: Int): ColorAdjust = when (p) {
        AdjustParam.TEMPERATURE -> copy(temperature = c(v)); AdjustParam.BRIGHTNESS -> copy(brightness = c(v))
        AdjustParam.CONTRAST -> copy(contrast = c(v)); AdjustParam.SATURATION -> copy(saturation = c(v))
        AdjustParam.GAMMA -> copy(gamma = c(v))
    }
    fun of(p: AdjustParam): Int = when (p) {
        AdjustParam.TEMPERATURE -> temperature; AdjustParam.BRIGHTNESS -> brightness; AdjustParam.CONTRAST -> contrast
        AdjustParam.SATURATION -> saturation; AdjustParam.GAMMA -> gamma
    }
    private fun c(v: Int) = v.coerceIn(-100, 100)
}

/** The five sliders, in processing order. [key] is the stable id stored in settings. */
enum class AdjustParam(val key: String) { TEMPERATURE("t"), BRIGHTNESS("b"), CONTRAST("c"), SATURATION("s"), GAMMA("g") }

/** Colour tables for one filter at one strength. Immutable; build with [FilterMath.colorTable]. */
class ColorTable internal constructor(
    /** 3 × 4 fixed-point matrix (×1024): r' = (m0·r + m1·g + m2·b) / 1024 + m3, etc.; null = identity. */
    internal val m: IntArray?,
    /** per-channel curves applied after the matrix; null = identity. */
    internal val cr: IntArray?, internal val cg: IntArray?, internal val cb: IntArray?,
    /** palette by luma (256 entries, 0xRRGGBB); applied last when not null. */
    internal val palette: IntArray?,
    /** strength × 256 */
    internal val s: Int,
    /** E4-D pre-stage: per-channel curves for temperature, brightness and contrast (r, g, b: 3 × 256); null = none. */
    internal val pa: IntArray? = null,
    /** E4-D saturation / greyscale matrix (as [m]); null = none. */
    internal val ps: IntArray? = null,
    /** E4-D gamma curve after the saturation matrix (256, the same for every channel); null = none or folded into [pa]. */
    internal val pg: IntArray? = null,
) {
    /** The filter part does nothing (RAW, strength 0, or no colour step). */
    internal val filterIdentity get() = s == 0 || (m == null && cr == null && cg == null && cb == null && palette == null)
    val identity get() = filterIdentity && pa == null && ps == null && pg == null
}

object FilterMath {
    /** ITU-R BT.601 luma weights in 1/256 (77 + 150 + 29 = 256). General broadcast formula. */
    fun luma(r: Int, g: Int, b: Int) = (77 * r + 150 * g + 29 * b) shr 8

    private fun curve(f: (Float) -> Float) = IntArray(256) { (f(it / 255f).coerceIn(0f, 1f) * 255f).roundToInt() }
    private fun mat(vararg v: Float) = IntArray(12) { i -> if (i % 4 == 3) v[i].roundToInt() else (v[i] * 1024f).roundToInt() }

    /** Saturation matrix around BT.601 luma: c' = luma + k·(c − luma). General colour-science identity. */
    private fun satRow(k: Float): FloatArray {
        val wr = 77f / 256f; val wg = 150f / 256f; val wb = 29f / 256f
        return floatArrayOf(
            wr * (1 - k) + k, wg * (1 - k), wb * (1 - k), 0f,
            wr * (1 - k), wg * (1 - k) + k, wb * (1 - k), 0f,
            wr * (1 - k), wg * (1 - k), wb * (1 - k) + k, 0f,
        )
    }

    /** Smoothstep 3x² − 2x³ (general polynomial), used as a gentle S-shaped contrast curve. */
    private fun smooth(x: Float) = x * x * (3 - 2 * x)

    /** Four evenly spaced output levels picked by luma quarter. */
    private fun levels(vararg rgb: Int) = IntArray(256) { rgb[min(3, it * 4 / 256)] }

    /** HSL → 0xRRGGBB (general conversion), for palettes defined by hue / saturation / lightness numbers we chose. */
    fun hsl(h: Float, s: Float, l: Float): Int {
        val c = (1 - kotlin.math.abs(2 * l - 1)) * s
        val hp = (h / 60f) % 6f
        val x = c * (1 - kotlin.math.abs(hp % 2 - 1))
        val (r1, g1, b1) = when {
            hp < 1 -> Triple(c, x, 0f); hp < 2 -> Triple(x, c, 0f); hp < 3 -> Triple(0f, c, x)
            hp < 4 -> Triple(0f, x, c); hp < 5 -> Triple(x, 0f, c); else -> Triple(c, 0f, x)
        }
        val mm = l - c / 2
        fun ch(v: Float) = ((v + mm) * 255f).roundToInt().coerceIn(0, 255)
        return (ch(r1) shl 16) or (ch(g1) shl 8) or ch(b1)
    }

    /** The four greens of "四阶绿" (id pea): one hue (100°), saturation and lightness steps chosen for this project. */
    val PEA_LEVELS = intArrayOf(hsl(100f, 0.45f, 0.16f), hsl(100f, 0.40f, 0.36f), hsl(96f, 0.42f, 0.58f), hsl(92f, 0.48f, 0.80f))
    /** The four greys of "四阶灰" (id pocket): slightly warm neutral steps chosen for this project. */
    val POCKET_LEVELS = intArrayOf(hsl(40f, 0.06f, 0.13f), hsl(40f, 0.05f, 0.38f), hsl(40f, 0.05f, 0.63f), hsl(40f, 0.08f, 0.88f))

    /**
     * E4-D adjustment formulas (general image-processing identities; the coefficients are this project's choice):
     *  - 色温 t ∈ [−1, 1]: channel gains R = 1 + 0.12t, G = 1 + 0.03t, B = 1 − 0.12t, divided by their BT.601 luma so a
     *    grey keeps its brightness (warm: more red, less blue; cool: the reverse);
     *  - 亮度 b: x + 0.25b (a fixed offset of up to a quarter of the range);
     *  - 对比度 c: 0.5 + (x − 0.5)·k around mid-grey, k = 1 + 0.6c (0.4…1.6);
     *  - 饱和度 s: the [satRow] matrix with k = 1 + s below 0 (−100 = grey) and 1 + 0.8s above (up to 1.8); 灰阶 = k 0;
     *  - Gamma g: x^e with e = 2^(−0.8g) (g > 0 lifts the mid-tones, g < 0 darkens them; black and white stay).
     * Temperature, brightness and contrast are one curve per channel ([ColorTable.pa]); with no saturation step the
     * gamma curve is folded into it as well, so a typical adjustment costs three table look-ups per pixel.
     */
    fun adjustTables(a: ColorAdjust): Triple<IntArray?, IntArray?, IntArray?> {
        if (a.neutral) return Triple(null, null, null)
        val t = a.temperature / 100f; val b = a.brightness / 100f; val c = a.contrast / 100f
        val sv = a.saturation / 100f; val g = a.gamma / 100f
        val gr = 1f + 0.12f * t; val gg = 1f + 0.03f * t; val gb = 1f - 0.12f * t
        val norm = (77f * gr + 150f * gg + 29f * gb) / 256f
        val k = 1f + 0.6f * c
        val e = 2f.pow(-0.8f * g)
        fun base(gain: Float, x: Float) = 0.5f + ((x * gain / norm + 0.25f * b).coerceIn(0f, 1f) - 0.5f) * k
        val satK = if (a.grey) 0f else if (sv < 0f) 1f + sv else 1f + 0.8f * sv
        val sat = satK != 1f
        val gam = a.gamma != 0
        val ch = floatArrayOf(gr, gg, gb)
        val needA = a.temperature != 0 || a.brightness != 0 || a.contrast != 0 || (gam && !sat)
        val pa = if (!needA) null else IntArray(768) { i ->
            var y = base(ch[i / 256], (i % 256) / 255f).coerceIn(0f, 1f)
            if (gam && !sat) y = y.pow(e)
            (y * 255f).roundToInt().coerceIn(0, 255)
        }
        val ps = if (sat) mat(*satRow(satK)) else null
        val pg = if (gam && sat) curve { x -> x.pow(e) } else null
        return Triple(pa, ps, pg)
    }

    fun colorTable(f: DisplayFilter, strength: Float, adjust: ColorAdjust = ColorAdjust()): ColorTable {
        val base = filterTable(f, strength)
        if (adjust.neutral) return base
        val (pa, ps, pg) = adjustTables(adjust)
        return ColorTable(base.m, base.cr, base.cg, base.cb, base.palette, base.s, pa, ps, pg)
    }

    private fun filterTable(f: DisplayFilter, strength: Float): ColorTable {
        val s = (strength.coerceIn(0f, 1f) * 256f).roundToInt()
        return when (f) {
            // 清透: +8 % saturation, and 35 % of a smoothstep S-curve (a little more mid-tone contrast, ends unchanged).
            DisplayFilter.CLEAR -> curve { x -> x + 0.35f * (smooth(x) - x) }.let { c -> ColorTable(mat(*satRow(1.08f)), c, c, c, null, s) }
            // 纸感: −30 % saturation, warm cast, highlights eased toward a cream white (250, 243, 226) above 70 %.
            DisplayFilter.PAPER -> {
                val sat = satRow(0.70f)
                val warm = floatArrayOf(1.02f, 1.0f, 0.92f)
                val m = FloatArray(12) { i -> if (i % 4 == 3) floatArrayOf(6f, 3f, -2f)[i / 4] else sat[i] * warm[i / 4] }
                fun toward(target: Float) = curve { x -> if (x <= 0.7f) x else x + (target - x) * ((x - 0.7f) / 0.3f) * 0.8f }
                ColorTable(mat(*m), toward(250 / 255f), toward(243 / 255f), toward(226 / 255f), null, s)
            }
            // 夜航: y = 0.05 + 0.87·x^0.85 — dark parts lifted, the brightest parts held 8 % lower (less glare at night).
            DisplayFilter.NIGHT -> curve { x -> 0.05f + 0.87f * x.pow(0.85f) }.let { c -> ColorTable(null, c, c, c, null, s) }
            // 显像管: rows get darker toward their lower edge (pattern); +6 % gain keeps the average brightness close.
            DisplayFilter.CRT -> curve { x -> x * 1.06f }.let { c -> ColorTable(null, c, c, c, null, s) }
            DisplayFilter.PEA -> ColorTable(null, null, null, null, levels(*PEA_LEVELS), s)
            DisplayFilter.POCKET -> ColorTable(null, null, null, null, levels(*POCKET_LEVELS), s)
            else -> ColorTable(null, null, null, null, null, 0)
        }
    }

    /** Applies [t] to [n] ARGB pixels from [src] into [dst] (may be the same array). Alpha is kept. No allocation. */
    fun apply(t: ColorTable, src: IntArray, dst: IntArray, n: Int) {
        if (t.identity) { if (src !== dst) System.arraycopy(src, 0, dst, 0, n); return }
        val m = t.m; val cr = t.cr; val cg = t.cg; val cb = t.cb; val pal = t.palette; val s = t.s
        val pa = t.pa; val ps = t.ps; val pg = t.pg; val fil = !t.filterIdentity
        for (i in 0 until n) {
            val p = src[i]
            var r0 = (p shr 16) and 255; var g0 = (p shr 8) and 255; var b0 = p and 255
            // E4-D: 色温 / 亮度 / 对比度 (one curve per channel) → 饱和度 / 灰阶 (matrix) → Gamma; the result is the
            // picture the filter works on, and the base its strength mixes from.
            if (pa != null) { r0 = pa[r0]; g0 = pa[256 + g0]; b0 = pa[512 + b0] }
            if (ps != null) {
                val rr = ((ps[0] * r0 + ps[1] * g0 + ps[2] * b0) shr 10) + ps[3]
                val gg = ((ps[4] * r0 + ps[5] * g0 + ps[6] * b0) shr 10) + ps[7]
                val bb = ((ps[8] * r0 + ps[9] * g0 + ps[10] * b0) shr 10) + ps[11]
                r0 = if (rr < 0) 0 else if (rr > 255) 255 else rr
                g0 = if (gg < 0) 0 else if (gg > 255) 255 else gg
                b0 = if (bb < 0) 0 else if (bb > 255) 255 else bb
            }
            if (pg != null) { r0 = pg[r0]; g0 = pg[g0]; b0 = pg[b0] }
            if (!fil) { dst[i] = (p and -0x1000000) or (r0 shl 16) or (g0 shl 8) or b0; continue }
            var r = r0; var g = g0; var b = b0
            if (m != null) {
                val rr = ((m[0] * r0 + m[1] * g0 + m[2] * b0) shr 10) + m[3]
                val gg = ((m[4] * r0 + m[5] * g0 + m[6] * b0) shr 10) + m[7]
                val bb = ((m[8] * r0 + m[9] * g0 + m[10] * b0) shr 10) + m[11]
                r = if (rr < 0) 0 else if (rr > 255) 255 else rr
                g = if (gg < 0) 0 else if (gg > 255) 255 else gg
                b = if (bb < 0) 0 else if (bb > 255) 255 else bb
            }
            if (cr != null) { r = cr[r]; g = cg!![g]; b = cb!![b] }
            if (pal != null) { val q = pal[luma(r, g, b)]; r = (q shr 16) and 255; g = (q shr 8) and 255; b = q and 255 }
            if (s < 256) { r = r0 + (((r - r0) * s) shr 8); g = g0 + (((g - g0) * s) shr 8); b = b0 + (((b - b0) * s) shr 8) }
            dst[i] = (p and -0x1000000) or (r shl 16) or (g shl 8) or b
        }
    }

    /**
     * "Sharp pixels" (清晰像素) step 1: the whole-number multiple k used before the final linear stretch. With scale
     * factor f ≥ 1 the picture is first enlarged k = ⌊f⌋ times with nearest neighbour, so the final linear stretch is
     * only f / k ≤ 2 and the blur stays inside a band at most one screen pixel wide on each seam. "Soft" (柔光) uses a
     * smaller k (⌊f / 2⌋, at least 1) so the seams blend over about two screen pixels.
     */
    fun preScale(sm: Smoothing, factor: Float, w: Int = 0, h: Int = 0): Int {
        // a whole-number factor needs no blending at all for SHARP: the raw nearest picture is already even
        if (sm == Smoothing.SHARP && kotlin.math.abs(factor - Math.round(factor)) <= 1e-3f) return 1
        var k = when (sm) {
            Smoothing.NEAREST -> 1
            Smoothing.SHARP -> max(1, floor(factor + 1e-4f).toInt())
            Smoothing.SOFT -> max(1, floor(factor / 2f + 1e-4f).toInt())
        }
        // memory bound for the enlarged copy (three are kept per screen): at most UP_BUDGET pixels each. A smaller k
        // only widens the blended seam band (f / k screen pixels); the picture stays aligned.
        if (w > 0 && h > 0) while (k > 1 && w.toLong() * k * h * k > UP_BUDGET) k--
        return k
    }

    /** Largest enlarged copy, in pixels (GBA up to 5×, one NDS screen up to 4×). */
    const val UP_BUDGET = 1_000_000L

    /**
     * Whether [f] at [factor] (screen pixels per native pixel) changes the picture at all: CRISP at a whole-number
     * factor enlarges exactly k = factor times and the final stretch is 1 : 1, which is the raw picture; LATTICE / CRT
     * skip their pattern when a native pixel is too small on screen. The settings sheet says so instead of offering a
     * slider without effect.
     */
    fun visibleAt(f: DisplayFilter, factor: Float): Boolean = when (f) {
        DisplayFilter.CRISP -> kotlin.math.abs(factor - Math.round(factor)) > 1e-3f
        DisplayFilter.LATTICE -> Math.round(factor) >= 3
        DisplayFilter.CRT -> Math.round(factor) >= 2
        DisplayFilter.SOFT -> factor > 1.001f
        else -> true
    }

    /**
     * Pattern tile for one native pixel drawn [cell] screen pixels wide. GRID: a one-screen-pixel line on the right and
     * bottom edge at opacity a. ROWS: inside each native row, opacity rises smoothly over its lower 45 % up to a.
     * Returned as ARGB (black with alpha); null when the cell is too small for the pattern to read as intended
     * (GRID below 3 screen pixels, ROWS below 2), in which case the pattern is skipped instead of producing moiré.
     */
    fun patternTile(p: Pattern, cell: Int, strength: Float): IntArray? {
        val a = when (p) { Pattern.GRID -> 0.28f; Pattern.ROWS -> 0.42f; Pattern.NONE -> return null } * strength.coerceIn(0f, 1f)
        if (p == Pattern.GRID && cell < 3 || p == Pattern.ROWS && cell < 2 || a <= 0f) return null
        val out = IntArray(cell * cell)
        for (y in 0 until cell) for (x in 0 until cell) {
            val v = when (p) {
                Pattern.GRID -> if (x == cell - 1 || y == cell - 1) a else 0f
                else -> { val t = (y + 0.5f) / cell; if (t < 0.55f) 0f else a * smooth((t - 0.55f) / 0.45f) }
            }
            out[y * cell + x] = (v * 255f).roundToInt() shl 24
        }
        return out
    }
}
