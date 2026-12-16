// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.ui.geometry.Rect
import xyz.goosegba.arc.core.model.Platform
import kotlin.math.max
import kotlin.math.min

/*
 * D-133 UI-D01 / UI-D02: default key layouts fitted to the real canvas (pure Kotlin, tested on the JVM).
 *
 * The stored defaults of [PadLayout.default] are fractions of the view measured on one 2400 × 1080 screenshot. On a
 * wider or shorter view (NX809J 2688 × 1216, 20:9) fractions of the width and height drift apart: in NDS landscape X, Y
 * and B covered A and A ran off the edge (UI-D01); in GBA landscape the D-pad, SELECT / START and B lay over the picture
 * (UI-D02). The fitted defaults are computed in dp from the edges of this canvas instead:
 *
 * - GB / GBC / GBA landscape: the D-pad, L, SELECT (and the rewind key) in the column left of the picture, A / B, R,
 *   START, ☰ and the fast-forward dial in the column right of it. The picture is centred in the safe area and
 *   keeps its native aspect. Tight columns use smaller margins first, then reduce the picture only as needed.
 * - NDS landscape: the D-pad bottom-left and an A / B / X / Y diamond bottom-right whose keys never overlap and stay
 *   fully on screen; SELECT, START, ⇅, ☰, the dial and the rewind key go to the free band under the screens when it
 *   holds them (side-by-side), or to the free columns beside the screens (stacked), so they do not lie on the touch
 *   screen; only when neither has room do they fall back to their stored places.
 * - Portrait keeps [PadLayout.default] (no defect there; the NDS portrait presets have their own key places).
 *
 * Only defaults change. A layout the player saved is stored as its own JSON (LayoutStore "layout_<family>_<dir>") and
 * is never rewritten: defaults are not stored at all (a key is written only by the editor's save), so no migration is
 * needed and none is done. A saved layout keeps exactly the keys and places it had.
 */
object FittedLayouts {
    /** Smallest D-pad scale used to fit a column. */
    const val MIN_DPAD = 0.8f
    /** Edge margin (dp) and the least gap (dp) between two keys / a key and the picture. */
    const val EDGE = 12f
    const val GAP = 8f
    /** Smallest scale of the NDS small keys in the band under the screens. */
    const val MIN_SMALL = 0.85f
    /** Centre distance of the NDS face diamond's neighbours (dp, along each axis): diagonal 80.6 dp > the 73 dp keys. */
    const val FACE_D = 57f

    // Fit the keys independently. The pair uses the full safe width. Use the same
    // rectangles for drawing, stylus input, OCR and the layout editor.
    data class PairFit(val keys: PadLayout, val screens: Map<NdsScreen, ScreenRect?>)

    fun sideBySide(c: LayoutCanvas, config: NdsConfig, savedKeys: Boolean, variant: LayoutVariant): PairFit? {
        if (config.kind != NdsLayoutKind.SIDE_BY_SIDE || savedKeys || config.custom.isNotEmpty() ||
            variant != LayoutVariant.STANDARD || c.w <= c.h) return null
        val w = c.w - c.safeLeft - c.safeRight
        val h = c.h - c.safeTop - c.safeBottom
        if (w <= 0f || h <= 0f) return null
        return PairFit(ndsEdgeKeys(c, w, h), NdsScreens.rects(config, c.w, c.h, c.dp, true,
            c.safeTop, c.safeBottom, c.safeLeft, c.safeRight))
    }

    private fun ndsEdgeKeys(c: LayoutCanvas, w: Float, h: Float): PadLayout {
        val unit = minOf(c.dp, w / 820f, h / 335f)
        val scale = unit / c.dp
        val left = c.safeLeft + 10 * unit
        val right = c.w - c.safeRight - 10 * unit
        val top = c.safeTop + 10 * unit
        val bottom = c.h - c.safeBottom - 10 * unit
        val keys = linkedMapOf<PadKey, Placement>()
        fun key(id: PadKey, x: Float, y: Float) { keys[id] = place(x, y, c, scale) }
        val l = left + 82 * unit
        val r = right - 94 * unit
        key(PadKey.L, l, top + 28 * unit)
        key(PadKey.R, r, top + 28 * unit)
        key(PadKey.SELECT, l, top + 89 * unit)
        key(PadKey.START, r, top + 89 * unit)
        key(PadKey.DPAD, l, bottom - 82 * unit)
        val y = bottom - 94 * unit
        key(PadKey.A, r + FACE_D * unit, y)
        key(PadKey.B, r, y + FACE_D * unit)
        key(PadKey.X, r, y - FACE_D * unit)
        key(PadKey.Y, r - FACE_D * unit, y)
        val center = (l + 82 * unit + r - 94 * unit) / 2
        key(PadKey.REWIND, center - 170 * unit, bottom - 24 * unit)
        key(PadKey.FF, center - 71 * unit, bottom - 24 * unit)
        key(PadKey.SWAP, center + 64 * unit, bottom - 24 * unit)
        key(PadKey.MENU, center + 159 * unit, bottom - 24 * unit)
        return PadLayout(keys)
    }

