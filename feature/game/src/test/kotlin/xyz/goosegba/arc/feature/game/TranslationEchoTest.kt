// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Test

class TranslationEchoTest {
    @Test fun retryOnlyOnLostWordsAndNeverPaintSymbolLoops() = kotlinx.coroutines.runBlocking {
        val requests = mutableListOf<String>()
        val output = translateLiveLines("바람이, 정말 세네요!", "ko", "es") {
            requests += it
            if (requests.size == 1) "¡ ¡¡¡ ¡¡¡" else "El viento es muy fuerte."
        }
        assertEquals("El viento es muy fuerte.", output)
        assertEquals(listOf("바람이, 정말 세네요!", "바람이 정말 세네요"), requests)
        assertEquals("L'été arrive", TranslationEcho.recover("L'été, arrive!", "☆ ☆") { it })
        assertEquals(null, TranslationEcho.recover("Letters!", "☆ ☆") { "..." })
        assertEquals(null, TranslationEcho.recover("Words!", "☆ ☆") { "Word\uFFFD" })
        assertEquals(null, TranslationEcho.recover("words", "☆☆") { error("no identical retry") })
        for ((s,t) in listOf("..." to "…", "HP: 20" to "20", "Run!" to "逃げて！")) {
            assertEquals(t, TranslationEcho.recover(s,t) { error("unnecessary retry") })
        }
    }

    @Test fun spacedPunctuationLoopsOnlyAfterOneMatchingSourceStop() {
        assertEquals("这是什么？", TranslationEcho.clean("What is it?", "这是什么？ ！ ！"))
        assertEquals("快逃!", TranslationEcho.clean("Run!", "快逃! ! ! !"))
        for (s in listOf("No?!", "No???", "What? No!", "No...", "")) {
            assertEquals("不？ ！ ！", TranslationEcho.clean(s, "不？ ！ ！"))
        }
        for (v in listOf("不？！", "不？ ！", "不！ ！ ！", "不？ ！ ！ 还没结束", "不？\n不？ ！ ！")) {
            assertEquals(v, TranslationEcho.clean("No?", v))
        }
    }

    @Test fun dropsOnlyCompleteIdenticalOutputsAndKeepsFinalPunctuation() {
        for ((source, target) in listOf(
            "MEND THE SAIL" to "修补船帆",
            "Attrape le papillon." to "抓住蝴蝶",
            "Abre la ventana" to "打开窗户",
            "Überquere die Straße" to "穿越馬路",
        )) {
            for (space in listOf(" ", "  ", "\t", "　")) {
                for (end in listOf("", "。", ".")) {
                    val once = target + end
                    assertEquals(once, TranslationEcho.clean(source, target + space + once))
                    assertEquals(once, TranslationEcho.clean(source, target + space + target + space + once))
                    assertEquals(once, TranslationEcho.clean(source, once))
                }
            }
        }
    }

    @Test fun doesNotFoldEmphasisQuotedSpeechRepetitionOrProtectedSpans() {
        val echo = "拉起风帆 拉起风帆"
        for (source in listOf(
            "RAISE THE SAIL RAISE THE SAIL", "Raise the sail raise", "Raise the sail!",
            "Raise the sail. Raise the sail.", "Raise the sail\nRaise the sail",
            "Raise, raise the sail", "Raise the sail?", "\"Raise the sail\"",
            "[5100] raise the sail", "Raise the 2 sails", "Raise sails", "船帆を 上げて ください",
        )) assertEquals(source, echo, TranslationEcho.clean(source, echo))
    }

    @Test fun keepsShortPhrasesSoundEffectsAndPartialMatchesIntact() {
        for (output in listOf(
            "走 走", "小心 小心", "别开门 别开门", "咚咚哒哒 咚咚哒哒", "噼里啪啦！噼里啪啦！",
            "慢慢升起 慢慢升起", "举起火把举起火把", "举起火把 举起火把！",
            "举起火把。\n举起火把。", "举起火把 举起火把 再走", "请举起火把 举起火把",
            "举起火把 放下火把", "举起火把 举起木棒", "举起火把！ 举起火把！", "Echo Echo",
        )) assertEquals(output, output, TranslationEcho.clean("Lift the torch", output))
    }
}
