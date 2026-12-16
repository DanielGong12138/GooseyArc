// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P6 §7.2 the recording badge's settings and place (pure logic). */
class RecBadgeLogicTest {
    @Test fun json_roundTrip_andBadValuesFallBack() {
        val c = RecBadgeConfig(auto = false, x = 0.25f, y = 0.8f, scale = 1.3f, alpha = 0.6f)
        assertEquals(c, RecBadgeConfig.fromJson(c.toJson()))
        assertEquals(RecBadgeConfig(), RecBadgeConfig.fromJson(null))
        assertEquals(RecBadgeConfig(), RecBadgeConfig.fromJson("garbage"))
        val wild = RecBadgeConfig.fromJson("{\"auto\":false,\"x\":7,\"y\":-3,\"scale\":9,\"alpha\":0.01}")
        assertEquals(1f, wild.x); assertEquals(0f, wild.y)
        assertEquals(RecBadgeConfig.SCALES.endInclusive, wild.scale); assertEquals(RecBadgeConfig.ALPHAS.start, wild.alpha)
        assertEquals("recBadge.NDS.port", RecBadgeConfig.key(LayoutFamily.NDS, false))
    }

    private val key = PerfObstacle(AvoidArea(400f, 0f, 520f, 60f), PerfAutoPlace.KEY) // a key at the top centre
    private val w = 1000f; private val h = 600f; private val pw = 160f; private val ph = 40f

    @Test fun auto_keepsClearOfKeys_nearTheAnchor_buttonsLive() {
        val (x, y) = RecBadgeMath.place(RecBadgeConfig(), w, h, pw, ph, listOf(key), emptyList(), w / 2 to ph / 2, 12f, 6f)
        assertEquals(0.0, PerfAutoPlace.keyOverlap(x, y, pw, ph, listOf(key)), 0.0)
        assertTrue("near the top centre: $x,$y", y < 120f && kotlin.math.abs(x + pw / 2 - w / 2) < 260f)
        assertTrue(RecBadgeMath.buttonsLive(x, y, pw, ph, listOf(key)))
    }

    @Test fun recordingNeverStealsTheLastRowsOfTheLowerScreen() {
        fun live(y: Float, scale: Float = 1f) =
            RecBadgeMath.clearOfStylus(420f, y, pw, ph, listOf(key), 48f, scale)
        assertFalse(live(64f))
        assertFalse(live(84f))
        assertTrue(live(86f))
        assertFalse(live(90f, 1.5f))
        assertTrue(live(99f, 1.5f))
        assertFalse(RecBadgeMath.clearOfStylus(0f,0f,0f,0f,emptyList(),48f,1f))
    }

    @Test fun manual_placeKept_onAKey_buttonsOff() {
        val cfg = RecBadgeConfig(auto = false, x = 0.42f, y = 0f)
        val (x, y) = RecBadgeMath.place(cfg, w, h, pw, ph, listOf(key), emptyList(), w / 2 to ph / 2, 12f, 6f)
        assertEquals(420f, x, 0.01f); assertEquals(0f, y, 0.01f)
        assertFalse("covering a key, the badge takes no touch", RecBadgeMath.buttonsLive(x, y, pw, ph, listOf(key)))
    }

    @Test fun stepsAsideFromBars_placeUnchanged() {
        val bar = AvoidArea(0f, 0f, 1000f, 50f)
        val cfg = RecBadgeConfig(auto = false, x = 0.1f, y = 0f)
        val (_, y) = RecBadgeMath.place(cfg, w, h, pw, ph, emptyList(), listOf(bar), w / 2 to ph / 2, 12f, 6f)
        assertEquals(56f, y, 0.01f)
        assertEquals(0f, cfg.y) // the saved place is untouched
        // clamped inside the layer
        val (cx, cy) = RecBadgeMath.place(RecBadgeConfig(auto = false, x = 1f, y = 1f), w, h, pw, ph, emptyList(), emptyList(), 0f to 0f, 12f, 6f)
        assertEquals(w - pw, cx, 0.01f); assertEquals(h - ph, cy, 0.01f)
    }

    @Test fun panelsAreAvoided_butDoNotSwitchTheButtonsOff() {
        val panel = PerfObstacle(AvoidArea(300f, 0f, 700f, 80f), PerfAutoPlace.NOTE)
        val (x, y) = RecBadgeMath.place(RecBadgeConfig(), w, h, pw, ph, listOf(panel), emptyList(), w / 2 to ph / 2, 12f, 6f)
        assertFalse("clear of the panel", panel.area.hits(x, y, pw, ph))
        assertTrue(RecBadgeMath.buttonsLive(400f, 0f, pw, ph, listOf(panel)))
    }
}
