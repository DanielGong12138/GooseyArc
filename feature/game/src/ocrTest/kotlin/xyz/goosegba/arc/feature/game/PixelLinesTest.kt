// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.nio.BufferOverflowException
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.feature.game.PixelLines.Line

class PixelLinesTest {
    private val alphabet = "A月7. "

    @Test fun diagonalShadowRequiresBothGeometryAndConsistentPaper() {
        val w = 40
        val ink = BooleanArray(w * 14)
        // Synthetic E stems and bars. No relationship to any game font or dialogue.
        for (cell in 0..3) for (y in 2..10) for (x in 0..5) {
            if (x == 0 || y in listOf(2, 6, 10)) ink[y * w + 2 + cell * 9 + x] = true
        }
        for ((paper, face, shadow) in listOf(Triple(18, 210, 106), Triple(253, 106, 17), Triple(93, 220, 11))) {
            val pixels = IntArray(ink.size) { paper }
            for (i in ink.indices) if (ink[i]) pixels[i + w + 1] = shadow
            for (i in ink.indices) if (ink[i]) pixels[i] = face
            val merged = BooleanArray(ink.size) { pixels[it] != paper }
            assertArrayEquals(ink, PixelLines.shadowInk(pixels, w, merged))
            assertArrayEquals(ink, PixelLines.shadowInk(pixels, w, BooleanArray(ink.size) { !merged[it] }))
            assertNull(PixelLines.shadowInk(pixels, w, ink))
            assertNull(PixelLines.shadowInk(pixels.copyOf().apply { this[0] = 33 }, w, merged))
            val noisyEdge = pixels.copyOf().apply { for (x in 0 until w) this[x] = face }
            assertNull(PixelLines.shadowInk(noisyEdge, w, merged))
        }
    }

    @Test fun threeTonesAloneAreNotAShadow() {
        val pixels = IntArray(32 * 14)
        for (y in 2..10) for (x in 2..28) pixels[y * 32 + x] = if (x % 2 == 0) 50 else 230
        val bits = BooleanArray(pixels.size)
        assertNull(PixelLines.shadowInk(pixels, 32, bits))
        assertNull(PixelLines.shadowInk(pixels, 0, bits))
        assertNull(PixelLines.shadowInk(pixels, 32, BooleanArray(0)))
        assertNull(PixelLines.shadowInk(pixels, 31, bits))
    }

    // Underscores are CTC blank frames. Each frame sums to one.
    @Test fun recoveredLabelRequiresTwoUnchangedWholeLineReadings() = kotlinx.coroutines.runBlocking {
        val width = 52
        val pixels = IntArray(width * 14) { -1 }
        for (j in 0..3) for (y in 1..12) for (x in 0..8) {
            if (x == 0 || y == 1 || y == 7) pixels[y * width + 1 + j * 12 + x] = 0
        }
        pixels[width + 46] = 0
        val bits = BooleanArray(pixels.size) { pixels[it] == 0 }
        val widths = mutableListOf<Int>()
        suspend fun attempt(vararg values: String?) = PixelLines.recover(pixels, width, bits) { w, mask ->
            val pos = widths.size
            widths.add(w)
            if (w == width * 2 || w == width * 3) {
                val scale = w / width
                for (i in mask.indices) if (mask[i] != bits[(i / w / scale) * width + i % w / scale]) {
                    throw AssertionError("Ink changed at $i")
                }
            }
            values.getOrNull(pos)
        }
        assertEquals("Bags", attempt("Bags", null, "Bags"))
        assertEquals(listOf(65, 104, 156), widths)
        widths.clear()
        assertNull(attempt("Bags", "Rags", "Bags"))
        widths.clear()
        assertNull(attempt("Bags"))
        widths.clear()
        assertEquals("新しい町", attempt("新しい町", "新しい町"))
        widths.clear()
        assertNull(attempt("新し町", "新し町"))
        widths.clear()
        assertNull(attempt("봄날", "봄날"))
        widths.clear()
        assertNull(attempt("98", "98"))
        widths.clear()
        assertNull(attempt("Yo", "Yo", "Yo"))
        widths.clear()
        assertNull(attempt(null, null, "Bags"))
        assertEquals(2, widths.size)
    }

    @Test fun recoveryRejectsSceneEdgesAndPartialOrEmptyRegions() = kotlinx.coroutines.runBlocking {
        suspend fun check(w: Int, bits: BooleanArray, pixels: IntArray) {
            assertNull(PixelLines.recover(pixels, w, bits) { _, _ -> error("unexpected inference") })
        }
        val width = 48
        val bits = BooleanArray(width * 16) { it / width in 2..13 && it % width in 3..44 && it % 2 == 0 }
        val pixels = IntArray(bits.size) { if (bits[it]) 0 else 100 }
        check(0, bits, pixels)
        check(width, bits, IntArray(11))
        check(width, BooleanArray(bits.size), pixels)
        check(width, bits, IntArray(bits.size) { it % 5 })
        check(width, bits + bits, pixels + pixels)
        check(width, bits.copyOf().apply { this[5 * width] = true }, pixels)
    }

