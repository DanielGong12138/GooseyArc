// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** X-MOTION-01 / 02 on simulated tilt data (no real phone). */
class MotionTest {
    private fun t(pitch: Float, roll: Float) = TiltMath.Tilt(pitch, roll)
    private val U = MotionDir.UP; private val D = MotionDir.DOWN; private val L = MotionDir.LEFT; private val R = MotionDir.RIGHT

    @Test fun trigger_release_hysteresis_noFlicker() {
        val m = MotionInput(MotionConfig())
        assertEquals(0, m.update(t(0f, 13f)))         // below trigger 14
        assertEquals(R, m.update(t(0f, 15f)))         // on
        assertEquals(R, m.update(t(0f, 11f)))         // still on above release 10
        assertEquals(0, m.update(t(0f, 9.5f)))        // off below release
        // noise around the trigger angle never toggles every sample
        var changes = 0; var last = -1
        for (i in 0 until 200) { val b = m.update(t(0f, 12f + if (i % 2 == 0) 1.9f else -1.9f)); if (b != last) changes++; last = b }
        assertTrue("changes $changes", changes <= 1)
    }

    @Test fun directions_signs_invert_sensitivity() {
        val m = MotionInput(MotionConfig())
        assertEquals(U, m.update(t(20f, 0f))); m.reset()
        assertEquals(D, m.update(t(-20f, 0f))); m.reset()
        assertEquals(L, m.update(t(0f, -20f))); m.reset()
        m.config = MotionConfig(invertX = true, invertY = true)
        assertEquals(R, m.update(t(0f, -20f))); m.reset(); assertEquals(D, m.update(t(20f, 0f)))
        m.config = MotionConfig(sensitivity = 2f)
        assertEquals(R, m.update(t(0f, 8f)))           // 8° × 2 = 16° > 14°
        m.config = MotionConfig(sensitivity = 0.5f)
        assertEquals(0, m.update(t(0f, 20f)))          // 10° < 14°
    }

    @Test fun eightWay_diagonal_fourWay_dominantAxis() {
        val m8 = MotionInput(MotionConfig(eightWay = true))
        assertEquals(U or R, m8.update(t(20f, 20f)))
        val m4 = MotionInput(MotionConfig(eightWay = false))
        assertEquals(R, m4.update(t(16f, 20f)))
        assertEquals(R, m4.update(t(20f, 18f)))        // up leads by 2° < margin 4°: stays right
        assertEquals(U, m4.update(t(25f, 18f)))        // leads by 7°: switches
        // never two directions in four-way, never opposite directions in either mode
        for (p in -40..40 step 3) for (r in -40..40 step 3) {
            val b4 = m4.update(t(p.toFloat(), r.toFloat())); assertTrue(Integer.bitCount(b4) <= 1)
            val b8 = m8.update(t(p.toFloat(), r.toFloat())); assertTrue((b8 and (U or D)) != (U or D) && (b8 and (L or R)) != (L or R))
        }
    }

    @Test fun noData_releasesAll() {
        val m = MotionInput(MotionConfig())
        assertEquals(U or R, m.update(t(30f, 30f)))
        assertEquals(0, m.update(null)); assertEquals(0, m.bits)
        // after a gap the old state is not kept: a value between release and trigger stays off
        assertEquals(0, m.update(t(12f, 12f)))
    }

    @Test fun config_sane_and_text() {
        val c = MotionConfig(triggerDeg = 5f, releaseDeg = 50f, deadDeg = 8f, sensitivity = 9f).sane()
        assertTrue(c.releaseDeg < c.triggerDeg && c.releaseDeg >= c.deadDeg && c.sensitivity == 2f)
        val x = MotionConfig(MotionMode.MIXED, 16f, 11f, 6f, 1.3f, false, true, false, 12.5f, -3f, true)
        assertEquals(x, MotionConfig.fromJson(x.toJson()))
        assertEquals(MotionConfig(), MotionConfig.fromJson("garbage")); assertEquals(MotionConfig(), MotionConfig.fromJson(null))
        assertEquals(MotionMode.DPAD, MotionConfig.fromJson(x.toJson().replace("MIXED", "HACK")).mode)
    }

    @Test fun calibration_waitsForStillness_restartsOnMovement() {
        val c = NeutralCalibrator()
        var ns = 0L
        for (i in 0 until 30) { assertNull(c.feed(t(30f + (i % 2) * 0.5f, 5f), ns)); ns += 15_000_000 }    // 450 ms: not yet
        c.feed(t(45f, 5f), ns); ns += 15_000_000                                                             // moved: restart
        assertEquals(1, c.restarts)
        var r: TiltMath.Tilt? = null
        for (i in 0 until 45) { r = c.feed(t(45f, 5f), ns); ns += 15_000_000 }
        assertNotNull(r); assertEquals(45f, r!!.pitch, 0.01f); assertEquals(5f, r.roll, 0.01f)
    }

    // ---- glass ball ----------------------------------------------------------------------------------------------

