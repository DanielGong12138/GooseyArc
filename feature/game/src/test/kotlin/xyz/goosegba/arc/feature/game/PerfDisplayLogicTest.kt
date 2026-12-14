// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** E5-A (X-PERF-01): configuration, counters and the arithmetic of a sampling window. JVM only. */
class PerfDisplayLogicTest {
    @After fun off() { PerfProbe.active = false; PerfProbe.restart() }

    @Test fun t01_config_defaultsRoundTripAndClamping() {
        val d = PerfDisplayConfig()
        assertEquals(false, d.enabled); assertEquals(PerfMode.SIMPLE, d.mode)
        // D-113: auto placement by default; simple 100 %, detailed 85 %, opacity 85 %
        assertTrue(d.simple.auto); assertTrue(d.detail.auto)
        assertEquals(1f, d.simple.scale); assertEquals(0.85f, d.detail.scale); assertEquals(0.85f, d.alpha)
        assertEquals(1f, d.scale); assertEquals(0.85f, d.copy(mode = PerfMode.DETAIL).scale)
        assertEquals(d, PerfDisplayConfig.fromJson(null)); assertEquals(d, PerfDisplayConfig.fromJson("{bad"))
        val c = PerfDisplayConfig(enabled = true, mode = PerfMode.DETAIL, graph = false, alpha = 0.5f,
            simple = PerfPlace(false, 0.2f, 0.3f, 1.2f), detail = PerfPlace(true, 0.4f, 0.7f, 0.9f))
        assertEquals(c, PerfDisplayConfig.fromJson(c.toJson()))
        val wild = PerfDisplayConfig.fromJson("""{"on":true,"mode":"TURBO","alpha":0.01,"simple":{"auto":false,"x":4,"y":-1,"scale":9}}""")
        assertEquals(PerfMode.SIMPLE, wild.mode)
        assertEquals(1f, wild.simple.x); assertEquals(0f, wild.simple.y)
        assertEquals(PerfDisplayConfig.SCALES.endInclusive, wild.simple.scale); assertEquals(PerfDisplayConfig.ALPHAS.start, wild.alpha)
        assertEquals("a missing mode keeps its default", d.detail, wild.detail)
        assertEquals("perfDisplay.NDS.port", PerfDisplayConfig.key(LayoutFamily.NDS, false))
        assertEquals("perfDisplay.GBA.land", PerfDisplayConfig.key(LayoutFamily.GBA, true))
        assertEquals(1_000L, PerfDisplayConfig(mode = PerfMode.SIMPLE).periodMillis)
        assertEquals(500L, PerfDisplayConfig(mode = PerfMode.DETAIL).periodMillis)
    }

    /** Each mode keeps its own size and place; changing one leaves the other alone. */
    @Test fun t13_config_perModePlace_andV1Migration() {
        val c = PerfDisplayConfig(mode = PerfMode.DETAIL).withPlace(PerfPlace(false, 0.1f, 0.2f, 1.1f))
        assertEquals(PerfPlace(false, 0.1f, 0.2f, 1.1f), c.detail); assertEquals(PerfDisplayConfig().simple, c.simple)
        assertEquals(0.1f, c.placement().x); assertEquals(1.1f, c.placement().scale)
        // the E5-A preview (7f4a794) stored one manual place: both modes take it, the player's place is not overwritten
        val v1 = PerfDisplayConfig.fromJson("""{"v":1,"on":true,"mode":"SIMPLE","graph":true,"x":0.4,"y":0.7,"scale":1.3,"alpha":0.5}""")
        assertTrue(v1.enabled); assertEquals(0.5f, v1.alpha)
        assertEquals(PerfPlace(false, 0.4f, 0.7f, 1.3f, sized = true), v1.simple); assertEquals(v1.simple, v1.detail)
    }

    @Test fun t02_probe_countsNothingWhenOff() {
        PerfProbe.active = false
        PerfProbe.onCoreLoop(5_000_000); PerfProbe.onDrawn(1, 1_000); PerfProbe.onDrawn(2, 17_000_000)
        val d = PerfProbe.drain()
        assertEquals(0L, d.presented); assertEquals(0, d.intervalsNanos.size); assertEquals(0L, d.loops)
    }

