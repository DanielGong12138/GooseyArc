// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.model.TiltMath

/** The shared gyroscope: screen frame from the live rotation, running sum, one listener, released when unused. */
class GyroSourceTest {
    private class Fake(override val available: Boolean = true) : GyroSource.Backend {
        var sink: ((FloatArray, Long) -> Unit)? = null
        var active = 0; var period = 0; var now = 0L; var rot = 0
        override fun start(periodUs: Int, sink: (FloatArray, Long) -> Unit) { this.sink = sink; period = periodUs; active++ }
        override fun stop() { sink = null; period = 0; active-- }
        override fun rotation() = rot
        override fun nowNs() = now
        fun send(x: Float, y: Float, z: Float, ns: Long) { now = ns; sink?.invoke(floatArrayOf(x, y, z), ns) }
    }

    private val rad = Math.toRadians(30.0).toFloat()

    @Test fun g01_screenFrame_followsTheLiveRotation() {
        val f = Fake(); val s = GyroSource(f); s.subscribe(TiltSource.Rate.GAME)
        // ASSERTION-CHANGE-REMAP-01 (see TiltMathTest): in landscape rotation 1 the screen's y axis is the device's +x
        // axis (old standard: -x). Turning about device +x at 30 °/s:
        f.rot = 1; f.send(rad, 0f, 0f, 1_000_000)
        val a = s.latest.value!!
        assertEquals(1, a.rotation)
        assertEquals(TiltMath.toScreen(TiltMath.Vec(30f, 0f, 0f), 1), a.rate)
        assertEquals(0f, a.rate.x, 1e-3f); assertEquals(30f, a.rate.y, 1e-3f)
        // flipped landscape (rotation 3, no configuration change): read from the display at every sample
        f.rot = 3; f.send(rad, 0f, 0f, 21_000_000)
        assertEquals(-30f, s.latest.value!!.rate.y, 1e-3f)
    }

    @Test fun g02_runningSum_isTheWholeTurn_evenIfReadersSkipSamples() {
        val f = Fake(); val s = GyroSource(f); s.subscribe(TiltSource.Rate.GAME)
        var ns = 0L
        repeat(51) { f.send(0f, rad, 0f, ns); ns += 20_000_000 }   // 50 steps of 20 ms = 1 s at 30 °/s
        assertEquals(30f, s.latest.value!!.total.y, 0.05f)
        assertTrue(s.valid())
    }

    @Test fun g03_oneListener_background_and_restartClearsTheSum() {
        val f = Fake(); val s = GyroSource(f)
        assertFalse(s.listening)
        val a = s.subscribe(TiltSource.Rate.UI); val b = s.subscribe(TiltSource.Rate.GAME)
        assertEquals(1, f.active); assertEquals(20_000, f.period)
        f.send(0f, rad, 0f, 0); f.send(0f, rad, 0f, 100_000_000)
        assertTrue(s.latest.value!!.total.y > 0f)
        s.setForeground(false)
        assertEquals(0, f.active); assertFalse(s.listening); assertFalse(s.valid())
        s.setForeground(true)
        assertNull("no old turn is reused after a restart", s.latest.value)
        f.send(0f, 0f, 0f, 200_000_000)
        assertEquals(0f, s.latest.value!!.total.y, 1e-6f)
        a.close(); b.close()
        assertEquals(0, f.active); assertEquals(s.starts, s.stops)
    }

    @Test fun g04_noGyroscope_neverStarts() {
        val f = Fake(available = false); val s = GyroSource(f)
        s.subscribe(TiltSource.Rate.GAME)
        assertEquals(0, f.active); assertFalse(s.available)
    }
}
