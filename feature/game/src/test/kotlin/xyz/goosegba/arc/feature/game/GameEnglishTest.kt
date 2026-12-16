// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GameEnglishTest {
    @Test fun accentedNamesCanReachTheBilingualTokenizerButMixedScriptsCannot() {
        for (s in listOf("Visit São Jorge.", "I met Léa at the café.", "Go to Łódź!", "Don’t wait…"))
            org.junit.Assert.assertTrue(GameEnglish.bilingualAlphabet(s))
        for (s in listOf("007", "ß", "A×B", "Route 一", "Go →", "Meet Иван."))
            org.junit.Assert.assertFalse(GameEnglish.bilingualAlphabet(s))
    }

    private suspend fun local(text: String) =
        translateLiveLines(text, "en", "zh-CN") { throw AssertionError("Unexpected model input $it") }

    @Test fun preserveDirectionAndProhibitionWithoutGuessingVerbsOrLocations() = runBlocking {
        assertEquals("请不要在桥边向右转。", local("Please do not turn right at the bridge."))
        assertEquals("千万不要在那里向北走！", local("NEVER WALK NORTH THERE!"))
        assertEquals("不要在这里直走。", local("Don't go straight here."))
        assertEquals("在河边向左转。", local("Turn left at the river."))
        for (line in listOf("Turn east.", "I left here.", "Don't turn down the offer.",
            "Never turn left at the stairs.", "Go north?", "Please go to bed.")) {
            assertNull(line, RpgPhrases.translate(line))
        }
    }

    @Test fun subjectDemonstrativeDoesNotHideMixedCasePossessives() = runBlocking {
        assertEquals("那些是Jo-Lynn的靴子吗？", translateLiveLines("Are those Jo-Lynn’s boots?", "en", "zh-CN") {
            assertEquals("Are those [5100]'s boots?", it)
            "那些是[5100]的靴子吗？"
        })
        assertEquals("国王的大衣", translateLiveLines("The King's coat", "en", "zh-CN") {
            assertEquals("The King's coat", it)
            "国王的大衣"
        })
    }

    @Test fun missingGapAfterPossessiveRequiresAnApostropheAndAWholeNoun() = runBlocking {
        assertEquals("Talia的再战", local("Talia ’ srematch"))
        assertEquals("McKay的队伍。去见McKay。", local("McKay'steam. Meet McKay."))
        assertEquals("Jo-Lynn的任务！", local("Jo-Lynn'squest!"))
        assertEquals("O'Neil的挑战", local("O’Neil’s challenge"))
        assertEquals("IRIS的重要道具", local("IRISʼSKEY ITEMS"))
        assertEquals("en", GameEnglish.source("Irisʼs map", "ja"))
        assertEquals("ja", GameEnglish.source("Irisʼs map を見る", "ja"))
        for (line in listOf("Talia steam", "Talia'steamwork", "It'steam", "Let'sbattle", "Talia'squest is over.")) {
            assertEquals("整句", translateLiveLines(line, "en", "zh-CN") {
                assertEquals(line, it)
                "整句"
            })
        }
    }

    @Test fun contractedLocationPredicatesDoNotBecomePossessiveLabels() = runBlocking {
        assertEquals("Nora在洞穴。", local("Nora's in the cave."))
        assertEquals("Devon正在2号房间等候。", local("Devon’s waiting at\nRoom No. 2."))
        assertEquals("ALIX在大门。", local("ALIX'S AT THE GATE."))
        assertEquals("夜间，Rae在村庄。", local("At night, Rae's in the village."))
    }

    @Test fun modelGetsNegativeAuxiliariesWithoutChangingNamesOrQuestions() {
        assertEquals("The keys are not here.", EnglishNegation.expand("The keys aren't here."))
        assertEquals("Ada's horse cannot jump.", EnglishNegation.expand("Ada's horse can’t jump."))
        assertEquals("I will not move.", EnglishNegation.expand("I won't move."))
        assertEquals("WE DID NOT GO", EnglishNegation.expand("WE DIDN'T GO"))
        assertEquals("Isn't it late?", EnglishNegation.expand("Isn't it late?"))
        assertEquals("Canaan's house", EnglishNegation.expand("Canaan's house"))
        assertEquals(true, EnglishNegation.containsNegative("I cannot answer."))
        assertEquals(true, EnglishNegation.containsNegative("Don't panic!"))
        assertEquals(true, EnglishNegation.containsNegative("They are not there."))
        assertEquals(false, EnglishNegation.containsNegative("Leave a note in the notebook."))
    }

    @Test fun discourseMarkersAndTagQuestionsRespectPolarityScope() {
        assertEquals(true, EnglishNegation.single("But we can't climb that ladder."))
        assertEquals(false, EnglishNegation.single("But I didn't agree, but she did."))
        assertEquals(false, EnglishNegation.single("She knew it, but I did not."))
        val tag = "It's cold but you like the snow, don't you?"
        assertEquals(true, EnglishNegation.single(tag))
        assertEquals(true, EnglishNegation.single("It's noisy, but quite lively, don't you agree?"))
        assertEquals(false, EnglishNegation.single("It's noisy, but don't you agree with them?"))
        assertEquals(true, EnglishNegation.preserved(tag, "天气冷但你喜欢雪，不是吗？"))
        assertEquals(false, EnglishNegation.preserved(tag, "天气冷但你不喜欢雪。"))
        assertEquals(false, EnglishNegation.preserved("I cannot read.", "我能读，不是吗？"))
        assertEquals(false, EnglishNegation.preserved("Do not run.", "不管什么，跑吧。"))
        assertEquals(true, EnglishNegation.preserved("I cannot stay.", "不管怎样我不能留下。"))
    }

    @Test fun oneNegativeOnlyForSimpleClauses() {
        for (input in listOf("I cannot see the castle.", "Don't climb the wall!", "We never left."))
            assertEquals(input, true, EnglishNegation.single(input))
        for (input in listOf("The door opens.", "Not only the door.", "I can't do it without help.",
            "I can't wait and will not stay.", "Never say never.", "Nothing. Nobody.",
            "Don't touch it unless you have gloves.", "It was not until Friday."))
            assertEquals(input, false, EnglishNegation.single(input))
    }

    @Test fun negativeOutputNeedsAPredicateAndUnchangedNumbers() {
        val input = "We cannot open gate 7."
        for (s in listOf("我们无法打开7号门。", "我們無法打開7號門。", "7号门打不开。"))
            assertEquals(s, true, EnglishNegation.preserved(input, s))
        for (s in listOf("7号门打开了。", "我们无法打开门。", "我们无法打开17号门。", "7号门不", "7号门不。",
            "7号门特别重。", "7号门，别人的锁。", "7号门，未来再开。", "7号门打不开，7号门打开。", "7号门不开，门不开。"))
            assertEquals(s, false, EnglishNegation.preserved(input, s))
        assertEquals(true, EnglishNegation.preserved("We cannot save now.", "现在不能保存。"))
        assertEquals(false, EnglishNegation.preserved("We cannot save now.", "我们现在不能救人。"))
    }

    @Test fun scopeAndPolarityRejectMisleadingCandidates() {
        for (s in listOf("No ships arrived.", "None returned.", "We arrived without food.",
            "I never agreed, but Lana did.", "He did not agree although I did.")) {
            assertEquals(s, true, EnglishNegation.containsNegative(s))
            assertEquals(s, false, EnglishNegation.single(s))
        }
        assertEquals(false, EnglishNegation.containsNegative("Visit room No. 5."))
        assertEquals(false, EnglishNegation.preserved("Weiyang did not open the door.", "未央开了门。"))
        assertEquals(true, EnglishNegation.preserved("Weiyang did not open the door.", "未央没开门。"))
        assertEquals(false, EnglishNegation.preserved("I did not save the map.", "我不小心保存了地图。"))
        for (s in listOf("我没有锁门，已经锁门了。", "我沒有鎖門，已經鎖門了。", "我不会锁门，可以锁门呀。"))
            assertEquals(s, false, EnglishNegation.preserved("I did not lock the gate.", s))
        assertEquals(true, EnglishNegation.preserved("I did not lock the gate.", "我沒有鎖門。"))
    }

    @Test fun compactQuestIncludesAllRowsAndPreservesCase() = runBlocking {
        assertEquals("Mira的再战", local("Mira ’ s rematch"))
        assertEquals("Jo-Anne的队伍", local("Jo-Anneʼs team"))
        assertEquals("LYRA的背包", local("LYRA'S BAG"))
        assertEquals("LYRA住在村庄。", local("LYRA LIVES IN THE VILLAGE."))
        assertEquals("McKay的背包", local("McKay's bag"))
        val text = "Area Two: at night, Mira\nlives in Room No. 5,\nthe house near the lake\nin the north of the forest. Defeat him in a\nbattle."
        assertEquals("二区：夜间，Mira住在5号房间，即森林北部湖附近的房子。在对战中击败他。", local(text))
    }

    @Test fun numberedLocationsAndNamedInstructionsWorkIndependently() = runBlocking {
        assertEquals("进入4号道馆。", local("Enter Gym No. 4."))
        assertEquals("在再战中击败Alex！", local("Beat Alex in a rematch!"))
        assertEquals("前往山丘上的塔。", local("Go to the tower on the hill."))
        assertEquals("与Mia交谈。", local("Talk to\nMia."))
        assertEquals("按下 START\n继续\n技能", local("PRESS START\nContinue\nSkills"))
    }

    @Test fun modelPunctuationMayChangeButNamesCannotBeLostOrDuplicated() = runBlocking {
        assertEquals("你好，Alice！", translateLiveLines("Hi, Alice!", "en", "zh-CN") {
            assertEquals("Hi, [5100]!", it)
            "你好，（5100）！"
        })
        assertEquals("找到Jana!", translateLiveLines("Find Jana!", "en", "zh-CN") {
            if (it == "Find") "找到" else "[5100][5100]"
        })
        assertEquals("区域标题", translateLiveLines("Forest South: danger", "en", "zh-CN") {
            assertEquals("Forest South: danger", it)
            "区域标题"
        })
    }

    @Test fun unsupportedClausesStayIntactAndUnknownTokensAreNotShown() = runBlocking {
        val text = "Go to the tower and wait until dawn."
        assertEquals("到塔边等到天亮。", translateLiveLines(text, "en", "zh-CN") {
            assertEquals(text, it)
            "到塔边等到天亮。"
        })
        assertEquals("other language", translateLiveLines("Rematch", "en", "ja") { "other language" })
        assertNull(translateLiveLines("Examine it.", "en", "zh-CN") { "调查<unk>" })
    }

    @Test fun japaneseDefaultUsesEnglishOnlyWithEvidenceInThisBlock() {
        for (text in listOf("Aria's quest", "Save", "Stay in the forest.", "Press Start")) {
            assertEquals("en", GameEnglish.source(text, "ja"))
        }
        for (text in listOf("春の村", "Aria's quest を開始", "HP 20", "Mira", "IN IN", "A B")) {
            assertEquals("ja", GameEnglish.source(text, "ja"))
        }
        assertEquals("es", GameEnglish.source("Start", "es"))
    }

    @Test fun uppercaseModelInputRetainsAcronymsNamesAndCounters() = runBlocking {
        assertEquals("Restore the HP of [5100]!", GameEnglish.modelInput("RESTORE THE HP OF [5100]!"))
        assertEquals("I need your ID", GameEnglish.modelInput("I NEED YOUR ID"))
        for (text in listOf("Lyra and McCoy", "Use Gate C-28", "HP 15", "SKILL")) {
            assertEquals(text, GameEnglish.modelInput(text))
        }
        assertNull(translateLiveLines("A\uFFFDB", "en", "zh-CN") { error("unreadable input") })
        assertEquals("[KEEP WALKING TO REACH HOME]", translateLiveLines("KEEP WALKING\nTO REACH HOME", "en", "ja") { "[$it]" })
    }

    @Test fun keepPrintedWordsIntactAndJoinGrammaticalWraps() = runBlocking {
        for (text in listOf("Rina smiles", "Hot steam", "Rina squest", "Bring matches!")) {
            assertEquals("en", GameEnglish.source(text, "ja"))
            assertEquals("[$text]", translateLiveLines(text, "en", "zh-CN") { "[$it]" })
        }
        for (text in listOf("Go through the\nNorth Gate.", "CHECK THE\nFINAL RECORD.",
                "You need\n38 crystals.", "Take the key to\nBlue Harbor.")) {
            assertEquals("[" + text.replace('\n', ' ') + "]", translateLiveLines(text, "en", "ja") { "[$it]" })
        }
        assertEquals("[North]\n[South]", translateLiveLines("North\nSouth", "en", "ja") { "[$it]" })
    }
    @Test fun onlyUnpunctuatedCapitalsWithAnInvertedSubjectGetAQuestionMark() {
        assertEquals("Do we need help?", GameEnglish.multilingualInput("DO WE NEED HELP"))
        assertEquals("Did she leave?", GameEnglish.multilingualInput("DID SHE LEAVE"))
        assertEquals("Do your best", GameEnglish.multilingualInput("DO YOUR BEST"))
        assertEquals("Do it now", GameEnglish.multilingualInput("DO IT NOW"))
        assertEquals("What did I lose?", GameEnglish.multilingualInput("What did I lose?"))
        assertEquals("Did they win!", GameEnglish.multilingualInput("DID THEY WIN!"))
    }

    @Test fun retainContextNamesAndPunctuationWithoutChangingTheOcr() = runBlocking {
        val query = EnglishInput("Did [5100] meet [5101]?")
        assertEquals("Did Qzx meet Qzy?", query.source)
        assertEquals("[5100]见到[5101]了吗？", query.restore("Qzx见到Qzy了吗？"))
        assertNull(query.restore("Qzx见到了吗？"))
        assertNull(query.restore("Qzx Qzy Qzx"))
        assertEquals("How far now?", EnglishInput("HOW FAR NOW").source)
        assertEquals("Move both boxes.", EnglishInput("MOVE BOTH BOXES").source)
        assertEquals("Can Iris help?", EnglishInput("Can Iris help?").source)
        assertEquals("Nia能来吗？", translateLiveLines("Can Nia come?", "en", "zh-CN") {
            assertEquals("Can [5100] come?", it)
            "[5100]能来吗？"
        })
        assertEquals("[STAY INSIDE WHEN IT SNOWS]", translateLiveLines("STAY INSIDE\nWHEN IT SNOWS", "en", "ja") { "[$it]" })
        assertEquals("我需要额外的6颗珍珠。", local("I need 6 more pearls."))
    }
    @Test fun capitalizedCommonSubjectsAndDependentClausesStayTogether() = runBlocking {
        for (text in listOf("THE WIND WENT QUIET\nAS WE CROSSED", "My Dog lives\nbehind the mill.",
            "THE LETTER FELL\nINSIDE THE CART", "THE BOAT IS BETWEEN\nTWO BIG ROCKS",
            "THAT NARROW TRAIL\nWINDS THROUGH THE VALLEY", "THEY ASKED\nFOR AN AXE",
            "UNLESS YOU CAN SWIM\nWAIT FOR ME")) {
            assertEquals("完整译文", translateLiveLines(text, "en", "zh-CN") {
                assertEquals(text.replace('\n', ' '), it)
                "完整译文"
            })
        }
    }

    @Test fun uppercaseGroupSubjectsAndConnectorsStayInContext() = runBlocking {
        for (line in listOf("A FLOCK OF BIRDS HAS ARRIVED", "ASK BEFORE YOU ENTER", "HELP AFTER DARK")) {
            assertEquals("整句", translateLiveLines(line, "en", "zh-CN") {
                assertEquals(line, it)
                "整句"
            })
        }
    }

    @Test fun objectPronounsRemainInTheSentenceAndNamedCharactersStayProtected() = runBlocking {
        assertEquals("与他交谈", local("Talk to Him"))
        for (text in listOf("CAN YOU HELP THEM", "WALK WITH ME", "FILL IT WITH WATER", "ASK US FIRST", "Tell everyone now.")) {
            assertEquals("整句", translateLiveLines(text, "en", "zh-CN") {
                assertEquals(text, it)
                "整句"
            })
        }
        assertEquals("应该去找Mira", translateLiveLines("I should find Mira.", "en", "zh-CN") {
            assertEquals("I should find [5100].", it)
            "应该去找[5100]"
        })
    }

    @Test fun avoidWholeClauseDecoderLoopsWithoutRemovingIntentionalRepetition() {
        val sentence = EnglishInput("STAND STILL")
        assertEquals("Stand still.", sentence.source)
        assertEquals("Hold A to run.", EnglishInput("HOLD A TO RUN").source)
        assertEquals("She found a ring.", EnglishInput("SHE FOUND A RING").source)
        assertEquals("When is sunset?", EnglishInput("WHEN IS SUNSET").source)
        assertEquals("When I was young.", EnglishInput("WHEN I WAS YOUNG").source)
        assertEquals("站住", sentence.restore("站住 站住 站住。"))
        assertEquals("别乱动", sentence.restore("别乱动 别乱动 别乱动"))
        assertEquals("大家别乱动", sentence.restore("大家别乱动 别乱动 别乱动"))
        assertEquals("别乱动 别乱动", sentence.restore("别乱动 别乱动"))
        val repeats = "停下来 停下来 停下来"
        assertEquals(repeats, EnglishInput("Stop stop stop!").restore(repeats))
        assertEquals("别乱动 别乱动 别说话", sentence.restore("别乱动 别乱动 别说话"))
    }
}
