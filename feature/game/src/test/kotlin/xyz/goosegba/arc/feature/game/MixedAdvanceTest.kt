// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MixedAdvanceTest {
    // Each glyph has a unique silhouette. No Android fonts or downloaded
    // vocabulary are needed to verify advances, word breaks and ink coverage.
    private fun recognize(text: String, damage: Boolean = false) = with(WideGlyphs) {
        val bearings = ByteArray(65536)
        val wide = WideGlyphs.Index(12, bearings)
        val digits = WideGlyphs.Index(7, bearings)
        val symbol = WideGlyphs.Index(4, bearings)
        wide.space = 3
        wide.proportional = listOf(wide, digits, symbol)
        val w = 256
        val mask = BooleanArray(12 * w)
        var pen = 0
        for (ch in text) {
            if (ch == ' ') {
                pen += wide.space
                continue
            }
            val font = when (ch) {
                in '0'..'9' -> digits
                ':', '.' -> symbol
                else -> wide
            }
            val l = if (font == wide || ch == '1') 2 else 1
            bearings[ch.code] = l.toByte()
            for (y in 0..11) for (x in l until font.step - 1) {
                if (x == l || y == 0 || (y == 11 && x + 2 == font.step) ||
                    (y > 0 && ch.code and (1 shl (y - 1)) != 0)) mask[y * w + pen + x] = true
            }
            val key = requireNotNull(GlyphReader.shape(mask, w, pen, pen + font.step, 0, 12, full = true))
            font.exact[key] = ch
            pen += font.step
        }
        if (damage) mask[pen + 6] = true
        val columns = (0 until w).filter { x -> (0..11).any { y -> mask[y * w + x] } }
        wide.numberLine(mask, w, 0..11, columns.first(), columns.last(), null)
    }

    @Test fun resumesFullWidthAfterAmountsTimesAndSpaces() {
        for (s in listOf("港 23:45 駅", "1枚の札", "毎日6時", "出発19:54", "船 7.20 元", "新宿駅7番")) {
            assertEquals(s, s, recognize(s))
        }
    }

    @Test fun rejectsUnmatchedInkAndNumberOnlyRows() {
        assertNull(recognize("道 24", damage = true))
        assertNull(recognize("23:49"))
        assertNull(recognize("春夏秋冬"))
    }
}
