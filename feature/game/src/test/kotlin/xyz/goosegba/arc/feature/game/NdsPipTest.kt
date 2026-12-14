// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** E4-E (X-DISPLAY-05): picture-in-picture geometry, roles, limits and which screen a finger is on. */
class NdsPipTest {
    private val dp = 2.625f
    private fun cfg(swapped: Boolean = false, custom: Map<NdsScreen, NormScreen> = emptyMap()) = NdsConfig(NdsLayoutKind.PIP, swapped, custom)
    private fun rects(c: NdsConfig, land: Boolean) = if (land) NdsScreens.rects(c, 2400f, 1080f, dp, true) else NdsScreens.rects(c, 1080f, 2400f, dp, false)
    private fun is43(r: ScreenRect) = abs(r.width * 3f / 4f - r.height) < 0.5f
    private fun inside(r: ScreenRect, w: Float, h: Float) = r.left >= -0.5f && r.top >= -0.5f && r.right <= w + 0.5f && r.bottom <= h + 0.5f

    @Test fun p01_defaults_mainLarge_subInTheCornerOfTheMain_both43() {
        for (land in listOf(true, false)) {
            val w = if (land) 2400f else 1080f; val h = if (land) 1080f else 2400f
            val r = rects(cfg(), land)
            val main = r.getValue(NdsScreen.TOP)!!; val sub = r.getValue(NdsScreen.BOTTOM)!!
            assertTrue(is43(main) && is43(sub))
            assertTrue(inside(main, w, h) && inside(sub, w, h))
            // the floating screen lies inside the main picture, at its top-right corner
            assertTrue("sub inside main ($land)", sub.left >= main.left && sub.right <= main.right && sub.top >= main.top && sub.bottom <= main.bottom)
            assertTrue(sub.cx > main.cx && sub.cy < main.cy)
            assertTrue(sub.width < main.width * 0.6f)
            if (land) assertEquals(1080f - 2 * NdsScreens.MARGIN_DP * dp, main.height, 1f) else assertEquals(1080f, main.width, 1f)
        }
    }

    @Test fun p02_swap_changesRolesOnly_placesFollowTheRole() {
        for (land in listOf(true, false)) {
            val a = rects(cfg(), land); val b = rects(cfg(swapped = true), land)
            // swapped: the lower screen is the main picture, the upper screen floats where the floating screen was
            assertEquals(a[NdsScreen.TOP], b[NdsScreen.BOTTOM]); assertEquals(a[NdsScreen.BOTTOM], b[NdsScreen.TOP])
            assertEquals(NdsScreen.BOTTOM, NdsScreens.pipMain(cfg(swapped = true))); assertEquals(NdsScreen.TOP, NdsScreens.pipSub(cfg(swapped = true)))
            // an adjusted floating screen stays the floating screen's place after a swap (kept by role)
            val moved = NormScreen(0.2f, 0.3f, 0.3f)
            val c1 = cfg(custom = mapOf(NdsScreens.slotOf(cfg(), NdsScreen.BOTTOM) to moved))
            val c2 = cfg(swapped = true, custom = c1.custom)
            assertEquals(rects(c1, land)[NdsScreen.BOTTOM], rects(c2, land)[NdsScreen.TOP])
        }
    }

    @Test fun p03_drawOrderAndTouch_topMostScreenTakesTheFinger() {
        for (swapped in listOf(false, true)) {
            val c = cfg(swapped = swapped)
            val r = rects(c, true)
            assertEquals(listOf(NdsScreens.pipMain(c), NdsScreens.pipSub(c)), NdsScreens.drawOrder(c))
            val sub = r.getValue(NdsScreens.pipSub(c))!!; val main = r.getValue(NdsScreens.pipMain(c))!!
            // inside the floating screen: always the floating screen, never the main picture under it
            assertEquals(NdsScreens.pipSub(c), NdsScreens.screenAt(c, r, sub.cx, sub.cy))
            for ((x, y) in listOf(sub.left + 1, sub.top + 1, sub.right - 1, sub.bottom - 1).let { listOf(it[0] to it[1], it[2] to it[1], it[0] to it[3], it[2] to it[3]) })
                assertEquals(NdsScreens.pipSub(c), NdsScreens.screenAt(c, r, x, y))
            // the main picture outside the floating screen
            assertEquals(NdsScreens.pipMain(c), NdsScreens.screenAt(c, r, main.left + 5, main.bottom - 5))
            assertNull(NdsScreens.screenAt(c, r, 2f, 2f))
            // hidden floating screen: no touch area left, the main picture is reached there
            val hidden = r + (NdsScreens.pipSub(c) to null)
            assertEquals(NdsScreens.pipMain(c), NdsScreens.screenAt(c, hidden, sub.cx, sub.cy))
        }
        // the standard layouts keep their behaviour: the lower screen is drawn last
        val side = NdsConfig(NdsLayoutKind.SIDE_BY_SIDE)
        assertEquals(listOf(NdsScreen.TOP, NdsScreen.BOTTOM), NdsScreens.drawOrder(side))
    }

