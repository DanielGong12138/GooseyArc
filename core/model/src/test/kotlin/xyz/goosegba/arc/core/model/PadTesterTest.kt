// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** E6-B: controller test state (simulated events; no real controller). */
class PadTesterTest {
    @Test fun twoPads_keysAxes_separate_andRemoval() {
        val t = PadTester()
        t.connected(7, "Pad A", true)
        t.key(7, "Pad A", true, 96, true, 10)       // BUTTON_A down
        t.key(8, "Pad B", true, 97, true, 11)       // a second pad appears by sending
        t.axes(7, "Pad A", true, mapOf(0 to 0.5f, 1 to -1.4f, 17 to 0.8f, 999 to 1f), 12)
        assertEquals(listOf(7, 8), t.all().map { it.id })
        assertEquals(setOf(96), t.device(7)!!.keys)
        assertEquals(setOf(97), t.device(8)!!.keys)
        assertEquals(0.5f, t.device(7)!!.axes[PadTester.Axis.LX]!!, 0f)
        assertEquals("clamped", -1f, t.device(7)!!.axes[PadTester.Axis.LY]!!, 0f)
        assertEquals(0.8f, t.device(7)!!.axes[PadTester.Axis.LT]!!, 0f)
        assertEquals(3, t.device(7)!!.axes.size)
        t.key(7, "Pad A", true, 96, false, 13)
        assertTrue(t.device(7)!!.keys.isEmpty())
        val v = t.version
        t.removed(8); assertNull(t.device(8)); assertTrue(t.version > v)
        t.axes(7, "Pad A", true, mapOf(0 to Float.NaN), 14)
        assertEquals("NaN ignored", 0.5f, t.device(7)!!.axes[PadTester.Axis.LX]!!, 0f)
    }

    @Test fun circle_clamp() {
        assertEquals(0.3f to 0.4f, PadTester.circle(0.3f, 0.4f))
        val (x, y) = PadTester.circle(1f, 1f)
        assertEquals(1f, x * x + y * y, 1e-5f)
    }
}