    /** The fitted default for [family] and direction on [canvas]; [ndsScreens] = the NDS screens shown (landscape). */
    fun fitted(family: LayoutFamily, landscape: Boolean, canvas: LayoutCanvas, ndsScreens: List<ScreenRect>? = null, touchScreen: ScreenRect? = null): PadLayout {
        if (family == LayoutFamily.FC && canvas.w > canvas.safeLeft + canvas.safeRight &&
            canvas.h > canvas.safeTop + canvas.safeBottom && (canvas.w > canvas.h) == landscape)
            return fc(canvas, landscape)
        val base = PadLayout.default(family, landscape)
        if (!landscape || canvas.w <= 0f || canvas.h <= 0f || canvas.w <= canvas.h) return base
        return when (family) {
            LayoutFamily.NDS -> {
                val screens = ndsScreens ?: defaultNdsScreens(canvas)
                // the touch (lower) screen: given by the caller, else as in the unswapped default (the right-hand screen)
                nds(base, canvas, screens, touchScreen ?: screens.maxByOrNull { it.left })
            }
            // the stored default where it already fits this view (the 2400 × 1080 reference it was measured on),
            // the fitted one only where it does not (UI-D02: NX809J and other shapes)
            else -> if (fits(family, base, canvas)) base else machine(family, base, canvas)
        }
    }

    /**
     * Whether the GB / GBA [layout] fits [c] as it is: every key inside the safe area, no two keys overlapping (round keys
     * as discs) and no key on the picture.
     */
    fun fits(family: LayoutFamily, layout: PadLayout, c: LayoutCanvas): Boolean {
        val s = resolveSlots(layout, family, true, c.w, c.h, c.dp, 1f)
        val glass = machineGeometry(c.w, c.h, c.dp, family.platform, true, screen = layout.screen).screen
        val area = Rect(c.safeLeft, c.safeTop, c.w - c.safeRight, c.h - c.safeBottom)
        for ((i, a) in s.withIndex()) {
            val r = a.rect
            if (r.left < area.left - 0.5f || r.top < area.top - 0.5f || r.right > area.right + 0.5f || r.bottom > area.bottom + 0.5f) return false
            if (r.overlaps(glass)) return false
            for (j in i + 1 until s.size) if (hits(a, s[j])) return false
        }
        return true
    }

    private fun hits(a: KeySlot, b: KeySlot): Boolean =
        if (a.round && b.round) (a.center - b.center).getDistance() < (min(a.size.width, a.size.height) + min(b.size.width, b.size.height)) / 2f - 0.5f
        else a.rect.overlaps(b.rect) && a.rect.intersect(b.rect).let { it.width > 0.5f && it.height > 0.5f }

    fun defaultNdsScreens(c: LayoutCanvas): List<ScreenRect> =
        NdsScreens.defaults(NdsLayoutKind.SIDE_BY_SIDE, false, c.w, c.h, c.dp, true, c.safeTop, c.safeBottom, c.safeLeft, c.safeRight).values.filterNotNull()

    private fun place(cx: Float, cy: Float, c: LayoutCanvas, scale: Float = 1f, vertical: Boolean = false) = Placement(cx / c.w, cy / c.h, scale, null, vertical)

