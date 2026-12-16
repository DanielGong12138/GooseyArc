// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D-133 §七.2: the lower-screen stylus in every arrangement — each layout, swapped or not, landscape and portrait,
 * adjusted (moved / resized) screens, every picture scaling (integer scaling refits the screen) and a display cutout:
 * the lower screen's corners give 0,0 and 255,191, its centre 128,96, a point on the top screen never becomes a stylus,
 * and a point outside both screens is never the lower screen.
 */
class NdsTouchMappingTest {
    private val views = listOf(
        Triple(2688f, 1216f, 2.8125f), Triple(1216f, 2688f, 2.8125f), Triple(2400f, 1080f, 2.625f), Triple(1080f, 2400f, 2.625f),
        Triple(1920f, 1200f, 2f), Triple(1200f, 1920f, 2f),
    )

    @Test fun lowerScreenCornersAreReachableInsideTheWindowAfterSwapping() {
        // Testing toCore(rect.right, rect.bottom) alone passes even for off-window coordinates.
        val windows = listOf(1280f to 960f, 1920f to 1200f, 1080f to 1100f, 2400f to 1080f)
        for ((w, h) in windows) for (left in listOf(0f, 90f)) for (right in listOf(0f, 90f)) {
            val land = w > h
            val top = if (land) 0f else 86f
            val bottom = if (land) 0f else 36f
            for (kind in listOf(NdsLayoutKind.BIG_SMALL, NdsLayoutKind.SINGLE, NdsLayoutKind.PIP)) {
                for (swapped in listOf(true, false)) for (mode in ScaleMode.entries) {
                    val c = NdsConfig(kind, swapped)
                    val raw = NdsScreens.rects(c, w, h, 2f, land, top, bottom, left, right)
                    val rects = DisplayFit.ndsRects(raw, mode)
                    val lcd = rects[NdsScreen.BOTTOM] ?: continue
                    val what = "$kind swapped=$swapped $mode ${w}x$h [$left,$right] $lcd"
                    if (kind == NdsLayoutKind.BIG_SMALL) {
                        val other = rects.getValue(NdsScreen.TOP)!!
                        assertTrue(what, if (land) lcd.right <= other.left || other.right <= lcd.left
                            else lcd.bottom <= other.top || other.bottom <= lcd.top)
                    }
                    // Hit actual pixel centres, skipping only the part deliberately covered by the top PIP.
                    for (x in listOf(0, 255)) for (y in listOf(0, 191)) {
                        val px = lcd.left + (x + .5f) * lcd.width / 256f
                        val py = lcd.top + (y + .5f) * lcd.height / 192f
                        assertTrue(what, px >= left && px < w - right && py >= top && py < h - bottom)
                        if (kind == NdsLayoutKind.PIP && swapped && rects[NdsScreen.TOP]?.contains(px, py) == true) continue
                        val pen = NdsPen()
                        pen.dispatch(0, 0, px, py, c, rects, true, 0f)
                        assertEquals(what, NdsPen.Sample(x, y, true), pen.sample())
                        pen.dispatch(0, 2, px, py, c, rects, true, 0f)
                        assertTrue(what, !pen.sample().down)
                    }
                }
            }
        }
    }

    @Test fun resizingFullscreenPipCannotInvertTheVerticalClamp() {
        val c = NdsConfig(NdsLayoutKind.PIP, swapped = true,
            custom = mapOf(NdsScreen.TOP to NormScreen(.5f, .7f, 1f)))
        for ((w, h) in listOf(2400f to 960f, 2688f to 1048f, 2560f to 1000f)) {
            val b = NdsScreens.rects(c, w, h, 2f, true).getValue(NdsScreen.BOTTOM)!!
            assertEquals(0f, b.top, .001f)
            assertEquals(h, b.bottom, .001f)
        }
    }

    private fun all(): List<Pair<String, Map<NdsScreen, ScreenRect?>>> {
        val out = ArrayList<Pair<String, Map<NdsScreen, ScreenRect?>>>()
        for ((w, h, d) in views) {
            val land = w > h
            for (kind in NdsLayoutKind.entries) {
                if (kind == NdsLayoutKind.PORTRAIT_CLASSIC_EQUAL) continue // retired, opens as D (D-073)
                if (land && NdsPortraitPresets.isPreset(kind)) continue
                for (swapped in listOf(false, true)) for (cut in listOf(0f, 90f)) {
                    val c = NdsConfig(kind, swapped)
                    val base = NdsScreens.rects(c, w, h, d, land, cutTop = if (land) 0f else cut, cutLeft = if (land) cut else 0f)
                    for (mode in ScaleMode.entries) out += "$kind sw=$swapped ${w.toInt()}x${h.toInt()} cut=$cut $mode" to DisplayFit.ndsRects(base, mode)
                    // an adjusted lower screen (moved and resized by the player)
                    val moved = c.copy(custom = mapOf(NdsScreens.slotOf(c, NdsScreen.BOTTOM) to NormScreen(0.3f, 0.6f, 0.4f)))
                    out += "$kind sw=$swapped adjusted ${w.toInt()}x${h.toInt()}" to NdsScreens.rects(moved, w, h, d, land)
                }
            }
        }
        return out
    }

