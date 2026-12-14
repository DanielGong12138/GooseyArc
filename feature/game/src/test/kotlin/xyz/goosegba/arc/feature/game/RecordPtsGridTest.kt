// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.feature.game.RecordEncoder.Companion.PTS_GRID_US
import xyz.goosegba.arc.feature.game.RecordEncoder.Companion.gridPts

/** D-129 / D-130 §4.2: the recording's picture times on the 100 µs grid (RecordEncoder.gridPts). */
class RecordPtsGridTest {

    @Test fun rounds_to_nearest_grid_point() {
        assertEquals(0L, gridPts(0, -1))
        assertEquals(0L, gridPts(49, -1))
        assertEquals(100L, gridPts(50, -1))
        assertEquals(16_700L, gridPts(16_667, 0))
        assertEquals(33_300L, gridPts(33_334, 16_700))
    }

    @Test fun every_grid_time_is_whole_ticks_of_timescales_that_are_multiples_of_10_kHz() {
        for (scale in longArrayOf(10_000, 30_000, 60_000, 90_000, 600_000, 1_000_000)) {
            assertEquals("scale $scale", 0L, PTS_GRID_US * scale % 1_000_000)
        }
        // and not for the others (D-130: do not assume every muxer uses 90 kHz)
        for (scale in longArrayOf(600, 1_000, 24_000, 44_100, 48_000)) {
            assertTrue("scale $scale", PTS_GRID_US * scale % 1_000_000 != 0L)
        }
    }

    @Test fun duplicate_or_backward_times_still_strictly_increase_on_the_grid() {
        var last = gridPts(1_000_000, -1)
        for (t in longArrayOf(1_000_000, 1_000_020, 999_000, 1_000_049)) {
            val p = gridPts(t, last)
            assertEquals(last + PTS_GRID_US, p)
            last = p
        }
        // the next normal picture returns to its own time
        assertEquals(1_016_700L, gridPts(1_016_667, last))
    }

    @Test fun long_recording_60_and_30_fps_with_jitter_never_drifts_and_moves_at_most_half_a_step() {
        for (fps in intArrayOf(60, 30)) {
            val period = 1_000_000_000L / fps
            var last = -1L
            var maxMove = 0L
            val rnd = java.util.Random(fps.toLong())
            val frames = fps * 60 * 60 * 10 // 10 hours
            for (i in 0 until frames) {
                val ns = i * period + rnd.nextInt(2_000_000) // up to 2 ms of grab jitter
                val us = ns / 1000
                val p = gridPts(us, last)
                assertTrue(p > last)
                assertEquals(0L, p % PTS_GRID_US)
                maxMove = maxOf(maxMove, kotlin.math.abs(p - us))
                last = p
            }
            assertTrue("fps $fps moved $maxMove", maxMove <= PTS_GRID_US / 2)
        }
    }

    @Test fun very_large_times_do_not_overflow() {
        val t = 100L * 365 * 24 * 3600 * 1_000_000 // a century in µs
        assertEquals(t, gridPts(t + 10, t - PTS_GRID_US))
    }
}
