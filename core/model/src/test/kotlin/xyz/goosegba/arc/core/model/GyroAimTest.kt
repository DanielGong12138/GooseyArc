// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.model.TiltMath.Vec
import kotlin.math.cos
import kotlin.math.sin

/**
 * Gyroscope steering (owner feedback 2026-12-11): the side pressed down is the direction, the same in every screen
 * rotation and pose.
 *
 * ASSERTION-CHANGE-GYRO-02 (same day, commit 93f78ca -> this one). Old standard: left / right = turning about the
 * vertical (shooter gyro aim), up = top edge towards the player. Reason: the owner reported left / right reversed and
 * "lying flat, tilting left / right does not react"; the recorded gestures (run rd-GyroProbeTest-12111536) were tilts,
 * which the old axes ignored or reversed. New standard below. The new assertions fail on the old code (flatPhone_*
 * gives 0 there; steeringWheel_* gives 0 there; pressTopAway_* is reversed there).
 * Gestures are written as device-frame gyroscope readings from physical facts (Display.getRotation: ROTATION_90 = the
 * device turned 90° counter-clockwise, so screen x = -device y, screen y = device x), not from the code under test.
 *
 * ASSERTION-CHANGE-GYRO-03 (same day, after the owner's 2nd try: "no direct change up <-> down / left <-> right, the
 * ball lags, up / down hardest"). Old standard: reading = physical degrees, counted up to trigger + 20°. New: reading =
 * physical × GAIN (× PITCH_GAIN for up / down), counted up to trigger + 4. Expected numbers below are written in
 * physical degrees times those factors. New test directReversal_* fails on the old constants (needs 48° there).
 */
class GyroAimTest {
    private val cfg = MotionConfig()
    private val gx = GyroAim.GAIN
    private val gy = GyroAim.GAIN * GyroAim.PITCH_GAIN
    private val lim = cfg.triggerDeg + GyroAim.RANGE_DEG

    private class Run(val aim: GyroAim = GyroAim()) {
        var total = Vec(0f, 0f, 0f); var ns = 0L
        var out = TiltMath.Tilt(0f, 0f)
        private var primed = false
        /** Constant screen-frame rate for [sec] in 20 ms steps, integrating the running sum as GyroSource does. */
        fun turn(rate: Vec, sec: Float, up: Vec?, cfg: MotionConfig): TiltMath.Tilt {
            if (!primed) { primed = true; aim.feed(Vec(0f, 0f, 0f), total, up, ns, cfg) }
            repeat((sec / 0.02f).toInt().coerceAtLeast(1)) {
                ns += 20_000_000
                total = Vec(total.x + rate.x * 0.02f, total.y + rate.y * 0.02f, total.z + rate.z * 0.02f)
                out = aim.feed(rate, total, up, ns, cfg)
            }
            return out
        }
    }

    private val flat = Vec(0f, 0f, 1f)          // lying face up
    private val upright = Vec(0f, 1f, 0f)       // held upright in front of the player
    private fun back(deg: Double) = Vec(0f, cos(Math.toRadians(deg)).toFloat(), sin(Math.toRadians(deg)).toFloat())

    // screen-frame rates of the gestures (right-hand rule, °/s)
    /** Lying flat, right edge down: about the screen's +y axis. */
    private fun flatRightDown(w: Float) = Vec(0f, w, 0f)
    /** Held upright, right edge down like a steering wheel: clockwise seen from the front = about -z. */
    private fun wheelRight(w: Float) = Vec(0f, 0f, -w)
    /** Top edge away from the player (down when flat): about -x. */
    private fun topAway(w: Float) = Vec(-w, 0f, 0f)

    @Test fun flatPhone_rightEdgeDown_isRight_heldWhileStill_releasedWhenLevel() {
        val r = Run(); val m = MotionInput(cfg)
        val t = r.turn(flatRightDown(20f), 0.5f, flat, cfg)                       // 10° of real tilt
        assertEquals(10f * gx, t.roll, 0.5f); assertEquals(0f, t.pitch, 0.01f)
        assertEquals(MotionDir.RIGHT, m.update(t))
        assertEquals("held while still", MotionDir.RIGHT, m.update(r.turn(Vec(0f, 0f, 0f), 5f, flat, cfg)))
        assertEquals("level again: released", 0, m.update(r.turn(flatRightDown(-20f), 0.5f, flat, cfg)))
        assertEquals("left edge down: left", MotionDir.LEFT, m.update(r.turn(flatRightDown(-20f), 0.5f, flat, cfg)))
    }

    @Test fun steeringWheel_upright_rightDown_isRight() {
        val t = Run().turn(wheelRight(20f), 0.5f, upright, cfg)
        assertEquals(10f * gx, t.roll, 0.5f)
        assertEquals(MotionDir.RIGHT, MotionInput(cfg).update(t))
    }

    @Test fun pressTopAway_isUp_flatAndUpright() {
        for (up in listOf(flat, upright, back(45.0))) {
            val t = Run().turn(topAway(16f), 0.5f, up, cfg)                       // 8° of real tilt
            assertEquals("pose $up", 8f * gy, t.pitch, 0.5f)
            assertEquals(MotionDir.UP, MotionInput(cfg).update(t))
        }
    }

    /** Right edge down while leaning back: about the horizontal axis "away from the player"; counts fully in any pose. */
    @Test fun rightEdgeDown_countsFully_inEveryPose() {
        for (deg in listOf(0.0, 30.0, 60.0, 90.0)) {
            val u = back(deg)
            val f = Vec(0f, u.z, -u.y)                      // away from the player, horizontal
            val t = Run().turn(Vec(f.x * 20f, f.y * 20f, f.z * 20f), 0.5f, u, cfg)
            assertEquals("leaning back $deg°", 10f * gx, t.roll, 0.5f); assertEquals(0f, t.pitch, 0.5f)
        }
    }

