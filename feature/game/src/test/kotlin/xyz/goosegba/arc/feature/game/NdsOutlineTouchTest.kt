// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NdsOutlineTouchTest {
    private val pad = KeySlot("DPAD", PadKey.DPAD, null, Offset(128f, 96f), Size(160f, 160f), .55f)

    private fun penWins(
        offset: Offset, key: KeySlot = pad, style: DpadStyle = DpadStyle.OUTLINE,
        cross: Boolean = false, glass: Boolean = false, tilt: Offset = Offset.Zero,
        density: Float = 1f, held: Boolean = false, extra: List<KeySlot> = emptyList(),
    ): Boolean {
        val point = key.center + offset
        val shape = if (PadSkin(style).displayedDpad(cross, glass) == DpadStyle.OUTLINE)
            OutlineDpadGeometry(key, tilt, density) else null
        val blockers = stylusBlockers(listOf(key) + extra, emptySet(), dpadHeld = held, outline = shape, point = point)
        return preferLowerTouch(blockers, point, priority = false)
    }

    @Test fun centreAndDiagonalGapsAreTransparentAtEveryScale() {
        for (scale in listOf(.6f, 1f, 2.5f)) {
            val key = pad.copy(size = pad.size * scale, center = Offset(400f, 310f))
            fun pen(x: Float, y: Float) = penWins(Offset(x, y) * scale, key, density = scale)
            assertTrue(pen(0f, 0f))
            for (x in listOf(-1f, 1f)) for (y in listOf(-1f, 1f)) {
                assertTrue(pen(38f * x, 38f * y))
                assertFalse(pen(46f * x, 0f))
                assertFalse(pen(0f, 46f * y))
                assertFalse(pen(22f * x, 22f * y))
                assertTrue(pen(73f * x, 27f * y))
                assertFalse(pen(70f * x, 24f * y))
            }
        }
    }

    @Test fun strokeAndReboundTrackWhatIsPainted() {
        // With an 80 px radius the inner straight edge is at 19.2 px before the stroke.
        assertTrue(penWins(Offset(18f, 0f)))
        assertFalse(penWins(Offset(18f, 0f), density = 2f))
        assertFalse(penWins(Offset(21f, 0f)))
        assertTrue(penWins(Offset(21f, 0f), tilt = Offset(1f, 0f)))
        assertFalse(penWins(Offset(-16f, 0f), tilt = Offset(1f, 0f)))
    }

    @Test fun heldPadYieldsButOtherVisibleKeysStillBlock() {
        val arm = Offset(0f, -46f)
        assertFalse(penWins(arm))
        assertTrue(penWins(arm, held = true))
        assertTrue(penWins(arm, key = pad.copy(alpha = 0f)))
        val button = KeySlot("A", PadKey.A, null, pad.center, Size(32f, 32f), .55f)
        assertFalse(penWins(Offset.Zero, extra = listOf(button)))
        assertFalse(penWins(Offset.Zero, held = true, extra = listOf(button)))
    }

    @Test fun otherSkinsAndPresetOverridesRetainTheDisc() {
        for (style in DpadStyle.entries.filterNot { it == DpadStyle.OUTLINE })
            assertFalse(style.name, penWins(Offset.Zero, style = style))
        assertFalse(penWins(Offset.Zero, cross = true))
        assertFalse(penWins(Offset.Zero, glass = true))
        assertEquals(pad, hitTest(listOf(pad), pad.center, 1f).single())
    }

    @Test fun strokeStartingInTheGapCanCrossAVisibleArmAndCancel() {
        val pen = NdsPen()
        val config = NdsConfig(NdsLayoutKind.SINGLE, swapped = true)
        val screens = mapOf(NdsScreen.BOTTOM to ScreenRect(0f, 0f, 256f, 192f))
        assertTrue(penWins(Offset.Zero))
        fun dispatch(phase: Int, y: Float) = pen.dispatch(1L, phase, 128f, y, config, screens, true, 0f)
        dispatch(0, 96f)
        assertEquals(NdsPen.Sample(128, 96, true), pen.sample())
        dispatch(1, 50f)
        assertEquals(NdsPen.Sample(128, 50, true), pen.sample())
        dispatch(3, 50f)
        assertFalse(pen.sample().down)
    }
}
