// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import xyz.goosegba.arc.engine.api.MotionInput

/** D-126: phone sensor readings into the core's motion input (screen frame, milli-g, milli-degrees per second). */
class CartMotionFeedTest {
    private val g = 9.80665f

    @Test fun lyingFaceUp_isOneGOutOfTheScreen() {
        assertEquals(MotionInput(0, 0, 1000, 0, 0, 0), CartMotionFeed.toInput(floatArrayOf(0f, 0f, g), null, 0))
    }

    @Test fun landscapeTurnsTheAxes() {
        // ASSERTION-CHANGE-REMAP-01 (2026-12-11, see TiltMathTest): old standard ROTATION_90 (x, y) = device (y, -x),
        // ROTATION_270 (-y, x) turned landscape readings by 180°. Now: ROTATION_90 = device turned counter-clockwise,
        // screen (x, y) = device (-y, x); ROTATION_270: (y, -x). Device x = +0.5 g (its natural right edge up):
        val r1 = CartMotionFeed.toInput(floatArrayOf(g / 2, 0f, 0f), null, 1)!!
        assertEquals(0, r1.accelX); assertEquals(500, r1.accelY)
        val r3 = CartMotionFeed.toInput(floatArrayOf(g / 2, 0f, 0f), null, 3)!!
        assertEquals(0, r3.accelX); assertEquals(-500, r3.accelY)
        val r2 = CartMotionFeed.toInput(floatArrayOf(g / 2, 0f, 0f), null, 2)!!
        assertEquals(-500, r2.accelX)
    }

    @Test fun gyroInMilliDegreesPerSecond_zKeepsItsSignInEveryRotation() {
        val halfPi = (Math.PI / 2).toFloat()
        for (rot in 0..3) {
            val m = CartMotionFeed.toInput(null, floatArrayOf(0f, 0f, halfPi), rot)!!
            assertEquals("rotation $rot", 90_000, m.gyroZ)
            assertEquals(0, m.accelZ) // no accelerometer reading: zero
        }
    }

    @Test fun nothingOrNonsense_isNoReading() {
        assertNull(CartMotionFeed.toInput(null, null, 0))
        assertNull(CartMotionFeed.toInput(floatArrayOf(Float.NaN, 0f, 0f), null, 0))
    }

    @Test fun hugeAccelerationIsClampedToTheField() {
        val m = CartMotionFeed.toInput(floatArrayOf(1000f * g, 0f, 0f), null, 0)!!
        assertEquals(32767, m.accelX)
    }
}
