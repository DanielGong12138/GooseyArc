// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CalendarFieldTest {
    @Test fun hintsRequireAnUnambiguousDatedHeading() {
        for ((s, lang) in listOf(
            "Fälligkeitsdatum: 2040-01-30" to "de", "Date d’ouverture : 2028/02/29" to "fr",
            "更新日：2026/04/01\n受取日：2034/06/19\n登録日：2026/10/29" to "ja",
            "Fecha de entrega: 2034/6/17" to "es", "Contest date: 2035-12-03" to "en",
            "발급일: 2031/11/24" to "ko",
        )) assertEquals(s, lang, GameLanguage.detect(s, GameLanguage.AUTO))
        assertNull(CalendarField.language("Date: 2008/10/04"))
        assertNull(CalendarField.language("今日：2027-01-01"))
        assertNull(CalendarField.language("日期：2027-01-01"))
        assertEquals("en", GameLanguage.detect("Date de départ: 2024-03-01", "en"))
    }

    @Test fun preservesYearMonthDayAndOriginalSeparators() = runBlocking {
        val requested = mutableListOf<String>()
        val out = translateLiveLines("交換日：2028/2/29\n終了日 : 2041-02-28", "ja", "zh-CN") {
            requested.add(it)
            when (it) {
                "交換日" -> "交换日期。"
                "終了日" -> "结束日期:"
                else -> null
            }
        }
        assertEquals("交换日期：2028/2/29\n结束日期 : 2041-02-28", out)
        assertEquals(listOf("交換日","終了日"), requested)
    }

    @Test fun rejectsInvalidOrPartialCalendarDataAndDoesNotDropWords() = runBlocking {
        for (s in listOf("Cora: 2032-02-19","Save date: 2025-02-29","End date: 23/02/01",
            "Start date: 2027-04/06","Test date: 2027-03-16 tomorrow","Date: 2026/13/03",
            "Last date: 2026-05-20\nStart: 2","Test date: 2035-03-00")) {
            assertNull(s, CalendarField.translate(s,"en") { error("unsafe shortening") })
        }
        for (bad in listOf("01/04","2027年",":","?", "日期\n其他", "日期： 2001")) {
            assertNull(CalendarField.translate("失效日期：2098-06-04", "zh-TW") { bad })
        }
    }

    @Test fun keepsCalendarContextForCompactKoreanAndCopiesActualDigits() = runBlocking {
        val row = "발급일：2032/5/16"
        val output = CalendarField.translate(row, "ko") {
            assertEquals(row, it)
            "签发日期: 2030-05-18"
        }
        assertEquals("签发日期：2032/5/16", output)
        assertNull(CalendarField.translate(row, "ko") { "签发日期：20-02" })
        assertNull(CalendarField.language("届满日：2034/01/01"))
    }

    @Test fun quantityFieldsKeepCurrencyAndDurationContext() = runBlocking {
        assertEquals("合计: £20.99", translateLiveLines("Total: £20.99", "en", "zh-CN") { null })
        assertNull(NumericField.language("Total: £20.99"))
        assertEquals("往返时间: 07:29", translateLiveLines("왕복 시간: 07:29", "ko", "zh-CN") { null })
    }

    @Test fun translatedDistanceHonoursTheSourceDecimal() = runBlocking {
        assertEquals("町から3.7km。", translateLiveLines("离小镇3.7公里。","zh-CN","ja") { "町から3km。" })
    }
}
