// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NdsPixelTouchTest {
    private val button = KeySlot("A", PadKey.A, null, Offset(128f, 96f), Size(160f, 160f), .55f)
    private val turbo = button.copy(id = "turbo", key = null,
        custom = CustomKey("turbo", CustomKind.TURBO, 1, "Turbo", Placement(.5f, .5f)))

    private fun wins(
        offset: Offset, key: KeySlot = button, held: Set<String> = emptySet(),
        more: List<KeySlot> = emptyList(), depth: ((String) -> Float?)? = { 0f },
    ): Boolean {
        val point = key.center + offset
        val blockers = stylusBlockers(listOf(key) + more, held, point = point, pixelDepth = depth)
        return preferLowerTouch(blockers, point, priority = false)
    }

    @Test fun transparentCapsAndStepsPassThroughWhilePaintedPixelsRemainButtons() {
        val faces = listOf(PadKey.A, PadKey.B, PadKey.X, PadKey.Y).map { button.copy(key = it, id = it.name) }
        for (base in faces + turbo) for (scale in listOf(.6f, 1f, 2.5f)) {
            val key = base.copy(size = base.size * scale, center = Offset(351f, 431f))
            fun pen(x: Float, y: Float) = wins(Offset(x, y) * scale, key)
            for (sign in listOf(-1f, 1f)) {
                assertTrue(pen(0f, sign * 66f))
                assertTrue(pen(40f, sign * 44f))
                assertTrue(pen(-61f, sign * 30f))
                assertFalse(pen(22f, sign * 45f))
                assertFalse(pen(54f, sign * 30f))
                assertFalse(pen(68f, sign * 18f))
            }
            assertTrue(pen(-38f, 44f))
            assertFalse(pen(-38f, -44f)) // top-left highlight
        }
    }

    @Test fun pressAndReboundMoveTheVisibleCap() {
        assertFalse(wins(Offset(0f, -48f)))
        assertTrue(wins(Offset(0f, -48f), depth = { 1f }))
        assertFalse(wins(Offset(0f, 53f), depth = { 1f }))
        assertTrue(wins(Offset(0f, 50f), depth = { -.25f }))
    }

    @Test fun stickerOrdinarySkinsAndActionKeysRetainTheirOriginalTargets() {
        val clear = Offset(0f, -66f)
        assertFalse(wins(clear, depth = null))
        assertFalse(wins(clear, depth = { null }))
        for (key in listOf(PadKey.MENU, PadKey.REWIND, PadKey.DPAD)) {
            assertFalse(wins(clear, button.copy(key = key, id = key.name)))
        }
        assertEquals(button, hitTest(listOf(button), button.center + clear, 1f).single())
    }

    @Test fun heldFacesYieldButAnotherVisibleKeyStillWins() {
        assertTrue(wins(Offset.Zero, held = setOf(button.id)))
        assertTrue(wins(Offset.Zero, turbo, held = setOf(turbo.id)))
        assertFalse(wins(Offset.Zero, held = setOf(button.id), more = listOf(turbo)))
        assertFalse(wins(Offset(0f, -66f), more = listOf(turbo.copy(center = Offset(128f, 30f)))))
        assertTrue(wins(Offset.Zero, button.copy(alpha = 0f)))
    }

    @Test fun strokeStartingInTheGapCanCrossTheButtonAndLift() {
        val pen = NdsPen()
        val layout = NdsConfig(NdsLayoutKind.SINGLE, swapped = true)
        val bottom = mapOf(NdsScreen.BOTTOM to ScreenRect(0f, 0f, 256f, 192f))
        fun dispatch(phase: Int, y: Float) = pen.dispatch(8L, phase, 128f, y, layout, bottom, true, 0f)
        assertTrue(wins(Offset(0f, -66f)))
        dispatch(0, 30f)
        assertEquals(NdsPen.Sample(128, 30, true), pen.sample())
        dispatch(1, 96f)
        assertEquals(NdsPen.Sample(128, 96, true), pen.sample())
        dispatch(2, 96f)
        assertFalse(pen.sample().down)
    }
}
