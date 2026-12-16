// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NumericFieldTest {
    @Test fun translatesStatsInEveryPackAndKeepsFormatting() = runBlocking {
        val levels = listOf("Level", "レベル", "等级", "等級", "Nivel", "Niveau", "Stufe", "레벨")
        var calls = 0
        for ((i, src) in MenuTerms.languages.withIndex()) for ((j, dst) in MenuTerms.languages.withIndex()) {
            if (src == dst) continue
            val suffix = " : 007/100"
            assertEquals("$src/$dst", levels[j] + suffix, translateLiveLines(levels[i] + suffix, src, dst) {
                calls++
                null
            })
        }
        assertEquals(0, calls)
    }

    @Test fun usesOnlyUnambiguousHudNamesAsLanguageHints() {
        assertEquals("es", GameLanguage.detect("Nivel: 007", GameLanguage.AUTO))
        assertEquals("fr", GameLanguage.detect("Score : 456\nNiveau : 02", GameLanguage.AUTO))
        assertEquals("de", GameLanguage.detect("Stufe: 25", GameLanguage.AUTO))
        assertEquals("ja", GameLanguage.detect("攻撃力：150", GameLanguage.AUTO))
        assertEquals("zh-TW", GameLanguage.detect("等級：7", GameLanguage.AUTO))
        assertNull(NumericField.language("Score : 085"))
        assertNull(NumericField.language("命中率: 7%"))
        assertEquals("en", GameLanguage.detect("Go to the next village!\nNiveau: 8", GameLanguage.AUTO))
        val mixed = "Niveau: 2\nNivel: 3\nStufe: 4"
        assertEquals(mixed.lines(), GameLanguage.scriptBlocks(mixed, GameLanguage.AUTO))
        assertEquals(listOf(mixed), GameLanguage.scriptBlocks(mixed, "en"))
    }

    @Test fun probabilityDoesNotSwitchAnEnglishPageToFrenchLuck() = runBlocking {
        val text = "Level: 3\nChance: 25%"
        assertEquals(listOf(text), GameLanguage.scriptBlocks(text, GameLanguage.AUTO))
        assertEquals("en", GameLanguage.detect(text, GameLanguage.AUTO))
        assertEquals("等级: 3\n概率: 25%", translateLiveLines(text, "en", "zh-CN") { null })
        assertEquals("幸运 : 08", translateLiveLines("Chance : 08", "fr", "zh-CN") { null })
        assertEquals("確率：24％", translateLiveLines("Chance：24％", "de", "ja") { null })
        for (key in listOf("Chance", "Force", "Endurance"))
            assertNull(NumericField.language("$key: 25"))
    }

    @Test fun differentValuesShareTheLabelButNotTheAnswer() = runBlocking {
        val seen = mutableListOf<String>()
        val result = translateLiveLines("回復量：+120\n回復量：+85\n防御力：023", "ja", "zh-CN") {
            seen.add(it)
            "恢复量: 1"
        }
        assertEquals(listOf("回復量: +1", "回復量: +1"), seen)
        assertEquals("恢复量：+120\n恢复量：+85\n防御力：023", result)
    }

    @Test fun preservesSignsSeparatorsMoneyAndClockFields() = runBlocking {
        for ((input, cue, out) in listOf(
            Triple("Altitude : -1 202", "Altitude: -1", "海拔: 1"),
            Triple("Coût : 42,75 €", "Coût: 1 €", "费用：1€"),
            Triple("구매가 : ₩12,540", "구매가: ₩1", "售价:₩1"),
            Triple("成功率：96%", "成功率: 1%", "概率: 1%"),
            Triple("開始：00:08:09", "開始: 1", "开始:1"),
        )) {
            val field = requireNotNull(NumericField.parse(input))
            val got = field.translate("fr", "zh-CN") {
                assertEquals(cue, it)
                out
            }
            val head = out.substringBefore(':').substringBefore('：')
            assertEquals(head + input.dropWhile { it.isLetter() }, got)
        }
    }

    @Test fun restoresOriginalCurrencyAfterDecoderSpellsItOut() = runBlocking {
        val charge = NumericField.parse("Frais : 1.245,35 €")!!
        assertEquals("费用 : 1.245,35 €", charge.translate("fr", "zh-CN") { "费用: 1 欧元" })
        assertEquals("料金 : 1.245,35 €", charge.translate("fr", "ja") { "料金: 1 ユーロ" })
        assertNull(charge.translate("fr", "ja") { "料金: 1円から" })
        assertNull(charge.translate("fr", "ja") { "料金: 11円" })
        assertNull(NumericField.parse("Poids : 245")!!.translate("fr", "ja") { "重さ: 1円" })
    }

    @Test fun neverMasksDialogueNamesDatesOrUnitsWrittenInWords() = runBlocking {
        for (input in listOf("HP: 30 pts", "Alex: Run!", "12:03", "ID: 4: Ready", "技能：1级", "10月：2日",
            "甲：", "：05", "Score: 2\n1", "位置：123.4N", "Score: 1 + 5", "Game: ----", "Score: 1."))
            assertNull(input, NumericField.parse(input))
        for ((s, src) in listOf("Cora: 120" to "en", "记录：2021-02-15" to "zh-CN", "Fecha: 12/10/25" to "es")) {
            var used = false
            assertNull(NumericField.parse(s)!!.translate(src, "ja") { used = true; "誤り：1" })
            assertTrue(!used)
        }
    }

    @Test fun aLostOrDuplicatedCueFallsBackToTheWholeOriginalLine() = runBlocking {
        for (invalid in listOf("重量", "重量: 11", "重量: 1 / 1", "重量: 1 和别的东西", "<unk>:1", "")) {
            val calls = mutableListOf<String>()
            val result = translateLiveLines("重量：0358", "zh-CN", "ja") {
                calls.add(it)
                if (it == "重量: 1") invalid else "重さ：0358"
            }
            assertEquals(listOf("重量: 1", "重量：0358"), calls)
            assertEquals("重さ：0358", result)
        }
    }

    @Test fun wrappedUnitsStayWithTheFullAmount() = runBlocking {
        val calls = mutableListOf<String>()
        val result = translateLiveLines("Room fee: 5\ngold per night.\nLevel: 02", "en", "zh-CN") {
            calls.add(it)
            "每晚房费为5金币。"
        }
        assertEquals(listOf("Room fee: 5 gold per night."), calls)
        assertEquals("每晚房费为5金币。\n等级: 02", result)
    }

    @Test fun aFieldCannotBecomeTheTailOfThePreviousSentence() = runBlocking {
        val calls = mutableListOf<String>()
        val result = translateLiveLines("A hero with\nDefense: 123\nRun!", "en", "ja") {
            calls.add(it)
            when (it) {
                "A hero with" -> "勇者と"
                "Run!" -> "走れ！"
                else -> null
            }
        }
        assertEquals("勇者と\n防御力: 123\n走れ！", result)
        assertTrue(calls.none { "123" in it })
    }
}