    /** Independent FC pad. Keep the two rapid-fire keys editable like player-added ones.
     * The two side rails become a bottom deck in portrait, including on near-square foldables. */
    internal fun fc(c: LayoutCanvas, landscape: Boolean): PadLayout {
        val w = c.w - c.safeLeft - c.safeRight
        val h = c.h - c.safeTop - c.safeBottom
        val unit = if (landscape) minOf(c.dp, w / 630f, h / 306f)
            else minOf(c.dp, w / 310f, h / 494f)
        val k = linkedMapOf<PadKey, Placement>()
        fun p(x: Float, y: Float, scale: Float = 1f) = place(x, y, c, scale * unit / c.dp)
        val left = c.safeLeft
        val top = c.safeTop
        val right = c.w - c.safeRight
        val bottom = c.h - c.safeBottom
        val aspect = screenAspect(Platform.FC)
        val sw: Float
        val sy: Float
        val ta: Placement
        val tb: Placement
        if (landscape) {
            sw = minOf(w - 396 * unit, (h - 46 * unit) * aspect)
            sy = top + h / 2 - 9 * unit
            val x = minOf((w - sw) / 4, 128 * unit)
            val lx = left + x
            val rx = right - x
            val y = bottom - 143 * unit
            k[PadKey.DPAD] = p(lx, y)
            k[PadKey.FF] = p(lx, top + 36 * unit)
            k[PadKey.REWIND] = p(rx - 42 * unit, top + 36 * unit)
            k[PadKey.MENU] = p(rx + 42 * unit, top + 36 * unit)
            k[PadKey.SELECT] = p(lx, bottom - 28 * unit)
            k[PadKey.START] = p(rx, bottom - 28 * unit)
            k[PadKey.A] = p(rx + 42 * unit, y + 28 * unit)
            k[PadKey.B] = p(rx - 42 * unit, y + 48 * unit)
            ta = p(rx + 42 * unit, y - 48 * unit, .77f)
            tb = p(rx - 42 * unit, y - 28 * unit, .77f)
        } else {
            sw = minOf(w - 34 * unit, (h - 292 * unit) * aspect)
            sy = top + 16 * unit + sw / (2 * aspect)
            val edge = minOf(w * .24f, 112 * unit)
            val x = right - edge
            val y = bottom - 124 * unit
            k[PadKey.DPAD] = p(left + edge, y)
            k[PadKey.FF] = p(left + edge, bottom - 214 * unit, .83f)
            k[PadKey.REWIND] = p(x, bottom - 214 * unit)
            k[PadKey.MENU] = p(c.axis, bottom - 32 * unit)
            k[PadKey.SELECT] = p(c.axis - 80 * unit, bottom - 32 * unit)
            k[PadKey.START] = p(c.axis + 80 * unit, bottom - 32 * unit)
            k[PadKey.A] = p(x + 33 * unit, y + 18 * unit)
            k[PadKey.B] = p(x - 33 * unit, y + 35 * unit)
            ta = p(x + 33 * unit, y - 40 * unit, .8f)
            tb = p(x - 33 * unit, y - 23 * unit, .8f)
        }
        val turbo = listOf(
            CustomKey("fc-ta", CustomKind.TURBO, xyz.goosegba.arc.engine.api.Buttons.A, "A+", ta),
            CustomKey("fc-tb", CustomKind.TURBO, xyz.goosegba.arc.engine.api.Buttons.B, "B+", tb),
        )
        return PadLayout(k, custom = turbo, cross = true, screen = NormScreen(c.axis / c.w, sy / c.h, sw / c.w))
    }

