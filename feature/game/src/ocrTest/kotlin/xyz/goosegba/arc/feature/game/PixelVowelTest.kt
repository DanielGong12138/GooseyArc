// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.nio.FloatBuffer
import org.junit.Assert.*
import org.junit.Test

class PixelVowelTest {
    @Test fun partialWordEndDoesNotTeachASessionThatLettersAreDigits() {
        val history = PixelLines.RoundHistory()
        val o = GlyphReader.Shape(19, 3, 6, 11)
        fun digit(source: String) {
            val row = PixelLines.RoundLetters(history)
            row.digits[source.indexOf('0')] = o
            row.resolve(source)
        }
        fun mixed(text: String): String {
            val row = PixelLines.RoundLetters(history)
            row.uncertain[text.indexOf('0')] = o
            row.letters[text.lastIndexOf('O')] = o
            return row.resolve(text)
        }
        digit("Try the WATERPR0")
        digit("Try the WATERPR00")
        val text = "Try the WATERPR0OF gear."
        assertEquals("Try the WATERPROOF gear.", mixed(text))
        for (code in listOf("WATERPR0OF", "Use WATERPR0OF", "Use the code WATERPR0OF.",
            "Use the #WATERPR0OF mark.", "Try a new ABC0OD!", "Try the WATERPR0OF 2.")) {
            assertEquals(code, mixed(code))
        }
        digit("Time left 10.")
        assertEquals(text, mixed(text))
    }

    @Test fun corroboratedLetterPairsCannotTurnCodesOrAmountsIntoProse() {
        val o = GlyphReader.Shape(11, 8, 6, 10)
        val history = PixelLines.RoundHistory()
        fun scan(input: String, shape: GlyphReader.Shape = o): String {
            val row = PixelLines.RoundLetters(history)
            for ((at, c) in input.withIndex()) when (c) {
                'O' -> row.exemplars[at] = shape
                '0' -> row.uncertain[at] = shape
            }
            return row.resolve(input)
        }
        val phrase = "Take the BALL00N."
        repeat(5) {
            val probe = PixelLines.RoundLetters(history)
            probe.exemplars[8] = o
            probe.resolve("This is OPEN.", learn = false)
        }
        assertEquals(phrase, scan(phrase))
        repeat(3) { scan("We are OPEN.") }
        assertEquals("Take the BALLOON.", scan(phrase))
        assertEquals(phrase, scan(phrase, o.copy(w = 8)))
        for (text in listOf("Use code BALL00N.", "Enter serial BALL00N here.", "Save slot ROOM00N.",
            "They paid 1000.", "Walk to BALL0N.", "Walk to BALL000N.", "Go to BALL00N-5.",
            "Go to #BALL00N", "Try ABO00CD.", "Meet ABC0CDO.", "BALL00N", "Start\nBALL00N")) assertEquals(text, scan(text))
        history.record(o, digit = true)
        assertEquals("Meet ABO0CD.", scan("Meet ABO0CD."))
        repeat(5) { scan("It is OPEN.") }
        assertEquals(phrase, scan(phrase))
        history.clear()
        assertEquals(phrase, scan(phrase))
    }

    @Test fun narrowStemsMustBeSeparatedEqualContinuousAndTall() {
        val row = PixelLines.Line(0, 0, 27, 12)
        val bits = BooleanArray(27 * 12)
        for (y in 1..9) for (x in listOf(5, 9)) bits[y * 27 + x] = true
        fun pair() = row.pairedStems(bits, 27, 4, 12) != null
        assertTrue(pair())
        for (column in listOf(4, 5, 7, 9, 10, 11)) {
            bits[4 * 27 + column] = !bits[4 * 27 + column]
            assertFalse(pair())
            bits[4 * 27 + column] = !bits[4 * 27 + column]
        }
        for (x in listOf(5, 9)) bits[3 * 27 + x] = false
        assertFalse(pair())
    }

