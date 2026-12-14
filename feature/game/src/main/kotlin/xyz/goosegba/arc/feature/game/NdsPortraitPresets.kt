// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.max
import kotlin.math.min

/**
 * Batch 5 extension (owner, 2026-11-30): four NDS presets made for holding a phone upright, on top of the
 * four original layouts (which stay unchanged). Registered as extension requirements X-NDS-P1…P4, not part
 * of the original 121 functions.
 *
 * - A 双屏均衡 Balanced Dual Screen (suggested default of the four): two equal screens, controls below.
 * - B 下屏优先 Touch Screen Focus: small but complete upper screen, large lower screen; controls in the
 *   same places as A so switching A ↔ B needs no re-learning.
 * - C 双屏满宽 Full-Width Dual Screen: both screens as wide as the phone allows, L — ⇄ — R between them.
 * - D 经典双屏掌机 Classic Dual-Screen Handheld: an original two-part handheld body with a hinge bar
 *   (L — ⇄ — R), keys beside the lower screen.
 *
 * Everything is computed from the real view size (dp), so 16:9 … 21:9 phones get the same structure:
 * screens keep 4:3 and shrink when the height is short; keys never cover a screen.
 * STATUS: static design for the owner's review — interaction details and saving per preset follow after
 * the owner confirms the look (batch 5 supplement §9).
 */
object NdsPortraitPresets {
    /** The four presets offered to the player (A, B, C, D), in this order. */
    val KINDS = listOf(
        NdsLayoutKind.PORTRAIT_BALANCED, NdsLayoutKind.PORTRAIT_TOUCH_FOCUS,
        NdsLayoutKind.PORTRAIT_FULL_WIDTH, NdsLayoutKind.PORTRAIT_CLASSIC_HANDHELD,
    )
    /** Retired presets and what a saved choice opens as (D-073: D2 → D). Their geometry is kept for the record. */
    val RETIRED = mapOf(NdsLayoutKind.PORTRAIT_CLASSIC_EQUAL to NdsLayoutKind.PORTRAIT_CLASSIC_HANDHELD)
    fun migrate(k: NdsLayoutKind) = RETIRED[k] ?: k
    fun isPreset(k: NdsLayoutKind) = k in KINDS || k in RETIRED

    /** A tappable pill drawn by the chrome (header menu, layout entry, "放大上屏", info chips). */
    data class Chip(val id: String, val center: Offset, val width: Float, val height: Float, val info: Boolean = false)

    /** Body parts drawn under the screens (D only) and labels; all in px. */
    data class Geometry(
        val screens: Map<NdsScreen, ScreenRect?>,
        /** Key placements as fractions of the view, ready for [PadLayout]. */
        val keys: Map<PadKey, Placement>,
        val header: Rect?,
        val chips: List<Chip>,
        val shells: List<Rect> = emptyList(),
        val hinge: Rect? = null,
        val speakers: List<Offset> = emptyList(),
        val emboss: Offset? = null,
        /** Centre of the MockCore notice. */
        val banner: Offset,
        val crossDpad: Boolean = false,
    )

    private const val HEADER_DP = 44f

    /**
     * [cutTop] / [cutBottom]: display-cutout insets in px (the game runs full screen, drawn under a notch or
     * punch hole). The preset is laid out in the band between them, so no screen, key or pill sits under the
     * cutout; positions stay relative to the whole view.
     */
    fun geometry(kind: NdsLayoutKind, swapped: Boolean, w: Float, h: Float, dp: Float, cutTop: Float = 0f, cutBottom: Float = 0f): Geometry {
        val W = w / dp; val H = (h - cutTop - cutBottom) / dp
        val g = when (kind) {
            NdsLayoutKind.PORTRAIT_BALANCED -> balanced(W, H, swapped, touchFocus = false)
            NdsLayoutKind.PORTRAIT_TOUCH_FOCUS -> balanced(W, H, swapped, touchFocus = true)
            NdsLayoutKind.PORTRAIT_FULL_WIDTH -> fullWidth(W, H, swapped)
            NdsLayoutKind.PORTRAIT_CLASSIC_HANDHELD -> classic(W, H, swapped, equal = false)
            NdsLayoutKind.PORTRAIT_CLASSIC_EQUAL -> classic(W, H, swapped, equal = true)
            else -> error("not a portrait preset: $kind")
        }
        return g.toPx(dp, w, h, cutTop)
    }

    // ---- shared pieces (dp) --------------------------------------------------------------------------------