    // ---- GB / GBC / GBA landscape ----------------------------------------------------------------------------------
    private fun machine(family: LayoutFamily, base: PadLayout, c: LayoutCanvas): PadLayout {
        val dp = c.dp
        val platform = if (family == LayoutFamily.GB) Platform.GB else Platform.GBA
        val full = machineGeometry(c.w, c.h, dp, platform, true).screen
        val (dpadW, _) = PadSizes.of(PadKey.DPAD, true)
        // D-134 D02: share the space lost to the cutout between both columns. Keep full-size
        // shoulders and dial (130dp), and reserve at least 80% of the 164dp D-pad.
        val safeW = c.w - c.safeLeft - c.safeRight
        val safeH = c.h - c.safeTop - c.safeBottom
        val minColumn = dpadW * MIN_DPAD * dp
        val minEdge = 4f * dp
        val width = minOf(full.width, safeW - 2 * (minColumn + GAP * dp + minEdge),
            (safeH - 44f * dp) * screenAspect(platform))
        if (width < 48f * dp) return base
        val screen = if (c.safeLeft == c.safeRight && c.safeTop == 0f && c.safeBottom == 0f && width == full.width) null
            else NormScreen(c.axis / c.w, (c.safeTop + safeH / 2f - 8f * dp) / c.h, width / c.w)
        val glass = machineGeometry(c.w, c.h, dp, platform, true, screen = screen).screen
        val leftCol = glass.left - GAP * dp
        val rightCol = glass.right + GAP * dp
        val margin = ((safeW - width) / 2f - GAP * dp - minColumn).coerceIn(minEdge, EDGE * dp)
        val edgeL = c.safeLeft + margin; val edgeR = c.w - c.safeRight - margin
        // Short multi-window views: reserve room for the full right stack (R, dial, menu,
        // staggered A/B and START) with gaps. Use the same factor on both sides.
        val scale = ((safeH / dp - 2 * EDGE - 3 * GAP) / 310f).coerceIn(PadLayout.MIN_SCALE, 1f)
        val dpadScale = ((leftCol - edgeL) / (dpadW * dp)).coerceIn(MIN_DPAD, 1f) * scale
        val k = LinkedHashMap(base.keys)
        val (lw0, lh0) = PadSizes.of(PadKey.L, true)
        val (sw0, sh0) = PadSizes.of(PadKey.SELECT, true)
        val (ab0, _) = PadSizes.of(PadKey.A, true)
        val (ffW0, ffH0) = PadSizes.of(PadKey.FF, true)
        val (mw0, _) = PadSizes.of(PadKey.MENU, true)
        val (rw0, _) = PadSizes.of(PadKey.REWIND, true)
        val top = c.safeTop + EDGE * dp
        val bottom = c.h - c.safeBottom - EDGE * dp
        // left column: L at the top, SELECT at the bottom, the D-pad between them (low, under the left thumb)
        val leftShoulderBottom = if (family == LayoutFamily.GBA) top + lh0 * scale * dp else top
        run {
            val lw = lw0 * scale; val lh = lh0 * scale; val sw = sw0 * scale; val sh = sh0 * scale
            val shoulderY = top + lh * dp / 2f
            val leftMid = (edgeL + leftCol) / 2f
            val selY = bottom - sh * dp / 2f
            val dD = dpadW * dp * dpadScale
            val dpadLo = selY - sh * dp / 2f - GAP * dp - dD / 2f
            val dpadHi = shoulderY + lh * dp / 2f + GAP * dp + dD / 2f
            val dpadY = if (dpadLo >= dpadHi) dpadLo else (dpadLo + dpadHi) / 2f
            val dpadX = max(edgeL + dD / 2f, min(leftMid, leftCol - dD / 2f))
            k[PadKey.DPAD] = place(dpadX, dpadY, c, dpadScale)
            k[PadKey.SELECT] = place(clampX(leftMid, sw * dp, edgeL, leftCol, c.w), selY, c, scale)
            if (family == LayoutFamily.GBA) k[PadKey.L] = place(clampX(edgeL + lw * dp / 2f, lw * dp, edgeL, leftCol, c.w), shoulderY, c, scale)
        }
        // right column: START at the bottom, B and A above it (A higher, at the edge), the dial under R and ☰ between
        val lw = lw0 * scale; val lh = lh0 * scale; val sw = sw0 * scale; val sh = sh0 * scale
        val ab = ab0 * scale; val ffW = ffW0 * scale; val ffH = ffH0 * scale; val mw = mw0 * scale
        val shoulderY = top + lh * dp / 2f
        val selY = bottom - sh * dp / 2f
        if (family == LayoutFamily.GBA) k[PadKey.R] = place(clampX(edgeR - lw * dp / 2f, lw * dp, rightCol, edgeR, c.w), shoulderY, c, scale)
        val rightMid = (rightCol + edgeR) / 2f
        k[PadKey.START] = place(clampX(rightMid, sw * dp, rightCol, edgeR, c.w), selY, c, scale)
        val aX = edgeR - ab * dp / 2f
        // B as far left as the column allows (≤ 105 dp from A), never closer to A than the keys' size plus a gap: in a
        // narrow column B goes lower instead (dy up to 64 dp)
        val reach = (ab + GAP) * dp
        val avail = aX - (rightCol + ab * dp / 2f)
        val dy = if (avail >= kotlin.math.sqrt(reach * reach - 1600f * dp * dp)) 40f * dp
            else kotlin.math.sqrt(max(0f, reach * reach - max(0f, avail) * max(0f, avail))).coerceIn(40f * dp, 64f * dp)
        val minDx = kotlin.math.sqrt(max(0f, reach * reach - dy * dy))
        val dx = max(minDx, min(avail, 105f * dp))
        val bY = selY - sh * dp / 2f - GAP * dp - ab * dp / 2f
        k[PadKey.B] = place(aX - dx, bY, c, scale)
        k[PadKey.A] = place(aX, bY - dy, c, scale)
        val shoulderBottom = if (family == LayoutFamily.GBA) shoulderY + lh * dp / 2f else top
        if (edgeR - rightCol >= ffW * dp) {
            val ffY = shoulderBottom + GAP * dp + ffH * dp / 2f
            k[PadKey.FF] = place(clampX(rightMid, ffW * dp, rightCol, edgeR, c.w), ffY, c, scale)
            // the rewind key sits in the left column at the dial's height, measured from the left column's own shoulder
            val rw = rw0 * scale
            val rwY = leftShoulderBottom + GAP * dp + ffH0 * scale * dp / 2f
            if (edgeL < leftCol - rw * dp) k[PadKey.REWIND] = place(edgeL + rw * dp / 2f, rwY, c, scale)
            val aTop = bY - dy - ab * dp / 2f
            k[PadKey.MENU] = place(edgeR - mw * dp / 2f, (ffY + ffH * dp / 2f + aTop) / 2f, c, scale)
        } else {
            k[PadKey.MENU] = place(edgeR - mw * dp / 2f, (shoulderBottom + bY - dy - ab * dp / 2f) / 2f, c, scale)
        }
        return base.copy(keys = k, screen = screen)
    }

