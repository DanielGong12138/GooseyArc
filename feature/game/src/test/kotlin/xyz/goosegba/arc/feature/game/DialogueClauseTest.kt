// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlinx.coroutines.runBlocking

class DialogueClauseTest {
    @Test fun shortRepliesRequireACompleteTokenAndTheCorrectLanguage() {
        assertEquals("No!", MenuTerms.reply("Non !", "fr", "en"))
        assertEquals("是！", MenuTerms.reply("¡Sí!", "es", "zh-TW"))
        assertEquals("¡No!", MenuTerms.reply("いいえ！", "ja", "es"))
        assertEquals("Oui.", MenuTerms.reply("JA.", "de", "fr"))
        assertEquals("否。", MenuTerms.reply("아니요.", "ko", "zh-CN"))
        assertNull(MenuTerms.reply("No way!", "en", "fr"))
        assertNull(MenuTerms.reply("Nein", "en", "fr"))
        assertNull(MenuTerms.reply("No?", "es", "de"))
        assertNull(MenuTerms.reply("Non! Oui.", "fr", "ja"))
    }

    @Test fun isolateOnlyExplicitAnswersBeforeCommas() = runBlocking {
        assertEquals("不，雨停了。", translateLiveLines("いいえ、雨がやんだ。", "ja", "zh-CN") {
            if (it == "雨がやんだ。") "雨停了。" else null
        })
        assertEquals("Yes, tomorrow.", translateLiveLines("Oui, demain.", "fr", "en") {
            if (it == "demain.") "tomorrow." else null
        })
        assertEquals("We cannot go.", translateLiveLines("Nein, wir bleiben.", "de", "en") {
            if (it == "Nein, wir bleiben.") "We cannot go." else null
        })
        assertNull(MenuTerms.leadingReply("No, 14", "en", "zh-CN"))
        assertNull(MenuTerms.leadingReply("No way, stop!", "en", "zh-CN"))
        assertNull(MenuTerms.leadingReply("はい、", "ja", "en"))
        assertNull(MenuTerms.leadingReply("No quiero, gracias.", "es", "en"))
        assertNull(MenuTerms.leadingReply("Oui, monsieur.", "de", "ja"))
    }

    @Test fun completeWeatherClausesPreservePlaceIntensityAndQuestions() {
        assertEquals("Is it snowing lightly in the forest?",
            KoreanWeather.translate("숲에서 눈이 조금 내려요?", "en"))
        assertEquals("It has been raining heavily on the island since this morning.",
            KoreanWeather.translate("아침부터 섬에 비가 세차게 내립니다.", "en"))
        assertEquals("It is still raining outside!",
            KoreanWeather.translate("밖에 계속 비가 오고 있어요!", "en"))
        assertEquals("村里在下小雪。", KoreanWeather.translate("마을에 눈이 조금 내린다.", "zh-CN"))
        assertNull(KoreanWeather.translate("눈이 아파요.", "en"))
        assertNull(KoreanWeather.translate("비가 오지 않아요.", "en"))
        assertNull(KoreanWeather.translate("눈이 와요. 쉬자.", "en"))
        assertNull(KoreanWeather.translate("눈이 내립니다.", "de"))
    }

    @Test fun temperatureInflectionsPreservePlaceTimeAndDegree() {
        assertEquals("It is very cold on the mountain now.", KoreanWeather.translate("지금 산 위는 매우 추워요.", "en"))
        assertEquals("It is hot in the village today!", KoreanWeather.translate("오늘 마을은 덥습니다!", "en"))
        assertEquals("It is cool.", KoreanWeather.translate("선선해요.", "en"))
        assertEquals("It is a little chilly in the forest.", KoreanWeather.translate("숲은 좀 쌀쌀하네요.", "en"))
        assertEquals("很热。", KoreanWeather.translate("더워.", "zh-CN"))
        assertEquals("今天天气很凉爽。", KoreanWeather.translate("오늘 날씨는 선선합니다.", "zh-CN"))
        assertEquals("現在這裡有點熱。", KoreanWeather.translate("지금 여기는 조금 더워요.", "zh-TW"))
        assertEquals("Is it cool outside?", KoreanWeather.translate("밖은 시원해요?", "en"))
        assertEquals("Is it warm now?", KoreanWeather.translate("지금 날씨가 따뜻합니까?", "en"))
        assertEquals("外面冷嗎？", KoreanWeather.translate("밖은 추워요?", "zh-TW"))
    }

    @Test fun ambiguousNegatedAndIncompleteTemperatureClausesFallBack() {
        for (text in listOf(
            "안 추워요.", "오늘 날씨가 덥지 않아요.", "추워요?", "따뜻해요.", "시원해요.",
            "물이 시원해요.", "마음이 따뜻합니다.", "추웠어요.", "날씨가 춥습니까.", "밖은 춥네요?",
            "오늘은 덥습니다. 쉬어요.", "추운 날씨", "민지는 추워요.",
        )) assertNull(text, KoreanWeather.translate(text, "en"))
        assertNull(KoreanWeather.translate("날씨가 따뜻해요.", "ja"))
    }
}
