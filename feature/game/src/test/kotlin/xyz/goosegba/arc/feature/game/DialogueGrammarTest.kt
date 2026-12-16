// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DialogueGrammarTest {
    @Test fun wrappedNumbersReachTheSamePlaceParserAndKeepLeadingZeros() = runBlocking {
        for (line in listOf("Enter Room No. 0017.", "Enter Room No.\n0017.", "ENTER ROOM NO.\n0017.")) {
            assertEquals("进入0017号房间。", translateLiveLines(line, "en", "zh-CN") {
                throw AssertionError("Unexpected model request: $it")
            })
        }
        assertEquals("[No. 42 won.]", translateLiveLines("No.\n42 won.", "en", "fr") { "[$it]" })
    }

    @Test fun wrappedTitlesDoNotConsumeSpeakersOrNegativeReplies() = runBlocking {
        for (title in listOf("Dr.", "Ms.", "Prof.")) {
            val sentence = "Ask $title\nQuinn tomorrow."
            assertEquals("[Ask $title Quinn tomorrow.]", translateLiveLines(sentence, "en", "ja") { "[$it]" })
        }
        assertEquals("[Dr.]\n[Arden: Hello.]", translateLiveLines("Dr.\nArden: Hello.", "en", "fr") { "[$it]" })
        assertEquals("[No.] [We need more time.]", translateLiveLines("No. We need more time.", "en", "fr") { "[$it]" })
        assertEquals("[No. 19 arrived.] [We can go.]", translateLiveLines("No. 19 arrived. We can go.", "en", "fr") { "[$it]" })
    }

    @Test fun placePredicatesPreserveTheSubjectAndPolarity() = runBlocking {
        suspend fun local(sentence: String) = translateLiveLines(sentence, "en", "zh-CN") {
            throw AssertionError("Recognized location was lost: $it")
        }
        assertEquals("Inez不在图书馆。", local("Inez’s not at the library."))
        assertEquals("Dex不在002号房间！", local("Dex isn't in Room No. 002!"))
        assertEquals("Mira不在城镇。", local("Mira is not in town."))
        assertEquals("Mira在城镇。", local("Mira is in town."))
        assertEquals("Mira正在港口等候。", local("Mira's waiting at the harbor."))
        assertNull(GameEnglish.translate("Inez is not waiting at the market.", setOf("Inez")))
        assertNull(GameEnglish.translate("Dex's room is in town.", setOf("Dex")))
    }

    @Test fun apostropheAfterNameKeepsTheEntireClauseForTheModel() = runBlocking {
        for ((tail, rendered) in listOf("not ready." to "尚未准备好。", "already left." to "已经走了。",
            "coat is damp." to "的外套湿了。")) {
            assertEquals("Arden$rendered", translateLiveLines("Arden’s $tail", "en", "zh-CN") {
                assertEquals("[5100]'s $tail", it)
                "[5100]$rendered"
            })
        }
        assertEquals("Arden的队伍", translateLiveLines("Arden's team", "en", "zh-CN") {
            throw AssertionError("Known label sent to the model")
        })
    }

    @Test fun lostMarkerRetriesWholeClauseAndRejectsRenamesAndDuplicates() = runBlocking {
        val input = "I think Jo-Lynn's gone."
        val marked = "I think [5100]'s gone."
        for (reply in listOf("我想Jo-Lynn走了。", "我想Jo-Lynne走了。", "我想Jo-Lynn和Jo-Lynn走了。", "我想她走了。")) {
            val calls = mutableListOf<String>()
            val result = translateLiveLines(input, "en", "zh-CN") {
                calls.add(it)
                if (it == marked) "标记丢失" else reply
            }
            assertEquals(listOf(marked, input), calls)
            if (reply == "我想Jo-Lynn走了。") assertEquals(reply, result) else assertNull(result)
        }
    }
}
