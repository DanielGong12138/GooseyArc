// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WeatherAndWaitTest {
    @Test fun celestialBodiesSelectTheVerbSenseAndAspect() {
        assertEquals("The sun has risen.", KoreanWeather.translate("해가 떴다.", "en"))
        assertEquals("The moon has just set!", KoreanWeather.translate("방금 달이 졌어요!", "en"))
        assertEquals("Has the full moon already risen?", KoreanWeather.translate("보름달이 벌써 떴습니까?", "en"))
        assertEquals("Is the sun setting?", KoreanWeather.translate("태양이 지고 있어요?", "en"))
        assertEquals("太阳终于升起了！", KoreanWeather.translate("해가 드디어 떴네요!", "zh-CN"))
        assertEquals("滿月已經落下了嗎？", KoreanWeather.translate("이미 보름달이 졌어요?", "zh-TW"))
        for (text in listOf(
            "눈을 떴다.", "배가 떴다.", "해가 안 떴다.", "달이 뜨지 않았다.", "이미 해가 방금 떴어.",
            "달이 떴습니까.", "태양이 졌습니다?", "떴다 해가.", "해가 떴다면 가자.", "달이 떴어. 가자!",
        )) assertNull(text, KoreanWeather.translate(text, "en"))
        assertNull(KoreanWeather.translate("달이 떴다.", "de"))
    }

    @Test fun fogKeepsLocationTimeAndIntensityWithoutMatchingCloudsOrMistNames() {
        assertEquals("There is fog at night.", GameItemStates.translate("夜里有雾。", "zh-CN", "en"))
        assertEquals("There is still thick fog in the valley now!",
            GameItemStates.translate("現在山谷裡還有濃霧！", "zh-TW", "en"))
        assertEquals("There is light fog by the river in the early morning.",
            GameItemStates.translate("清晨河边有薄雾。", "zh-CN", "en"))
        for (text in listOf(
            "夜里没有雾。", "夜裡有霧嗎？", "有雾的话，回去吧。", "夜里有云。", "山上有雾灯。",
            "森林里有毒雾。", "今晚可能有大雾。", "有夜里雾。", "她叫夜雾。", "今晚有雾。小心！", "还有雾。",
        )) assertNull(text, GameItemStates.translate(text, "zh-CN", "en"))
        assertNull(GameItemStates.translate("今晚有雾。", "ja", "en"))
    }

    @Test fun waitRequiresAgreementAndDistinguishesCommandsFromMaintenance() {
        assertEquals("I am waiting.", GameItemStates.translate("Ich warte.", "de", "en"))
        assertEquals("Wait!", GameItemStates.translate("Warte!", "de", "en"))
        assertEquals("You are waiting there for us.", GameItemStates.translate("Du wartest dort auf uns.", "de", "en"))
        assertEquals("Please wait for me!", GameItemStates.translate("Bitte wartet auf mich!", "de", "en"))
        assertEquals("他在等你们。", GameItemStates.translate("Er wartet auf euch.", "de", "zh-CN"))
        assertEquals("請在這裡等我們！", GameItemStates.translate("Warten Sie bitte hier auf uns!", "de", "zh-TW"))
        for (text in listOf(
            "Ich warte nicht.", "Wir wartet hier.", "Ich warte den Motor.", "Ihr wartet die Maschinen.",
            "Die Warte!", "Warte", "Warten Sie?", "Er wartet auf sie.", "Ich warte auf dir.", "Wartet ihr hier?",
            "Bitte warte bitte!", "Dort wir warten.", "Ich warte. Warte!",
        )) assertNull(text, GameItemStates.translate(text, "de", "en"))
        assertNull(GameItemStates.translate("Warte!", "fr", "en"))
    }

    @Test fun independentClausesKeepTheirOrderAndPassUnknownsThrough() = runBlocking {
        assertEquals("Please wait here! We are waiting for you. [Du gehst.]",
            translateLiveLines("Warte bitte hier! Wir warten auf dich. Du gehst.", "de", "en") { "[$it]" })
        assertEquals("There is fog at sea tonight. [真的嗎？]",
            translateLiveLines("今晚海上有霧。真的嗎？", "zh-TW", "en") { "[$it]" })
        assertEquals("太陽正在落下。月亮升起了！[갈까요?]",
            translateLiveLines("해가 지고 있어요. 달이 떴어! 갈까요?", "ko", "zh-TW") {
                assertEquals("갈까요?", it)
                "[$it]"
            })
    }
}
