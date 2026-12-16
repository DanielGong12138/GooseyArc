// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MixedLatinAdvanceTest {
    // Synthesized glyphs with distinct strokes and measured advances. Each
    // uncertain point lies inside the bounds, never in the next cell.
    class Sample(val text: String, uncertain: Boolean = false, damage: Boolean = false) {
        private val bearings = ByteArray(65536)
        private val wide = WideGlyphs.Index(14, bearings)
        private val w = 240
        private val mask = BooleanArray(13 * w)
        private val levels: WideGlyphs.Levels?
        private val first: Int
        private val last: Int
        init {
            val fonts = (11 downTo 5).map { WideGlyphs.Index(it, bearings) }
            wide.space = 4
            wide.proportional = listOf(wide) + fonts
            val changes = mutableListOf<Int>()
            var pen = 1
            for (ch in text) {
                if (ch == ' ') {
                    pen += wide.space
                    continue
                }
                val font = if (ch.code >= 0x3040) wide else fonts[ch.code % fonts.size]
                val left = if (font === wide) 2 else 1
                bearings[ch.code] = left.toByte()
                for (y in 0..12) for (dx in left until font.step - 1) {
                    if (dx == left || y == 0 || y == 12 ||
                        (ch.code and (1 shl (y - 1))) != 0) mask[y * w + pen + dx] = true
                }
                val key = requireNotNull(GlyphReader.shape(mask, w, pen, pen + font.step, 0, 13, true))
                font.exact[key] = ch
                changes.add(6 * w + pen + left + 1)
                pen += font.step
            }
            if (damage) mask[pen + 4] = true
            levels = if (uncertain) {
                val low = mask.copyOf()
                val high = mask.copyOf()
                for (at in changes) {
                    low[at] = false
                    high[at] = true
                    mask[at] = !mask[at]
                }
                WideGlyphs.Levels(low, high)
            } else null
            val columns = (0 until w).filter { x -> (0..12).any { y -> mask[y * w + x] } }
            first = columns.first()
            last = columns.last()
        }

        fun read() = with(WideGlyphs) { wide.numberLine(mask, w, 0..12, first, last, levels) }
    }

    @Test fun wordsAndSingleLettersNeedNoDigit() {
        for (line in listOf("東 A 西", "AB駅", "日B本", "港 Air", "길 Bus 정류장", "北 XP 南")) {
            assertEquals(line, line, Sample(line).read())
        }
    }

    @Test fun recoverQuantizedMixturesInEitherDirection() {
        for (line in listOf("駅A", "XP 右", "南Air駅", "海12橋", "B7番", "朝 A 夕")) {
            assertEquals(line, line, Sample(line, uncertain = true).read())
        }
    }

    @Test fun doNotAcceptUnmatchedInkOrSingleScriptRows() {
        for (uncertain in listOf(false, true)) {
            for (line in listOf("123456", "AB12", "ABCD", "天地山川", "月:日")) {
                assertNull(line, Sample(line, uncertain).read())
            }
            assertNull(Sample("駅 A", uncertain, damage = true).read())
        }
    }
}
