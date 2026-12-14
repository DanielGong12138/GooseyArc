// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SENSOR-1: one shared listener, rate = the highest asked for, released when unused / in the background (simulated sensor). */
class TiltSourceTest {
    private class Fake(override val kind: TiltSource.Kind = TiltSource.Kind.GRAVITY) : TiltSource.Backend {
        var sink: ((FloatArray, Long) -> Unit)? = null
        var period = 0
        var active = 0
        var now = 0L
        override fun start(periodUs: Int, sink: (FloatArray, Long) -> Unit) { this.sink = sink; period = periodUs; active++ }
        override fun stop() { sink = null; period = 0; active-- }
        override fun nowNs() = now
        fun send(x: Float, y: Float, z: Float, ns: Long) { now = ns; sink?.invoke(floatArrayOf(x, y, z), ns) }
    }

    @Test fun t01_threeFeatures_oneListener_highestRate_releasedWhenAllClose() {
        val f = Fake(); val s = TiltSource(f)
        assertFalse(s.listening)
        val skin = s.subscribe(TiltSource.Rate.UI)
        assertEquals(1, f.active); assertEquals(66_000, f.period)
        val crystal = s.subscribe(TiltSource.Rate.UI)
        assertEquals("no second listener for the second skin", 1, s.starts)
        val motion = s.subscribe(TiltSource.Rate.GAME)
        assertEquals(1, f.active); assertEquals(20_000, f.period) // re-registered once at the faster rate
        motion.close()
        assertEquals(66_000, f.period)
        skin.close(); crystal.close(); crystal.close()
        assertEquals(0, f.active); assertFalse(s.listening)
        assertEquals(s.starts, s.stops)
    }

    @Test fun t02_background_stops_foreground_resumes() {
        val f = Fake(); val s = TiltSource(f)
        val sub = s.subscribe(TiltSource.Rate.GAME)
        s.setForeground(false); assertEquals(0, f.active)
        s.setForeground(true); assertEquals(1, f.active)
        sub.close(); s.setForeground(false); s.setForeground(true)
        assertEquals("nothing subscribed: nothing registered in the foreground", 0, f.active)
    }

    @Test fun t03_samples_validity_staleness_andRejectedValues() {
        val f = Fake(); val s = TiltSource(f)
        s.subscribe(TiltSource.Rate.GAME)
        assertFalse(s.valid())
        f.send(0f, 0f, 9.8f, 1_000_000_000)
        assertTrue(s.valid()); assertEquals(9.8f, s.latest.value!!.up.z, 0.001f)
        f.send(Float.NaN, 0f, 9.8f, 1_020_000_000); f.send(0f, 0f, 40f, 1_040_000_000)
        assertEquals(2L, s.rejected); assertEquals(1L, s.samples)
        f.now = 1_600_000_000
        assertFalse("no sample for 600 ms: not valid", s.valid())
    }

    @Test fun t04_screenRotation_applied_andNoSensor_neverListens() {
        val f = Fake(); val s = TiltSource(f)
        s.rotation = 1
        s.subscribe(TiltSource.Rate.UI)
        f.send(0f, 9.8f, 0f, 1)
        // ASSERTION-CHANGE-REMAP-01 (see core TiltMathTest): old standard +9.8 (device top = screen right in rotation 1);
        // rotation 1 = device turned counter-clockwise, its natural top is the screen's LEFT side: up.x = -9.8
        assertEquals(-9.8f, s.latest.value!!.up.x, 0.001f)
        val none = Fake(TiltSource.Kind.NONE); val s2 = TiltSource(none)
        s2.subscribe(TiltSource.Rate.GAME)
        assertEquals(0, none.active); assertNull(s2.latest.value); assertFalse(s2.valid())
    }

    @Test fun t05_rotationVectorKind_convertsToUp() {
        val f = Fake(TiltSource.Kind.GAME_ROTATION_VECTOR); val s = TiltSource(f)
        s.subscribe(TiltSource.Rate.GAME)
        f.sink!!.invoke(floatArrayOf(0f, 0f, 0f, 1f), 5)
        assertEquals(1f, s.latest.value!!.up.z, 0.001f)
    }
}
