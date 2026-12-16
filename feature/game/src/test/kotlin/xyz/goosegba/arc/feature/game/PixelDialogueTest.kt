// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PixelDialogueTest {
    // Independent pixel strokes, including a four-column outline, dotted i
    // and punctuation. No ROM, game image or system font is needed.
    private val strokes = mapOf(
        'H' to intArrayOf(17, 17, 17, 31, 17, 17, 17),
        'I' to intArrayOf(31, 4, 4, 4, 4, 4, 31),
        'A' to intArrayOf(14, 17, 17, 31, 17, 17, 17),
        'O' to intArrayOf(14, 17, 17, 17, 17, 17, 14),
        'C' to intArrayOf(14, 17, 16, 16, 16, 17, 14),
        'c' to intArrayOf(0, 14, 17, 16, 16, 17, 14),
        'a' to intArrayOf(0, 14, 1, 15, 17, 17, 15),
        'i' to intArrayOf(4, 0, 4, 4, 4, 4, 4),
        '!' to intArrayOf(4, 4, 4, 4, 4, 0, 4),
        '?' to intArrayOf(14, 17, 1, 2, 4, 0, 4),
        '2' to intArrayOf(14, 17, 1, 2, 4, 8, 31),
        '.' to intArrayOf(0, 0, 0, 0, 0, 0, 4),
    )

    private fun dialogue(lines: List<String>, scale: Int, narrow: Boolean = false): AssistImage {
        val advance = if (narrow) 5 else 6
        val w = (lines.maxOf { it.length } * advance + 3) * scale
        val h = lines.size * 10 * scale
        val pixels = IntArray(w * h) { -1 }
        for ((r, line) in lines.withIndex()) for ((c, ch) in line.withIndex()) {
            if (ch == ' ') continue
            for ((y, bits) in strokes.getValue(ch).withIndex()) for (x in 0 until advance - 1) {
                val col = if (narrow && x >= 2) x + 1 else x
                if (bits and (16 shr col) == 0) continue
                val left = (1 + c * advance + x) * scale
                val top = (1 + r * 10 + y) * scale
                for (row in top until top + scale) {
                    pixels.fill(0xff101010.toInt(), row * w + left, row * w + left + scale)
                }
            }
        }
        return AssistImage(w, h, pixels)
    }

    @Test fun recognizesPreviouslyUnseenRowsAtIntegerScalesAndBothPolarities() {
        val text = listOf("Hi i2!", "HaHa?", "AiiA.", "CcCc!")
        for (scale in 1..4) {
            val image = dialogue(text, scale)
            for (invert in listOf(false, true)) {
                if (invert) for (i in image.argb.indices) image.argb[i] = image.argb[i] xor 0xffffff
                val box = DialogueRegions.detect(image).single()
                val block = AssistImage(box.width, box.height, AssistRegion.crop(image.argb, image.width, image.height, box))
                assertEquals("scale=$scale invert=$invert", text.joinToString("\n"), GlyphReader.compact(block, "en"))
            }
        }
    }

    @Test fun exactPairsAndNarrowCharactersDoNotNeedSystemFontRendering() {
        assertEquals("HI", GlyphReader.compact(dialogue(listOf("HI"), 1), "en"))
        for (scale in 1..4) {
            assertEquals("AHO", GlyphReader.compact(dialogue(listOf("AHO"), scale, narrow = true), "en"))
        }
    }

    @Test fun inconsistentUpscalingFallsBackWithoutDiscardingPixels() {
        val image = dialogue(listOf("AAH"), 2)
        image.argb[2 * image.width + 4] = -1
        assertNull(GlyphReader.compact(image, "en"))
        assertNull(GlyphReader.compact(dialogue(listOf("AAH"), 1), "zh-CN"))
    }
}
