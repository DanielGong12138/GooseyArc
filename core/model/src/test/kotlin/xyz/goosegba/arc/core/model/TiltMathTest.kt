// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.model.TiltMath.Tilt
import xyz.goosegba.arc.core.model.TiltMath.Vec
import kotlin.math.cos
import kotlin.math.sin

/** SENSOR-1: the pure tilt maths (simulated readings; no device involved). */
class TiltMathTest {
    private fun near(e: Float, a: Float, tol: Float = 0.5f) = assertEquals(e, a, tol)
    private fun rad(d: Double) = Math.toRadians(d)

    @Test fun flat_isZero_andUpright_isMinus90() {
        val flat = TiltMath.tiltOf(Vec(0f, 0f, 9.81f)); near(0f, flat.pitch); near(0f, flat.roll)
        near(-90f, TiltMath.tiltOf(Vec(0f, 9.81f, 0f)).pitch) // top edge raised to vertical
    }

    @Test fun topAway_isUp_rightDown_isRight() {
        // top edge tilted 20° away (down): "up" leans to -y
        val a = TiltMath.tiltOf(Vec(0f, -sin(rad(20.0)).toFloat(), cos(rad(20.0)).toFloat()))
        near(20f, a.pitch)
        // right edge 15° down: "up" leans to -x
        val b = TiltMath.tiltOf(Vec(-sin(rad(15.0)).toFloat(), 0f, cos(rad(15.0)).toFloat()))
        near(15f, b.roll)
        val d = TiltMath.Directions()
        assertArrayEquals(booleanArrayOf(true, false, false, true), d.update(Tilt(a.pitch, b.roll)))
    }

    @Test fun rotationVector_identity_andAboutX() {
        val g0 = TiltMath.gravityFromRotationVector(floatArrayOf(0f, 0f, 0f, 1f)); near(1f, g0.z, 0.001f)
        // 30° about the device x axis: quaternion (sin 15°, 0, 0, cos 15°)
        val s = sin(rad(15.0)).toFloat(); val c = cos(rad(15.0)).toFloat()
        val g = TiltMath.gravityFromRotationVector(floatArrayOf(s, 0f, 0f, c))
        near(-30f, TiltMath.tiltOf(g).pitch)
        // w left out (older devices give 3 values)
        val g3 = TiltMath.gravityFromRotationVector(floatArrayOf(s, 0f, 0f))
        near(g.y, g3.y, 0.001f)
    }

    /**
     * ASSERTION-CHANGE-REMAP-01 (2026-12-11). Old standard: rotation 1 -> (y, -x), rotation 3 -> (-y, x) ("matches
     * remapCoordinateSystem"), and "rotation 1: the device's top is the screen's right side". Those pairs are for
     * rotation matrices; for vectors they turn every landscape reading by 180°. Reason / evidence: owner report
     * ("not the real direction, landscape and portrait differ", "left / right reversed") and the recorded run
     * rd-GyroProbeTest-12111536 (right edge pressed down read as lifted). New standard from Display.getRotation:
     * ROTATION_90 = device turned 90° counter-clockwise -> its natural right edge is the top, its natural top the left
     * side: screen x = -device y, screen y = device x. The old code fails every rotation-1 / -3 line below.
     */
    @Test fun screenRotation_vectorsFollowTheTurnedDevice() {
        val v = Vec(1f, 2f, 3f)
        assertEquals(v, TiltMath.toScreen(v, 0))
        assertEquals(Vec(-2f, 1f, 3f), TiltMath.toScreen(v, 1))
        assertEquals(Vec(-1f, -2f, 3f), TiltMath.toScreen(v, 2))
        assertEquals(Vec(2f, -1f, 3f), TiltMath.toScreen(v, 3))
        // landscape (rotation 1): the device's natural top is now the screen's LEFT side; lifting it = right edge down = roll > 0
        val g = TiltMath.toScreen(Vec(0f, sin(rad(10.0)).toFloat(), cos(rad(10.0)).toFloat()), 1)
        near(10f, TiltMath.tiltOf(g).roll)
        // held upright in landscape (rotation 1: the device's natural right edge on top): "up" is the screen's +y
        val u = TiltMath.toScreen(Vec(1f, 0f, 0f), 1); near(0f, u.x); near(1f, u.y)
        val u3 = TiltMath.toScreen(Vec(-1f, 0f, 0f), 3); near(0f, u3.x); near(1f, u3.y)
    }

    @Test fun relative_toCalibratedGrip_andWraps() {
        val grip = Tilt(-35f, 2f)
        val r = TiltMath.relative(Tilt(-25f, 2f), grip); near(10f, r.pitch); near(0f, r.roll)
        near(-20f, TiltMath.relative(Tilt(170f, 0f), Tilt(-170f, 0f)).pitch)
    }

    @Test fun implausibleReadings_rejected() {
        assertFalse(TiltMath.plausible(Vec(Float.NaN, 0f, 9.8f), true))
        assertFalse(TiltMath.plausible(Vec(0f, 0f, 0f), false))
        assertFalse(TiltMath.plausible(Vec(0f, 0f, 30f), true)) // a hard knock, not gravity
        assertTrue(TiltMath.plausible(Vec(0f, 0f, 30f), false)) // rotation-vector derived: only direction counts
        assertTrue(TiltMath.plausible(Vec(0.3f, 0.2f, 9.7f), true))
    }

    @Test fun smoother_byTime_notBySamples_andSingleGlitchIgnored() {
        // the same step reached at 50 Hz and at 200 Hz: after 100 ms both are at the same place
        fun after100ms(hz: Int): Float {
            val s = TiltMath.Smoother(tauMs = 60f); s.update(Tilt(0f, 0f), 0)
            val stepNs = 1_000_000_000L / hz; var t = 0L; var out = Tilt(0f, 0f)
            while (t < 100_000_000L) { t += stepNs; out = s.update(Tilt(20f, 0f), t) }
            return out.pitch
        }
        near(after100ms(50), after100ms(200), 0.3f)
        val s = TiltMath.Smoother(tauMs = 1f, maxStepDeg = 45f)
        s.update(Tilt(0f, 0f), 0)
        near(0f, s.update(Tilt(170f, 0f), 20_000_000).pitch) // one glitch: ignored
        assertEquals(1, s.glitches)
        near(0f, s.update(Tilt(0f, 0f), 40_000_000).pitch)
        s.update(Tilt(90f, 0f), 60_000_000) // a real turn: first sample held back …
        near(90f, s.update(Tilt(90f, 0f), 80_000_000).pitch, 1f) // … the second accepted
    }

    @Test fun stale_afterHalfASecond() {
        assertTrue(TiltMath.stale(0, 1_000))
        assertFalse(TiltMath.stale(1_000_000_000, 1_400_000_000))
        assertTrue(TiltMath.stale(1_000_000_000, 1_600_000_000))
    }

    @Test fun directions_deadZone_andHysteresis() {
        val d = TiltMath.Directions(deadDeg = 8f, hysteresisDeg = 3f)
        assertArrayEquals(BooleanArray(4), d.update(Tilt(7f, -7f)))
        assertArrayEquals(booleanArrayOf(true, false, true, false), d.update(Tilt(9f, -9f)))
        // falling back to 6°: still held (releases only below 5°), no flicker around 8°
        assertArrayEquals(booleanArrayOf(true, false, true, false), d.update(Tilt(6f, -6f)))
        assertArrayEquals(BooleanArray(4), d.update(Tilt(4f, -4f)))
        d.update(Tilt(20f, 0f)); d.reset()
        assertArrayEquals(BooleanArray(4), d.update(Tilt(6f, 0f)))
    }
}
