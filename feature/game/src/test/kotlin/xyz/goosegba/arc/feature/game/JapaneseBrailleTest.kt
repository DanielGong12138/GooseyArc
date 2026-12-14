// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JapaneseBrailleTest {
    private fun read(vararg masks: Int) = JapaneseBraille.decode(masks.joinToString("") { ('\u2800' + it).toString() })

    @Test fun nativeWordsReadWithoutSpellingGuesses() {
        assertEquals("こんにちは", JapaneseBraille.decode("⠪⠴⠇⠗⠥"))
        assertEquals("にほん の そら", read(7, 46, 52, 0, 14, 0, 58, 17))
        assertEquals("やゆよ わをん", read(12, 44, 28, 0, 4, 20, 52))
        assertEquals("あいうえお", read(1, 3, 9, 11, 10))
    }

    @Test fun marksAreScopedToExactlyOneKana() {
        assertEquals("がっこー", read(16, 33, 2, 42, 18))
        assertEquals("ぱぴぷぺぽ", read(32, 37, 32, 39, 32, 45, 32, 47, 32, 46))
        assertEquals("げーむ", read(16, 43, 18, 61))
        assertEquals("だいじょーぶ", read(16, 21, 3, 24, 58, 18, 16, 45))
    }

    @Test fun contractionsAndForeignSounds() {
        assertEquals("きゃ ぎょ じゅ ぴゃ", read(8, 33, 0, 24, 42, 0, 24, 57, 0, 40, 37))
        assertEquals("しぇあ", read(8, 59, 1))
        assertEquals("ふぁいる", read(34, 37, 3, 25))
        assertEquals("でぃ ゔ てゅ どぅ", read(24, 23, 0, 16, 9, 0, 40, 29, 0, 50, 29))
    }

    @Test fun numericModeAndPunctuationRespectBoundaries() {
        assertEquals("1234567890", read(60, 1, 3, 9, 25, 17, 11, 27, 19, 10, 26))
        assertEquals("5えん。", read(60, 17, 36, 11, 52, 50))
        assertEquals("あ、  い？ う！", read(1, 48, 0, 0, 3, 34, 0, 9, 22))
    }

    @Test fun wrongCellsAndIncompletePairsInvalidateTheLine() {
        for (value in listOf("", "⠀", "⠁ ⠁", "⠁\n⠁", "⡀", "⣿", "⠁あ")) assertNull(JapaneseBraille.decode(value))
        for (prefix in listOf(8, 16, 24, 32, 40, 56, 60)) assertNull(read(1, prefix))
        assertNull(read(1, 16, 0, 33))
        assertNull(read(32, 33))
        assertNull(read(24, 5))
        assertNull(read(16, 16, 33))
        assertNull(read(60, 1, 36))
    }
}
