// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P6 (REVIEW-E5D-01): turbo pulse on the emulated frame clock. */
class TurboClockTest {

    /** Pressed / released runs of the first [frames] frames; cycles = number of press starts. */
    private fun pattern(rate: Int, fps: Double, frames: Int): BooleanArray = BooleanArray(frames) { TurboClock.pressed(it.toLong(), rate, fps) }
    private fun cycles(p: BooleanArray): Int = p.indices.count { p[it] && (it == 0 || !p[it - 1]) }

    @Test fun t01_rates_fullCyclesPerEmulatedSecond_coreFps() {
        // GBA ≈ 59.7275, NDS ≈ 59.8261, GB ≈ 59.7275, and a 60 / 50 fps core: never a fixed 60
        for (fps in listOf(59.7275, 59.8261, 60.0, 50.0)) for (rate in TurboClock.RATES) {
            val secs = 60
            val p = pattern(rate, fps, (fps * secs).toInt())
            val c = cycles(p)
            val want = minOf(rate.toDouble(), fps / 2) * secs // never more than one frame pressed, one released
            assertTrue("fps $fps rate $rate: $c cycles in $secs s, want %.1f".format(want), kotlin.math.abs(c - want) <= 1.0)
            // every cycle has pressed and released frames; an odd-length cycle (20 at 60 fps = 3 frames) cannot be split
            // evenly, so the pressed share lies between 1/3 and 2/3
            val on = p.count { it }
            assertTrue("fps $fps rate $rate: pressed $on of ${p.size}", on * 3 >= p.size - 3 && on * 3 <= 2 * p.size + 3)
            assertEquals("fps $fps rate $rate: as many releases as presses", c, p.indices.count { !p[it] && it > 0 && p[it - 1] } + (if (p.last()) 1 else 0))
        }
    }

    @Test fun t02_firstFramePressed_30isOneOnOneOff_15isTwoTwo() {
        for (rate in TurboClock.RATES) assertTrue("rate $rate starts pressed", TurboClock.pressed(0, rate, 59.7275))
        val p30 = pattern(30, 60.0, 8).joinToString("") { if (it) "1" else "0" }
        assertEquals("10101010", p30)
        val p15 = pattern(15, 60.0, 8).joinToString("") { if (it) "1" else "0" }
        assertEquals("the Phase 5 feel", "11001100", p15)
        val p20 = pattern(20, 60.0, 6).joinToString("") { if (it) "1" else "0" }
        assertEquals("3-frame cycles", "110110", p20)
        assertEquals("111111000000", pattern(5, 60.0, 12).joinToString("") { if (it) "1" else "0" })
    }

    /** The rhythm is a function of the emulated frame only: fast-forward (n frames per step) changes nothing in game time. */
    @Test fun t03_speedIndependent_inEmulatedTime() {
        val one = pattern(30, 59.7275, 600)
        for (speed in listOf(2, 3, 4, 8)) {
            val out = BooleanArray(600); var f = 0
            while (f < 600) { repeat(speed) { if (f < 600) { out[f] = TurboClock.pressed(f.toLong(), 30, 59.7275); f++ } } }
            assertTrue("speed $speed", one.contentEquals(out))
        }
    }

    @Test fun t04_rateOf_migration_andBounds() {
        assertEquals(30, TurboClock.rateOf(null)) // no stored rate (older configs): the new default
        assertEquals(15, TurboClock.rateOf("15"))
        assertEquals(30, TurboClock.rateOf("7")) // not an offered step
        assertFalse(TurboClock.pressed(-1, 30, 60.0))
        // a slow core cannot pulse faster than one frame pressed, one released
        assertEquals("1010", pattern(30, 40.0, 4).joinToString("") { if (it) "1" else "0" })
        // fps not known yet (0): treated as 60
        assertEquals("10101010", pattern(30, 0.0, 8).joinToString("") { if (it) "1" else "0" })
    }
}
