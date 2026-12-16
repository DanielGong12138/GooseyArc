// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Test

class DetachedTailTest {
    private val normal = listOf(PxRect(4, 2, 17, 11))
    private fun panel(
        darkText: Boolean = true, height: Int = 20, draw: (put: (Int, Int, Int) -> Unit) -> Unit,
    ): AssistImage {
        val paper = if (darkText) 232 else 23
        val pixels = IntArray(32 * height) { paper * 0x010101 }
        fun put(x: Int, y: Int, ink: Int) {
            pixels[y * 32 + x] = (paper + if (darkText) -ink else ink) * 0x010101
        }
        // Two hand-drawn open forms with the same baseline.
        for (x in listOf(5, 12)) for (y in 3..9) {
            if (y == 3 || y == 9) for (i in 0..3) put(x + i, y, 190)
            else put(x, y, 190)
        }
        draw(::put)
        return AssistImage(32, height, pixels)
    }

    @Test fun faintConnectionAndTwoRowTailSurviveBothPolarities() {
        for (dark in listOf(true, false)) for (bend in -1..1) {
            val image = panel(dark) { put ->
                put(14, 10, 17)
                put(14, 11, 156)
                put(14 + bend, 12, 124)
            }
            val box = DialogueRegions.detect(image).single()
            assertEquals(PxRect(4, 2, 17, 14), box)
            val bits = requireNotNull(GlyphReader.mask(image))
            val bands = GlyphReader.spans(box.height) { dy ->
                (box.left until box.right).any { x -> bits[(box.top + dy) * image.width + x] }
            }
            assertEquals(listOf(1..10), GlyphReader.joinDots(bands))
        }
    }

    @Test fun clippedPanelDoesNotReadPastLastPixel() {
        for (height in 10..13) {
            val image = panel(height = height) { put ->
                if (height > 10) put(14, 10, 19)
                if (height > 11) put(14, 11, 160)
                if (height > 12) put(13, 12, 150)
            }
            val expected = if (height == 13) height else minOf(height, 11)
            assertEquals(listOf(PxRect(4, 2, 17, expected)), DialogueRegions.detect(image))
        }
    }

    @Test fun avoidNoiseBordersAndUnrelatedInk() {
        for (kind in 0..6) {
            val image = panel { put ->
                if (kind != 0) put(14, 10, 17)
                put(14, 11, 156)
                if (kind != 1) put(if (kind == 2) 10 else 13, 12, 124)
                when (kind) {
                    3 -> put(13, 13, 176)
                    4 -> for (x in 1..30) put(x, 11, 180)
                    5 -> put(6, 12, 170)
                    6 -> put(6, 11, 170)
                }
            }
            assertEquals("kind $kind", normal, DialogueRegions.detect(image))
        }
    }
}
