// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** E4-A (X-DISPLAY-01): integer scaling, aspect fit and the fallback, for every platform's output size. */
class DisplayFitTest {
    private val sizes = mapOf("GB" to (160 to 144), "GBA" to (240 to 160), "NDS" to (256 to 192))

    private fun assertInside(f: PictureFit, l: Float, t: Float, w: Float, h: Float) {
        assertTrue("left ${f.left} >= $l", f.left >= l - 0.001f)
        assertTrue("top ${f.top} >= $t", f.top >= t - 0.001f)
        assertTrue("right ${f.right} <= ${l + w}", f.right <= l + w + 0.001f)
        assertTrue("bottom ${f.bottom} <= ${t + h}", f.bottom <= t + h + 0.001f)
    }

    @Test fun integer_isOutputTimesTheLargestWholeNumber_centred_andExact() {
        // area, expected n, per platform
        for ((name, s) in sizes) {
            val (sw, sh) = s
            for (area in listOf(1440f to 960f, 1080f to 720f, 2400f to 1080f, 1001f to 999f, 3840f to 2160f, 500f to 1700f)) {
                val f = DisplayFit.fit(0f, 0f, area.first, area.second, sw, sh, ScaleMode.INTEGER)
                val n = minOf((area.first / sw).toInt(), (area.second / sh).toInt())
                if (n < 1) continue
                assertEquals("$name $area", n, f.multiple)
                assertEquals("$name $area width", sw * n, f.width)
                assertEquals("$name $area height", sh * n, f.height)
                assertFalse(f.fallback)
                assertInside(f, 0f, 0f, area.first, area.second)
                // centred: the two margins differ by at most one pixel
                val lr = (area.first.toInt() - f.width); assertTrue(kotlin.math.abs(f.left - (lr - f.left)) <= 1)
                val tb = (area.second.toInt() - f.height); assertTrue(kotlin.math.abs(f.top - (tb - f.top)) <= 1)
            }
        }
    }

    @Test fun integer_keepsTheAspectExactly_neverStretches() {
        for ((_, s) in sizes) for (w in 160..2000 step 37) for (h in 144..1400 step 53) {
            val f = DisplayFit.fit(0f, 0f, w.toFloat(), h.toFloat(), s.first, s.second, ScaleMode.INTEGER)
            if (f.multiple > 0) assertEquals(s.first.toLong() * f.height, s.second.toLong() * f.width)
        }
    }

    @Test fun integer_cap_limitsTheMultiple_butNeverExceedsWhatFits() {
        val f3 = DisplayFit.fit(0f, 0f, 1440f, 960f, 240, 160, ScaleMode.INTEGER, cap = 3)
        assertEquals(3, f3.multiple); assertEquals(720, f3.width); assertEquals(480, f3.height)
        assertEquals(360, f3.left); assertEquals(240, f3.top)
        val f12 = DisplayFit.fit(0f, 0f, 1440f, 960f, 240, 160, ScaleMode.INTEGER, cap = 12)
        assertEquals(6, f12.multiple)
    }

    @Test fun integer_whenOneTimesDoesNotFit_fallsBackToAspectDownscale_andSaysSo() {
        val f = DisplayFit.fit(0f, 0f, 200f, 300f, 240, 160, ScaleMode.INTEGER)
        assertTrue(f.fallback); assertEquals(0, f.multiple)
        assertEquals(200, f.width); assertTrue(f.height in 132..134) // 200 × 160 / 240 = 133.3
        assertInside(f, 0f, 0f, 200f, 300f)
        // NDS lower screen as a small window
        val n = DisplayFit.fit(10f, 20f, 180f, 135f, 256, 192, ScaleMode.INTEGER)
        assertTrue(n.fallback); assertInside(n, 10f, 20f, 180f, 135f)
    }