    @Test fun t03_probe_samePictureCountedOnce_redrawNotNew() {
        PerfProbe.active = true; PerfProbe.restart()
        PerfProbe.onDrawn(10, 1_000_000_000)
        PerfProbe.onDrawn(10, 1_001_000_000)            // second NDS screen / PiP / redraw of the same picture
        PerfProbe.onDrawn(11, 1_016_700_000)
        PerfProbe.onDrawn(12, 1_050_000_000)
        val d = PerfProbe.drain()
        assertEquals(3L, d.presented)
        assertEquals(listOf(16_700_000L, 33_300_000L), d.intervalsNanos.toList())
        // drained: the next window starts empty, but the interval to the last picture is still measured
        PerfProbe.onDrawn(13, 1_066_700_000)
        val e = PerfProbe.drain()
        assertEquals(1L, e.presented); assertEquals(listOf(16_700_000L), e.intervalsNanos.toList())
    }

    @Test fun t04_probe_restartForgetsThePause() {
        PerfProbe.active = true; PerfProbe.restart()
        PerfProbe.onDrawn(1, 0L + 1); PerfProbe.restart()
        PerfProbe.onDrawn(2, 5_000_000_000)             // 5 s later, after a pause: not one long interval
        assertEquals(0, PerfProbe.drain().intervalsNanos.size)
    }

    @Test fun t05_probe_coreLoopAverageAndMax() {
        PerfProbe.active = true; PerfProbe.restart()
        for (n in listOf(1_000_000L, 3_000_000L, 2_000_000L)) PerfProbe.onCoreLoop(n)
        val d = PerfProbe.drain()
        assertEquals(3L, d.loops); assertEquals(6_000_000L, d.loopNanos); assertEquals(3_000_000L, d.loopMaxNanos)
    }

    @Test fun t06_percentiles_nearestRank() {
        val v = DoubleArray(100) { (it + 1).toDouble() }
        assertEquals(50.0, PerfMath.percentile(v, 50.0)); assertEquals(90.0, PerfMath.percentile(v, 90.0)); assertEquals(99.0, PerfMath.percentile(v, 99.0))
        assertEquals(7.0, PerfMath.percentile(doubleArrayOf(7.0), 99.0))
        assertNull(PerfMath.percentile(DoubleArray(0), 50.0))
    }

    @Test fun t07_stutter_isLongerThanOneAndAHalfFrames() {
        val iv = doubleArrayOf(16.7, 16.8, 25.0, 25.1, 33.4, 50.0)   // limit at 60 fps: 25.0 ms
        assertEquals(3, PerfMath.stutters(iv, 60.0))
        assertEquals(0, PerfMath.stutters(iv, 0.0))
    }

    /** Core frame rate, picture updates and presented frames are three different numbers (8× speed). */
    @Test fun t08_window_coreAndPresentedKeptApart_speedFromCoreFrames() {
        val a = PerfReading(0, coreFrames = 1_000, pictures = 100, cpuMillis = 2_000, heapBytes = 10L shl 20, heapMaxBytes = 256L shl 20)
        val b = PerfReading(1_000_000_000, coreFrames = 1_000 + 480, pictures = 160, cpuMillis = 2_450, heapBytes = 12L shl 20, heapMaxBytes = 256L shl 20)
        val d = PerfProbe.Drain(presented = 58, intervalsNanos = LongArray(57) { 16_666_667 }, loops = 60, loopNanos = 60 * 4_000_000L, loopMaxNanos = 9_000_000)
        val s = PerfMath.window(a, b, d, nominalFps = 60.0, speed = 8, cores = 8)!!
        assertEquals(480.0, s.coreFps, 1e-9)
        assertEquals(60.0, s.updateFps, 1e-9)
        assertEquals(60.0, s.presentFps, 1e-4)          // 57 intervals of 16.67 ms: from the time stamps, not the window edges
        assertEquals(800, s.speedPercent); assertEquals(800, s.targetPercent)
        assertEquals(45, s.cpuPercent)                       // 450 ms CPU in 1 s = 45 % of one core
        assertEquals(4.0, s.loopAvgMs!!, 1e-9); assertEquals(9.0, s.loopMaxMs!!, 1e-9)
        assertEquals(12.0, s.heapMb!!, 1e-9)
        assertEquals(0, s.stutters)
        assertNull("PSS is read separately (every 5 s)", s.pssMb)
    }