    private fun r(l: Float, t: Float, width: Float) = ScreenRect(l, t, width, width * 3f / 4f)
    private fun pair(first: ScreenRect, second: ScreenRect, swapped: Boolean) =
        if (!swapped) mapOf(NdsScreen.TOP to first, NdsScreen.BOTTOM to second) else mapOf(NdsScreen.TOP to second, NdsScreen.BOTTOM to first)

    /** A / B control rows (dp from the top), anchored to the bottom so both presets put every key in the same place. */
    private class AbRows(H: Float) {
        val selY = H - 58f                    // SELECT · 屏幕布局 · START
        val faceY = selY - 108f               // D-pad and the A B X Y diamond (X top = faceY − 88)
        val lrY = faceY - 116f                // L / R: clear above X
        val chipY = lrY - 20.5f - 8f - 13f    // chip row under the lower screen
        val top = chipY - 13f                 // top of the whole control block
    }

    private fun abControls(W: Float, H: Float, k: MutableMap<PadKey, Placement>, chips: MutableList<Chip>, touchFocus: Boolean) {
        val rows = AbRows(H)
        val selY = rows.selY; val faceY = rows.faceY; val lrY = rows.lrY; val chipRowY = rows.chipY
        k[PadKey.DPAD] = Placement(0.21f * W, faceY)
        val o = 60f; val fx = min(0.76f * W, W - 8f - o - 28f) // A stays ≥ 8 dp from the edge on narrow phones
        k[PadKey.X] = Placement(fx, faceY - o); k[PadKey.Y] = Placement(fx - o, faceY); k[PadKey.A] = Placement(fx + o, faceY); k[PadKey.B] = Placement(fx, faceY + o)
        k[PadKey.L] = Placement(0.18f * W, lrY); k[PadKey.R] = Placement(0.82f * W, lrY)
        // SELECT / START a fixed distance either side of the 76 dp layout pill (4 dp clear on any width).
        k[PadKey.SELECT] = Placement(W / 2f - 73f, selY); k[PadKey.START] = Placement(W / 2f + 73f, selY)
        // Rewind (shown only when rewind is on): centred in the gap between the D-pad and Y.
        k[PadKey.REWIND] = Placement((0.21f * W + 56f + fx - o - 28f) / 2f, faceY)
        chips += Chip("layout", Offset(0.5f * W, selY), 76f, 27f)
        // Chip row under the lower screen: what the lower screen does, ⇄ (A) or 触控笔设置 (B), and the original dial.
        chips += Chip("touchInfo", Offset(0.25f * W, chipRowY), 104f, 26f, info = true)
        if (touchFocus) chips += Chip("stylus", Offset(0.52f * W, chipRowY), 76f, 26f)
        else k[PadKey.SWAP] = Placement(0.52f * W, chipRowY, 1.15f)
        k[PadKey.FF] = Placement(0.79f * W, chipRowY, 0.62f)
    }

    private fun balanced(W: Float, H: Float, swapped: Boolean, touchFocus: Boolean): Geometry {
        val k = LinkedHashMap<PadKey, Placement>(); val chips = ArrayList<Chip>()
        val ctrlTop = AbRows(H).top
        val top = HEADER_DP + 8f
        val avail = ctrlTop - 10f - top
        val gap = 12f
        val screens: Map<NdsScreen, ScreenRect?>
        if (!touchFocus) {
            // A: two equal screens, centred (Codex sheet left ≈ 69 % of the width; up to 78 % when there is room).
            val sw = min(0.78f * W, (avail - gap) / 2f * 4f / 3f)
            val sh = sw * 0.75f
            val t0 = top + (avail - (2 * sh + gap)) / 2f
            screens = pair(r((W - sw) / 2f, t0, sw), r((W - sw) / 2f, t0 + sh + gap, sw), swapped)
        } else {
            // B: the upper screen small but whole, quick actions to its right; the lower screen large.
            // The lower screen stays clearly the main one (upper ≤ 45 % of its width) on short phones too.
            val big = min(0.92f * W, (avail - gap) / (0.75f * 1.45f))
            val small = min(0.42f * W, 0.45f * big)
            val total = small * 0.75f + gap + big * 0.75f
            val t0 = top + (avail - total) / 2f
            val left = (W - big) / 2f
            val s = r(left, t0, small)
            val b = r(left, t0 + s.height + gap, big)
            screens = pair(s, b, swapped)
            val qx = (s.right + left + big) / 2f
            chips += Chip("enlarge", Offset(qx, s.cy - 18f), 88f, 27f)
            k[PadKey.SWAP] = Placement(qx, s.cy + 18f, 1.3f)
        }
        abControls(W, H, k, chips, touchFocus)
        chips += Chip("menu", Offset(W - 46f, HEADER_DP / 2f + 2f), 68f, 30f)
        return Geometry(screens, k, Rect(0f, 0f, W, HEADER_DP), chips, banner = Offset(W / 2f, H - 18f))
    }

