// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.*
import org.junit.Test

class ScaleAreasTest {
    private val integer = DisplayConfig(scale = ScaleMode.INTEGER)

    @Test fun fractionalOriginsUseTheActualLowerScreenAndExcludeHiddenPip() {
        for ((x, y) in listOf(10.5f to 20f, 10f to 20.5f)) {
            val shown = mapOf(NdsScreen.TOP to null, NdsScreen.BOTTOM to ScreenRect(x, y, 512f, 384f))
            val lower = DisplayFit.ndsRects(shown, ScaleMode.INTEGER).getValue(NdsScreen.BOTTOM)!!
            val areas = ScaleAreas.nds(shown)
            val (screen, fit) = areas.fits(integer).single()
            assertEquals(NdsScreen.BOTTOM, screen)
            assertEquals(lower, fit.toScreenRect())
            assertEquals(1, fit.multiple)
            assertEquals(1, areas.maxMultiple)
            assertEquals(mapOf(1 to 1f), areas.factors(integer))
            assertEquals(0 to 0, NdsScreens.toCore(lower.left, lower.top, fit.toScreenRect()))
            assertEquals(255 to 191, NdsScreens.toCore(lower.right - 0.1f, lower.bottom - 0.1f, fit.toScreenRect()))
        }
    }

    @Test fun capAndSmallScreenFallbackMatchBothDrawnRectsRegardlessOfOrder() {
        val shown = mapOf(
            NdsScreen.BOTTOM to ScreenRect(20.25f, 410f, 256f, 192f),
            NdsScreen.TOP to ScreenRect(350f, 18f, 768f, 576f),
        )
        val areas = ScaleAreas.nds(shown)
        val capped = integer.copy(maxMultiple = 2)
        val drawn = DisplayFit.ndsRects(shown, capped.scale, capped.maxMultiple)
        val fits = areas.fits(capped).toMap()
        assertEquals(3, areas.maxMultiple)
        assertEquals(2, fits.getValue(NdsScreen.TOP).multiple)
        assertTrue(fits.getValue(NdsScreen.BOTTOM).fallback)
        assertEquals(drawn, fits.mapValues { it.value.toScreenRect() })
        assertEquals(mapOf(0 to 2f, 1 to drawn.getValue(NdsScreen.BOTTOM)!!.width / 256f), areas.factors(capped))
    }

    @Test fun aspectKeepsFractionalNdsWidthWhileSingleScreenUsesFrameViewFit() {
        val aspect = DisplayConfig(scale = ScaleMode.ASPECT)
        val shown = mapOf(NdsScreen.TOP to ScreenRect(52.5f, 6.5f, 511.5f, 383.625f), NdsScreen.BOTTOM to null)
        assertEquals(mapOf(0 to 511.5f / 256f), ScaleAreas.nds(shown).factors(aspect))
        val single = ScaleAreas(listOf(null to ScreenRect(0f, 0f, 1200f, 750f)), 240, 160)
        assertEquals(mapOf(0 to 1125f / 240f), single.factors(aspect))
        assertEquals(4, single.maxMultiple)
        assertEquals(mapOf(0 to 4f), single.factors(integer))
    }
}
