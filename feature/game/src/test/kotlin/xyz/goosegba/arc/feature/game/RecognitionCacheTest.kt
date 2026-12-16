// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RecognitionCacheTest {
    @Test fun alphaOnlyTemplatesKeepCoverageThresholdPitchAndClipping() {
        val random = kotlin.random.Random(1902)
        for (size in 6..76) {
            val cell = size + 10
            val pitch = 4 * ((cell * 3 + 6) / 4)
            val start = (96 - size - 25).coerceAtLeast(0)
            val bytes = ByteArray(pitch * 96)
            // Include neighbouring ink and the exact alpha cut-off.
            random.nextBytes(bytes)
            bytes[start * pitch + cell] = 127
            bytes[start * pitch + cell + 1] = 128.toByte()
            val ink = BooleanArray(bytes.size) { (bytes[it].toInt() and 255) >= 128 }
            assertEquals(GlyphReader.shape(ink, pitch, cell, 2 * cell, start, 96),
                GlyphReader.coverageShape(bytes, pitch, cell, 2 * cell, start, 96))
            for (y in start..95) bytes.fill(127, y * pitch + cell, y * pitch + 2 * cell)
            assertEquals(null, GlyphReader.coverageShape(bytes, pitch, cell, 2 * cell, start, 96))
            bytes[95 * pitch + 2 * cell - 1] = 128.toByte()
            assertEquals(1, GlyphReader.coverageShape(bytes, pitch, cell, 2 * cell, start, 96)?.w)
        }
    }

    @Test fun sameInkTotalDoesNotMoveFaintStrokesAboveOrBelowTheBaseline() {
        // Two identical black stems. The faint dot lies above one and below the other.
        val high = ByteArray(32 * 2)
        for (y in 18..23) high[y * 2] = -1
        high[16 * 2 + 1] = 96
        val low = high.copyOf().also { it[33] = 0; it[51] = 96 }
        val frame = ByteArray(12 * 9)
        for (y in 0 until 12) high.copyInto(frame, y * 9 + 3, (15 + y) * 2, (16 + y) * 2)
        assertEquals(0, GlyphReader.coverageError(high, frame, 9, 3, 3..8, 18))
        assertEquals(192, GlyphReader.coverageError(low, frame, 9, 3, 3..8, 18))
        val clipped = frame.copyOfRange(3 * 9, 9 * 9)
        assertEquals(0, GlyphReader.coverageError(low, clipped, 9, 3, 0..5, 18))
        assertEquals(0, GlyphReader.coverageError(high, clipped, 9, 3, 0..5, 18))
    }

    @Test fun alternatingScriptsPreserveLineOrderAndRejectPartialMatches() {
        val wide = listOf(null, "列車に乗る。", null, "다시 만나요.")
        val mixed = GlyphReader.mergeScripts(wide, "Le train arrive.\nBis morgen!")
        assertEquals("Le train arrive.\n列車に乗る。\nBis morgen!\n다시 만나요.", mixed)
        assertEquals(null, GlyphReader.mergeScripts(wide, "Only one line"))
        assertEquals(null, GlyphReader.mergeScripts(wide, "One\n  "))
        assertEquals(null, GlyphReader.mergeScripts(wide, "A\nB\nC"))
        assertEquals(null, GlyphReader.mergeScripts(listOf("道", null, ""), "Turn right"))
    }

    @Test fun compactMaskPreservesBothInkPolaritiesAndRecomputesForReusedBuffers() {
        val random = kotlin.random.Random(977)
        for (width in listOf(1, 9, 16, 239, 256)) {
            val image = AssistImage(width, 15, IntArray(width * 15))
            for (kind in 0..4) {
                for (i in image.argb.indices) image.argb[i] = when (kind) {
                    0 -> if (i % 3 == 0) -1 else 0
                    1 -> if (i % 3 == 0) 0 else -1
                    2 -> if (i and 1 == 0) -1 else 0
                    3 -> 0xff757575.toInt()
                    else -> random.nextInt()
                }
                val luma = image.argb.map {
                    ((it shr 16 and 255) * 3 + (it shr 8 and 255) * 6 + (it and 255)) / 10
                }
                val mid = (luma.min() + luma.max()) / 2
                val light = luma.count { it > mid } < luma.size / 2
                val expected = if (luma.max() - luma.min() < 72) null else luma.map { (it > mid) == light }
                assertEquals(expected, GlyphReader.mask(image)?.toList())
            }
        }
    }

    @Test fun cachedSampleColumnsMatchScalarPixelCentresIncludingPaddedAndEmptyRows() {
        val random = kotlin.random.Random(186)
        for (width in listOf(1, 5, 10, 14, 24, 64, 65, 101)) for (height in listOf(1, 7, 12, 26)) {
            val stride = width + 5
            val bits = BooleanArray(stride * (height + 3))
            assertEquals(null, GlyphReader.shape(bits, stride, 2, width + 2, 1, height + 1, true))
            for (y in 1..height) for (x in 2..width + 1) if (y % 4 != 0) bits[y * stride + x] = random.nextBoolean()
            bits[stride + 2] = true
            bits[height * stride + width + 1] = true
            var detail = 0
            for (y in 1..height) for (x in 2..width + 1) detail = detail * 31 + if (bits[y * stride + x]) 1 else 0
            val halves = LongArray(2)
            for (i in 0 until 120) {
                val x = 2 + (2 * (i % 10) + 1) * width / 20
                val y = 1 + (2 * (i / 10) + 1) * height / 24
                if (bits[y * stride + x]) halves[i / 60] = halves[i / 60] or (1L shl (i % 60))
            }
            assertEquals(GlyphReader.Shape(halves[0], halves[1], width, height, detail),
                GlyphReader.shape(bits, stride, 0, stride, 0, height + 3, full = true))
        }
    }

    @Test fun stackedStrokesRouteDenseRowsPastLatinSearchButRetainShortOrAccentedText() {
        val wide = IntArray(100) { if (it % 5 == 0) 0b101010101 else 0b11101110 }
        assertTrue(GlyphReader.denseStrokes(listOf(wide)))
        assertTrue(!GlyphReader.denseStrokes(listOf(wide.take(25).toIntArray())))
        assertTrue(!GlyphReader.denseStrokes(listOf(IntArray(80) { if (it < 3) 0b101010101 else 0b1010101 })))
        assertTrue(!GlyphReader.denseStrokes(listOf(IntArray(96) { if (it % 4 == 0) 0 else 0b111011101 })))
    }

    @Test fun shadedConsoleTextDiffersFromBothBinaryAndAntialiasedInk() {
        fun sample(count: Int) = AssistImage(48, 12, IntArray(48 * 12) { it % count })
        assertTrue(shadowedPanel(sample(3)))
        assertTrue(shadowedPanel(sample(7)))
        assertTrue(!shadowedPanel(sample(2)))
        assertTrue(!shadowedPanel(sample(8)))
    }

    @Test fun coldFontBudgetPreservesGrayscaleAndColouredAntialiasing() {
        assertTrue(!WideGlyphs.textured(IntArray(256) { it * 0x010101 }))
        assertTrue(!WideGlyphs.textured(IntArray(120) { it * 0x020101 + 0x03080a }))
        assertTrue(!WideGlyphs.textured(IntArray(24) { (it % 6) * 0x113418 }))
        assertTrue(WideGlyphs.textured(IntArray(120) { if (it % 3 == 0) 0xff0000 else it * 0x010101 }))
    }

    @Test fun thinStrokeBetweenSamplesSurvivesExactLookup() {
        val a = BooleanArray(11 * 12) { it % 11 == 0 || it % 11 == 10 }
        val b = a.copyOf().apply { this[6 * 11 + 5] = true }
        fun read(pixels: BooleanArray, full: Boolean) = GlyphReader.shape(pixels, 11, 0, 11, 0, 12, full)
        assertEquals(read(a, false), read(b, false))
        org.junit.Assert.assertNotEquals(read(a, true), read(b, true))
    }

    @Test fun isolatedDotAndDescenderDoNotSplitTheLine() {
        val strokes = listOf(1..10, 12..12, 20..21, 23..29, 31..40, 46..47)
        assertEquals(listOf(1..12, 20..29, 31..40, 46..47), GlyphReader.joinDots(strokes))
    }

    @Test fun koreanWordSpacesSurviveCropAndUnequalSideBearings() {
        for (step in listOf(11, 13, 14, 17, 21, 26)) {
            val previous = -2 // The crop starts two pixels inside the first cell.
            for (bearing in 0..3) {
                val nextInk = previous + step + bearing
                assertTrue(!WideGlyphs.koreanSpace(step, previous, nextInk - bearing))
                assertTrue(!WideGlyphs.koreanSpace(step, previous, nextInk + 1 - bearing))
                assertTrue(WideGlyphs.koreanSpace(step, previous, nextInk + step / 4 - bearing))
            }
        }
    }

    @Test fun accentedCapitalsAndDescendersDoNotExcludeTheBodyFont() {
        val rows = listOf(2..12, 21..31, 39..54, 62..75)
        assertEquals(14, GlyphReader.monoSizes(rows).first())
        assertTrue(14 in GlyphReader.monoSizes(listOf(39..54)))
        assertTrue(24 in GlyphReader.monoSizes(listOf(2..28)))
        assertTrue(12 in GlyphReader.monoSizes(listOf(4..9, 14..23)))
    }

    @Test fun monoSizeSearchRejectsNoiseAndKeepsItsBounds() {
        for (height in 5..30) {
            val sizes = GlyphReader.monoSizes(listOf(0 until height))
            assertTrue(sizes.isNotEmpty() && sizes.all { it in 9..24 })
        }
        assertTrue(GlyphReader.monoSizes(listOf(1..4)).isEmpty())
        assertTrue(GlyphReader.monoSizes(listOf(1..31)).isEmpty())
        assertTrue(GlyphReader.monoSizes(List(13) { 1..9 }).isEmpty())
    }

    private val page = GlyphReader.Page("zh-CN", 0, 16, true, 0x4e00, 0x4e3f)

    @Test fun cachedPageIncludesMissingGlyphsWithoutCrossingFontOrLanguageBoundaries() {
        val cache = GlyphReader.TemplateCache(8)
        var draws = 0
        fun draw(code: Int): GlyphReader.Shape? {
            draws++
            return if (code == page.first) null else GlyphReader.Shape(code.toLong(), 0, 16, 16)
        }
        fun render(p: GlyphReader.Page) = cache.get(p) {
            Array(p.last - p.first + 1) { draw(p.first + it) }
        }
        val first = render(page)
        assertSame(first, render(page.copy()))
        assertEquals(64, draws)
        assertEquals(null, first.first())
        assertEquals(page.last.toLong(), first.last()!!.a)
        for (other in listOf(page.copy(source = "ja"), page.copy(face = 1),
            page.copy(px = 17), page.copy(aa = false), page.copy(first = 0x4e40, last = 0x4e7f))) {
            assertNotSame(first, render(other))
        }
        assertEquals(6 * 64, draws)
    }

    @Test fun boundedCacheEvictsLeastRecentlyUsedPage() {
        val cache = GlyphReader.TemplateCache(2)
        val second = page.copy(px = 17)
        val a = cache.get(page) { arrayOfNulls(64) }
        val b = cache.get(second) { arrayOfNulls(64) }
        assertSame(a, cache.get(page) { error("unexpected rasterization") })
        cache.get(page.copy(px = 18)) { arrayOfNulls(64) }
        assertSame(a, cache.get(page) { error("evicted most recent") })
        assertNotSame(b, cache.get(second) { arrayOfNulls(64) })
    }

    @Test fun boundedDistanceNeverChangesWhichTemplateWinsOrTies() {
        val glyph = GlyphReader.Shape(0x11ff, 0x111, 6, 9)
        for (width in 1..18) for (bits in 0..30) for (best in 1..26) {
            val ref = GlyphReader.Shape((1L shl bits) - 1, 0x11, width, 10)
            val exact = ref.distance(glyph)
            val bounded = ref.distance(glyph, best)
            if (exact < best) assertEquals(exact, bounded) else assertTrue(bounded >= best)
        }
    }
}