    @Test fun p04_limits_floatingScreenWhollyInside_minAndMaxSize() {
        for (land in listOf(true, false)) {
            val w = if (land) 2400f else 1080f; val h = if (land) 1080f else 2400f
            val c = cfg()
            val sub = NdsScreens.pipSub(c)
            val min = if (land) NdsScreens.PIP_MIN_LAND else NdsScreens.PIP_MIN_PORT
            val max = if (land) NdsScreens.PIP_MAX_LAND else NdsScreens.PIP_MAX_PORT
            // too small, too big, off every edge
            for (n in listOf(NormScreen(0.5f, 0.5f, 0.01f), NormScreen(0.5f, 0.5f, 2f), NormScreen(-1f, -1f, 0.3f), NormScreen(2f, 2f, 0.3f), NormScreen(1f, 0f, 0.5f))) {
                val k = NdsScreens.clampFor(c, sub, n, w, h, land)
                val r = NdsScreens.fromNorm(k, w, h)
                assertTrue("inside $n -> $r", inside(r, w, h))
                assertTrue(k.w >= min - 1e-4f || r.height >= h - 1f); assertTrue(k.w <= max + 1e-4f)
            }
            // stored adjusted places are clamped the same way when drawn
            val r = rects(cfg(custom = mapOf(NdsScreen.BOTTOM to NormScreen(1.5f, -0.4f, 0.05f))), land)[NdsScreen.BOTTOM]!!
            assertTrue(inside(r, w, h) && is43(r))
        }
    }

    @Test fun p05_opacityStoredPerOrientation_defaultFull() {
        assertEquals(100, NdsScreens.pipAlpha(emptyMap(), true))
        assertEquals(60, NdsScreens.pipAlpha(mapOf(NdsScreens.pipAlphaKey(false) to "60"), false))
        assertEquals(100, NdsScreens.pipAlpha(mapOf(NdsScreens.pipAlphaKey(false) to "60"), true))
        assertEquals(NdsScreens.PIP_ALPHA_MIN, NdsScreens.pipAlpha(mapOf(NdsScreens.pipAlphaKey(true) to "5"), true))
        assertEquals(100, NdsScreens.pipAlpha(mapOf(NdsScreens.pipAlphaKey(true) to "x"), true))
        // the layout choice is stored by name in both orientations (a preset-only check never drops it in landscape)
        val p = mapOf(NdsScreens.kindKey(true) to "PIP", NdsScreens.swapKey(true, NdsLayoutKind.PIP) to "true")
        assertEquals(NdsConfig(NdsLayoutKind.PIP, true), NdsScreens.load(p, true))
        assertEquals(NdsScreens.SwapLabel.PIP_SWAP, NdsScreens.swapLabel(cfg()))
    }

    @Test fun p06_hiddenFloatingScreen_keyShowsItAgain() {
        assertEquals(NdsScreens.SwapLabel.PIP_SHOW, NdsScreens.swapLabel(cfg(), pipHidden = true))
        assertEquals(NdsScreens.SwapLabel.PIP_SWAP, NdsScreens.swapLabel(cfg(swapped = true), pipHidden = false))
        // other layouts ignore the PIP hide state
        assertEquals(NdsScreens.SwapLabel.EXCHANGE, NdsScreens.swapLabel(NdsConfig(NdsLayoutKind.STACKED), pipHidden = true))
    }

    @Test fun p07_defaultFloatingScreen_belowTheTopGestureBand() {
        for (land in listOf(true, false)) {
            val sub = rects(cfg(), land)[NdsScreen.BOTTOM]!!
            assertTrue("top ${sub.top} >= 30 dp ($land)", sub.top >= NdsScreens.PIP_SUB_TOP_DP * dp - 0.5f)
            // with a deep cutout, below the cutout too
            val c = if (land) NdsScreens.rects(cfg(), 2400f, 1080f, dp, true, cutTop = 120f) else NdsScreens.rects(cfg(), 1080f, 2400f, dp, false, cutTop = 120f)
            assertTrue(c[NdsScreen.BOTTOM]!!.top >= 120f)
        }
    }

    @Test fun p08_widthRanges_onlyForPip() {
        val c = cfg()
        assertEquals(NdsScreens.PIP_MIN_LAND..NdsScreens.PIP_MAX_LAND, NdsScreens.pipWidthRange(c, NdsScreens.pipSub(c), true))
        assertEquals(NdsScreens.PIP_MIN_PORT..NdsScreens.PIP_MAX_PORT, NdsScreens.pipWidthRange(c, NdsScreens.pipSub(c), false))
        assertEquals(NdsScreens.MAX_W, NdsScreens.pipWidthRange(c, NdsScreens.pipMain(c), true)!!.endInclusive)
        assertNull(NdsScreens.pipWidthRange(NdsConfig(NdsLayoutKind.SIDE_BY_SIDE), NdsScreen.BOTTOM, true))
        // the standard layouts keep their own clamp
        val n = NormScreen(0.5f, 0.5f, 0.02f)
        assertEquals(NdsScreens.clamp(n), NdsScreens.clampFor(NdsConfig(NdsLayoutKind.STACKED), NdsScreen.BOTTOM, n, 1080f, 2400f, false))
    }
}