    @Test fun lowerScreenMapsTo256x192InEveryArrangement() {
        for ((what, rects) in all()) {
            val b = rects[NdsScreen.BOTTOM] ?: continue // single screen showing the top screen: no stylus
            assertEquals(what, 0 to 0, NdsScreens.toCore(b.left, b.top, b))
            assertEquals(what, 255 to 191, NdsScreens.toCore(b.right, b.bottom, b))
            // the centre: 128, 96 (± 1 — a screen of odd pixel size has its centre on a cell edge)
            val (mx, my) = NdsScreens.toCore(b.cx, b.cy, b)
            assertTrue("$what centre $mx,$my", mx in 127..128 && my in 95..96)
            // a quarter in: 64, 48 (± 1 for float rounding at the cell edge)
            val (qx, qy) = NdsScreens.toCore(b.left + b.width / 4f + 0.01f, b.top + b.height / 4f + 0.01f, b)
            assertTrue("$what quarter $qx,$qy", qx in 63..64 && qy in 47..48)
            // every result stays in range
            for (fx in listOf(-0.5f, 0f, 0.37f, 1f, 1.5f)) for (fy in listOf(-0.5f, 0f, 0.61f, 1f, 1.5f)) {
                val (x, y) = NdsScreens.toCore(b.left + b.width * fx, b.top + b.height * fy, b)
                assertTrue("$what out of range $x,$y", x in 0..255 && y in 0..191)
            }
        }
    }

    @Test fun topScreenAndOutsideNeverBecomeTheStylus() {
        for ((what, rects) in all()) {
            val kind = NdsLayoutKind.valueOf(what.substringBefore(' '))
            val c = NdsConfig(kind, what.contains("sw=true"))
            val t = rects[NdsScreen.TOP]
            val b = rects[NdsScreen.BOTTOM]
            // the middle of the top screen, where the lower screen does not cover it
            if (t != null && (b == null || !b.contains(t.cx, t.cy)) && kind != NdsLayoutKind.PIP)
                assertNotEquals(what, NdsScreen.BOTTOM, NdsScreens.screenAt(c, rects, t.cx, t.cy))
            // a point outside every visible screen
            val outside = listOf(-5f to -5f, 1e6f to 1e6f)
            for ((x, y) in outside) assertEquals(what, null, NdsScreens.screenAt(c, rects, x, y))
            if (b != null) {
                // the lower screen's own centre resolves to it unless a floating top screen (PIP swapped) lies over it
                val shown = NdsScreens.screenAt(c, rects, b.cx, b.cy)
                if (!(kind == NdsLayoutKind.PIP && t != null && t.contains(b.cx, b.cy) && NdsScreens.drawOrder(c).last() == NdsScreen.TOP))
                    assertEquals(what, NdsScreen.BOTTOM, shown)
            }
        }
    }

    @Test fun swapMovesTheTouchScreenWithTheLowerScreen() {
        // side by side, landscape: not swapped the lower (touch) screen is on the right, swapped on the left
        val (w, h, d) = Triple(2688f, 1216f, 2.8125f)
        val a = NdsScreens.rects(NdsConfig(NdsLayoutKind.SIDE_BY_SIDE, false), w, h, d, true)
        val s = NdsScreens.rects(NdsConfig(NdsLayoutKind.SIDE_BY_SIDE, true), w, h, d, true)
        assertTrue(a[NdsScreen.BOTTOM]!!.left > a[NdsScreen.TOP]!!.left)
        assertTrue(s[NdsScreen.BOTTOM]!!.left < s[NdsScreen.TOP]!!.left)
        // the same physical point maps to the lower screen's own coordinates in both
        val sb = s[NdsScreen.BOTTOM]!!
        assertEquals(128 to 96, NdsScreens.toCore(sb.cx, sb.cy, sb))
    }
}