    @Test fun aspect_isTheBehaviourBeforePhase4() {
        // FrameView before E4-A: k = min(w/sw, h/sh), size truncated, centred with integer division
        for ((_, s) in sizes) for ((w, h) in listOf(1440 to 960, 1083 to 721, 2400 to 1080, 999 to 1500)) {
            val k = minOf(w.toFloat() / s.first, h.toFloat() / s.second)
            val ew = (s.first * k).toInt(); val eh = (s.second * k).toInt()
            val f = DisplayFit.fit(0f, 0f, w.toFloat(), h.toFloat(), s.first, s.second, ScaleMode.ASPECT)
            assertTrue(kotlin.math.abs(f.width - ew) <= 1 && kotlin.math.abs(f.height - eh) <= 1)
            assertEquals(0, f.multiple); assertFalse(f.fallback)
            assertInside(f, 0f, 0f, w.toFloat(), h.toFloat())
        }
    }

    @Test fun fractionalAreas_resultIsWholePixelsInsideTheArea() {
        val f = DisplayFit.fit(12.4f, 7.6f, 770.3f, 578.9f, 256, 192, ScaleMode.INTEGER)
        assertEquals(3, f.multiple) // whole pixels inside: 13..782 (769) × 8..786 (578) → 3×
        assertInside(f, 12.4f, 7.6f, 770.3f, 578.9f)
    }

    @Test fun nds_eachScreenRefittedIndependently_hiddenStaysHidden_aspectUnchanged() {
        val rects = mapOf(NdsScreen.TOP to ScreenRect(0f, 0f, 1200f, 900f), NdsScreen.BOTTOM to ScreenRect(1210f, 0f, 520f, 390f))
        val same = DisplayFit.ndsRects(rects, ScaleMode.ASPECT)
        assertEquals(rects, same)
        val fit = DisplayFit.ndsRects(rects, ScaleMode.INTEGER)
        assertEquals(1024f, fit[NdsScreen.TOP]!!.width); assertEquals(768f, fit[NdsScreen.TOP]!!.height) // 4×
        assertEquals(512f, fit[NdsScreen.BOTTOM]!!.width); assertEquals(384f, fit[NdsScreen.BOTTOM]!!.height) // 2×
        assertTrue(fit[NdsScreen.BOTTOM]!!.left >= 1210f)
        val single = DisplayFit.ndsRects(mapOf(NdsScreen.TOP to null, NdsScreen.BOTTOM to ScreenRect(0f, 0f, 800f, 600f)), ScaleMode.INTEGER)
        assertEquals(null, single[NdsScreen.TOP]); assertEquals(768f, single[NdsScreen.BOTTOM]!!.width)
    }

    @Test fun nds_touchOnTheFittedLowerScreen_mapsCornersAndCentreExactly() {
        val b = DisplayFit.ndsRects(mapOf(NdsScreen.BOTTOM to ScreenRect(100f, 50f, 900f, 675f)), ScaleMode.INTEGER)[NdsScreen.BOTTOM]!!
        assertEquals(768f, b.width) // 3×
        assertEquals(0 to 0, NdsScreens.toCore(b.left, b.top, b))
        assertEquals(255 to 191, NdsScreens.toCore(b.right - 0.01f, b.bottom - 0.01f, b))
        assertEquals(128 to 96, NdsScreens.toCore(b.left + 128 * 3 + 1, b.top + 96 * 3 + 1, b))
        // a point in the margin around the fitted picture is clamped to the edge, never another screen's input
        assertEquals(0 to 0, NdsScreens.toCore(b.left - 20f, b.top - 20f, b))
    }

    @Test fun config_json_roundTrip_andBadInputFallsBack() {
        val c = DisplayConfig(ScaleMode.INTEGER, 4)
        assertEquals(c, DisplayConfig.fromJson(c.toJson()))
        assertEquals(DisplayConfig(), DisplayConfig.fromJson(null))
        assertEquals(DisplayConfig(), DisplayConfig.fromJson("{\"scale\":\"stretch\",\"max\":99}"))
        assertEquals(DisplayConfig(ScaleMode.INTEGER, 0), DisplayConfig.fromJson("{\"scale\":\"integer\",\"max\":-3}"))
        assertEquals("display.GB.land", DisplayConfig.key(LayoutFamily.GB, true))
        assertEquals("display.NDS.port", DisplayConfig.key(LayoutFamily.NDS, false))
    }
}