    private fun run(b: GlassBall, tilt: TiltMath.Tilt?, seconds: Double, hz: Int, start: Long = 1): Pair<Long, List<GlassBall.Hit>> {
        val step = (1e9 / hz).toLong(); var ns = start; val hits = ArrayList<GlassBall.Hit>()
        b.advance(tilt, ns)
        repeat((seconds * hz).toInt()) { ns += step; hits += b.advance(tilt, ns) }
        return ns to hits
    }

    @Test fun ball_neverLeavesTheContainer_andHitsTheWall() {
        val b = GlassBall()
        val (_, hits) = run(b, t(0f, 60f), 2.0, 60)
        assertTrue(hypot(b.x, b.y) <= b.limit + 1e-4f)
        assertTrue("rolled right: ${b.x}", b.x > 0.6f)
        assertTrue("hit the wall", hits.isNotEmpty())
        // shaking hard in every direction: still inside, speed capped
        var ns = 10_000_000_000L
        for (i in 0 until 2000) { ns += 8_333_333; b.advance(t(if (i % 40 < 20) 89f else -89f, if (i % 30 < 15) 89f else -89f), ns, 2f); assertTrue(hypot(b.x, b.y) <= b.limit + 1e-4f); assertTrue(hypot(b.vx, b.vy) <= 6.0001f) }
    }

    @Test fun ball_sameMotionAt60And120Hz_andNotTiedToGameSpeed() {
        val a = GlassBall(); val c = GlassBall()
        run(a, t(10f, 25f), 0.5, 60); run(c, t(10f, 25f), 0.5, 120)
        assertEquals(a.x, c.x, 0.02f); assertEquals(a.y, c.y, 0.02f)
        // a 2 s stall (background) is not caught up: at most 100 ms of motion
        val s = GlassBall(); s.advance(t(0f, 30f), 1); s.advance(t(0f, 30f), 2_000_000_001)
        assertTrue("steps ${s.steps}", s.steps <= GlassBall.MAX_STEPS)
    }

    @Test fun ball_loses_energy_and_rests() {
        val b = GlassBall()
        run(b, t(0f, 60f), 1.0, 120)                         // pushed to the wall
        var ns = 2_000_000_000L; var e = b.energy; var grew = 0
        b.advance(null, ns)
        repeat(600) { ns += 8_333_333; b.advance(null, ns); if (b.energy > e + 1e-6f) grew++; e = b.energy }
        assertEquals("energy never grows on a level phone", 0, grew)
        assertTrue("comes to rest", b.resting)
        val before = b.steps; b.advance(null, ns + 8_333_333); assertTrue(b.resting)
        assertTrue(b.steps - before <= 1)
    }

    @Test fun ball_hits_decay_onBounces_and_noRepeatWhileTouching() {
        val b = GlassBall()
        // flick: strong tilt right for 0.3 s, then level: the ball bounces, each hit weaker
        val (ns, first) = run(b, t(0f, 80f), 0.3, 120)
        var n = ns; val hits = ArrayList<GlassBall.Hit>(first)
        b.advance(null, n); repeat(360) { n += 8_333_333; hits += b.advance(null, n) }
        val speeds = hits.map { it.speed }
        for (i in 1 until speeds.size) assertTrue("$speeds", speeds[i] <= speeds[i - 1] + 1e-3f)
        // held against the wall: no stream of hits
        val h = GlassBall(); val (end, _) = run(h, t(0f, 45f), 2.0, 120)
        var hn = end; val late = ArrayList<GlassBall.Hit>()
        repeat(240) { hn += 8_333_333; late += h.advance(t(0f, 45f), hn) }
        assertEquals("no hits after settling against the wall: $late", 0, late.size)
    }

    @Test fun direction_input_isImmediate_ballDoesNotDecideIt() {
        // the tilt crosses the trigger in one sample: input is on at once, while the ball has barely moved
        val m = MotionInput(MotionConfig()); val b = GlassBall()
        b.advance(t(0f, 0f), 1); b.advance(t(0f, 20f), 16_666_668)
        assertEquals(R, m.update(t(0f, 20f)))
        assertTrue("ball still near the centre: ${b.x}", b.x < 0.05f)
    }

    @Test fun heldAgainstTheWall_comesToRest() {
        // tilt held into one wall: the ball goes there and must come to rest (no endless jitter, no repeated hits)
        val b = GlassBall(); var ns = 1_000_000_000L
        b.advance(TiltMath.Tilt(18f, 0f), ns)
        repeat(400) { ns += 8_333_333L; b.advance(TiltMath.Tilt(18f, 0f), ns) }   // ~3.3 s
        assertTrue("at the wall", b.y > b.limit - 0.01f)
        assertTrue("resting", b.resting)
        var hits = 0
        repeat(240) { ns += 8_333_333L; hits += b.advance(TiltMath.Tilt(18f, 0f), ns).size }
        assertEquals(0, hits); assertTrue(b.resting)
        // a diagonal tilt into the wall: it slides to the lowest point and rests there too
        repeat(900) { ns += 8_333_333L; b.advance(TiltMath.Tilt(12f, 12f), ns) }   // 7.5 s
        assertTrue("diagonal resting", b.resting)
        val ang = Math.toDegrees(kotlin.math.atan2(b.y.toDouble(), b.x.toDouble()))
        assertEquals("rests at the lowest point", 45.0, ang, 5.0)
    }
}