    private fun fullWidth(W: Float, H: Float, swapped: Boolean): Geometry {
        val k = LinkedHashMap<PadKey, Placement>(); val chips = ArrayList<Chip>()
        val m = 8f
        val midBar = 54f
        // Controls block from the bottom: notice 30, SELECT row, face block.
        val selY = H - 52f
        val faceY = selY - 96f
        val ctrlTop = faceY - 54f - 26f - 8f
        val top = HEADER_DP + 4f
        val sw = min(W - 2 * m, (ctrlTop - top - midBar) / 2f * 4f / 3f)
        val sh = sw * 0.75f
        val t0 = top + max(0f, (ctrlTop - top - midBar - 2 * sh) / 2f)
        val first = r((W - sw) / 2f, t0, sw)
        val second = r((W - sw) / 2f, t0 + sh + midBar, sw)
        val barY = first.bottom + midBar / 2f
        // L — ⇄ — R between the screens: shoulders at the view edges (screens may narrow on short phones), full-size keys.
        k[PadKey.L] = Placement(m + 4f + 89f / 2f, barY); k[PadKey.R] = Placement(W - m - 4f - 89f / 2f, barY)
        k[PadKey.SWAP] = Placement(W / 2f, barY, 1.3f)
        // Compact controls below the lower screen; no second L / R.
        k[PadKey.DPAD] = Placement(0.20f * W, faceY, 0.93f)
        val o = 54f; val fx = min(0.78f * W, W - 8f - o - 26f) // A ≥ 8 dp from the edge
        k[PadKey.X] = Placement(fx, faceY - o, 0.93f); k[PadKey.Y] = Placement(fx - o, faceY, 0.93f)
        k[PadKey.A] = Placement(fx + o, faceY, 0.93f); k[PadKey.B] = Placement(fx, faceY + o, 0.93f)
        k[PadKey.REWIND] = Placement((0.20f * W + 52f + fx - o - 26f) / 2f, faceY - 30f) // centred between the D-pad and Y
        k[PadKey.FF] = Placement(0.17f * W, selY, 0.62f)
        k[PadKey.SELECT] = Placement(0.40f * W, selY); k[PadKey.START] = Placement(0.60f * W, selY)
        chips += Chip("layout", Offset(0.84f * W, selY), 76f, 27f)
        chips += Chip("menu", Offset(W - 46f, HEADER_DP / 2f + 2f), 68f, 30f)
        return Geometry(pair(first, second, swapped), k, Rect(0f, 0f, W, HEADER_DP), chips, banner = Offset(W / 2f, H - 16f))
    }

