// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChineseBrailleTest {
    private fun reads(expected: String, cells: String) = assertEquals(expected, ChineseBraille.decode(cells))

    @Test fun explicitTonesAndWordBoundaries() {
        reads("nǐ hǎo！", "⠝⠊⠄⠓⠖⠄⠰⠂")
        reads("zhōng guó", "⠀⠌⠲⠁⠀⠛⠕⠂⠀")
        reads("mā má mǎ mà ma", "⠍⠔⠁⠍⠔⠂⠍⠔⠄⠍⠔⠆⠍⠔")
        reads("wǒ ài nǐ。", "⠕⠄⠀⠪⠆⠀⠝⠊⠄⠐⠆")
    }

    @Test fun spellingDependsOnTheFollowingFinal() {
        reads("gu ku hu ji qi xi ju qu xu", "⠛⠥⠅⠥⠓⠥⠛⠊⠅⠊⠓⠊⠛⠬⠅⠬⠓⠬")
        reads("nǚ lǜ xué quán jūn", "⠝⠬⠄⠇⠬⠆⠓⠾⠂⠅⠯⠂⠛⠸⠁")
        reads("liú guì jiǔ", "⠇⠳⠂⠛⠺⠆⠛⠳⠄")
        reads("bo po fo me/mo e/o", "⠃⠢⠏⠢⠋⠢⠍⠢⠀⠢")
    }

    @Test fun syllabicInitialsAndShortForms() {
        reads("zhi chi shi ri zi ci si", "⠌⠟⠱⠚⠵⠉⠎")
        reads("shì yī", "⠱⠆⠊⠁")
        reads("shi yi", "⠱⠊")
        reads("ni de me ta", "⠝⠙⠍⠞")
    }

    @Test fun zeroInitialsAndAllIndependentFinals() {
        reads("a e/o er ai ao ei ou an ang en eng", "⠔⠢⠗⠪⠖⠮⠷⠧⠦⠴⠼")
        reads("yi ya yao ye you yan yang yin ying yong", "⠊⠫⠜⠑⠳⠩⠭⠣⠡⠹")
        reads("wu wa wai wei wo wan wang wen weng", "⠥⠿⠽⠺⠕⠻⠶⠒⠲")
        reads("yu yue yuan yun", "⠬⠾⠯⠸")
    }

    @Test fun numbersAndPunctuation() {
        reads("2026", "⠼⠃⠚⠃⠋")
        reads("fēng， hǎo？", "⠋⠼⠁⠐⠓⠖⠄⠐⠄")
        reads("（wǒ）", "⠰⠄⠕⠄⠠⠆")
        reads("“nǐ hǎo！”", "⠘⠝⠊⠄⠓⠖⠄⠰⠂⠘")
        reads("《zhōng guó》", "⠐⠤⠌⠲⠁⠛⠕⠂⠤⠂")
    }

    @Test fun rejectsBrokenCellsInsteadOfGivingPartialReadings() {
        listOf("", "⠀", "⠃", "⠁", "⠍⠔⠁⠂", "⠡A", "⠝⠊⠀⣿", "⠁\n").forEach {
            assertNull(it, ChineseBraille.decode(it))
        }
    }
}