    @Test fun onlyDetachedColoredDownwardPromptCanBeReRead() {
        val width = 52
        val height = 14
        val pixels = IntArray(width * height)
        for (y in 1..11) for (x in 2..35) if (x % 5 < 2) pixels[y * width + x] = 1
        val text = BooleanArray(pixels.size) { pixels[it] == 1 }
        fun marker(vararg sizes: Int, color: Int = 2, at: Int = 45, outline: Boolean = false, period: Boolean = false): BooleanArray? {
            val panel = pixels.copyOf()
            for ((y, n) in sizes.withIndex()) for (i in 0 until n) panel[(4 + y) * width + at + i - n / 2] = color
            if (period) panel[11 * width + at] = 1
            if (outline) for (side in listOf(-3, 3)) panel[5 * width + at + side] = 1
            val input = BooleanArray(panel.size) { panel[it] != 0 }
            val before = input.copyOf()
            val result = PixelLines.withoutPrompt(panel, width, input)
            assertArrayEquals(before, input)
            return result
        }
        assertArrayEquals(text, marker(5, 5, 5, 3, 1))
        assertArrayEquals(text, marker(5, 5, 5, 3, 1, outline = true))
        assertNull(marker(5, 5, 5, 3, 1, color = 1))
        assertNull(marker(1, 3, 5, 5))
        assertNull(marker(5, 5, 5, 3, 1, period = true))
        assertNull(marker(3, 3, 3))
        assertNull(marker(5, 0, 3, 1))
        assertNull(marker(5, 5, 5, 3, 1, at = 38))
        assertNull(marker(5, 5, 5, 5, 5))
    }

    @Test fun roundLettersRequireAnIdenticalLetterInProseAndAConfusableDigit() {
        fun resolve(input: String, witness: Boolean = true, identical: Boolean = true): String {
            val votes = PixelLines.RoundLetters()
            val oval = GlyphReader.Shape(11, 8, 6, 10)
            if (witness) for (i in input.indices) if (input[i] == 'O') votes.exemplars[i] = oval
            for ((i, ch) in input.withIndex()) if (ch == '0') {
                votes.uncertain[i] = if (identical) oval else oval.copy(a = 7)
            }
            return votes.resolve(input)
        }
        val text = "Open the BALLO0N."
        assertEquals("Open the BALLOON.", resolve(text))
        assertEquals(text, resolve(text, witness = false))
        assertEquals(text, resolve(text, identical = false))
        for (code in listOf("0", "300", "5.00", "A0", "VOID0", "AB0D34", "SAVE-ABCD0FX",
            "B00K", "B00K_308", "09:00", "N0. 4", "2010/01/01", "ABCD0FX", "ABCDE0X/01")) {
            assertEquals(code, resolve(code))
        }
        for (text in listOf("Open slot 100.", "Open slot ABCD0FX.", "Open\nABCD0FX", "Open\nOBCD0FX"))
            assertEquals(text, resolve(text))
    }

    @Test fun anAcuteRequiresVisibleInkAndACompetingCandidateInTheSameFamily() {
        // Generated rows only. The mark sits over a detached, five-column stem.
        val stride = 92
        val row = PixelLines.Line(0, 0, stride, 10)
        val mask = BooleanArray(stride * 10)
        val tick = 12
        val x = row.sourceX(tick)
        mask[x + 1] = true
        mask[stride + x] = true
        for (dy in 3..9) for (dx in -2..2) mask[dy * stride + x + dx] = true
        val letters = "abéēê"
        fun read(acute: Float, ink: BooleanArray? = mask, extra: Int = 0): String? {
            val buf = FloatBuffer.allocate((tick + 1 + extra) * 6)
            for (i in 0 until tick) buf.put(if (i % 2 == 0)
                floatArrayOf(0f, 1f, 0f, 0f, 0f, 0f) else floatArrayOf(0f, 0f, 1f, 0f, 0f, 0f))
            buf.put(floatArrayOf(.39f - acute, .04f, .04f, acute, .35f, .18f))
            if (extra == 2) buf.put(floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f))
            if (extra > 0) buf.put(floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f))
            buf.flip()
            return PixelLines.decode(buf, tick + 1 + extra, letters, row, ink, stride)
        }
        assertEquals("ab".repeat(6) + "é", read(.24f))
        assertNull(read(.24f, null))
        assertNull(read(.24f, BooleanArray(mask.size)))
        assertNull(read(.10f))
        assertEquals("ab".repeat(6) + "é", read(.24f, extra = 1))
        assertEquals("ab".repeat(6) + "éé", read(.24f, extra = 2))
        val spots = mask.copyOf()
        spots[x + 1] = false
        spots[stride + x] = false
        spots[x + 2] = true
        spots[stride + x - 2] = true
        assertNull(read(.24f, spots))
    }
}
