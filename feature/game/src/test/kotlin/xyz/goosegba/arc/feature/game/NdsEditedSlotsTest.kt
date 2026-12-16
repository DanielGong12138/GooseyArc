// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class NdsEditedSlotsTest {
    private val bottom = NdsScreen.BOTTOM
    private val top = NdsScreen.TOP
    private val places = mapOf(top to NormScreen(.72f, .62f, .33f), bottom to NormScreen(.25f, .25f, .29f))
    private val config = NdsConfig(NdsLayoutKind.SIDE_BY_SIDE, swapped = true, custom = places)
    private val target = ScreenRect(300f, 180f, 400f, 300f)

    @Test fun savedFractionFollowsTheDrawnPixelsInSplitWindow() {
        val stored = NormScreen(.7f, .5f, .3f).encode()
        val r = NdsScreens.fromNorm(checkNotNull(NormScreen.decode(stored)), 1500f, 1080f)
        assertEquals(128 to 96, NdsScreens.toCore(1050f, 540f, r))
        // Test every native pixel centre, including each edge of the LCD.
        for (y in 0..191) for (x in 0..255) {
            val px = 825f + (x + .5f) * 450f / 256
            val py = 371.25f + (y + .5f) * 337.5f / 192
            assertEquals(x to y, NdsScreens.toCore(px, py, r))
        }
    }

    @Test fun editedLowerLcdUpdatesPhysicalSlotOnly() {
        val edited = NdsScreens.applyEdits(config, mapOf(bottom to target), emptyMap(), 1000f, 660f, true)
        assertEquals(mapOf(top to NormScreen(.5f, .5f, .4f), bottom to places[bottom]), edited.custom)
        assertEquals(places[top], config.custom[top])
    }

    @Test fun resetRemovesOnlyTheSelectedSlot() {
        for (value in listOf(null, target)) {
            val edited = NdsScreens.applyEdits(config, mapOf(bottom to value), mapOf(bottom to target), 1000f, 660f, true)
            assertEquals(places - top, edited.custom)
        }
    }

    @Test fun singleLowerLcdPreservesHiddenTop() {
        val single = config.copy(kind = NdsLayoutKind.SINGLE)
        val edited = NdsScreens.applyEdits(single, mapOf(bottom to null), emptyMap(), 1000f, 660f, true)
        assertEquals(places - bottom, edited.custom)
    }

    @Test fun noMeasurementOrChangeKeepsOriginalPositions() {
        assertSame(config, NdsScreens.applyEdits(config, emptyMap(), emptyMap(), 1000f, 660f, true))
        assertSame(config, NdsScreens.applyEdits(config, mapOf(bottom to target), emptyMap(), 0f, 660f, true))
    }
}
