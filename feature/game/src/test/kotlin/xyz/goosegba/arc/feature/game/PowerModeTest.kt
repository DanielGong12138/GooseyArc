// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** E5-B (X-PERF-02): what each performance mode changes — and that the speed is not one of them. JVM only. */
class PowerModeTest {
    @Test fun m01_defaultAndParsing() {
        assertEquals(PowerMode.BALANCED, PowerMode.DEFAULT)
        assertEquals(PowerMode.BALANCED, PowerMode.fromString(null)); assertEquals(PowerMode.BALANCED, PowerMode.fromString("TURBO"))
        for (m in PowerMode.entries) { assertEquals(m, PowerMode.fromString(m.name)); assertEquals(m, PowerMode.fromString(m.option)) }
        // the stored options are exactly the settings catalogue's choices, default included
        assertEquals(xyz.goosegba.arc.core.model.SettingKeys.powerMode.options, PowerMode.entries.map { it.option })
        assertEquals(PowerMode.fromString(xyz.goosegba.arc.core.model.SettingKeys.powerMode.default), PowerMode.DEFAULT)
    }

    /** Balanced is exactly the behaviour before E5-B (DISPLAY priority, plain sleep, same ambient and display periods). */
    @Test fun m02_balancedKeepsThePreviousBehaviour() {
        val b = PowerMode.BALANCED
        assertEquals(android.os.Process.THREAD_PRIORITY_DISPLAY, b.corePriority)
        assertEquals(0L, b.spinNanos); assertEquals(1, b.ambientPeriodFactor); assertTrue(b.performanceHint)
    }

    @Test fun m03_eachModeDiffers() {
        val p = PowerMode.PERFORMANCE; val s = PowerMode.SAVER
        assertEquals(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY, p.corePriority)
        assertEquals(android.os.Process.THREAD_PRIORITY_DEFAULT, s.corePriority)
        assertTrue(p.spinNanos > 0); assertEquals(0L, s.spinNanos)
        assertTrue(p.performanceHint); assertTrue(!s.performanceHint)
        assertEquals(2, s.ambientPeriodFactor)
        assertEquals(1, p.ambientPeriodFactor)
    }

    /** Pacing statistics keep the last values in order and forget them on reset (a mode change). */
    @Test fun m05_pacingStats() {
        val p = PacingStats(4)
        for (v in 1L..6L) p.record(v)
        assertEquals(listOf(3L, 4L, 5L, 6L), p.snapshot().toList())
        p.reset(); assertEquals(0, p.snapshot().size)
        p.record(9); assertEquals(listOf(9L), p.snapshot().toList())
    }

    /** Refresh choice: the highest for performance, none for balanced, the lowest not below the game's rate for saver. */
    @Test fun m04_refreshChoice() {
        val offered = listOf(120f, 60f, 90f, 60f)
        assertEquals(120f, PowerMode.refreshFor(PowerMode.PERFORMANCE, offered, 59.73)!!, 0f)
        assertNull(PowerMode.refreshFor(PowerMode.BALANCED, offered, 59.73))
        assertEquals(60f, PowerMode.refreshFor(PowerMode.SAVER, offered, 59.73)!!, 0f)
        // a 48 / 90 Hz panel: saver never goes below the game's own rate
        assertEquals(90f, PowerMode.refreshFor(PowerMode.SAVER, listOf(48f, 90f), 59.73)!!, 0f)
        // a single-rate display (the A12 / A16 emulators): nothing to choose in any mode
        for (m in PowerMode.entries) assertNull(PowerMode.refreshFor(m, listOf(60f), 59.73))
    }

    /** E5-B 收尾: a refused priority falls back step by step, never above the mode's own; none accepted = null. */
    @Test fun priorityFallback() {
        assertEquals(listOf(-8, -4, 0), PowerMode.PERFORMANCE.priorityFallbacks)
        assertEquals(listOf(-4, 0), PowerMode.BALANCED.priorityFallbacks)
        assertEquals(listOf(0), PowerMode.SAVER.priorityFallbacks)
        val tried = ArrayList<Int>()
        assertEquals(-4, PowerMode.PERFORMANCE.applyPriority { tried += it; if (it < -4) throw SecurityException("refused") })
        assertEquals(listOf(-8, -4), tried)
        assertEquals(-8, PowerMode.PERFORMANCE.applyPriority { })
        assertEquals(null, PowerMode.BALANCED.applyPriority { throw IllegalArgumentException("refused") })
    }
}