    private fun classic(W: Float, H: Float, swapped: Boolean, equal: Boolean): Geometry {
        val k = LinkedHashMap<PadKey, Placement>(); val chips = ArrayList<Chip>()
        val m = 4f
        val hingeH = 40f
        // Lower body: the screen sits between the cross pad and the face diamond. When the phone is narrow the
        // screen gives way first; keys keep at least 0.70 × the base size (≈ 39 dp) so they stay easy to hit.
        val faceKey = 0.70f; val o = 29f // 29 × √2 ≈ 41 dp between diagonal neighbours > 39 dp key
        val faceHalf = o + 28f * faceKey
        val padSize = 112f * 0.84f
        // Keys stay ≥ 8 dp from the view edge, i.e. inside the body outline (4 dp margin).
        val side = 8f + 2f * max(faceHalf, padSize / 2f) + 6f
        val bw = min(0.50f * W, W - 2 * side)
        val bh = bw * 0.75f
        val lowerH = 18f + bh + 126f
        // Upper body: brand row, then the screen between two speaker grilles; it takes the spare height.
        val topMax = W - 2 * m - 2 * 34f
        val fixed = 38f + 18f + (hingeH - 12f) + lowerH + 16f + 30f
        // The handheld look comes first, not the largest picture: the upper screen stops at 72 % of the width.
        // Equal variant: the upper screen takes exactly the lower screen's size (the keys beside the lower screen
        // decide it), so both screens match and nothing else moves.
        val tw = if (equal) bw else min(min(topMax, 0.72f * W), max(0.55f * W, (H - fixed) * 4f / 3f))
        val th = tw * 0.75f
        val upperH = 38f + th + 18f
        val total = upperH + (hingeH - 12f) + lowerH
        val y0 = max(8f, (H - 30f - total) / 2f)
        val upper = Rect(m, y0, W - m, y0 + upperH)
        val ts = r((W - tw) / 2f, y0 + 38f, tw)
        val hinge = Rect(m + 18f, upper.bottom - 6f, W - m - 18f, upper.bottom - 6f + hingeH)
        val lower = Rect(m, hinge.bottom - 6f, W - m, hinge.bottom - 6f + lowerH)
        val bs = r((W - bw) / 2f, lower.top + 18f, bw)
        val faceY = bs.cy
        val barY = hinge.center.y
        // Hinge bar: L — ⇄ — R (shoulders at the bar ends, same key style as everywhere else).
        k[PadKey.L] = Placement(m + 46f, barY, 0.95f); k[PadKey.R] = Placement(W - m - 46f, barY, 0.95f)
        k[PadKey.SWAP] = Placement(W / 2f, barY, 1.35f)
        // Cross pad left of the lower screen, X / Y / A / B diamond to its right (X top, Y left, A right, B bottom).
        k[PadKey.DPAD] = Placement(max(8f + padSize / 2f, bs.left / 2f), faceY, 0.84f)
        val fx = W - 8f - faceHalf
        k[PadKey.X] = Placement(fx, faceY - o, faceKey); k[PadKey.Y] = Placement(fx - o, faceY, faceKey)
        k[PadKey.A] = Placement(fx + o, faceY, faceKey); k[PadKey.B] = Placement(fx, faceY + o, faceKey)
        val selY = bs.bottom + 50f
        k[PadKey.SELECT] = Placement(W / 2f - 52f, selY); k[PadKey.START] = Placement(W / 2f + 52f, selY)
        val dialY = selY + 46f
        k[PadKey.FF] = Placement(W / 2f - 20f, dialY, 0.8f)
        k[PadKey.REWIND] = Placement(W / 2f + 96f, dialY)
        chips += Chip("menu", Offset(upper.right - 38f, y0 + 20f), 56f, 26f)
        val speakers = listOf(Offset((upper.left + ts.left) / 2f, ts.cy), Offset((ts.right + upper.right) / 2f, ts.cy))
        return Geometry(
            pair(ts, bs, swapped), k, null, chips, shells = listOf(upper, lower), hinge = hinge,
            speakers = speakers, emboss = Offset(W / 2f, bs.bottom + 22f),
            banner = Offset(W / 2f, min(H - 16f, lower.bottom + 20f)), crossDpad = true,
        )
    }

    /**
     * "放大上屏" (B, temporary): the upper screen alone, as large as the area of the two screens allows (4:3,
     * never wider than the view); the lower screen is hidden until "恢复双屏". Not saved; px in, px out.
     */
    fun enlargedTop(screens: Map<NdsScreen, ScreenRect?>, w: Float): Map<NdsScreen, ScreenRect?> {
        val all = screens.values.filterNotNull()
        if (all.isEmpty()) return screens
        val t = all.minOf { it.top }; val b = all.maxOf { it.bottom }
        val sw = min(w, (b - t) * 4f / 3f); val sh = sw * 0.75f
        return mapOf(NdsScreen.TOP to ScreenRect((w - sw) / 2f, t + (b - t - sh) / 2f, sw, sh), NdsScreen.BOTTOM to null)
    }

    // ---- dp → px -------------------------------------------------------------------------------------------

    /** dp → px, moved down by [off] px (the top cutout); key places become fractions of the whole view ([w] × [h] px). */
    private fun Geometry.toPx(dp: Float, w: Float, h: Float, off: Float): Geometry {
        fun pt(o: Offset) = Offset(o.x * dp, o.y * dp + off)
        fun sr(s: ScreenRect) = ScreenRect(s.left * dp, s.top * dp + off, s.width * dp, s.height * dp)
        fun rc(x: Rect) = Rect(x.left * dp, x.top * dp + off, x.right * dp, x.bottom * dp + off)
        return copy(
            screens = screens.mapValues { (_, s) -> s?.let(::sr) },
            keys = keys.mapValues { (_, p) -> Placement(p.cx * dp / w, (p.cy * dp + off) / h, p.scale, p.alpha) },
            header = header?.let(::rc),
            chips = chips.map { it.copy(center = pt(it.center), width = it.width * dp, height = it.height * dp) },
            shells = shells.map(::rc), hinge = hinge?.let(::rc),
            speakers = speakers.map(::pt), emboss = emboss?.let(::pt), banner = pt(banner),
        )
    }
}
