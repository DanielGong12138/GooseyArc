// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WideGlyphsTest {
    @Test fun horizontalAntialiasingNeedsAnUnbrokenEdgeAndAUniqueFingerprint() {
        fun read(width: Int, edge: Int = 2, hole: Boolean = false, ambiguous: Boolean = false): Char? {
            val w = width + 4
            val certain = BooleanArray(w * 4) { it / w == 1 && it % w in 2 until w - 2 }
            val possible = BooleanArray(w * 4) {
                certain[it] || it / w == edge && it % w in 2 until w - 2 && !(hole && it % w == w / 2)
            }
            val index = WideGlyphs.Index(w, ByteArray(0))
            fun mask(ink: BooleanArray) = requireNotNull(GlyphReader.shape(ink, w, 0, w, 0, 4, full = true))
            index.exact[mask(possible)] = 'ー'
            if (ambiguous) index.exact[mask(certain)] = '一'
            return with(WideGlyphs) { index.quantized(WideGlyphs.Levels(certain, possible), w, 0, w, 0..3) }
        }
        for (n in listOf(5, 10, 16)) {
            assertEquals('ー', read(n))
            assertEquals('ー', read(n, edge = 0))
            assertEquals(null, read(n, ambiguous = true))
        }
        assertEquals(null, read(10, hole = true))
        assertEquals(null, read(17))
        assertEquals(null, read(10, edge = 3))
    }

    @Test fun finalKernedPunctuationRequiresBothMasksAndOneUnambiguousReading() {
        val cells = mutableMapOf((15 to 25) to '夜', (25 to 30) to '！')
        fun match() = WideGlyphs.compressedStop(15, 30, 12) { a, b -> cells[a to b] }
        assertEquals("夜！", match())
        cells[15 to 24] = '夜'
        cells[24 to 30] = '！'
        assertEquals("夜！", match())
        cells[24 to 30] = '。'
        assertEquals(null, match())
        cells.remove(25 to 30)
        cells[24 to 30] = '山'
        assertEquals(null, match())
        cells.remove(15 to 24)
        cells[24 to 30] = '。'
        assertEquals(null, match())
        assertEquals(null, WideGlyphs.compressedStop(0, 12, 12) { _, _ -> error("single cell") })
        assertEquals(null, WideGlyphs.compressedStop(0, 24, 12) { _, _ -> error("two whole cells") })
    }

    @Test fun quantizedRowRestoresOnlyUncertainEdgesWithinTheCurrentCell() {
        val w = 12
        val certain = BooleanArray(w * 13) { it / w in 2..9 && it % w == 4 }
        val possible = certain.copyOf()
        val levels = WideGlyphs.Levels(certain, possible)
        val row = 2..9
        assertEquals(row, levels.rowWithEdges(w, 2, 9, row))
        possible[w + 1] = true
        possible[10 * w + 9] = true
        assertEquals(row, levels.rowWithEdges(w, 2, 9, row))
        possible[w + 4] = true
        possible[10 * w + 3] = true
        assertEquals(1..10, levels.rowWithEdges(w, 2, 9, row))
        certain[11 * w + 4] = true
        assertEquals(1..9, levels.rowWithEdges(w, 2, 9, row))
        certain[w + 4] = true
        assertEquals(row, levels.rowWithEdges(w, 2, 9, row))
        assertEquals(0..12, levels.rowWithEdges(w, 0, w, 0..12))
    }

    @Test fun fullFingerprintsHandleUncertainInkOutsideTheSampleGrid() {
        val w = 23
        val low = BooleanArray(w * 20) { it % 7 == 0 }
        val high = low.copyOf()
        val change = listOf(0, 2 * w + 5, 6 * w + 11, 12 * w + 14)
        for (i in change) high[i] = true
        val levels = WideGlyphs.Levels(low, high)
        val details = requireNotNull(levels.details(w, 2, 17, 1, 18, change.size))
        // Pixel 0 is uncertain but outside this candidate's bounding box.
        val expected = (0 until 8).map { mask ->
            val image = low.copyOf()
            for (j in 0..2) image[change[j + 1]] = mask and (1 shl j) != 0
            GlyphReader.sampleShape(image, w, 2, 17, 1, 18, true).detail
        }
        for (detail in expected) assertTrue(detail in details)
        val impossible = low.copyOf().apply { this[2 * w + 8] = true }
        assertFalse(GlyphReader.sampleShape(impossible, w, 2, 17, 1, 18, true).detail in details)
        assertEquals(null, levels.details(w, 2, 17, 1, 18, 17))
        val unknown = (31..52).filter { !low[it] }.take(16)
        val many = WideGlyphs.Levels(low, low.copyOf().apply { unknown.forEach { this[it] = true } })
        val sums = requireNotNull(many.details(w, 0, w - 1, 0, 19, unknown.size))
        val trial = low.copyOf().apply { unknown.forEachIndexed { i, at -> this[at] = i % 2 == 0 } }
        assertTrue(GlyphReader.sampleShape(trial, w, 0, w - 1, 0, 19, true).detail in sums)
    }

    @Test fun explicitAndAutomaticWideModesUseTheSameVocabularyBarrier() {
        for (source in listOf(GameLanguage.AUTO, "ja", "ko", "zh-CN", "zh-TW")) {
            assertTrue(WideGlyphs.usesVocabulary(source))
        }
        for (source in listOf("en", "fr", "es", "de")) assertFalse(WideGlyphs.usesVocabulary(source))
    }

    @Test fun expandingTheFontSkipsOnlyAlreadyRasterisedCells() {
        val all = "かな橋船門道，。ー"
        val ready = "ー。かな門船"
        val more = WideGlyphs.remainingCharacters(all, ready)
        assertEquals("橋道，", more)
        assertEquals(all.toSet(), (more + ready).toSet())
        assertEquals("", WideGlyphs.remainingCharacters(all, all))
    }

    @Test fun onlyQuantizedMidtonesMayHaveAmbiguousInk() {
        val pixels = IntArray(24) { if (it < 9) 0xff000000.toInt() else -1 }
        val ink = BooleanArray(24) { it < 9 }
        assertEquals(null, WideGlyphs.consoleLevels(pixels, ink))
        pixels[8] = 0xff84847b.toInt()
        pixels[9] = 0xff7b8484.toInt()
        val levels = requireNotNull(WideGlyphs.consoleLevels(pixels, ink))
        for (i in pixels.indices) {
            assertEquals(i < 8, levels.certain[i])
            assertEquals(i < 10, levels.possible[i])
        }
        val definite = GlyphReader.Shape(1L, 0L, 9, 12)
        val possible = definite.copy(a = 3L)
        assertTrue(levels.fits(definite, definite, possible))
        assertTrue(levels.fits(possible, definite, possible))
        assertFalse(levels.fits(definite.copy(a = 2L), definite, possible))
        assertFalse(levels.fits(definite.copy(b = 8L), definite, possible))
        pixels[8] = 0xff818181.toInt()
        assertEquals(null, WideGlyphs.consoleLevels(pixels, ink))
    }

    @Test fun quantizedLookupVisitsEveryCompatibleStrokeBucketExactlyOnce() {
        val levels = WideGlyphs.Levels(booleanArrayOf(), booleanArrayOf())
        val choices = List(64) { bits ->
            GlyphReader.Shape((bits.toLong() and 7L) shl 21, (bits.toLong() and 56L) shl 32, 14, 13)
        }
        assertEquals(64, choices.map(WideGlyphs::bucket).distinct().size)
        for (lo in choices) for (hi in choices) {
            if (!levels.fits(lo, lo, hi)) continue
            val keys = mutableListOf<Int>()
            WideGlyphs.visitBuckets(lo, hi) { keys.add(it) }
            val expected = choices.filter { levels.fits(it, lo, hi) }.map(WideGlyphs::bucket)
            assertEquals(expected.sorted(), keys.sorted())
            assertFalse(WideGlyphs.bucket(lo.copy(h = 14)) in keys)
        }
    }

    @Test fun fullWidthAndNarrowerSystemFallbackCanAlternateWithoutDroppingARow() {
        val widths = listOf(14, 13, 13, 14)
        val rows = widths.indices.map { it..it }
        fun resolve(fonts: List<Int>) = WideGlyphs.exactRows(fonts, rows) { step, row ->
            step.toString().takeIf { step == widths[row.first] }
        }
        assertEquals("14\n13\n13\n14", resolve(listOf(14, 13)))
        assertEquals(null, resolve(listOf(14)))
        assertEquals(null, resolve(listOf(13)))
        assertEquals(null, resolve(emptyList()))
    }

    @Test fun coldFontBuildIsSharedWithoutBlockingOtherSizes() = runBlocking {
        withTimeout(3000) {
            val cache = WideGlyphs.AtlasCache<Int, Any>(2)
            val release = CompletableDeferred<Unit>()
            val first = async(start = CoroutineStart.UNDISPATCHED) { cache.load(14) { release.await(); Any() } }
            val second = async(start = CoroutineStart.UNDISPATCHED) { cache.load(14) { error("duplicate build") } }
            assertFalse(second.isCompleted)
            cache.load(12) { Any() }
            release.complete(Unit)
            assertSame(first.await(), second.await())
            cache.load(16) { Any() }
            assertEquals(setOf(14, 16), cache.keys)
        }
    }

    @Test fun survivingRequestRebuildsAfterCancelledRasterisation() = runBlocking {
        withTimeout(3000) {
            val cache = WideGlyphs.AtlasCache<Int, String>(1)
            val first = async(start = CoroutineStart.UNDISPATCHED) { cache.load(14) { awaitCancellation() } }
            val cancelled = async(start = CoroutineStart.UNDISPATCHED) { cache.load(14) { "unused" } }
            val retry = async(start = CoroutineStart.UNDISPATCHED) { cache.load(14) { "complete" } }
            cancelled.cancelAndJoin()
            assertFalse(first.isCompleted)
            assertFalse(retry.isCompleted)
            first.cancelAndJoin()
            assertEquals("complete", retry.await())
            assertEquals("complete", cache.load(14) { error("missing result") })
        }
    }

    @Test fun samplesPreserveStrokeDetailsAndIgnoreTouchingOrNarrowNeighbours() {
        val width = 60
        val ink = BooleanArray(width * 14)
        for (y in 1..12) for (x in 0 until width) {
            ink[y * width + x] = when (x) {
                in 0..9 -> y == 1 || y == 12 || x == 0 || x == 9
                in 13..36 -> y == 6 || x % 4 == 0
                in 38..41 -> true
                in 46..55 -> y == 1 || y == 12 || x == 46 || x == 55 || x == 51 && y == 7
                else -> false
            }
        }
        val samples = WideGlyphs.samples(ink, width, listOf(1..12))
        assertEquals(2, samples.size)
        assertEquals(GlyphReader.shape(ink, width, 0, 10, 1, 13, full = true), samples[0])
        assertEquals(GlyphReader.shape(ink, width, 46, 56, 1, 13, full = true), samples[1])
        assertTrue(samples[0] != samples[1])
    }

    @Test fun narrowTextOrASingleWideSymbolNeverStartsAFontSearch() {
        val width = 120
        val ink = BooleanArray(width * 12) { it % 6 < 4 }
        assertTrue(WideGlyphs.samples(ink, width, listOf(0..11)).isEmpty())
        for (y in 0..11) for (x in 0..9) ink[y * width + x] = true
        assertTrue(WideGlyphs.samples(ink, width, listOf(0..11)).isEmpty())
    }

    @Test fun samplesCanSpanRowsAndStayBoundedOnDensePages() {
        val narrow = BooleanArray(12 * 25) { it % 12 < 10 && it / 12 != 12 }
        assertEquals(2, WideGlyphs.samples(narrow, 12, listOf(0..11, 13..24)).size)
        val dense = BooleanArray(600 * 12) { it % 12 < 10 }
        assertEquals(24, WideGlyphs.samples(dense, 600, listOf(0..11)).size)
    }
}
