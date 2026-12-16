// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ShadowGlyphsTest {
    // Two lines of abstract cells. The shadow fills the single-row
    // gap. Draw all the shadows first so that overlapping strokes stay intact.
    private fun panel(
        paper: Int, ink: Int, shade: Int, padding: Int = 1, step: Int = 12, w: Int = 50,
    ): AssistImage {
        val h = 2 * (step + 1 + padding)
        val pixels = IntArray(w * h) { paper }
        for (offset in 1 downTo 0) {
            for (row in 0..1) for (cell in 0 until w / step) {
                val start = (padding + row * (step + 1) + offset) * w + 1 + cell * step + offset
                for (y in 0 until step) for (x in 0 until step - 2) {
                    if (x % 3 == 0 || y == 3 + cell) {
                        pixels[start + y * w + x] = if (offset == 0) ink else shade
                    }
                }
            }
        }
        return AssistImage(w, h, pixels)
    }

    private fun AssistImage.match(color: Int) = BooleanArray(argb.size) { argb[it] == color }

    @Test fun shortPairsReachTheBitmapProbeWithOrWithoutTheOptionalPixelReader() {
        val ink = 0xff101010.toInt()
        for (width in 16..23) {
            val image = panel(-1, ink, 0xff555555.toInt(), step = 8, w = width)
            val mask = requireNotNull(GlyphReader.mask(image))
            for (hasPixel in listOf(false, true)) {
                val result = readPanelText(image, GameLanguage.AUTO, hasPixel,
                    bitmap = {
                        val restored = requireNotNull(WideGlyphs.shadowInk(image.argb, width, mask))
                        assertArrayEquals(image.match(ink), restored)
                        "exact"
                    },
                    pixel = { error("unexpected pixel fallback at width $width") },
                    monospace = { error("unexpected monospace fallback at width $width") },
                )
                assertEquals("exact", result)
            }
        }
    }

    @Test fun aMissPreservesReaderOrderWithoutRetryingOrRequiringThePixelModel() {
        fun trace(image: AssistImage, hasPixel: Boolean, language: String = GameLanguage.AUTO): String {
            val calls = StringBuilder()
            assertNull(readPanelText(image, language, hasPixel,
                bitmap = { calls.append('B'); null },
                pixel = { calls.append('P'); null },
                monospace = { calls.append('M'); null },
            ))
            return calls.toString()
        }
        fun sample(w: Int) = panel(-1, 0xff101010.toInt(), 0xff555555.toInt(), step = 8, w = w)
        assertEquals("M", trace(sample(15), false))
        assertEquals("BMP", trace(sample(23), true))
        assertEquals("BM", trace(sample(24), false))
        assertEquals("BPM", trace(sample(24), true))
        assertEquals("PM", trace(sample(24), true, "en"))
        val varied = sample(24)
        varied.argb[1] = 0xff336699.toInt()
        assertEquals("PM", trace(varied, true))
        assertEquals("M", trace(varied, false))
    }

    @Test fun denseLightAndDarkPanelsRecoverInkWhenTheThresholdSelectsPaper() {
        for (paper in intArrayOf(0xff000000.toInt(), -1)) {
            val ink = paper xor 0xffffff
            val image = panel(paper, ink, ink xor 0x444444)
            val pixels = image.argb.copyOf()
            assertTrue(shadowedPanel(image))
            val mask = requireNotNull(GlyphReader.mask(image))
            assertArrayEquals(image.match(paper), mask)
            val restored = requireNotNull(WideGlyphs.shadowInk(image.argb, image.width, mask))
            assertArrayEquals(image.match(ink), restored)
            assertArrayEquals(pixels, image.argb)
            assertArrayEquals(image.match(paper), mask)
        }
    }

    @Test fun aMergedMaskSplitsBackIntoTwoWholeRowsAndEightUnblurredCells() {
        val ink = 0xff101010.toInt()
        val image = panel(-1, ink, 0xff555555.toInt(), padding = 6)
        val w = image.width
        fun rows(mask: BooleanArray) = GlyphReader.spans(image.height) { y ->
            (0 until w).any { x -> mask[y * w + x] }
        }
        val merged = requireNotNull(GlyphReader.mask(image))
        assertEquals(listOf(6..31), rows(merged))
        val restored = requireNotNull(WideGlyphs.shadowInk(image.argb, w, merged))
        assertArrayEquals(image.match(ink), restored)
        assertEquals(listOf(6..17, 19..30), rows(restored))
        val cells = WideGlyphs.samples(restored, w, rows(restored))
        assertEquals(8, cells.size)
        assertTrue(cells.all { it.w == 10 && it.h == 12 })
        assertEquals(4, cells.take(4).distinct().size)
        assertEquals(cells.take(4), cells.drop(4))
    }

    @Test fun correctMaskIsReusedEvenWhenAnEdgeShadowEntersThePaletteFirst() {
        val shade = 0xffcccccc.toInt()
        val ink = 0xff111111.toInt()
        val image = panel(-1, ink, shade)
        image.argb[image.width] = shade
        val mask = requireNotNull(GlyphReader.mask(image))
        assertArrayEquals(image.match(ink), mask)
        assertSame(mask, WideGlyphs.shadowInk(image.argb, image.width, mask))
    }

    @Test fun alternatingBandsWithEqualDiagonalEvidenceDoNotImplyAShadowDirection() {
        val w = 32
        val image = AssistImage(w, 16, IntArray(w * 16) {
            when {
                it % w !in 4..27 || it / w !in 3..11 -> -1
                it / w % 2 == 0 -> 0xff202020.toInt()
                else -> 0xff555555.toInt()
            }
        })
        assertTrue(shadowedPanel(image))
        assertNull(WideGlyphs.shadowInk(image.argb, w, requireNotNull(GlyphReader.mask(image))))
    }

    @Test fun aFourthColorOrMismatchedCropDoesNotDiscardUnidentifiedPixels() {
        val image = panel(-1, 0xff101010.toInt(), 0xff555555.toInt())
        val mask = requireNotNull(GlyphReader.mask(image))
        assertNull(WideGlyphs.shadowInk(image.argb, image.width, mask.copyOf(mask.size - 1)))
        assertNull(WideGlyphs.shadowInk(image.argb, image.width - 1, mask))
        image.argb[image.width + 2] = 0xff336699.toInt()
        assertTrue(shadowedPanel(image))
        assertNull(WideGlyphs.shadowInk(image.argb, image.width, requireNotNull(GlyphReader.mask(image))))
    }
}