    private fun scores(path: String, peak: Float = .99f): FloatArray {
        val columns = alphabet.length + 1
        return FloatArray(path.length * columns) { i ->
            val id = ("_" + alphabet).indexOf(path[i / columns])
            require(id >= 0)
            if (i % columns == id) peak else (1f - peak) / alphabet.length
        }
    }

    @Test fun paddedStepsRespectTheLimitAndLateTokensAfterUncertainBlanks() {
        val blank = scores("_", .49f)
        val clear = scores("_".repeat(100))
        val data = scores("月") + blank + scores("月7") + clear
        val buffer = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buffer.put(data)
        buffer.flip()
        assertEquals("月月7", PixelLines.decode(buffer, 104, alphabet))
        assertEquals(0, buffer.remaining())
        buffer.limit(data.size - 1)
        buffer.position(data.size - alphabet.length - 1)
        assertThrows(BufferUnderflowException::class.java) { PixelLines.decode(buffer, 1, alphabet) }
    }

    @Test fun onlyAnIsolatedCommaTailChangesTheCjkStop() {
        val line = PixelLines.Line(0, 0, 28, 12)
        fun check(text: String, rows: List<String>): String {
            val mask = BooleanArray(28 * 12)
            for ((i, row) in rows.withIndex()) for (j in row.indices)
                mask[(12 - rows.size + i) * 28 + 28 - row.length + j] = row[j] == '1'
            return line.punctuation(text, mask, 28)
        }
        val comma = listOf("010", "111", "001", "010", "110")
        assertEquals("月亮，", check("月亮。", comma))
        assertEquals("月亮。", check("月亮。", listOf("0110", "1001", "1001", "0110")))
        assertEquals("月亮。", check("月亮。", listOf("11", "11")))
        assertEquals("雨天？", check("雨天？", comma))
        assertEquals("OK。", check("OK。", comma))
    }

    @Test fun ctcCollapsesAdjacentIdsAndResetsAtBlanksWithoutReadingTheNextLine() {
        val first = "_ AA_AA月月_ "
        val second = "月_77"
        val data = floatArrayOf(-9f) + scores(first) + scores(second) + -8f
        val buffer = FloatBuffer.wrap(data, 1, data.size - 2)
        assertEquals("AA月", PixelLines.decode(buffer, first.length, alphabet))
        assertEquals(1 + first.length * (alphabet.length + 1), buffer.position())
        assertEquals("月7", PixelLines.decode(buffer, second.length, alphabet))
        assertEquals(0, buffer.remaining())
    }

    @Test fun rejectsEmptyShortAndLowConfidenceText() {
        fun decode(path: String, peak: Float = .99f) =
            PixelLines.decode(FloatBuffer.wrap(scores(path, peak)), path.length, alphabet)
        assertNull(decode("____"))
        assertNull(decode("_AAA.. "))
        assertNull(decode("A月", .90f))
        assertEquals("A月", decode("A月", .92f))
        // This mean exceeds .91, but one emitted character is below the .4 floor.
        val weak = scores("A月7A月7A月7") + scores("A", .39f)
        assertNull(PixelLines.decode(FloatBuffer.wrap(weak), 10, alphabet))
    }

    private fun bars(width: Int, height: Int, vararg lines: Line): BooleanArray {
        val mask = BooleanArray(width * height)
        for (line in lines) for (y in line.top until line.bottom) for (x in line.left until line.right) {
            if ((x - line.left) % 3 == 0 || x == line.right - 1) mask[y * width + x] = true
        }
        return mask
    }

    @Test fun rejectsEmptyMalformedOrOutOfRangeImages() {
        assertNull(PixelLines.scan(booleanArrayOf(), 0))
        assertNull(PixelLines.scan(BooleanArray(12 * 7), 12))
        assertNull(PixelLines.scan(BooleanArray(12 * 7 + 1), 12))
        val small = Line(0, 0, 12, 7)
        assertEquals(listOf(small), PixelLines.scan(bars(12, 7, small), 12))
        assertNull(PixelLines.scan(bars(11, 7, Line(0, 0, 11, 7)), 11))
        assertNull(PixelLines.scan(bars(12, 6, Line(0, 0, 12, 6)), 12))
        assertEquals(listOf(small), PixelLines.scan(bars(1024, 512, small), 1024))
        assertNull(PixelLines.scan(bars(1025, 7, small), 1025))
        assertNull(PixelLines.scan(bars(12, 513, small), 12))
    }