    /** The same physical gesture from the raw gyroscope in all four screen rotations. */
    @Test fun sameGesture_sameDirection_inEveryScreenRotation() {
        // lying flat, right edge (of the screen as shown) down = about the screen's y axis, which is this device axis:
        val screenYInDevice = mapOf(0 to Vec(0f, 1f, 0f), 1 to Vec(1f, 0f, 0f), 2 to Vec(0f, -1f, 0f), 3 to Vec(-1f, 0f, 0f))
        for (rot in 0..3) {
            val d = screenYInDevice.getValue(rot)
            val rate = TiltMath.toScreen(Vec(d.x * 20f, d.y * 20f, d.z * 20f), rot)
            val t = Run().turn(rate, 0.5f, flat, cfg)
            assertEquals("rotation $rot", 10f * gx, t.roll, 0.5f)
            assertEquals("rotation $rot", 0f, t.pitch, 0.5f)
        }
    }

    @Test fun slowDrift_isRemovedNearTheCentre() {
        val t = Run().turn(flatRightDown(0.5f), 60f, flat, cfg)
        assertTrue("drift stays near the centre: ${t.roll}", t.roll < 1f)
    }

    @Test fun limit_tiltingBackAlwaysReleasesQuickly() {
        val r = Run(); val m = MotionInput(cfg)
        val far = r.turn(flatRightDown(90f), 1f, flat, cfg)
        assertEquals(lim, far.roll, 0.01f)
        assertEquals(MotionDir.RIGHT, m.update(far))
        assertEquals(0, m.update(r.turn(flatRightDown(-12f), 0.5f, flat, cfg)))   // 6° back releases
    }

    /** From a held direction straight to the opposite one: about 20° of real tilt left / right, 16° up / down. */
    @Test fun directReversal_smallSwing() {
        val r = Run(); val m = MotionInput(cfg)
        assertEquals(MotionDir.RIGHT, m.update(r.turn(flatRightDown(90f), 1f, flat, cfg)))   // far right
        var t = r.out; var swung = 0f
        while (m.update(t) != MotionDir.LEFT && swung < 40f) { t = r.turn(flatRightDown(-50f), 0.02f, flat, cfg); swung += 1f }
        assertEquals(MotionDir.LEFT, m.update(t))
        assertTrue("left after $swung° of swing", swung <= 21f)
        val r2 = Run(); val m2 = MotionInput(cfg)
        assertEquals(MotionDir.UP, m2.update(r2.turn(topAway(90f), 1f, flat, cfg)))
        var p = r2.out; var sw2 = 0f
        while (m2.update(p) != MotionDir.DOWN && sw2 < 40f) { p = r2.turn(topAway(-50f), 0.02f, flat, cfg); sw2 += 1f }
        assertEquals(MotionDir.DOWN, m2.update(p))
        assertTrue("down after $sw2° of swing", sw2 <= 17f)
    }

    @Test fun recenter_and_sensorRestartJump() {
        val r = Run()
        r.turn(flatRightDown(20f), 0.5f, flat, cfg)
        r.aim.recenter()
        assertEquals(0f, r.turn(Vec(0f, 0f, 0f), 0.1f, flat, cfg).roll, 0.01f)
        r.total = Vec(0f, 400f, 0f)
        assertEquals(0f, r.turn(Vec(0f, 0f, 0f), 0.02f, flat, cfg).roll, 0.01f)
    }

    @Test fun noUpDirection_assumesLeaningBack45() {
        val t = Run().turn(flatRightDown(20f), 0.5f, null, cfg)
        assertTrue("still right: ${t.roll}", t.roll > 8f)
    }

    /** The ball follows the reading at once (owner: "the ball lags"): 90 % of the way within 0.1 s, one hit at the wall. */
    @Test fun ball_followsAtOnce_andHitsTheWallOnce() {
        val b = GlassBall(); var ns = 1_000_000_000L
        b.follow(TiltMath.Tilt(0f, 0f), ns, lim)
        val target = TiltMath.Tilt(0f, lim / 2f)                      // half way to the right
        repeat(6) { ns += 16_000_000; b.follow(target, ns, lim) }     // ~0.1 s of frames
        assertTrue("x=${b.x}", b.x > 0.9f * b.limit / 2f)
        var hits = 0
        repeat(30) { ns += 16_000_000; hits += b.follow(TiltMath.Tilt(0f, lim * 2f), ns, lim).size }
        assertEquals(1, hits); assertEquals(b.limit, b.x, 0.01f)
    }

    /** D-132-A: texts of earlier versions with any `style` become the gyroscope configuration, other values kept. */
    @Test fun config_oldStyles_migrate() {
        val base = MotionConfig(mode = MotionMode.MIXED, triggerDeg = 20f, releaseDeg = 12f, deadDeg = 6f, sensitivity = 1.5f, eightWay = false,
            invertX = true, invertY = true, neutralPitch = 30f, neutralRoll = -10f, calibrated = true)
        val now = base.toJson()
        assertTrue("the style is no longer written", !now.contains("style"))
        assertEquals(base, MotionConfig.fromJson(now))
        for (old in listOf("GYRO_ANGLE", "GYRO_RATE", "TILT", "HACK")) {
            val text = now.removeSuffix("}") + ",\"style\":\"$old\"}"
            assertEquals("stored style $old", base, MotionConfig.fromJson(text))
            assertEquals(now, MotionConfig.fromJson(text).toJson())
        }
        assertEquals(MotionConfig(), MotionConfig.fromJson("{\"v\":1,\"style\":\"TILT\"}"))
    }
}
