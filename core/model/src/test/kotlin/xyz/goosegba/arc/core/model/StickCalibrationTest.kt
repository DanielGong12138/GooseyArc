// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max

/** E6-C: stick calibration; the default must give exactly the old directions (B-4). */
class StickCalibrationTest {
    /** The rule before E6-C (GamepadMapping.axisDirections, stick part). */
    private fun old(x: Float, y: Float, flat: Float): BooleanArray { val t = max(flat, 0.32f); return booleanArrayOf(x < -t, x > t, y < -t, y > t) }

    @Test fun default_equalsTheOldRule_onAGrid() {
        val c = StickCalibration()
        assertTrue(c.isDefault)
        var n = 0
        for (flat in listOf(0f, 0.1f, 0.32f, 0.4f)) for (i in -20..20) for (j in -20..20) {
            val x = i / 20f; val y = j / 20f
            assertArrayEquals("x=$x y=$y flat=$flat", old(x, y, flat), c.directions(x, y, flat)); n++
        }
        assertEquals(4 * 41 * 41, n)
    }

    @Test fun center_dead_sensitivity_inversion() {
        // a stick resting at x = 0.2 no longer reads as "right" with a centre at 0.2 and a small dead zone
        val c = StickCalibration(centerX = 0.2f, dead = 0.1f)
        assertArrayEquals(BooleanArray(4), c.directions(0.25f, 0f, 0f))
        assertArrayEquals(booleanArrayOf(false, true, false, false), c.directions(0.35f, 0f, 0f))
        // the device's own flat stays the lower limit
        assertEquals(0.3f, StickCalibration(dead = 0.1f).threshold(0.3f), 0f)
        // sensitivity 2: 0.2 counts as 0.4
        assertArrayEquals(booleanArrayOf(false, true, false, false), StickCalibration(sensitivity = 2f).directions(0.2f, 0f, 0f))
        // inversion
        assertArrayEquals(booleanArrayOf(false, false, false, true), StickCalibration(invertY = true).directions(0f, -0.8f, 0f))
    }

    @Test fun json_roundTrip_andBadText_givesDefault() {
        val c = StickCalibration(0.1f, -0.05f, 0.2f, 1.5f, true, false)
        assertEquals(c, StickCalibration.fromJson(c.toJson()))
        assertEquals(StickCalibration(), StickCalibration.fromJson(StickCalibration().toJson()))
        assertEquals(StickCalibration(), StickCalibration.fromJson("garbage"))
        assertEquals(StickCalibration(), StickCalibration.fromJson(null))
        assertEquals("out-of-range values clamped", 2f, StickCalibration.fromJson("{\"v\":1,\"sens\":9}").sensitivity, 0f)
    }

    @Test fun centreSampling_refusesMovement() {
        assertEquals(0.1f to -0.02f, StickCalibration.centerFrom(List(20) { 0.1f to -0.02f }))
        assertNull(StickCalibration.centerFrom(List(5) { 0f to 0f }))
        assertNull(StickCalibration.centerFrom(List(20) { i -> (i / 20f) to 0f }))
    }
}