    @Test fun t09_window_slowCoreShowsTheMeasuredSpeed_notTheTarget() {
        val a = PerfReading(0, 0, 0, null, null, null)
        val b = PerfReading(2_000_000_000, coreFrames = 600, pictures = 150, cpuMillis = null, heapBytes = null, heapMaxBytes = null)
        val s = PerfMath.window(a, b, PerfProbe.Drain(0, LongArray(0), 0, 0, 0), nominalFps = 59.7275, speed = 5, cores = 4)!!
        assertEquals(300.0, s.coreFps, 1e-9)
        assertEquals(502, s.speedPercent); assertEquals(500, s.targetPercent)
        assertNull("CPU unreadable stays unreadable, not 0", s.cpuPercent)
        assertNull(s.loopAvgMs); assertNull(s.p50Ms); assertNull(s.heapMb)
    }

    /** A picture just across the window edge does not make the presented rate exceed the picture rate. */
    @Test fun t12_presentRate_fromTimeStamps_notWindowEdges() {
        val d = PerfProbe.Drain(presented = 31, intervalsNanos = LongArray(30) { 16_741_000 }, loops = 0, loopNanos = 0, loopMaxNanos = 0)
        assertEquals(59.73, PerfMath.presentRate(d, 0.5), 0.01)       // 31 / 0.5 s would say 62
        assertEquals(4.0, PerfMath.presentRate(PerfProbe.Drain(2, LongArray(1) { 5 }, 0, 0, 0), 0.5), 1e-9)
    }

    /** Refreshing every 0.5 s, each sample covers the last second (two periods); a new start forgets the pause. */
    @Test fun t14_slidingWindow_lastSecond() {
        val w = PerfWindow()
        fun r(t: Double, frames: Long) = PerfReading((t * 1e9).toLong(), frames, frames, null, null, null)
        fun dr(n: Int) = PerfProbe.Drain(n.toLong(), LongArray(n) { 16_666_667 }, n.toLong(), n * 2_000_000L, 3_000_000)
        w.start(r(0.0, 0))
        val s1 = w.push(r(0.5, 31), dr(30), 60.0, 1, 4)!!        // only half a second yet: 31 frames in 0.5 s
        assertEquals(62.0, s1.coreFps, 1e-9)
        val s2 = w.push(r(1.0, 60), dr(30), 60.0, 1, 4)!!        // one second: 60 frames
        assertEquals(60.0, s2.coreFps, 1e-9); assertEquals(1_000_000_000L, w.spanCoveredNanos)
        val s3 = w.push(r(1.5, 91), dr(30), 60.0, 1, 4)!!        // 0.5 … 1.5 s: 60 frames, the edge frame no longer shows
        assertEquals(60.0, s3.coreFps, 1e-9); assertEquals(1_000_000_000L, w.spanCoveredNanos)
        assertEquals(60, s3.intervalsMs.size)                     // both halves' intervals, not just the last one
        assertEquals(60L * 2_000_000L / 60 / 1e6, s3.loopAvgMs!!, 1e-9)
        // nothing is clamped to the nominal rate: a real 10 % slow-down shows as such
        val s4 = w.push(r(2.0, 91 + 27), dr(27), 60.0, 1, 4)!!
        assertEquals(58.0, s4.coreFps, 1e-9); assertEquals(97, s4.speedPercent)        // 1.0 … 2.0 s: 118 − 60 frames
        // resume: a new window, the pause is never inside it
        w.start(r(100.0, 500))
        assertEquals(60.0, w.push(r(100.5, 530), dr(30), 60.0, 1, 4)!!.coreFps, 1e-9)
        // the simple panel (1 s refresh) covers exactly the last period
        val one = PerfWindow(); one.start(r(0.0, 0)); one.push(r(1.0, 60), dr(60), 60.0, 1, 4)
        assertEquals(59.0, one.push(r(2.0, 119), dr(59), 60.0, 1, 4)!!.coreFps, 1e-9)   // 1.0 … 2.0 s only
    }

