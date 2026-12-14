// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 7 / E7 (X-TOOL-02): the screen-area picker's arithmetic (AssistRegion.kt). */
class AssistRegionTest {
    private val gba = PxRect(0, 0, 240, 160)

    @Test fun views_ndsSplitsTheStackedFrame_othersShowTheWholeFrame() {
        assertEquals(listOf(AssistView.WHOLE), AssistRegion.views(dual = false))
        assertEquals(listOf(AssistView.TOP, AssistView.BOTTOM, AssistView.WHOLE), AssistRegion.views(dual = true))
        // NDS: 256 × 384, top screen first (DualScreenView draws rows i * h/2 … (i + 1) * h/2)
        assertEquals(PxRect(0, 0, 256, 192), AssistRegion.viewRect(256, 384, true, AssistView.TOP))
        assertEquals(PxRect(0, 192, 256, 384), AssistRegion.viewRect(256, 384, true, AssistView.BOTTOM))
        assertEquals(PxRect(0, 0, 256, 384), AssistRegion.viewRect(256, 384, true, AssistView.WHOLE))
        // single screen: the split is ignored
        assertEquals(gba, AssistRegion.viewRect(240, 160, false, AssistView.TOP))
        // odd height: the last row is not part of either screen
        assertEquals(PxRect(0, 2, 4, 4), AssistRegion.viewRect(4, 5, true, AssistView.BOTTOM))
    }

    @Test fun clamp_ordersCutsAndKeepsOnePixel() {
        assertEquals(PxRect(10, 20, 30, 40), AssistRegion.clamp(PxRect(30, 40, 10, 20), gba))
        assertEquals(PxRect(0, 0, 240, 160), AssistRegion.clamp(PxRect(-5, -9, 999, 999), gba))
        assertEquals(PxRect(239, 159, 240, 160), AssistRegion.clamp(PxRect(500, 500, 600, 600), gba))
        assertEquals(PxRect(5, 5, 6, 6), AssistRegion.clamp(PxRect(5, 5, 5, 5), gba))
        val bottom = PxRect(0, 192, 256, 384)
        assertEquals(PxRect(0, 192, 10, 200), AssistRegion.clamp(PxRect(0, 0, 10, 200), bottom))
    }

    @Test fun toFrame_scalesAndStaysInsideTheView() {
        // a 480 × 320 picture of the GBA frame: 2 view px per frame px
        assertEquals(PxPoint(0, 0), AssistRegion.toFrame(0f, 0f, 480f, 320f, gba))
        assertEquals(PxPoint(10, 5), AssistRegion.toFrame(21f, 11f, 480f, 320f, gba))
        assertEquals(PxPoint(239, 159), AssistRegion.toFrame(480f, 320f, 480f, 320f, gba))
        assertEquals(PxPoint(0, 0), AssistRegion.toFrame(-30f, -30f, 480f, 320f, gba))
        // NDS bottom screen: view y 0 is frame row 192
        val bottom = PxRect(0, 192, 256, 384)
        assertEquals(PxPoint(128, 192 + 96), AssistRegion.toFrame(256f, 192f, 512f, 384f, bottom))
        // nothing laid out yet
        assertEquals(PxPoint(0, 192), AssistRegion.toFrame(5f, 5f, 0f, 0f, bottom))
    }

    @Test fun toView_isTheInverseForDrawing() {
        val v = AssistRegion.toView(PxRect(10, 20, 30, 40), 480f, 320f, gba)
        assertEquals(ViewRect(20f, 40f, 60f, 80f), v)
        val bottom = PxRect(0, 192, 256, 384)
        assertEquals(ViewRect(0f, 0f, 512f, 384f), AssistRegion.toView(bottom, 512f, 384f, bottom))
    }

    @Test fun corners_moveAndDragMode() {
        assertEquals(PxRect(10, 5, 21, 16), AssistRegion.fromCorners(PxPoint(20, 15), PxPoint(10, 5), gba))
        assertEquals(PxRect(7, 7, 8, 8), AssistRegion.fromCorners(PxPoint(7, 7), PxPoint(7, 7), gba))
        val sel = PxRect(10, 10, 50, 30)
        assertEquals(PxRect(15, 13, 55, 33), AssistRegion.move(sel, 5, 3, gba))
        // stops at the edges, size kept
        assertEquals(PxRect(200, 140, 240, 160), AssistRegion.move(sel, 1000, 1000, gba))
        assertEquals(PxRect(0, 0, 40, 20), AssistRegion.move(sel, -1000, -1000, gba))
        assertTrue(AssistRegion.dragMoves(sel, PxPoint(20, 20), gba))
        assertFalse(AssistRegion.dragMoves(sel, PxPoint(60, 20), gba))
        // the whole view is never "moved": a drag draws a new box
        assertFalse(AssistRegion.dragMoves(gba, PxPoint(20, 20), gba))
    }

    @Test fun crop_copiesTheSelectedRows() {
        val w = 4; val h = 3
        val px = IntArray(w * h) { it }
        assertArrayEquals(intArrayOf(5, 6, 9, 10), AssistRegion.crop(px, w, h, PxRect(1, 1, 3, 3)))
        assertArrayEquals(px, AssistRegion.crop(px, w, h, PxRect(0, 0, 4, 3)))
        assertArrayEquals(intArrayOf(11), AssistRegion.crop(px, w, h, PxRect(9, 9, 12, 12)))
    }

    @Test fun engines_sayNotProvided() {
        assertFalse(UnavailableTextRecognizer.available)
        assertFalse(UnavailableTranslator.available)
    }
}
