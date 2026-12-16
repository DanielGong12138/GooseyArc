// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RpgPhrasesTest {
    @Test fun slotsReferToMenuPositionsOnlyForKnownLabels() {
        assertEquals("快捷栏", RpgPhrases.translate("Quick Slots"))
        assertEquals("存档位", RpgPhrases.translate("SAVE SLOT"))
        assertEquals("技能栏位", RpgPhrases.translate("Skill slot"))
        assertEquals("交易提议", RpgPhrases.translate("Trade Offers"))
        assertNull(RpgPhrases.translate("Coin Slot"))
    }

    @Test fun controlsPreservePolarityAndRefuseAmbiguousObjects() {
        assertEquals("请不要关闭警报！", RpgPhrases.translate("Please do not switch the alarm off!"))
        assertEquals("打开机器", RpgPhrases.translate("TURN ON THE MACHINE"))
        assertEquals("关闭音乐", RpgPhrases.translate("Switch off music"))
        assertNull(RpgPhrases.translate("Turn off the road"))
        assertNull(RpgPhrases.translate("Turn on the light when ready"))
    }

    @Test fun encountersRequireAllNounsAndModifiers() {
        assertEquals("我们在塔后面发现了一只蓝色的鸟。", RpgPhrases.translate("We spotted a blue bird behind the tower."))
        assertEquals("我能看见一只猫头鹰", RpgPhrases.translate("I CAN SEE AN OWL"))
        assertNull(RpgPhrases.translate("You saw a red bird near the stranger"))
        assertNull(RpgPhrases.translate("I saw a Golden Goose"))
    }

    @Test fun independentLabelsComposeMaterialsElementsAndRanks() {
        assertEquals("冬季外套", RpgPhrases.translate("Winter Coat"))
        assertEquals("丝绸长袍", RpgPhrases.translate("Silk Robe"))
        assertEquals("橡木法杖", RpgPhrases.translate("Oak Staff"))
        assertNull(RpgPhrases.translate("Hospital Staff"))
        assertEquals("青铜手镯", RpgPhrases.translate("Bronze Bracelet"))
        assertEquals("铁头盔", RpgPhrases.translate("IRON HELMET"))
        assertEquals("03枚金币", RpgPhrases.translate("03 GOLD COINS"))
        assertEquals("海洋宝珠", RpgPhrases.translate("sea orb"))
        assertEquals("寒冰水晶", RpgPhrases.translate("Ice Crystal"))
        assertEquals("治疗术士", RpgPhrases.translate("HEALING SORCERER"))
        assertEquals("精英法师", RpgPhrases.translate("Elite Mage"))
        assertEquals("见习炼金术士", RpgPhrases.translate("Apprentice Alchemist"))
        assertEquals("装备钢盾牌！", RpgPhrases.translate("Equip the steel shield!"))
        assertEquals("给我两瓶解毒剂。", RpgPhrases.translate("Give me two antidotes."))
    }

    @Test fun landmarkObjectivesRetainNegationQuantitiesAndHeadings() {
        assertEquals("请不要过桥！", RpgPhrases.translate("Please don't cross the bridge!"))
        assertEquals("千万不要穿越沙漠。", RpgPhrases.translate("NEVER CROSS THE DESERT."))
        assertEquals("保护村庄。", RpgPhrases.translate("Protect the village."))
        assertEquals("守卫营地", RpgPhrases.translate("Defend the camp"))
        assertEquals("请藏好三把红色钥匙。", RpgPhrases.translate("Please hide three red keys."))
        assertEquals("你能取回我的外套吗？", RpgPhrases.translate("Can you retrieve my coat?"))
        assertEquals("第九集", RpgPhrases.translate("EPISODE NINE"))
        assertEquals("第013关", RpgPhrases.translate("Stage 013"))
        assertEquals("向西行驶", RpgPhrases.translate("WESTBOUND"))
        for (line in listOf("Chapter an", "Hide and seek!", "Cross the river if you can.",
                "Cross the road?", "Protect the Silver Tower.", "Find the Camp.", "Keep your promise.", "Unbound"))
            assertNull(line, RpgPhrases.translate(line))
    }

    @Test fun ambiguousActionsUnrecognizedModifiersAndIdentifiersStayIntact() {
        for (s in listOf("Ring", "BOOK", "Shield", "Iron", "Crystal", "Wind", "Iron Mage",
                "Wandering Knight", "SeaGlass Orb", "Green Key Road", "Steel shield fell",
                "Take an elixir.", "Collect four bronze.", "Find the White Knight."))
            assertNull(s, RpgPhrases.translate(s))
    }

    @Test fun commandsAndRepliesComposeTheSameNouns() {
        assertEquals("请收集两颗蓝色宝石！", RpgPhrases.translate("Please collect two blue gems!"))
        assertEquals("你有007瓶绿色药水吗？", RpgPhrases.translate("DO YOU HAVE 007 GREEN POTIONS?"))
        assertEquals("我们需要一张票。", RpgPhrases.translate("We need a ticket."))
        assertEquals("你能给我带来她的信吗？", RpgPhrases.translate("Can you bring me her letter?"))
        assertEquals("找到McKay的钥匙", RpgPhrases.translate("Find McKay’s key"))
        assertEquals("使用ELI的地图", RpgPhrases.translate("USE ELI'S MAP"))
    }
    @Test fun belongingsAndDirectionsUseTheFullNounPhrase() {
        assertEquals("她的蓝色帽子在哪里？", RpgPhrases.translate("Where is her blue hat?"))
        assertEquals("拿上他的盾牌。", RpgPhrases.translate("Take his shield."))
        assertEquals("在学校旁等候", RpgPhrases.translate("Wait by the school"))
        assertNull(RpgPhrases.translate("Take a potion."))
    }
    @Test fun directionsAndScenesUseKnownLandmarks() {
        assertEquals("去旅馆怎么走？", RpgPhrases.translate("How do I get to the inn?"))
        assertEquals("在喷泉向右转！", RpgPhrases.translate("Turn right at the fountain!"))
        assertEquals("商店在神殿北边。", RpgPhrases.translate("The shop is north of the temple."))
        assertEquals("宝箱锁上了", RpgPhrases.translate("The chest is locked"))
    }
    @Test fun familiarInterfacesDisambiguateWordsOnlyInCompleteLabels() {
        assertEquals("公会成员", RpgPhrases.translate("GUILD MEMBERS"))
        assertEquals("队长", RpgPhrases.translate("Squad Leader"))
        assertEquals("火焰抗性", RpgPhrases.translate("Fire Resistance"))
        assertEquals("法术消耗", RpgPhrases.translate("SPELL COST"))
        assertEquals("经验槽", RpgPhrases.translate("Exp Bar"))
        assertEquals("匕首熟练度", RpgPhrases.translate("Dagger Proficiency"))
        assertEquals("镜头速度", RpgPhrases.translate("Camera Speed"))
        assertEquals("装备筛选", RpgPhrases.translate("Equipment Filters"))
        for (s in listOf("Bow", "Another Party", "Party is over", "Blade of Dawn",
            "Mira Stats", "Fight the leader", "WorldMap Mode", "Row a boat", "Party Leader died."))
            assertNull(s, RpgPhrases.translate(s))
    }

    @Test fun warningsAndMissedActionsKeepTheMeaningWithoutGuessingExtraClauses() {
        assertEquals("小心守卫！", RpgPhrases.translate("Beware of the guards!"))
        assertEquals("小心敌人", RpgPhrases.translate("WATCH OUT FOR ENEMIES"))
        assertEquals("她出发得太晚了，没赶上最后一班渡轮。", RpgPhrases.translate("She left too late to catch the last ferry."))
        assertEquals("他们到得太晚了，没能阻止他们", RpgPhrases.translate("THEY ARRIVED TOO LATE TO STOP THEM"))
        assertNull(RpgPhrases.translate("We came too late to catch the fish"))
        assertNull(RpgPhrases.translate("Watch out for the guards at dawn"))
        assertNull(RpgPhrases.translate("He never arrived too late to help."))
    }

    @Test fun commandsAreRestrictedToValidObjectClasses() {
        assertEquals("复活队友", RpgPhrases.translate("Revive allies"))
        assertEquals("锻造盾牌", RpgPhrases.translate("Forge Shield"))
        assertEquals("放弃任务", RpgPhrases.translate("ABANDON QUEST"))
        assertEquals("领取奖品", RpgPhrases.translate("Claim prizes"))
        assertEquals("移除路标", RpgPhrases.translate("Remove Waypoint"))
        assertEquals("体力上限", RpgPhrases.translate("Max stamina"))
        for (s in listOf("Remove Hero", "Track Hammer", "Buy Moonlight", "Recruit Lisa", "Sell herbs now"))
            assertNull(s, RpgPhrases.translate(s))
    }

    @Test fun ambiguousObjectsAndExtraClausesRequireTheModel() {
        for (s in listOf("Find Dawn.", "Find the Green Apple.", "Find her 3 egg.",
                "Buy a apples", "Collect three blue", "Where is the inn on the hill?",
                "The door is open if you hurry.", "Walk west. Turn left.", "Go east\nnow"))
            assertNull(s, RpgPhrases.translate(s))
    }
}
