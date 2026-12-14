// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** E3-A (X-PLAY-01): quick-menu rules without Android: count rule, ring layout, relative slide selection, menu key. */
class QuickMenuLogicTest {

    // ---- count rule: N places = N − 1 own functions + the fixed full menu ----
    @Test fun q1_countIncludesTheFullMenuAndNeverExceedsIt() {
        for (n in 5..8) {
            val c = QuickMenuConfig(count = n)
            val shown = c.shown { true }
            assertEquals("count $n", n, shown.size)
            assertEquals(QuickAction.FULL_MENU, shown.last())
            assertEquals(1, shown.count { it == QuickAction.FULL_MENU })
            assertEquals(shown.size, shown.distinct().size)
        }
    }

    @Test fun q2_lowerCountKeepsTheConfigurationAndUnavailableItemsAreSkipped() {
        val c = QuickMenuConfig(count = 8)
        val five = c.copy(count = 5)
        assertEquals("nothing deleted when the count goes down", c.items, five.items)
        assertEquals(listOf(QuickAction.QUICK_SAVE, QuickAction.QUICK_LOAD, QuickAction.SCREENSHOT, QuickAction.REWIND, QuickAction.FULL_MENU), five.shown { true })
        // a core without audio: mute is not offered; the next chosen function moves up
        val noMute = c.shown { it != QuickAction.MUTE }
        assertFalse(QuickAction.MUTE in noMute)
        assertEquals(8, noMute.size)
        // E3-I: game switch and random play are offered where the screen can run them, skipped where it cannot
        val withSwitch = c.copy(items = listOf(QuickAction.SWITCH, QuickAction.RANDOM, QuickAction.QUICK_SAVE))
        assertEquals(listOf(QuickAction.SWITCH, QuickAction.RANDOM, QuickAction.QUICK_SAVE, QuickAction.FULL_MENU), withSwitch.shown { true })
        assertEquals(listOf(QuickAction.QUICK_SAVE, QuickAction.FULL_MENU), withSwitch.shown { it != QuickAction.SWITCH && it != QuickAction.RANDOM })
    }

    // ---- ring layout: equal angles, no overlap, for every count ----
    @Test fun q3_everyCountHasItsOwnEvenNonOverlappingLayout() {
        assertEquals(72.0, RingGeometry.step(5), 1e-9)
        assertEquals(60.0, RingGeometry.step(6), 1e-9)
        assertEquals(51.4286, RingGeometry.step(7), 1e-3)
        assertEquals(45.0, RingGeometry.step(8), 1e-9)
        for (n in 5..8) {
            assertTrue("keys apart, count $n: ${RingGeometry.gap(n)}", RingGeometry.gap(n) >= 12f)
            assertTrue("keys clear of the hub, count $n: ${RingGeometry.hubGap(n)}", RingGeometry.hubGap(n) >= 8f)
            // centres really at equal angles
            val pts = (0 until n).map { i -> val a = Math.toRadians(RingGeometry.angle(i, n)); RingGeometry.radius(n) * sin(a) to -RingGeometry.radius(n) * cos(a) }
            val d = (0 until n).map { i -> val (x1, y1) = pts[i]; val (x2, y2) = pts[(i + 1) % n]; kotlin.math.hypot(x2 - x1, y2 - y1) }
            assertTrue(d.max() - d.min() < 0.01)
        }
    }

    @Test fun q4_ringStaysInsideTheUsableArea() {
        val area = Area(0f, 80f, 1080f, 2400f - 60f) // portrait, cutout band and navigation bar removed
        val disc = RingGeometry.disc(8) * 2.75f
        val margin = 10f * 2.75f
        for (pos in RingPosition.entries) for ((mx, my) in listOf(1050f to 2390f, 0f to 0f, 540f to 1200f)) {
            val (cx, cy) = ringCenter(QuickMenuConfig(position = pos, customX = 0f, customY = 1f), area, mx to my, disc, margin)
            assertTrue("$pos $mx,$my", cx - disc >= area.left && cx + disc <= area.right && cy - disc >= area.top && cy + disc <= area.bottom)
        }
        val (cx, cy) = ringCenter(QuickMenuConfig(), area, null, disc, margin)
        assertEquals(540f, cx, 0.01f); assertEquals(80f + (2340f - 80f) / 2f, cy, 0.01f)
        // next to the menu key: follows the key when it moved
        val a = ringCenter(QuickMenuConfig(position = RingPosition.MENU_KEY), Area(0f, 0f, 2400f, 1080f), 1500f to 540f, 300f, 20f)
        val b = ringCenter(QuickMenuConfig(position = RingPosition.MENU_KEY), Area(0f, 0f, 2400f, 1080f), 1300f to 540f, 300f, 20f)
        assertEquals(1500f, a.first, 0.01f); assertEquals(1300f, b.first, 0.01f)
        // beside: the disc never covers the key itself, and still follows it
        val c = ringCenter(QuickMenuConfig(position = RingPosition.MENU_KEY), Area(0f, 0f, 2400f, 1080f), 2250f to 540f, 300f, 20f, besidePx = 400f)
        assertEquals(1850f, c.first, 0.01f); assertEquals(540f, c.second, 0.01f)
        assertTrue(2250f - c.first > 300f)
    }