    /** The expected draw period is the slower of the core's picture rate and the display refresh; intervals are counted, not frames. */
    @Test fun t15_stutterThreshold_followsTheSlowerRate() {
        assertEquals(1000.0 / 59.73, PerfMath.expectedPeriodMs(59.73, 120.0), 1e-9)   // 120 Hz display: still one picture per core frame
        assertEquals(1000.0 / 50.0, PerfMath.expectedPeriodMs(60.0, 50.0), 1e-9)      // a 50 Hz display limits the draws
        assertEquals(1000.0 / 60.0, PerfMath.expectedPeriodMs(60.0, 0.0), 1e-9)       // refresh unknown
        val iv = doubleArrayOf(20.0, 20.0, 29.0, 31.0)
        assertEquals("at 60 Hz the limit is 25 ms", 2, PerfMath.stutters(iv, 60.0, 60.0))
        assertEquals("at 50 Hz 20 ms is the normal pace and the limit is 30 ms", 1, PerfMath.stutters(iv, 60.0, 50.0))
    }

    /** The speed colour compares with the speed asked for now: 793 % at 8× is on target, 104 % at 1× too. */
    @Test fun t16_speedColour_againstTheTarget() {
        assertEquals(0, PerfMath.speedLevel(793, 800)); assertEquals(0, PerfMath.speedLevel(104, 100)); assertEquals(0, PerfMath.speedLevel(100, 100))
        assertEquals(1, PerfMath.speedLevel(700, 800)); assertEquals(1, PerfMath.speedLevel(88, 100))
        assertEquals(2, PerfMath.speedLevel(500, 800)); assertEquals(2, PerfMath.speedLevel(80, 100))
        assertEquals("800 % at 1× is not on target", 2, PerfMath.speedLevel(800, 100))
    }

    @Test fun t10_window_tooShortIsNoSample() {
        val a = PerfReading(0, 0, 0, null, null, null)
        assertNull(PerfMath.window(a, a.copy(atNanos = 10_000_000), PerfProbe.Drain(0, LongArray(0), 0, 0, 0), 60.0, 1, 1))
        assertNotNull(PerfMath.window(a, a.copy(atNanos = 100_000_000), PerfProbe.Drain(0, LongArray(0), 0, 0, 0), 60.0, 1, 1))
    }