    /** [x] kept inside the column lo..hi; a key wider than its column keeps to the screen edge (and may touch the picture). */
    private fun clampX(x: Float, width: Float, lo: Float, hi: Float, viewW: Float): Float =
        if (hi - lo >= width) x.coerceIn(lo + width / 2f, hi - width / 2f)
        else if (lo + hi < viewW) lo + width / 2f else hi - width / 2f

    // ---- NDS landscape ---------------------------------------------------------------------------------------------
    private fun nds(base: PadLayout, c: LayoutCanvas, screens: List<ScreenRect>, touch: ScreenRect?): PadLayout {
        val dp = c.dp
        val k = LinkedHashMap(base.keys)
        val edgeL = c.safeLeft + EDGE * dp; val edgeR = c.w - c.safeRight - EDGE * dp
        val bottom = c.h - c.safeBottom - EDGE * dp
        val (dpadW, _) = PadSizes.of(PadKey.DPAD, true)
        val (ab, _) = PadSizes.of(PadKey.A, true)
        val (lw, lh) = PadSizes.of(PadKey.L, true)
        val d = FACE_D * dp
        val dpad = (dpadW * dp)
        // A split window can be shorter than the D-pad itself. Fit the existing
        // edge controls as a group before trying to clamp full-size key centres.
        val safeW = c.w - c.safeLeft - c.safeRight
        val safeH = c.h - c.safeTop - c.safeBottom
        if (safeW <= 0f || safeH <= 0f) return base
        if (min(safeW, safeH) <= dpad) return ndsEdgeKeys(c, safeW, safeH)
        // D-pad bottom-left; diamond bottom-right (A at the edge, B at the bottom): every key fully on screen
        val dpadX = edgeL + dpad / 2f; val dpadY = bottom - dpad / 2f
        k[PadKey.DPAD] = place(dpadX, dpadY, c)
        val fx = edgeR - ab * dp / 2f - d; val fy = bottom - ab * dp / 2f - d
        k[PadKey.A] = place(fx + d, fy, c); k[PadKey.B] = place(fx, fy + d, c)
        k[PadKey.X] = place(fx, fy - d, c); k[PadKey.Y] = place(fx - d, fy, c)
        // L / R over the side columns, clear of the D-pad and the diamond below them
        val lY = min(base.keys[PadKey.L]!!.cy * c.h, dpadY - dpad / 2f - GAP * dp - lh * dp / 2f)
        val rY = min(base.keys[PadKey.R]!!.cy * c.h, fy - d - ab * dp / 2f - GAP * dp - lh * dp / 2f)
        k[PadKey.L] = place(edgeL + lw * dp / 2f, lY, c)
        k[PadKey.R] = place(edgeR - lw * dp / 2f, rY, c)
        // the small keys: in the free band under the screens, else in the free columns beside them
        val small = listOf(PadKey.SELECT, PadKey.REWIND, PadKey.FF, PadKey.SWAP, PadKey.MENU, PadKey.START)
        val sizes = small.associateWith { PadSizes.of(it, true).let { (w, h) -> w * dp to h * dp } }
        val g = GAP * dp
        val rowLo = dpadX + dpad / 2f + g; val rowHi = fx - d - ab * dp / 2f - g
        val screensBottom = screens.maxOfOrNull { it.bottom } ?: 0f
        val rowTop = screensBottom + g
        val rowH = sizes.values.maxOf { it.second }
        fun rowW(gap: Float) = sizes.values.sumOf { it.first.toDouble() }.toFloat() + gap * (small.size - 1)
        // a tight band (20:9 at a large display size) closes the gaps between the small keys to half
        val gap = if (rowHi - rowLo >= rowW(g)) g else g / 2f
        // still too narrow (e.g. 20:9 at a large display size): the small keys shrink together, down to MIN_SMALL
        val sumW = sizes.values.sumOf { it.first.toDouble() }.toFloat()
        val sc = ((rowHi - rowLo - gap * (small.size - 1)) / sumW).coerceAtMost(1f)
        if (bottom - rowTop >= rowH * sc && sc >= MIN_SMALL) {
            // spread evenly across the band, centred vertically in it
            val free = (rowHi - rowLo - sumW * sc - gap * (small.size - 1)) / (small.size + 1)
            val y = (rowTop + bottom) / 2f
            var x = rowLo + free
            for (key in small) { val w = sizes.getValue(key).first * sc; k[key] = place(x + w / 2f, y, c, scale = sc); x += w + gap + free }
            return base.copy(keys = k)
        }
        // columns beside the screens (stacked / centred screens): L / R go to the top corners; left gets SELECT and the
        // rewind key, right START, ☰, ⇅ and the dial, packed in rows between the shoulder key and the D-pad / diamond
        val left = screens.minOfOrNull { it.left } ?: 0f
        val right = screens.maxOfOrNull { it.right } ?: c.w
        val leftCol = edgeL to left - g
        val rightCol = right + g to edgeR
        val topY = c.safeTop + EDGE * dp + lh * dp / 2f
        val lFits = leftCol.second - leftCol.first >= lw * dp; val rFits = rightCol.second - rightCol.first >= lw * dp
        val placedLeft = packRows(listOf(PadKey.SELECT, PadKey.REWIND), sizes, leftCol, topY + lh * dp / 2f + g, dpadY - dpad / 2f - g, c)
        val placedRight = packRows(listOf(PadKey.START, PadKey.MENU, PadKey.SWAP, PadKey.FF), sizes, rightCol, topY + lh * dp / 2f + g, fy - d - ab * dp / 2f - g, c)
        if (lFits && rFits && placedLeft != null && placedRight != null) {
            k[PadKey.L] = place(edgeL + lw * dp / 2f, topY, c); k[PadKey.R] = place(edgeR - lw * dp / 2f, topY, c)
            k.putAll(placedLeft); k.putAll(placedRight)
        }
        // screens side by side filling the view (no band, no columns): the small keys go in rows at the bottom of the
        // screen that does not take touch, between the D-pad / diamond and the touch screen
        // Two custom LCDs can overlap exactly, including after integer fitting.
        // They occupy one area, so there is no non-touch side for extra keys.
        val other = if (screens.size == 2) screens.firstOrNull { it != touch } else null
        if (touch != null && other != null) {
            val col = if (touch.left >= other.left) (dpadX + dpad / 2f + g) to (touch.left - g) else (touch.right + g) to (fx - d - ab * dp / 2f - g)
            val order = listOf(PadKey.SELECT, PadKey.REWIND, PadKey.FF, PadKey.SWAP, PadKey.MENU, PadKey.START)
            val top = maxOf(c.safeTop + EDGE * dp, bottom - 200f * dp)
            val rows = packRows(order, sizes, col, top, bottom, c)
            if (rows != null) { k.putAll(rows); return base.copy(keys = k) }
            // A short side-by-side window has no column wide enough for the dial. Put it
            // below the screens, and stack the remaining keys on the non-touch side.
            if (other.right <= touch.left || touch.right <= other.left) {
                val scale = MIN_SMALL
                val compact = sizes.mapValues { (_, size) -> size.first * scale to size.second * scale }
                val (dialW, dialH) = compact.getValue(PadKey.FF)
                // Keep the stack clear of both the diamond and an asymmetric display cutout.
                val margin = g / 2f
                val large = MIN_DPAD
                val lo = edgeL + max(lw * dp, dpad * large) + margin
                val hi = edgeR - max(lw * dp, (2 * d + ab * dp) * large) - margin
                val side = if (touch.left >= other.left) lo to (touch.left - margin) else (touch.right + margin) to hi
                val stack = packRows(small - PadKey.FF, compact, side, c.safeTop + EDGE * dp, bottom - dialH - g, c)
                if (stack != null && hi - lo >= dialW && bottom - dialH >= rowTop && min(lY, rY) >= topY) {
                    for (key in listOf(PadKey.DPAD, PadKey.A, PadKey.B, PadKey.X, PadKey.Y)) {
                        val p = k.getValue(key)
                        val edge = if (key == PadKey.DPAD) edgeL else edgeR
                        k[key] = place(edge + (p.cx * c.w - edge) * large, bottom + (p.cy * c.h - bottom) * large, c, large)
                    }
                    for ((key, p) in stack) k[key] = p.copy(scale = scale)
                    k[PadKey.FF] = place((lo + hi) / 2f, bottom - dialH / 2f, c, scale)
                    return base.copy(keys = k)
                }
            }
        }
        // otherwise the small keys keep their stored places (above the diamond / under the dial), as before D-133,
        // pulled back inside the view where a stored place would leave a key partly off screen (16:9)
        for ((key, p) in k.entries.toList()) {
            val (kw, kh) = PadSizes.of(key, true).let { if (p.vertical) it.second to it.first else it }
            val hw = kw * dp * p.scale / 2f; val hh = kh * dp * p.scale / 2f
            val x = (p.cx * c.w).coerceIn(c.safeLeft + hw, c.w - c.safeRight - hw)
            val y = (p.cy * c.h).coerceIn(c.safeTop + hh, c.h - c.safeBottom - hh)
            k[key] = p.copy(cx = x / c.w, cy = y / c.h)
        }
        return base.copy(keys = k)
    }