    // ---- hold & slide: relative movement, dead zone, both directions, no jitter ----
    private fun at(deg: Double, r: Float) = (r * sin(deg * PI / 180).toFloat()) to (-r * cos(deg * PI / 180).toFloat())

    @Test fun q5_smallSlidePicksTheItemInThatDirection() {
        for (n in 5..8) {
            val s = SlideSelector(n)
            for (i in 0 until n) {
                s.reset()
                val (x, y) = at(RingGeometry.angle(i, n), 30f) // 30 dp: a small movement near the menu key
                assertEquals("count $n item $i", i, s.move(x, y))
            }
        }
    }

    @Test fun q6_deadZoneSelectsNothingAndReturningToTheCentreClearsTheSelection() {
        val s = SlideSelector(8)
        assertEquals(-1, s.move(0f, 0f))
        assertEquals(-1, s.move(8f, -10f)) // trembling around the origin
        assertEquals(0, s.move(0f, -30f))
        assertEquals(0, s.move(0f, -13f)) // inside the dead zone but outside the smaller release zone: kept
        assertEquals(-1, s.move(0f, -5f)) // back in the centre: nothing selected
        assertEquals(0f, s.cursorX); assertEquals(0f, s.cursorY)
    }

    @Test fun q7_clockwiseAndCounterClockwiseWithHysteresis() {
        val s = SlideSelector(8)
        val seq = listOf(0.0, 50.0, 95.0, 140.0, 185.0, 230.0, 275.0, 320.0, 365.0).map { val (x, y) = at(it, 40f); s.move(x, y) }
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 7, 0), seq)
        val back = listOf(320.0, 275.0, 230.0, 185.0).map { val (x, y) = at(it, 40f); s.move(x, y) }
        assertEquals(listOf(7, 6, 5, 4), back)
        // on the border between 4 (180°) and 5 (225°): jitter of ±5° keeps the current item
        val jitter = listOf(200.0, 207.0, 199.0, 206.0).map { val (x, y) = at(it, 40f); s.move(x, y) }
        assertEquals(listOf(4, 4, 4, 4), jitter)
        val (x, y) = at(212.0, 40f)
        assertEquals("clearly past the border", 5, s.move(x, y))
    }

    @Test fun q8_listSlideMovesAlongTheList() {
        val l = ListSlideSelector(6)
        assertEquals(-1, l.move(5f))
        assertEquals(0, l.move(20f)); assertEquals(1, l.move(50f)); assertEquals(5, l.move(500f))
        assertEquals(5, l.move(-20f)); assertEquals(4, l.move(-50f))
    }

    // ---- menu key (D-088): released before 200 ms = full menu; 200 ms = quick menu, release never opens the full menu ----
    @Test fun q9_tapAndLongPress() {
        assertEquals(200L, MenuKeyPress.LONG_MS)
        val k = MenuKeyPress()
        // deterministic clock: event times in ms, from an arbitrary monotonic origin
        val t0 = 5_000_000L
        for (ms in listOf(1L, 100L, 190L, 199L)) {
            k.down(t0); assertEquals("$ms", MenuKeyPress.Result.NONE, k.tick(t0 + ms)); assertEquals("$ms: full menu", MenuKeyPress.Result.FULL_MENU, k.up(t0 + ms))
        }
        k.down(t0); assertEquals(MenuKeyPress.Result.NONE, k.tick(t0 + 199)); assertEquals("200 ms: quick menu", MenuKeyPress.Result.QUICK_MENU, k.tick(t0 + 200))
        assertEquals("only once", MenuKeyPress.Result.NONE, k.tick(t0 + 250))
        for (ms in 300L..60_000L step 700L) assertEquals("held $ms: never again", MenuKeyPress.Result.NONE, k.tick(t0 + ms))
        assertEquals(MenuKeyPress.Result.RELEASE_AFTER_QUICK, k.up(t0 + 60_000))
        // the timer fired (UI clock) before the release
        k.down(t0); assertEquals(MenuKeyPress.Result.QUICK_MENU, k.timerFired()); assertEquals(MenuKeyPress.Result.NONE, k.timerFired())
        assertEquals("250 ms: never the full menu", MenuKeyPress.Result.RELEASE_AFTER_QUICK, k.up(t0 + 250))
        k.down(t0); assertEquals("late timer: 200 ms is still a long press", MenuKeyPress.Result.QUICK_MENU, k.up(t0 + 200))
        k.down(t0); assertEquals("late timer at 250 ms", MenuKeyPress.Result.QUICK_MENU, k.up(t0 + 250))
        k.down(t0); k.tick(t0 + 200); assertEquals(MenuKeyPress.Result.CANCELLED, k.cancel()); assertEquals(MenuKeyPress.Result.NONE, k.up(t0 + 300))
        k.down(t0); assertEquals("cancel before 200 ms: nothing", MenuKeyPress.Result.CANCELLED, k.cancel()); assertEquals(MenuKeyPress.Result.NONE, k.timerFired())
        assertEquals(MenuKeyPress.Result.NONE, k.up(t0))
    }
}
