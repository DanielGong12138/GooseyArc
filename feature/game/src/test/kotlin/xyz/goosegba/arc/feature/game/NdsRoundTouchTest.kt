// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NdsRoundTouchTest {
    private val button = KeySlot("A", PadKey.A, null, Offset(128f, 96f), Size(160f, 160f), .55f)
    private val styles = listOf(KeyStyle.RUBBER, KeyStyle.RUBBER_CONCAVE, KeyStyle.SHAPES,
        KeyStyle.WARM_PAIR, KeyStyle.COLOR_LETTERS, KeyStyle.OUTLINE)

    private fun penWins(
        style: KeyStyle, offset: Offset, key: KeySlot = button, density: Float = 2f,
        held: Set<String> = emptySet(), extra: List<KeySlot> = emptyList(),
        depth: (String) -> Float? = { 0f },
    ): Boolean {
        val point = key.center + offset
        val blockers = stylusBlockers(listOf(key) + extra, held, point = point,
            pixelDepth = depth, keyStyle = style, density = density)
        return preferLowerTouch(blockers, point, priority = false)
    }

    @Test fun outerRimPassesToLowerLcdButSolidCapRemainsClickable() {
        val turbo = button.copy(id = "turbo", key = null,
            custom = CustomKey("turbo", CustomKind.TURBO, 1, "Turbo", Placement(.5f, .5f)))
        val faces = listOf(PadKey.A, PadKey.B, PadKey.X, PadKey.Y).map { button.copy(key = it, id = it.name) }
        val failures = mutableSetOf<KeyStyle>()
        for (base in faces + turbo) for (scale in listOf(.6f, 1f, 2.5f)) for (style in styles) {
            val key = base.copy(size = base.size * scale)
            for (direction in listOf(-1f, 1f)) {
                if (!penWins(style, Offset(direction * 77f * scale, 0f), key)) failures += style
                assertFalse(penWins(style, Offset(direction * 67f * scale, 0f), key))
            }
        }
        assertTrue("Transparent rims still blocking: $failures", failures.isEmpty())
    }

    @Test fun outlineStrokeUsesScreenDensityAndTheMovingCapUsesPressDepth() {
        val edge = Offset(72f, 0f)
        assertFalse(penWins(KeyStyle.OUTLINE, edge, density = 2f))
        assertTrue(penWins(KeyStyle.OUTLINE, edge, density = 1f))
        assertTrue(penWins(KeyStyle.OUTLINE, edge) { 1f })
        val top = Offset(0f, -71f)
        for (style in styles - KeyStyle.OUTLINE) {
            assertFalse(penWins(style, top))
            assertTrue(penWins(style, top) { 1f })
        }
        assertFalse(penWins(KeyStyle.RUBBER, Offset(0f, 79f)) { 1f })
        assertFalse(penWins(KeyStyle.SHAPES, Offset(0f, -73f)) { -.25f })
    }

    @Test fun stickerAndAnotherVisibleKeyRetainTheirTargetsWhileAHeldFaceYields() {
        val gap = Offset(77f, 0f)
        val second = button.copy(id = "X", key = PadKey.X, center = button.center + gap)
        for (style in styles) {
            assertFalse(penWins(style, gap) { null })
            assertFalse(penWins(style, gap, extra = listOf(second)))
            assertTrue(penWins(style, Offset.Zero, held = setOf("A")))
        }
        assertFalse(penWins(KeyStyle.GOOSEY, gap))
        assertEquals(button, hitTest(listOf(button), button.center + gap, 2f).single())
    }

    @Test fun swappedLowerScreenOwnsTheStrokeCrossingTheCap() {
        val pen = NdsPen()
        val layout = NdsConfig(NdsLayoutKind.SINGLE, swapped = true)
        val rects = mapOf(NdsScreen.BOTTOM to ScreenRect(0f, 0f, 256f, 192f))
        fun send(phase: Int, x: Float) = pen.dispatch(8L, phase, x, 96f, layout, rects, true, 0f)
        if (penWins(KeyStyle.OUTLINE, Offset(77f, 0f))) send(0, 205f)
        assertEquals(NdsPen.Sample(205, 96, true), pen.sample())
        send(1, 204f)
        assertEquals(NdsPen.Sample(204, 96, true), pen.sample())
        send(1, 128f)
        assertEquals(NdsPen.Sample(128, 96, true), pen.sample())
        send(2, 128f)
        assertFalse(pen.sample().down)
    }
}
