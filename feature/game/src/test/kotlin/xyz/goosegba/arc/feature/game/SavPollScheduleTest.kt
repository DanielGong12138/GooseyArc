// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SavPollScheduleTest {
    @Test fun normalSpeedDsPollsWithinSixFrames() {
        val clock = SavPollSchedule(true, 0)
        for (i in 1..5) assertFalse(clock.due(i * 16_000_000L, 1))
        assertTrue(clock.due(96_000_000L, 1))
        assertFalse(clock.due(120_000_000L, 1))
        assertTrue(clock.due(196_000_000L, 1))
    }

    @Test fun fastForwardDoesNotWaitThirtyMultiframeBatches() {
        val clock = SavPollSchedule(true, 0)
        assertFalse(clock.due(15_000_000L, 4))
        assertTrue(clock.due(30_000_000L, 4))
        clock.captured(30_000_000L)
        for (i in 1..15) assertFalse(clock.due(30_000_000L + i * 16_000_000L, 16))
        assertTrue(clock.due(280_000_000L, 16))
        assertTrue(clock.due(296_000_000L, 16))
    }

    @Test fun alwaysHonourThirtyBatchCeilingAndOtherCoreCadence() {
        for (nds in listOf(true, false)) {
            val clock = SavPollSchedule(nds, 0)
            clock.captured(0)
            for (i in 1..29) assertFalse(clock.due(i * 1_000_000L, 1))
            assertTrue(clock.due(30_000_000L, 1))
        }
        val other = SavPollSchedule(false, 0)
        for (i in 1..29) assertFalse(other.due(i * 90_000_000L, 16))
        assertTrue(other.due(2_700_000_000L, 16))
    }
}
