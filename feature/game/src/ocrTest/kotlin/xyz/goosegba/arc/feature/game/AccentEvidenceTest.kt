// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.nio.FloatBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import xyz.goosegba.arc.feature.game.PixelLines.Line

class AccentEvidenceTest {
    private val stride = 34
    private val line = Line(5, 3, 26, 14)
    private val center = 15

    // Three separate five-column glyphs in a larger frame. The neighbours
    // have opposite accents so neither can supply a missing mark in the middle.
    private fun glyphs(upper: String, lower: String, gap: String = "....."): BooleanArray {
        val mask = BooleanArray(stride * 18)
        fun draw(left: Int, y: Int, row: String) {
            for (x in row.indices) if (row[x] == '#') mask[(line.top + y) * stride + left + x] = true
        }
        val body = listOf(".###.", "#...#", "#...#", "#####", "#....", "#....", "#...#", ".###.")
        for (left in listOf(5, 13, 21)) {
            for ((i, row) in body.withIndex()) draw(left, i + 3, row)
        }
        draw(5, 0, "..##.")
        draw(5, 1, ".##..")
        draw(21, 0, ".##..")
        draw(21, 1, "..##.")
        draw(13, 0, upper)
        draw(13, 1, lower)
        draw(13, 2, gap)
        return mask
    }

    @Test fun detachedOnePixelSlopesUseAbsoluteCoordinatesWithinTheScannedLine() {
        val acute = glyphs("..##.", ".##..")
        val grave = glyphs(".##..", "..##.")
        assertEquals(listOf(line), PixelLines.scan(acute, stride))
        assertEquals(1, line.accent(acute, stride, center))
        assertEquals(-1, line.accent(grave, stride, center))
    }

    @Test fun noAccentIsInferredFromEmptyInkDotsFlatMarksOrConnectedStrokes() {
        assertEquals(0, line.accent(BooleanArray(stride * 18), stride, center))
        // A detached zigzag has a net shift of one pixel but changes direction.
        val zigzag = glyphs("...#.", ".#...", "..#..")
        val gap = (line.top + 3) * stride + center - 2
        zigzag.fill(false, gap, gap + 5)
        for (mask in listOf(
            zigzag,
            glyphs(".....", "....."),
            glyphs(".....", "..#.."),
            glyphs("..#..", "..#.."),
            glyphs(".....", ".###."),
            glyphs(".###.", ".#.#."),
            glyphs("..##.", ".##..", "..#.."),
        )) assertEquals(0, line.accent(mask, stride, center))
    }

    @Test fun decodingWithoutAnImagePreservesAccentsAndBothConfidenceChecks() {
        val letters = "eéè"
        fun decode(path: String, peak: Float, last: Float = peak): String? {
            val scores = FloatBuffer.allocate(path.length * (letters.length + 1))
            for ((i, ch) in path.withIndex()) {
                val winner = ("_" + letters).indexOf(ch)
                val score = if (i == path.lastIndex) last else peak
                for (id in 0..letters.length) scores.put(if (id == winner) score else (1f - score) / letters.length)
            }
            scores.flip()
            return PixelLines.decode(scores, path.length, letters)
        }
        assertEquals("éeèe", decode("éé_eèè_e", .99f))
        assertEquals("éèéèéè", decode("éè".repeat(3), .99f, last = .55f))
        assertNull(decode("éè", .90f))
        // The mean still exceeds .91, but the last symbol is below the .4 floor.
        assertNull(decode("éè".repeat(5), .99f, last = .39f))
    }
}
