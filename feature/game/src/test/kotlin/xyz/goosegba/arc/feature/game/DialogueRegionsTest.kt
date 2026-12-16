// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DialogueRegionsTest {
    private val dark = 0xff102030.toInt()
    private val light = 0xfff4faef.toInt()
    private val image = AssistImage(240, 160, IntArray(240 * 160) { dark })

    private fun fill(left: Int, top: Int, right: Int, bottom: Int, colour: Int) {
        for (y in top until bottom) image.argb.fill(colour, y * image.width + left, y * image.width + right)
    }

    // Hand-drawn 5 x 7 "HI"; no Android graphics or system font required.
    private fun hi(x: Int, y: Int, colour: Int = light, scale: Int = 1) {
        val rows = listOf("10001011111", "10001000100", "10001000100", "11111000100",
            "10001000100", "10001000100", "10001011111")
        for ((j, row) in rows.withIndex()) for (i in row.indices) {
            if (row[i] == '1') fill(x + i * scale, y + j * scale, x + (i + 1) * scale, y + (j + 1) * scale, colour)
        }
    }

    @Test fun enclosedTinyCounterInsideAGlyphDoesNotInventASecondTextBox() {
        // A 7x6 bright stroke with two dark holes inside a much wider row.
        hi(8, 20)
        fill(21, 20, 28, 26, light)
        fill(22, 21, 23, 26, dark)
        fill(25, 21, 26, 26, dark)
        hi(30, 20)
        assertEquals(listOf(PxRect(7, 19, 42, 28)), DialogueRegions.detect(image))
    }

    @Test fun wideDoubleStrokeWithinALineIsNotANewPanel() {
        hi(8, 20, scale = 2)
        fill(32, 22, 43, 29, light)
        fill(34, 23, 35, 29, dark)
        fill(39, 23, 40, 29, dark)
        hi(45, 20, scale = 2)
        assertEquals(listOf(PxRect(7, 19, 68, 35)), DialogueRegions.detect(image))
    }

    @Test fun longestPanelSpansAndLastPixelAreAddressable() {
        val pixels = IntArray(1024 * 1024) { dark }
        repeat(7) { y ->
            for (x in 1000..1010 step 2) pixels[(y + 1006) * 1024 + x] = light
        }
        pixels[pixels.lastIndex] = light
        val panel = AssistImage(1024, 1024, pixels)
        assertEquals(listOf(PxRect(999, 1005, 1012, 1014)), DialogueRegions.detect(panel))
    }

    @Test fun texturedDialogueAndSolidFooterAreBothRetainedInEitherPolarity() {
        for (paper in listOf(light, dark)) {
            val ink = if (paper == light) dark else light
            for (y in 0 until 124) for (x in 0 until 240) {
                val grain = ((x / 2 + y / 3) % 2 * 18 + x % 5) * 0x010101
                image.argb[y * 240 + x] = if (paper == light) paper - grain else paper + grain
            }
            fill(0, 124, 240, 160, ink)
            hi(20, 9, ink)
            hi(35, 9, ink)
            hi(20, 19, ink)
            hi(35, 19, ink)
            hi(24, 138, paper)
            assertEquals(listOf(PxRect(19, 8, 47, 27), PxRect(23, 137, 36, 146)),
                DialogueRegions.detect(image))
        }
    }

    @Test fun detachedLeadingSpeckDoesNotExtendTheTextOnDitheredPaper() {
        for (i in image.argb.indices) image.argb[i] = dark + (i % 2 + (i / 240) % 2) % 2 * 0x141414
        hi(21, 20, light, scale = 2)
        hi(47, 20, light, scale = 2)
        fill(16, 19, 17, 20, light)
        val b = DialogueRegions.detect(image).single()
        assertEquals(20, b.left)
        assertEquals(70, b.right)
    }

    @Test fun compactBoundsOnPlainBackground() {
        hi(60, 112)
        assertEquals(listOf(PxRect(59, 111, 72, 120)), DialogueRegions.detect(image))
    }

    @Test fun groupsShortLineBreaksButSeparatesColumnsAndDistantMenus() {
        hi(10, 6)
        hi(25, 6)
        hi(160, 6)
        hi(12, 16)
        hi(160, 16)
        hi(10, 48)
        assertEquals(listOf(PxRect(9, 5, 37, 24), PxRect(159, 5, 172, 24), PxRect(9, 47, 22, 56)),
            DialogueRegions.detect(image))
    }

    @Test fun oppositePolarityPanelsOnTexturedScene() {
        for (i in image.argb.indices) image.argb[i] = 0xff000000.toInt() or (i * 7919 and 0xffffff)
        fill(8, 96, 208, 152, light)
        fill(150, 5, 235, 90, dark)
        hi(14, 103, dark, scale = 2)
        hi(14, 123, dark, scale = 2)
        hi(182, 32)
        assertEquals(listOf(PxRect(181, 31, 194, 40), PxRect(13, 102, 37, 138)), DialogueRegions.detect(image))
    }

    @Test fun keepsFullCharacterWordSpacesOnGradientScene() {
        for (i in image.argb.indices) {
            val x = (i % image.width) / 8
            val y = (i / image.width) / 8
            image.argb[i] = 0xff000020.toInt() or (x shl 19) or (y shl 11)
        }
        fill(12, 98, 228, 156, dark)
        for (y in listOf(109, 130)) {
            hi(28, y, scale = 2)
            hi(64, y, scale = 2)
        }
        assertEquals(listOf(PxRect(27, 108, 87, 145)), DialogueRegions.detect(image))
    }

    @Test fun clipsAtFrameEdges() {
        hi(0, 0)
        hi(229, 153)
        assertEquals(listOf(PxRect(0, 0, 12, 8), PxRect(228, 152, 240, 160)), DialogueRegions.detect(image))
    }

    @Test fun rejectsLowContrastBarsBlankAndMalformedFrames() {
        assertTrue(DialogueRegions.detect(image).isEmpty())
        hi(34, 81, 0xff334445.toInt())
        fill(10, 40, 30, 51, light)
        fill(33, 40, 58, 51, light)
        assertTrue(DialogueRegions.detect(image).isEmpty())
        assertTrue(DialogueRegions.detect(AssistImage(240, 160, IntArray(0))).isEmpty())
        assertTrue(DialogueRegions.detect(AssistImage(Int.MAX_VALUE, Int.MAX_VALUE, IntArray(1))).isEmpty())
    }

    @Test fun retainsEveryPanelOnADenseMenuInReadingOrder() {
        val expected = List(24) { index ->
            val x = 8 + index % 6 * 40
            val y = 10 + index / 6 * 38
            fill(x - 3, y - 2, x + 14, y + 9, light)
            hi(x, y, dark)
            PxRect(x - 1, y - 1, x + 12, y + 8)
        }
        assertEquals(expected, DialogueRegions.detect(image))
    }

    // ASSERTION-CHANGE: the old 12-block cut dropped half of the 24 panels
    // above. Use 72 candidates to verify the scanner's actual bound of 64.
    @Test fun capsNumberOfOcrRequestsInReadingOrder() {
        repeat(9) { row -> repeat(8) { hi(5 + it * 29, 10 + row * 16) } }
        val blocks = DialogueRegions.detect(image)
        assertEquals(64, blocks.size)
        assertEquals(PxRect(4, 9, 17, 18), blocks.first())
        assertEquals(PxRect(207, 121, 220, 130), blocks.last())
    }

    @Test fun splitsSixteenConnectedRowsWithoutCuttingOrDroppingTheLastLine() {
        repeat(16) { row -> repeat(14) { hi(5 + it * 12, 2 + row * 10) } }
        assertEquals(listOf(PxRect(4, 1, 173, 120), PxRect(4, 121, 173, 160)),
            DialogueRegions.detect(image))
    }

    @Test fun splitsDenseRowsBeforeTheTranslationLengthLimit() {
        // 48 narrow capital I glyphs per row. Ten rows plus nine line breaks fit.
        repeat(12) { row ->
            val y = 2 + row * 10
            repeat(48) {
                val x = 5 + it * 4
                fill(x, y, x + 3, y + 1, light)
                fill(x + 1, y + 1, x + 2, y + 6, light)
                fill(x, y + 6, x + 3, y + 7, light)
            }
        }
        assertEquals(listOf(PxRect(4, 1, 197, 100), PxRect(4, 101, 197, 120)),
            DialogueRegions.detect(image))
    }

    @Test fun interiorOfBlockCapitalDoesNotBecomeASecondTextPanel() {
        // The top and stem of a pixel J form a connected shape with two thin
        // stripes of negative space, which must not receive their own OCR job.
        for (scale in 1..3) {
            image.argb.fill(dark)
            hi(10, 30, scale = scale)
            val x = 10 + 12 * scale
            val glyph = intArrayOf(7, 2, 2, 2, 2, 18, 12)
            for ((row, bits) in glyph.withIndex()) for (col in 0..4) {
                if (bits and (16 shr col) != 0) fill(x + col * scale, 30 + row * scale,
                    x + (col + 1) * scale, 30 + (row + 1) * scale, light)
            }
            hi(x + 6 * scale, 30, scale = scale)
            assertEquals(listOf(PxRect(9, 29, x + 17 * scale + 1, 31 + 7 * scale)), DialogueRegions.detect(image))
        }
    }
}