    @Test fun lineLimitsApplyBeforeAndAfterScaling() {
        fun scan(w: Int, h: Int) = PixelLines.scan(bars(256, 40, Line(0, 0, w, h)), 256)
        assertEquals(1280, scan(236, 7)?.single()?.scaledWidth)
        assertNull(scan(237, 7))
        assertEquals(listOf(Line(0, 0, 54, 36)), scan(54, 36))
        assertNull(scan(53, 36))
        assertNull(scan(60, 37))
        assertNull(scan(18, 6))
        assertNull(PixelLines.scan(BooleanArray(32 * 8) { true }, 32))
        assertNull(PixelLines.scan(BooleanArray(32 * 8) { it % 32 == 0 || it == 255 }, 32))
    }

    @Test fun joinsADetachedDotButKeepsSeparateRowsAndExclusiveBounds() {
        val lower = Line(3, 12, 24, 22)
        val mask = bars(24, 22, Line(2, 2, 18, 10), lower)
        mask[4] = true
        assertEquals(listOf(Line(2, 0, 18, 10), lower), PixelLines.scan(mask, 24))
        val lines = List(13) { Line(0, 8 * it, 12, 8 * it + 7) }
        val twelve = lines.take(12)
        assertEquals(twelve, PixelLines.scan(bars(12, 104, *twelve.toTypedArray()), 12))
        assertNull(PixelLines.scan(bars(12, 104, *lines.toTypedArray()), 12))
    }

    @Test fun rendersThreeIdenticalPlanesWithBordersInterpolationAndNeutralRightPadding() {
        // 18 x 12 plus borders gives 24 x 16, an exact 3x scale.
        val first = Line(0, 0, 18, 12)
        val second = Line(1, 13, 19, 25)
        val mask = bars(20, 25, first, second)
        mask[13 * 20 + 1] = false
        assertEquals(72, first.scaledWidth)
        val width = 80
        val plane = width * 48
        val end = 1 + 6 * plane
        val buffer = ByteBuffer.allocateDirect((end + 1) * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buffer.put(end, -8f)
        buffer.put(-9f)
        buffer.limit(end)
        first.write(mask, 20, width, buffer)
        assertEquals(1 + 3 * plane, buffer.position())
        second.write(mask, 20, width, buffer)
        assertEquals(end, buffer.position())
        for (row in 0..1) {
            fun channel(c: Int) = FloatArray(plane) { buffer.get(1 + (row * 3 + c) * plane + it) }
            val blue = channel(0)
            assertArrayEquals(blue, channel(1), 0f)
            assertArrayEquals(blue, channel(2), 0f)
            assertEquals(.945f, blue[0], .0001f)
            assertEquals(if (row == 0) -.82f else .945f, blue[7 * width + 10], .0001f)
            for (y in 0 until 48) assertTrue((72 until width).all { blue[y * width + it] == 0f })
        }
        assertEquals(.945f - 1.765f * 2 / 3, buffer.get(1 + 7 * width + 9), .0001f)
        buffer.clear()
        assertEquals(-9f, buffer.get(0), 0f)
        assertEquals(-8f, buffer.get(end), 0f)
    }

    @Test fun pairedInterpolationIsBitExactOnTightCropsAndNegativeBorderRows() {
        val random = kotlin.random.Random(418)
        for (height in listOf(7, 11, 17, 30, 49)) for (top in listOf(0, 3)) {
            val stride = 136
            val mask = BooleanArray((height + top) * stride) { random.nextBoolean() }
            val line = Line(2, top, stride, top + height)
            val width = line.scaledWidth + 5
            val buffer = FloatBuffer.allocate(3 * 48 * width)
            line.write(mask, stride, width, buffer)
            val border = maxOf(1, (height + 3) / 6)
            fun ink(x: Int, y: Int) = if (x in 2 until stride && y in top until top + height &&
                mask[y * stride + x]) 1f else 0f
            for (j in 0..47) for (i in 0 until line.scaledWidth) {
                val x = (i + .5f) * (stride + 2 * border) / line.scaledWidth - .5f + 2 - border - 1
                val y = (2 * j + 1) * (height + 2 * border) / 96f - .5f + top - border
                val x0 = kotlin.math.floor(x).toInt()
                val y0 = kotlin.math.floor(y).toInt()
                val dx = x - x0
                val dy = y - y0
                val a = ink(x0, y0) * (1 - dx) + ink(x0 + 1, y0) * dx
                val b = ink(x0, y0 + 1) * (1 - dx) + ink(x0 + 1, y0 + 1) * dx
                assertEquals(.945f - 1.765f * (a * (1 - dy) + b * dy), buffer[j * width + i], 0f)
            }
        }
    }

    @Test fun respectsBufferLimitsEvenWhenBackingStorageIsLarger() {
        val input = FloatBuffer.wrap(scores("A7"))
        input.limit(input.capacity() - 1)
        assertThrows(BufferUnderflowException::class.java) { PixelLines.decode(input, 2, alphabet) }
        val line = Line(0, 0, 18, 12)
        val output = FloatBuffer.allocate(3 * 48 * line.scaledWidth)
        output.limit(output.capacity() - 1)
        assertThrows(BufferOverflowException::class.java) {
            line.write(bars(18, 12, line), 18, line.scaledWidth, output)
        }
    }
}