    @Test fun t11_text_fixedDecimalPoint() {
        val old = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)   // a comma locale must not change the figures
            assertEquals("59.7", fpsText(59.73)); assertEquals("480", fpsText(480.2))
            assertEquals("1.4", msText(1.44)); assertEquals("33", msText(33.4)); assertEquals("—", msText(null))
            assertEquals("118", mbText(118.0)); assertEquals("24.6", mbText(24.6))
        } finally { java.util.Locale.setDefault(old) }
        assertTrue(samplePerf().testCore)
    }

    // ---- automatic place (D-113) ----
    private fun key(l: Float, t: Float, r: Float, b: Float) = PerfObstacle(AvoidArea(l, t, r, b), PerfAutoPlace.KEY)
    private fun pic(l: Float, t: Float, r: Float, b: Float) = PerfObstacle(AvoidArea(l, t, r, b), PerfAutoPlace.PICTURE)
    private fun covers(x: Float, y: Float, pw: Float, ph: Float, o: PerfObstacle) = o.area.hits(x, y, pw, ph)

    /** Portrait GBA: the free body between the picture and the keys, right under the picture; no key covered. */
    @Test fun t17_auto_portrait_freeBodyUnderThePicture() {
        val w = 1080f; val h = 2300f; val pw = 300f; val ph = 60f
        val picture = AvoidArea(40f, 120f, 1040f, 800f)
        val obs = listOf(pic(40f, 120f, 1040f, 800f), key(40f, 1000f, 300f, 1100f), key(780f, 1000f, 1040f, 1100f),
            key(60f, 1300f, 500f, 1700f), key(700f, 1300f, 1040f, 1700f), key(200f, 2000f, 900f, 2100f))
        val (cx, cy) = PerfAutoPlace.anchor(LayoutFamily.GBA, false, w, pw, ph, picture, 10f)
        val (x, y) = PerfAutoPlace.place(w, h, pw, ph, obs, cx, cy, 24f, 10f)
        assertTrue("no obstacle covered at $x,$y", obs.none { covers(x, y, pw, ph, it) })
        assertTrue("just under the picture: y=$y", y >= 810f && y < 1000f)
        assertEquals("right-aligned with the picture", 1040f - pw, x, 1f)
    }

    /** Landscape, the shoulder keys and the menu key in the corners: never on a key; on the picture's edge if that is all there is. */
    @Test fun t18_auto_landscape_keysNeverCovered_pictureRatherThanKey() {
        val w = 2400f; val h = 1080f; val pw = 300f; val ph = 60f
        val obs = mutableListOf(pic(450f, 0f, 1950f, 1080f), key(0f, 0f, 380f, 190f), key(2020f, 0f, 2400f, 190f),
            key(100f, 500f, 600f, 1000f), key(1800f, 400f, 2400f, 1080f), key(2150f, 480f, 2350f, 600f))
        // fill the side columns so the only places left are on the picture
        obs += key(0f, 190f, 450f, 500f); obs += key(0f, 1000f, 450f, 1080f); obs += key(1950f, 190f, 2400f, 400f)
        val (cx, cy) = PerfAutoPlace.anchor(LayoutFamily.GBA, true, w, pw, ph, null, 10f)
        val (x, y) = PerfAutoPlace.place(w, h, pw, ph, obs, cx, cy, 24f, 10f)
        assertTrue("no key covered at $x,$y", obs.filter { it.weight == PerfAutoPlace.KEY }.none { covers(x, y, pw, ph, it) })
        assertEquals("top edge of the picture", 0f, y, 1f)
        // the least picture covered: it uses the free strip beside the picture and lies only on the picture's edge
        val onPicture = (minOf(x + pw, 1950f) - maxOf(x, 450f)).coerceAtLeast(0f)
        assertTrue("covers less than its own width of the picture: $onPicture at x=$x", onPicture < pw)
    }

    /** NDS portrait: the top margin; the lower (touch) screen is never covered when there is any other place. */
    @Test fun t19_auto_ndsPortrait_topMargin_touchScreenKeptClear() {
        val w = 1080f; val h = 2400f; val pw = 300f; val ph = 60f
        val top = pic(40f, 140f, 1040f, 900f); val bottom = key(40f, 905f, 1040f, 1665f)
        val obs = listOf(top, bottom, key(60f, 1800f, 400f, 2150f), key(680f, 1750f, 1040f, 2150f))
        val (cx, cy) = PerfAutoPlace.anchor(LayoutFamily.NDS, false, w, pw, ph, null, 10f)
        val (x, y) = PerfAutoPlace.place(w, h, pw, ph, obs, cx, cy, 24f, 10f)
        assertTrue("above the top screen: $y", y + ph <= 140f - 10f + 0.5f)
        assertEquals("top right", w - pw, x, 1f)
        // a detailed panel too tall for the margin: it may lie on the top screen, never on the touch screen
        val (x2, y2) = PerfAutoPlace.place(w, h, 560f, 700f, obs, w - 280f, 350f, 24f, 10f)
        assertTrue("touch screen clear at $x2,$y2", !covers(x2, y2, 560f, 700f, bottom))
        // the same layout gives the same place every time (it does not move between samples)
        assertEquals(x to y, PerfAutoPlace.place(w, h, pw, ph, obs, cx, cy, 24f, 10f))
    }

    /** D-114: default sizes per platform / orientation / mode; a size the player chose is never replaced; v2 and v3. */
    @Test fun t20_defaultSizes_perScreen_chosenSizeKept() {
        assertEquals(1f, PerfDisplayConfig.defaultScale(PerfMode.SIMPLE, LayoutFamily.NDS, false))
        assertEquals(0.80f, PerfDisplayConfig.defaultScale(PerfMode.DETAIL, LayoutFamily.NDS, false))
        assertEquals(0.85f, PerfDisplayConfig.defaultScale(PerfMode.DETAIL, LayoutFamily.NDS, true))
        for (f in LayoutFamily.entries.filter { it != LayoutFamily.NDS }) for (l in listOf(true, false))
            assertEquals(0.85f, PerfDisplayConfig.defaultScale(PerfMode.DETAIL, f, l))
        val d = PerfDisplayConfig().forScreen(LayoutFamily.NDS, false)
        assertEquals(0.80f, d.detail.scale); assertEquals(1f, d.simple.scale); assertFalse(d.detail.sized)
        assertEquals(0.85f, PerfDisplayConfig().forScreen(LayoutFamily.GBA, false).detail.scale)
        // reset to default (nothing stored) gives the new default
        assertEquals(0.80f, PerfDisplayConfig.fromJson(null).forScreen(LayoutFamily.NDS, false).detail.scale)
        // a chosen size stays, also where the default changed
        val mine = PerfDisplayConfig(detail = PerfPlace(scale = 0.85f, sized = true))
        assertEquals(0.85f, mine.forScreen(LayoutFamily.NDS, false).detail.scale)
        assertEquals(mine, PerfDisplayConfig.fromJson(mine.toJson()))
        // v2 (369d775): no flag; the default of that time (85 %) is not a choice, any other size is
        val v2 = PerfDisplayConfig.fromJson("""{"v":2,"on":true,"mode":"DETAIL","graph":true,"alpha":0.85,"simple":{"auto":true,"x":1.0,"y":0.03,"scale":1.2},"detail":{"auto":true,"x":1.0,"y":0.03,"scale":0.85}}""")
        assertTrue(v2.simple.sized); assertFalse(v2.detail.sized)
        assertEquals(1.2f, v2.forScreen(LayoutFamily.NDS, false).simple.scale)
        assertEquals(0.80f, v2.forScreen(LayoutFamily.NDS, false).detail.scale)
        // a manual place keeps its own size and place
        val man = PerfDisplayConfig.fromJson("""{"v":2,"detail":{"auto":false,"x":0.2,"y":0.4,"scale":0.85}}""").forScreen(LayoutFamily.NDS, false)
        assertFalse(man.detail.auto); assertEquals(0.2f, man.detail.x); assertEquals(0.4f, man.detail.y)
    }

    /** D-114 fallback: a default-sized panel too tall for the free room shrinks in 5 % steps (not below 70 %) until no key is covered. */
    @Test fun t21_sizeFallback_shrinksOnlyDefaultSizes_deterministic() {
        val w = 1080f; val h = 2400f; val uw = 600f; val uh = 800f
        val bottom = key(40f, 660f, 1040f, 1420f)
        val obs = PerfAutoPlace.picture(AvoidArea(40f, 0f, 1040f, 655f)) + listOf(bottom, key(60f, 1800f, 400f, 2150f), key(680f, 1750f, 1040f, 2150f))
        val anchor = { pw: Float, ph: Float -> PerfAutoPlace.anchor(LayoutFamily.NDS, false, w, pw, ph, null, 10f) }
        // 85 % = 680 px tall: taller than the 660 px above the touch screen; 80 % = 640 px fits
        val p = PerfAutoPlace.placeScaled(w, h, uw, uh, 0.85f, true, obs, anchor, 24f, 10f)
        assertEquals(0.80f, p.scale, 0.001f); assertEquals(0.0, p.keyOverlap, 0.5)
        assertEquals(p, PerfAutoPlace.placeScaled(w, h, uw, uh, 0.85f, true, obs, anchor, 24f, 10f))
        // a size the player chose is kept even then: the least covered place at that size
        val q = PerfAutoPlace.placeScaled(w, h, uw, uh, 0.85f, false, obs, anchor, 24f, 10f)
        assertEquals(0.85f, q.scale, 0.001f)
        // no room at any size: 70 % at the least, the place covering the least
        val tight = PerfAutoPlace.placeScaled(w, h, uw, uh, 0.85f, true, PerfAutoPlace.picture(AvoidArea(40f, 0f, 1040f, 395f)) + listOf(key(0f, 400f, w, h)), anchor, 24f, 10f)
        assertTrue(tight.scale >= PerfAutoPlace.MIN_SCALE - 0.001f); assertTrue(tight.keyOverlap > 0.0)
    }

    /** D-114: with free room only on the picture, the panel goes to an edge of it rather than its middle. */
    @Test fun t22_pictureMiddleAvoided_edgePreferred() {
        val w = 2400f; val h = 1080f; val pw = 500f; val ph = 600f
        val obs = PerfAutoPlace.picture(AvoidArea(0f, 0f, w, h))
        val (cx, cy) = w / 2 to h / 2 // a preferred spot right in the middle
        val (x, y) = PerfAutoPlace.place(w, h, pw, ph, obs, cx, cy, 24f, 10f)
        val mid = AvoidArea(w / 4, h / 4, w * 3 / 4, h * 3 / 4)
        val ox = (minOf(x + pw, mid.r) - maxOf(x, mid.l)).coerceAtLeast(0f); val oy = (minOf(y + ph, mid.b) - maxOf(y, mid.t)).coerceAtLeast(0f)
        assertTrue("less than a quarter of the panel on the middle: ${ox * oy} at $x,$y", ox * oy < pw * ph / 4)
    }
}
