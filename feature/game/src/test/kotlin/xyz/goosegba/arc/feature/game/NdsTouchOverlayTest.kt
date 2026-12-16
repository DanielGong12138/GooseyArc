// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NdsTouchOverlayTest {
    private fun hard(area: AvoidArea) = PerfObstacle(area, PerfAutoPlace.KEY)

    @Test fun undoKeepsItsPlaceUnlessTheLogicalLowerScreenIsThere() {
        val space = IntSize(360, 720)
        val wanted = IntOffset(130, 64)
        fun place(lcd: AvoidArea) = ndsOverlayPosition(
            space, IntSize(100, 34), wanted, Offset.Zero, 48, 0, listOf(hard(lcd)),
        )
        assertEquals(wanted, place(AvoidArea(0f, 300f, 360f, 570f)))
        val swapped = AvoidArea(0f, 0f, 360f, 270f)
        val at = checkNotNull(place(swapped))
        assertTrue(at.y - 7 >= 270)
        assertFalse(swapped.hits(at.x.toFloat(), at.y - 7f, 100f, 48f))
    }

    @Test fun transparentTouchPaddingCannotCatchTheEdgeOfACustomLcd() {
        // A visible 32 px release button fits at y=64. Its expanded 48 px hit area does not.
        val lcd = hard(AvoidArea(0f, 100f, 500f, 300f))
        val at = checkNotNull(ndsOverlayPosition(
            IntSize(500, 300), IntSize(120, 32), IntOffset(190, 64), Offset.Zero, 48, 0, listOf(lcd),
        ))
        assertTrue(at.y + 32 + 8 <= 100)
    }

    @Test fun toastReservesItsAnimatedPathWithInsetsAndButtons() {
        val origin = Offset(43.5f, 24f)
        val leftLcd = AvoidArea(43.5f, 24f, 450f, 355f)
        val topButton = AvoidArea(450f, 24f, 835f, 99f)
        val at = checkNotNull(ndsOverlayPosition(
            IntSize(800, 340), IntSize(144, 56), IntOffset(14, 10), origin, 48, 8,
            listOf(hard(leftLcd), hard(topButton)),
        ))
        for (shift in 0..8) {
            val x = origin.x + at.x
            val y = origin.y + at.y - shift
            assertFalse(leftLcd.hits(x, y, 144f, 56f))
            assertFalse(topButton.hits(x, y, 144f, 56f))
            assertTrue(x >= origin.x && x + 144 <= origin.x + 800 && y >= origin.y && y + 56 <= origin.y + 340)
        }
    }

    @Test fun noClickableOverlayWhenEveryPossibleTargetIntersectsTheLcd() {
        val full = hard(AvoidArea(0f, 0f, 640f, 480f))
        assertNull(ndsOverlayPosition(
            IntSize(640, 480), IntSize(110, 32), IntOffset(265, 64), Offset.Zero, 48, 0, listOf(full),
        ))
        assertNull(ndsOverlayPosition(
            IntSize(640, 46), IntSize(110, 32), IntOffset.Zero, Offset.Zero, 48, 0, emptyList(),
        ))
    }
}
