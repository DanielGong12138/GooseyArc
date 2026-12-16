// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A DS digitizer has one tip. Pad buttons keep their own pointer owners.
 * A geometry change cancels the old stroke; a second finger cannot take it over. */
internal class NdsContact {
    private var owner: Long? = null
    private var target: ScreenRect? = null
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false
    fun clear() { owner = null; target = null }

    fun accept(id: Long, phase: Int, x: Float, y: Float, config: NdsConfig,
               rects: Map<NdsScreen, ScreenRect?>, edge: Boolean, touchSlop: Float = 0f): Int {
        val rect = rects[NdsScreen.BOTTOM]
        if (phase == 0) {
            if (owner != null || rect == null || rect.width <= 0 || rect.height <= 0 ||
                !x.isFinite() || !y.isFinite() ||
                NdsScreens.screenAt(config, rects, x, y) != NdsScreen.BOTTOM) return IGNORE
            owner = id
            target = rect
            dragging = false
            lastX = x
            lastY = y
            return DRAW
        }
        if (owner != id) return IGNORE
        if (phase == 3 || rect == null || target != rect || !x.isFinite() || !y.isFinite()) {
            clear()
            return CANCEL
        }
        // Only MOVE may track the edge. Never write behind a visible floating top LCD.
        val covered = config.kind == NdsLayoutKind.PIP && NdsScreens.pipSub(config) == NdsScreen.TOP &&
            rects[NdsScreen.TOP]?.contains(x.coerceIn(rect.left, rect.right), y.coerceIn(rect.top, rect.bottom)) == true
        if (covered || (phase == 2 || !edge) && !rect.contains(x, y)) {
            clear()
            return END
        }
        val dx = x - lastX
        val dy = y - lastY
        val moved = when {
            dragging || touchSlop == 0f -> dx != 0f || dy != 0f
            dx * dx + dy * dy > touchSlop * touchSlop -> true
            else -> {
                // Measure in native pixels even on a stretched LCD. Accept the first
                // diagonal step (1, 1), but allow a little more drift on finger lift.
                val nativeX = dx * NdsScreens.NATIVE_W / rect.width
                val nativeY = dy * NdsScreens.NATIVE_H / rect.height
                val limit = if (phase == 2) 2f else 1.25f
                nativeX * nativeX + nativeY * nativeY > limit * limit
            }
        }
        if (phase == 2) {
            clear()
            return if (moved) END_AT_POINT else END
        }
        if (!moved) return IGNORE
        dragging = true
        lastX = x
        lastY = y
        return DRAW
    }

    companion object {
        const val IGNORE = 0
        const val DRAW = 1
        const val END = 2
        const val CANCEL = 3
        const val END_AT_POINT = 4
    }
}

/** Capture edges between UI events and emulated frames. Preserve the initial
 * press and an intervening lift. Retain only the newest position during a drag,
 * so a 240 Hz input stream never drains as seconds of delayed input at 0.1x. */
internal class NdsPen {
    data class Sample(val x: Int, val y: Int, val down: Boolean)
    data class Tip(val x: Float, val y: Float)
    private val contact = NdsContact()
    private val indicator = MutableStateFlow<Tip?>(null)
    val tip = indicator.asStateFlow()

    // Ownership, the indicator and the core queue must change as a unit. A jump
    // between accept() and point() would otherwise revive a pre-load stroke.
    @Synchronized fun dispatch(id: Long, phase: Int, x: Float, y: Float, config: NdsConfig,
                               rects: Map<NdsScreen, ScreenRect?>, edge: Boolean, slop: Float) {
        when (val action = contact.accept(id, phase, x, y, config, rects, edge, slop)) {
            NdsContact.DRAW, NdsContact.END_AT_POINT -> {
                val b = rects[NdsScreen.BOTTOM] ?: return cancel()
                val (cx, cy) = NdsScreens.toCore(x, y, b)
                if (action == NdsContact.DRAW) {
                    point(cx, cy, true)
                    indicator.value = Tip(x.coerceIn(b.left, b.right), y.coerceIn(b.top, b.bottom))
                } else finish(cx, cy)
            }
            NdsContact.END -> lift()
            NdsContact.CANCEL -> cancel()
        }
    }

    private val up = Sample(0, 0, false)
    private val edges = ArrayDeque<Sample>(6)
    private var latest = up
    // Only a press already observed by the guest needs a matching release.
    // A restored game can remember a press even if the host was idle.
    private var needsLift = false
    // Already sampled or queued for this stroke. Preserve a final drag point
    // if DOWN, MOVE and UP all arrive before the next slow guest frame.
    private var represented = up
    @Volatile var down = false
        private set

    private fun position(x: Int, y: Int) = Sample(x.coerceIn(0,255), y.coerceIn(0,191), true)

    @Synchronized fun point(x: Int, y: Int, pressed: Boolean) {
        if (!pressed) return lift()
        val next = position(x, y)
        if (!down) {
            // Two quick taps can straddle a slow frame. Never queue an unbounded macro.
            if (edges.size >= 4) {
                edges.clear()
                edges.addLast(up)
            }
            edges.addLast(next)
            represented = next
            down = true
        }
        latest = next
    }

    /** ACTION_UP may be the only event carrying the final position. A cancellation wins. */
    @Synchronized fun finish(x: Int, y: Int) {
        if (!down) return
        latest = position(x, y)
        lift()
    }

    private fun lift() {
        indicator.value = null
        if (!down) return
        if (latest != represented) edges.addLast(latest)
        edges.addLast(up)
        down = false
        latest = up
    }

    @Synchronized fun sample(): Sample {
        val next = edges.removeFirstOrNull() ?: latest.also { represented = it }
        needsLift = next.down
        return next
    }

    /** A step-mode change drops old taps. Keep the current physical contact
     * and, only between distinct strokes, an outstanding release. */
    @Synchronized fun changeFrameMode() {
        if (edges.isEmpty()) return
        val separate = needsLift && up in edges
        edges.clear()
        if (separate) edges.addLast(up)
        if (down) edges.addLast(latest)
        represented = latest
    }

    @Synchronized fun cancel(afterRestore: Boolean = false) {
        contact.clear()
        indicator.value = null
        edges.clear()
        // Consecutive cancellations before the next emulated frame must
        // neither erase the release nor delay a new stroke by multiple frames.
        if (afterRestore) needsLift = true
        if (needsLift) edges.addLast(up)
        down = false
        latest = up
        represented = up
    }
}
