// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/*
 * Phase 7 / E7 (X-TOOL-02, D-122): the screen-area picker's arithmetic, kept free of Android so it is tested on the JVM
 * (AssistRegionTest). A selection is always in the raw frame's pixels ([GameRuntime.copyFrame], never the filtered
 * picture). NDS frames are the two 256 × 192 screens stacked (top screen first), as DualScreenView draws them.
 */

/** A pixel rectangle; [right] and [bottom] are exclusive. */
data class PxRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    fun contains(p: PxPoint) = p.x in left until right && p.y in top until bottom
}

data class PxPoint(val x: Int, val y: Int)

/** A rectangle on the page, in view pixels (for drawing the selection box). */
data class ViewRect(val left: Float, val top: Float, val right: Float, val bottom: Float)

/** Which part of the frame the picker shows. Single-screen frames only use [WHOLE] (for NDS it reads "两屏"). */
enum class AssistView { TOP, BOTTOM, WHOLE }

object AssistRegion {
    /** The choices offered: NDS (two screens) can pick one screen or both; other systems show the whole picture. */
    fun views(dual: Boolean): List<AssistView> = if (dual) listOf(AssistView.TOP, AssistView.BOTTOM, AssistView.WHOLE) else listOf(AssistView.WHOLE)

    /** The part of a [frameW] × [frameH] frame that [view] shows. For a dual frame each screen is half the height. */
    fun viewRect(frameW: Int, frameH: Int, dual: Boolean, view: AssistView): PxRect {
        val w = max(frameW, 1); val h = max(frameH, 1)
        if (!dual || view == AssistView.WHOLE || h < 2) return PxRect(0, 0, w, h)
        val half = h / 2
        return if (view == AssistView.TOP) PxRect(0, 0, w, half) else PxRect(0, half, w, half * 2)
    }

    /** [r] ordered (left ≤ right), inside [bounds] and at least 1 × 1 pixel. */
    fun clamp(r: PxRect, bounds: PxRect): PxRect {
        val l = min(r.left, r.right).coerceIn(bounds.left, bounds.right - 1)
        val t = min(r.top, r.bottom).coerceIn(bounds.top, bounds.bottom - 1)
        val rr = max(r.left, r.right).coerceIn(l + 1, bounds.right)
        val b = max(r.top, r.bottom).coerceIn(t + 1, bounds.bottom)
        return PxRect(l, t, rr, b)
    }

    /** A view point ([x], [y] in a [viewW] × [viewH] picture showing [view]) as a frame pixel inside [view]. */
    fun toFrame(x: Float, y: Float, viewW: Float, viewH: Float, view: PxRect): PxPoint {
        if (viewW <= 0f || viewH <= 0f) return PxPoint(view.left, view.top)
        val fx = view.left + floor(x / viewW * view.width).toInt()
        val fy = view.top + floor(y / viewH * view.height).toInt()
        return PxPoint(fx.coerceIn(view.left, view.right - 1), fy.coerceIn(view.top, view.bottom - 1))
    }

    /** Where frame rectangle [r] is drawn in a [viewW] × [viewH] picture showing [view] (the part outside is cut off). */
    fun toView(r: PxRect, viewW: Float, viewH: Float, view: PxRect): ViewRect {
        val c = clamp(r, view)
        val sx = viewW / view.width; val sy = viewH / view.height
        return ViewRect((c.left - view.left) * sx, (c.top - view.top) * sy, (c.right - view.left) * sx, (c.bottom - view.top) * sy)
    }

    /** The selection spanned by two frame pixels (both included), inside [view]. */
    fun fromCorners(a: PxPoint, b: PxPoint, view: PxRect): PxRect =
        clamp(PxRect(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x) + 1, max(a.y, b.y) + 1), view)

    /** [r] moved by ([dx], [dy]) frame pixels, keeping its size and staying inside [view]. */
    fun move(r: PxRect, dx: Int, dy: Int, view: PxRect): PxRect {
        val c = clamp(r, view)
        val l = (c.left + dx).coerceIn(view.left, view.right - c.width)
        val t = (c.top + dy).coerceIn(view.top, view.bottom - c.height)
        return PxRect(l, t, l + c.width, t + c.height)
    }

    /** A drag that starts inside the current selection moves it; elsewhere (or when the box is the whole view) it draws a new one. */
    fun dragMoves(sel: PxRect, start: PxPoint, view: PxRect): Boolean = sel != view && sel.contains(start)

    /** The pixels of [r] (clamped to the frame) copied out of a [frameW]-wide ARGB frame, row by row. */
    fun crop(argb: IntArray, frameW: Int, frameH: Int, r: PxRect): IntArray {
        val c = clamp(r, PxRect(0, 0, frameW, frameH))
        val out = IntArray(c.width * c.height)
        for (y in 0 until c.height) System.arraycopy(argb, (c.top + y) * frameW + c.left, out, y * c.width, c.width)
        return out
    }
}