    private fun rect(cx: Float, cy: Float, w: Float, h: Float) = Rect(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)

    /**
     * [items] in rows (as many side by side as the column [col] is wide), the rows spread between [top] and [bottom];
     * null when they do not fit.
     */
    private fun packRows(items: List<PadKey>, sizes: Map<PadKey, Pair<Float, Float>>, col: Pair<Float, Float>, top: Float, bottom: Float, c: LayoutCanvas): Map<PadKey, Placement>? {
        val g = GAP * c.dp
        val width = col.second - col.first
        if (items.any { sizes.getValue(it).first > width }) return null
        val rows = ArrayList<MutableList<PadKey>>()
        for (key in items) {
            val row = rows.lastOrNull()
            val used = row?.sumOf { sizes.getValue(it).first.toDouble() + g }?.toFloat() ?: Float.MAX_VALUE
            if (row != null && used + sizes.getValue(key).first <= width) row += key else rows += mutableListOf(key)
        }
        val heights = rows.map { r -> r.maxOf { sizes.getValue(it).second } }
        val total = heights.sum() + g * (rows.size - 1)
        if (bottom - top < total) return null
        val free = (bottom - top - total) / (rows.size + 1)
        var y = top + free
        val out = LinkedHashMap<PadKey, Placement>()
        for ((i, r) in rows.withIndex()) {
            val rw = r.sumOf { sizes.getValue(it).first.toDouble() }.toFloat() + g * (r.size - 1)
            var x = (col.first + col.second - rw) / 2f
            for (key in r) { val (w, _) = sizes.getValue(key); out[key] = place(x + w / 2f, y + heights[i] / 2f, c); x += w + g }
            y += heights[i] + g + free
        }
        return out
    }
}

/** D-133: the key layout the game screen draws right now (fitted default, saved layout or preset), for instrumented tests. */
object PadTestHook {
    @Volatile var shown: PadLayout? = null
    /** The standard layout the key editor started from (family, landscape, layout): the fitted default when nothing is saved. */
    @Volatile var editorStd: Triple<LayoutFamily, Boolean, PadLayout>? = null
}
