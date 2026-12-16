// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class DialogueClockTest {
    @Test fun preservesExplicitEarlyAndLateClocksInTranslatedSentences() = runBlocking {
        val cases = listOf(
            listOf("en", "zh-CN", "Meet by the pier at 05:27.", "下午5時27分在码头见。", "05:27在码头见。"),
            listOf("es", "zh-TW", "Sale a las 20:52.", "出發時間為下午9點52分。", "出發時間為20:52。"),
            listOf("zh-CN", "ja", "请在 23:05 出发。", "午後2時5分に出発してください。", "23:05に出発してください。"),
            listOf("fr", "ko", "Départ à 00:18.", "오후 2시 18분 출발.", "00:18 출발."),
        )
        for ((src, dst, text, output, expected) in cases) {
            val seen = mutableListOf<String>()
            assertEquals(expected, translateLiveLines(text, src, dst) { seen.add(it); output })
            assertEquals(listOf(text), seen)
        }
    }

    @Test fun leavesValidTwelveHourConversionsAndAmbiguousNumbersAlone() {
        for ((src, reply) in listOf(
            "Ab 18:05." to "下午6点05分。",
            "From 09:21." to "上午9点21分。",
            "At 07:15 pm" to "晚上7点15分",
            "At 07:15 p.m." to "晚上7点15分",
            "7:15" to "下午7点15分",
            "下午 06:25" to "午後6時25分",
            "At 11:12" to "下午11点12分",
            "18:33 to 20:12" to "下午8点12分",
            "04:18" to "上午8点18分，20人",
            "02:03:06" to "下午2点03分",
            "06:20" to "下午6点",
            "Error 23:89" to "错误号 04:29",
            "00:45" to "时限 45 秒"
        )) assertEquals(src, reply, DialogueClock.preserve(src, reply, "zh-CN"))
        assertEquals("7:14 PM", DialogueClock.preserve("06:14", "7:14 PM", "en"))
    }

    @Test fun keepsSpacesAndFullWidthSyntax() {
        assertEquals("集合時間 07：38。", DialogueClock.preserve("Depart 07：38.", "集合時間 下午 7:38。", "zh-TW"))
        assertEquals("21:30 出发", DialogueClock.preserve("Arrive 21:30", "20:30 出发", "zh-CN"))
    }
}
