// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GameItemStatesTest {
    @Test fun chineseObservationsUseTheWholeSubjectAndItsPermittedStates() {
        assertEquals("This shield is rusty.", GameItemStates.translate("这面盾生锈了。", "zh-CN", "en"))
        assertEquals("That helmet is damaged!", GameItemStates.translate("那頂頭盔受損了！", "zh-TW", "en"))
        assertEquals("Your cloak is torn", GameItemStates.translate("你的披风破了", "zh-CN", "en"))
        assertEquals("My cage is locked.", GameItemStates.translate("我的笼子锁上了。", "zh-CN", "en"))
        assertEquals("The chest is still empty.", GameItemStates.translate("寶箱仍然是空的。", "zh-TW", "en"))
        assertEquals("This window is still open!", GameItemStates.translate("這扇窗戶還開著！", "zh-TW", "en"))
        assertEquals("The gate is still closed", GameItemStates.translate("大门还关着", "zh-CN", "en"))
        assertEquals("The door is locked", GameItemStates.translate("门上了锁", "zh-CN", "en"))
    }

    @Test fun germanPredicateKeepsGrammaticalNounCapitalsAndAspect() {
        assertEquals("The gate is closed.", GameItemStates.translate("Das Tor ist zu.", "de", "en"))
        assertEquals("The window is still open!", GameItemStates.translate("Das Fenster ist noch auf!", "de", "en"))
        assertEquals("The cage is still locked.", GameItemStates.translate("Der Käfig ist immer noch verriegelt.", "de", "en"))
        assertEquals("The chest is closed", GameItemStates.translate("Die Schatztruhe ist geschlossen", "de", "en"))
        assertEquals("The door is open.", GameItemStates.translate("Die Tür ist offen.", "de", "en"))
    }

    @Test fun germanObjectsAlsoSupportChineseStateAndAspect() {
        assertEquals("大門仍然鎖著。", GameItemStates.translate("Das Tor ist immer noch verriegelt.", "de", "zh-TW"))
        assertEquals("窗户关着！", GameItemStates.translate("Das Fenster ist zu!", "de", "zh-CN"))
        assertNull(GameItemStates.translate("Das Tor ist zu eng.", "de", "zh-CN"))
        assertNull(GameItemStates.translate("Der Käfig ist nicht auf!", "de", "zh-TW"))
    }

    @Test fun reverseRulesLeaveNamesModifiersNegativesAndQuestionsToTheModel() {
        for (text in listOf("生命之门开着。", "玲的笼子锁上了。", "你的剑还坏了。", "这把窗户开着。",
            "宝箱没有锁上。", "那个宝箱是空的吗？", "门没开着", "盾开着", "我的剑坏了，怎么办？", "门关着\n门开着")) {
            assertNull(text, GameItemStates.translate(text, "zh-CN", "en"))
        }
        for (text in listOf("Die Tür ist zu groß.", "Das Tor ist nicht zu.", "Die Tür ist zu?",
            "Das Tor von Edda ist zu.", "Das Fenster ist offen für alle.", "Die Tür ist Zu.",
            "Die Falle ist zu.", "Die Tor ist zu.", "Das Tor war auf.", "Der Käfig ist noch nicht verschlossen.")) {
            assertNull(text, GameItemStates.translate(text, "de", "en"))
        }
        assertNull(GameItemStates.translate("Die Tür ist offen.", "fr", "en"))
        assertNull(GameItemStates.translate("门开着。", "zh-CN", "de"))
    }

    @Test fun supplyRequestsKeepArticlesAndParticles() {
        assertEquals("J’ai besoin d’une hache", GameItemStates.translate("I need an axe", "en", "fr"))
        assertEquals("Wir brauchen einen Hammer!", GameItemStates.translate("WE NEED A HAMMER!", "en", "de"))
        assertEquals("私にはロープが必要だ", GameItemStates.translate("I need a rope", "en", "ja"))
        assertEquals("너에게는 검이 필요해", GameItemStates.translate("You need a sword", "en", "ko"))
        for (text in listOf("I need a Key", "I need a key?", "We need a new map", "We do not need a key")) {
            assertEquals(null, GameItemStates.translate(text, "en", "es"))
        }
    }

    @Test fun englishStatesKeepPossessionAndPunctuation() {
        assertEquals("私の兜は錆びている!", GameItemStates.translate("My helmet is rusty!", "en", "ja"))
        assertEquals("扉には鍵がかかっている.", GameItemStates.translate("THE DOOR IS LOCKED.", "en", "ja"))
        assertEquals("この盾は壊れている", GameItemStates.translate("This shield is broken", "en", "ja"))
        assertEquals("あなたの袋は空だ", GameItemStates.translate("Your bag is empty", "en", "ja"))
    }

    @Test fun frenchRespectsGenderAndElision() {
        assertEquals("剣は錆びている", GameItemStates.translate("L’épée est rouillée", "fr", "ja"))
        assertEquals("弓は壊れている！", GameItemStates.translate("L'arc est cassé！", "fr", "ja"))
        assertEquals("この檻には鍵がかかっている!", GameItemStates.translate("Cette cage est verrouillée !", "fr", "ja"))
        assertEquals("あなたの錠前は壊れている", GameItemStates.translate("Ta serrure est brisée", "fr", "ja"))
        for (text in listOf("La clé est cassé", "Ce clé est cassée", "La épée est rouillée",
            "Le coffre est ouverte", "Cette arc est brisé", "Le sac est pleine")) {
            assertNull(text, GameItemStates.translate(text, "fr", "ja"))
        }
    }

    @Test fun chineseClassifiersAndScriptDependOnTheTarget() {
        assertEquals("这把钥匙生锈了", GameItemStates.translate("This key is rusted", "en", "zh-CN"))
        assertEquals("這扇門關著。", GameItemStates.translate("Cette porte est fermée。", "fr", "zh-TW"))
        assertEquals("我的披風破了", GameItemStates.translate("Ma cape est déchirée", "fr", "zh-TW"))
    }

    @Test fun leaveOtherMeaningsToTheTranslator() {
        for (text in listOf("The gate is open?", "Is the gate open", "The door is not locked",
            "My old lock is rusty", "The lock is very rusty", "My shield was broken",
            "The sword is locked", "The Bow is broken", "The door is closed if you leave",
            "Locked chest", "OPEN BAG", "My shield is broken\nMy sword is rusty")) {
            assertNull(text, GameItemStates.translate(text, "en", "ja"))
        }
        for (text in listOf("La porte est ouverte ?", "Le coffre est-il fermé", "Le sac est déjà vide",
            "La grille ne ferme pas", "La serrure était cassée", "Le Piège est fermé")) {
            assertNull(text, GameItemStates.translate(text, "fr", "ja"))
        }
        assertNull(GameItemStates.translate("The door is open", "en", "de"))
        assertNull(GameItemStates.translate("The door is open", "fr", "ja"))
    }
}
