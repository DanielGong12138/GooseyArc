// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NumericHudTest {
    @Test fun eightPackClockAndShopFieldsPreserveExactSuffixes() = runBlocking {
        val cases = listOf(
            "Countdown|カウントダウン|倒计时|倒數計時|Cuenta atrás|Compte à rebours|Countdown|카운트다운" to "：00:07.82",
            "Unit price|単価|单价|單價|Precio unitario|Prix unitaire|Stückpreis|단가" to " : 00 315,50 €",
            "Rank|順位|排名|排名|Clasificación|Rang|Rang|순위" to ": 009/240",
            "Bonus points|ボーナスポイント|奖励点数|獎勵點數|Puntos extra|Points bonus|Bonuspunkte|보너스 포인트" to "：+047",
        )
        val languages = MenuTerms.languages
        var calls = 0
        for ((names, suffix) in cases) {
            val labels = names.split('|')
            for ((i, src) in languages.withIndex()) for ((j, dst) in languages.withIndex()) {
                if (i == j) continue
                val text = labels[i] + suffix
                assertEquals("$src->$dst $text", labels[j] + suffix,
                    NumericField.parse(text)!!.translate(src, dst) { calls++; null })
            }
        }
        assertEquals(0, calls)
    }

    @Test fun aliasesAndApostrophesDoNotLoseTheCurrencyOrClock() = runBlocking {
        val rows = listOf(
            Triple("fr", "Prix d’achat : £3.70", "买入价 : £3.70"),
            Triple("es", "CUENTA REGRESIVA: 02:11", "倒计时: 02:11"),
            Triple("ja", "値段：￥2,899", "价格：￥2,899"),
            Triple("de", "Verbleibende Zeit: 1:23:42", "剩余时间: 1:23:42"),
            Triple("ko", "필요 경험치: 0859", "所需经验值: 0859"),
            Triple("en", "EXPERIENCE POINTS: +0031", "经验值: +0031"),
            Triple("zh-TW", "餘額：−002", "余额：−002"),
        )
        var calls = 0
        for ((src, line, expected) in rows) {
            assertEquals(src, NumericField.language(line))
            assertEquals(expected, translateLiveLines(line, src, "zh-CN") { calls++; null })
        }
        assertEquals(0, calls)
    }

    @Test fun sharedLabelsDoNotHijackTheLocale() = runBlocking {
        for (label in listOf("Rang", "Gold", "Points", "Countdown", "排名", "時間", "XP", "EXP", "LV", "HP"))
            assertNull(label, NumericField.language("$label: 99"))
        val panel = "Rang: 02\nGold: 45\nXP: +12\nBestzeit: 00:32"
        assertEquals(listOf(panel), GameLanguage.scriptBlocks(panel, GameLanguage.AUTO))
        assertEquals("de", GameLanguage.detect(panel, GameLanguage.AUTO))
        assertEquals("排名: 02\n金币: 45\n经验值: +12\n最佳时间: 00:32",
            translateLiveLines(panel, "de", "zh-CN") { null })
        assertEquals("Rank: 9", translateLiveLines("Rang: 9", "fr", "en") { null })
        assertEquals("単価：277", translateLiveLines("单价：277", "zh-CN", "ja") { null })
    }

    @Test fun neverMatchPartOfAnUnknownLabelOrChangeTheFallback() = runBlocking {
        val seen = mutableListOf<String>()
        val field = NumericField.parse("Temps de repos : 02:25")!!
        assertNull(NumericField.language("Temps de repos : 02:25"))
        assertEquals("休息时间 : 02:25", field.translate("fr", "zh-CN") {
            seen.add(it)
            "休息时间：1"
        })
        assertEquals(listOf("Temps de repos: 1"), seen)
        assertNull(NumericField.parse("Price: 99 gold"))
        assertNull(NumericField.parse("Time left: Run!"))
        assertNull(NumericField.parse("Mira: 030")!!.translate("en", "de") { error("unexpected speaker inference") })
    }
}
