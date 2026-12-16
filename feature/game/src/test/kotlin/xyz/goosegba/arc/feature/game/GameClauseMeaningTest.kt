// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GameClauseMeaningTest {
    @Test fun completeRouteCommandsRetainBothClausesAndPolarity() {
        fun render(line: String) = GameItemStates.translate(line,"zh-TW","en")
        assertEquals("Please run northeast!",render("請朝東北跑！"))
        assertEquals("Do not go left. Go forward.",render("别往左走，向前走。"))
        assertEquals("Go southeast. The bridge isn't open yet.",render("向東南走，橋還沒開放。"))
        assertEquals("Do not take the right side. The tunnel has been blocked off!",
            render("不要走右边，隧道被封锁了！"))
        assertEquals("Please do not run west.",render("請別往西跑。"))
        for (s in listOf("  。","东南要塞。","往前走吗？","往左走，如果你願意。","禁止向北跑！",
            "朝東西跑。","向他走。","别往右走，木桥也许修好了。","请朝东跑，向南跑，向西跑。",
            "往南走，橋還没修好嗎？","往北跑","往前走，別停！")) assertNull(s,render(s))
        assertNull(GameItemStates.translate("往前走。","zh-CN","fr"))
    }

    @Test fun directionsRespectTheActionAndTheProhibition() {
        val route = "这条小溪"
        for ((verb, meaning) in listOf("绕过" to "go around", "渡过" to "cross")) {
            assertEquals("We must $meaning this stream!", GameItemStates.translate("我们必须$verb$route！", "zh-CN", "en"))
            assertEquals("You must not $meaning this stream.", GameItemStates.translate("你不得$verb$route。", "zh-CN", "en"))
        }
        assertEquals("This guard has to climb over that wall.",
            GameItemStates.translate("這個守衛得翻過那堵牆。", "zh-TW", "en"))
        assertEquals("She must go through this forest",
            GameItemStates.translate("她必须穿过这片森林", "zh-CN", "en"))
        for (text in listOf("你必须绕过这个河", "他不得不翻过那座山。", "他们得渡过这座塔。",
            "他得绕过那座塔吗？", "她得绕过那座塔才能到达。", "你得绕过这座山？", "我不必穿过那片森林。"))
            assertNull(text, GameItemStates.translate(text, "zh-CN", "en"))
    }

    @Test fun belongingsUseTheExistingObjectAndClassifierTogether() {
        assertEquals("That merchant does not have a shovel.",
            GameItemStates.translate("那個商人沒有鏟子。", "zh-TW", "en"))
        assertEquals("I have an umbrella!", GameItemStates.translate("我有一把雨伞！", "zh-CN", "en"))
        assertEquals("They do not have a map.", GameItemStates.translate("她们没有地图。", "zh-CN", "en"))
        assertEquals("This girl has an axe", GameItemStates.translate("这个女孩有一把斧头", "zh-CN", "en"))
        for (text in listOf("他没有地图商人。", "你没有船吗？", "我有一张钥匙", "我有两把伞。",
            "我的商人没有锤子", "他没有拿地图。", "她没有一把旧斧头。", "这条路没有灯。"))
            assertNull(text, GameItemStates.translate(text, "zh-CN", "en"))
    }

    @Test fun animalsAndMemoryKeepOwnersAndDoNotConsumeNames() {
        assertEquals("他们的白色兔子去哪儿了？", RpgPhrases.translate("Where did their white rabbit go?"))
        assertEquals("我们的猫头鹰在哪里？", RpgPhrases.translate("Where is our owl?"))
        assertEquals("你的地图在哪里？", RpgPhrases.translate("Where is your map?"))
        assertEquals("我们记得她的生日。", RpgPhrases.translate("We remember her birthday."))
        assertEquals("他们忘了你的地址！", RpgPhrases.translate("They forgot your address!"))
        for (text in listOf("Where did her Cat go?", "Where is their Wolf?", "Where did her bird fly?",
            "Where did my fox go after dark?", "I forgot her Address.", "We remember his face?",
            "We forgot his name and address.")) assertNull(text, RpgPhrases.translate(text))
    }

    @Test fun shortCommandsPreserveNegativeAndSpeedAndRequirePunctuation() {
        assertEquals("Run faster!", GameItemStates.translate("Courez plus vite !", "fr", "en"))
        assertEquals("別後退！", GameItemStates.translate("Ne reculez pas !", "fr", "zh-TW"))
        assertEquals("Do not flee!", GameItemStates.translate("¡No huyas!", "es", "en"))
        assertEquals("前進！", GameItemStates.translate("¡Avanza!", "es", "zh-TW"))
        assertEquals("fr", GameLanguage.detect("Fuyez !", "auto"))
        assertEquals("es", GameLanguage.detect("¡No corráis!", "auto"))
        assertEquals("de", GameLanguage.detect("Fuyez !", "de"))
        for (text in listOf("Cours", "Cours de magie !", "Fuis ?", "Cours: santé", "CourS !",
            "Ne cours plus !", "Ne cours !", "Recule sans bruit !", "Avance ! Cours !"))
            assertNull(text, GameItemStates.translate(text, "fr", "en"))
        for (text in listOf("Alto", "¡Alto nivel!", "¡No corre!", "¡No avances todavía!", "Corre?"))
            assertNull(text, GameItemStates.translate(text, "es", "en"))
    }

    @Test fun spanishSensationRequiresACompleteAgreeingPredicate() {
        assertEquals("We are very hungry.", GameItemStates.translate("Tenemos mucha hambre.", "es", "en"))
        assertEquals("他不太渴。", GameItemStates.translate("Él no tiene mucha sed.", "es", "zh-CN"))
        assertEquals("我們不熱！", GameItemStates.translate("¡No tenemos calor!", "es", "zh-TW"))
        assertEquals("You are not sleepy", GameItemStates.translate("Tú no tienes sueño", "es", "en"))
        assertEquals("es", GameLanguage.detect("Tenemos sed.", "auto"))
        for (text in listOf("Tengo un sueño.", "Tiene sed.", "Tenemos mucho hambre.", "Tú tengo sed.",
            "Tienes calor?", "¿No tengo miedo?", "Yo tengo sueño de volar.", "Tenemos sed de justicia.",
            "Ella tiene Frío.", "Tienes miedo de la noche."))
            assertNull(text, GameItemStates.translate(text, "es", "en"))
    }

    @Test fun severalCommandsShareALineWithoutHidingUnknownText() = runBlocking {
        val requests = mutableListOf<String>()
        val result = translateLiveLines("¡Retrocede! No tengo miedo. ¡No corras! ¿Vienes?", "es", "en") {
            requests.add(it)
            "Are you coming?"
        }
        assertEquals("Step back! I am not afraid. Do not run! Are you coming?", result)
        assertEquals(listOf("¿Vienes?"), requests)
    }
}
