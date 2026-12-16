// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.model.SettingKeys

class GameLanguageTest {
    @Test fun independentSentencesInOneRowRemainInReadingOrder() {
        for ((tag, lines) in mapOf(
            "zh-CN" to listOf("小心！", "船已经离开了。", "我们回去吧。"),
            "zh-TW" to listOf("別過來！", "地上有冰。"),
            "ja" to listOf("もう着いた？", "水を飲もう。"),
            "ko" to listOf("오늘은 비가 와요.", "내일 갈까요?"),
            "fr" to listOf("La porte est fermée.", "Où est la clé ?", "Nous attendons ici."),
            "es" to listOf("¡Cuidado!", "¿Adónde vas?", "Vamos juntos."),
            "de" to listOf("Bist du bereit?!", "Wir gehen jetzt."),
        )) {
            val separator = if (tag == "ja" || tag.startsWith("zh")) "" else " "
            assertEquals(lines, GameLanguage.sentences(lines.joinToString(separator), tag))
        }
    }

    @Test fun doNotSeparateAbbreviationsOrdinalsOrNestedSpeech() {
        for ((tag, line) in listOf(
            "fr" to "Mme. Claire est ici.", "es" to "El Dr. Ramírez te busca.",
            "de" to "Wir treffen uns am 3. August.", "de" to "Es kostet 2.50 Münzen.",
            "fr" to "M. Blanc nous attend.", "de" to "Oh... Du bist es.",
            "ja" to "「待って！先に行かないで」と彼は言った。", "zh-CN" to "请查看3.2版的规则。",
            "en" to "Dr. Green went home. I waited.",
        )) assertEquals(listOf(line), GameLanguage.sentences(line, tag))
    }

    @Test fun countWholeChineseNounsWithoutChangingNamesOrCompounds() = runBlocking {
        assertEquals("有两把钥匙、3本书、一个苹果。",
            RpgPhrases.countItems("有两个钥匙、3个书、一个苹果。", "zh-CN"))
        assertEquals("兩張地圖、五條繩子。", RpgPhrases.countItems("兩個地圖、五個繩子。", "zh-TW"))
        val line = "一个门卫、一个地图商人、下一个门派。"
        assertEquals(line, RpgPhrases.countItems(line, "zh-CN"))
        assertEquals("一个门。", RpgPhrases.countItems("一个门。", "ja"))
        assertEquals("有一扇窗户。", translatePage("Il y a une fenêtre.", "fr", "zh-CN") { "有一个窗户。" })
    }

    @Test fun missingChineseNounsUseDestinationTermsWithoutAlteringLoneCharacters() {
        assertEquals("检查 drawer 和 anvil", RareItems.forTarget("检查抽屉和鐵砧", "en").trim())
        assertEquals("Türriegel", RareItems.forTarget("門閂", "de").trim())
        assertEquals("抽屉", RareItems.forTarget("抽屉", "zh-TW"))
        assertEquals("屉", RareItems.forTarget("屉", "es"))
    }

    @Test fun exactOppositesDoNotOverrideNegatedOrConditionalCommands() = runBlocking {
        for ((source, lang, expected) in listOf(
            Triple("불을 꺼 주세요", "ko", "关灯"), Triple("불을 켜 주세요", "ko", "开灯"),
            Triple("Lösch die Fackel", "de", "熄灭火把"), Triple("Enciende la antorcha", "es", "点燃火把"),
            Triple("Open the door", "en", "开门"), Triple("ドアを閉めて", "ja", "关门"),
        )) assertEquals(expected, translatePage(source, lang, "zh-CN") { error("missed command") })
        for (source in listOf("Do not open the door", "Turn off the light if you can", "Close the door?"))
            assertEquals(AssistResult.Unavailable, MenuTerms.translate(source, "en", "zh-CN"))
    }

    @Test fun eventsAreNotCommandsAndPunctuationDoesNotHidePolarity() = runBlocking {
        for ((source, target, expected) in listOf(
            Triple("¡Se apagó la antorcha!", "en", "The torch went out!"),
            Triple("La lumière s’est allumée.", "zh-CN", "灯亮了。"),
            Triple("Apaga la luz.", "zh-TW", "關燈。"),
            Triple("Se apagó la luz.", "fr", "La lumière s'est éteinte."),
            Triple("DO NOT RING THE BELL!", "es", "¡No toques la campana!"),
            Triple("Don’t ring the bell.", "zh-CN", "别敲钟。"),
            Triple("鐘が鳴った！", "de", "Die Glocke hat geläutet!"),
            Triple("문이 닫혔다.", "ja", "ドアが閉まった。"),
        )) {
            val from = GameLanguage.detect(source, GameLanguage.AUTO)
            assertEquals(expected, translatePage(source, from, target) { error("unrecognized event") })
        }
        for (line in listOf("Ring the bell?", "I didn't ring the bell!", "The light went out twice.",
                "Ring the bell if it rains.", "Se apagó la luz del faro.", "¡Se apagó la luz?"))
            assertEquals(null, MenuTerms.eventLanguage(line))
    }

    @Test fun hangulRepertoireDoesNotDependOnModelTokens() {
        val cells = WideGlyphs.hangulCells()
        assertEquals(2350, cells.toSet().size)
        assertTrue("가땠넜힝".all { it in cells })
    }

    @Test fun hanSupplementDecodesSimplifiedAndJapaneseCharactersOnly() {
        val cells = WideGlyphs.hanCells().toSet()
        assertTrue("屉伞镰畑辻峠".all { it in cells })
        assertTrue(cells.all { it in '一'..'鿿' })
    }

    @Test fun expandsOnlySelectedUnrepresentedKoreanContractions() {
        val line = "어땠니? 쐈어, 견뎠다. 줬다 됐다"
        assertEquals(line, expandKoreanPast(line) { false })
        assertEquals("어떠했니? 쏘았어, 견디었다. 주었다 되었다", expandKoreanPast(line) { true })
        assertEquals("그때 건넜어", expandKoreanPast("그때 건넜어") { true })
    }

    @Test fun autoIsSourceOnlyAndManualOverridesRemainAvailable() {
        assertEquals("auto", SettingKeys.assistSrcLang.default)
        assertFalse(SettingKeys.assistLangs.contains("auto"))
        assertEquals("de", GameLanguage.detect("Hallo, Maya", "de"))
        assertEquals("es", GameLanguage.detect("Casa", "es"))
    }

    @Test fun sharedTravelNounsNeedEvidenceForFrench() {
        assertEquals("en", GameLanguage.detect("NORTH ROUTE", "auto"))
        assertEquals("en", GameLanguage.detect("Trail Guide", "auto"))
        assertEquals("fr", GameLanguage.detect("La route du village", "auto"))
        assertEquals("fr", GameLanguage.detect("Guide de la ville", "auto"))
    }

    @Test fun unseenRequestsWithCommonWordsAndShortLabels() {
        val cases = mapOf(
            "en" to listOf("HELP ME", "I AM READY", "A NEW QUEST", "The ruins are to the west."),
            "ja" to listOf("川を渡ってください。", "セーブ", "ここは安全ですか？"),
            "es" to listOf("Quiero volver al pueblo", "¿Qué pasa?", "La llave está en el jardín"),
            "fr" to listOf("Vous êtes ici", "Il faut attendre la nuit", "Où est mon épée ?"),
            "de" to listOf("Wir sind jetzt am Ziel", "Rufe den Wächter!", "Mein Schwert ist weg"),
            "ko" to listOf("내일 다시 오세요", "도구를 찾았다"),
            "zh-CN" to listOf("队伍正在前进", "孩子们回来了"),
            "zh-TW" to listOf("請跟著隊伍前進", "別離開這裡"),
        )
        assertEquals(SettingKeys.assistLangs.toSet(), cases.keys)
        for ((lang, lines) in cases) for (text in lines)
            assertEquals(text, lang, GameLanguage.detect(text, "auto"))
    }

    @Test fun samePanelCanSwitchLanguagesEvenWhenTheWritingSystemStaysTheSame() {
        val lines = listOf("We have the silver key!", "Vous avez la carte ?", "Du bist im Wald.",
            "Hay una llave en el pueblo.", "ここは海です。", "수영할 수 있어요?", "请让他们进来。", "這個村子裡很安靜。")
        val page = lines.joinToString("\n")
        val sections = GameLanguage.scriptBlocks(page, "auto")
        assertEquals(lines, sections)
        assertEquals(listOf("en", "fr", "de", "es", "ja", "ko", "zh-CN", "zh-TW"),
            sections.map { GameLanguage.detect(it, "auto") })
        assertEquals(listOf(page), GameLanguage.scriptBlocks(page, "es"))
    }

    @Test fun unmarkedHanSentencesStayInTheSameChineseScript() {
        val neutral = "大家都到了。"
        val tw = "請帶我過去。"
        val cn = "他们都在这里。"
        val jp = "ここだよ。"
        for (marker in listOf(tw, cn)) {
            val lang = if (marker == tw) "zh-TW" else "zh-CN"
            for (text in listOf("$neutral\n$marker", "$marker\n$neutral", "$marker\n$neutral\n$marker")) {
                assertEquals(listOf(text, jp), GameLanguage.scriptBlocks("$text\n$jp", "auto"))
                assertEquals(lang, GameLanguage.detect(text, "auto"))
            }
        }
        assertEquals(listOf("$tw\n$neutral", cn), GameLanguage.scriptBlocks("$tw\n$neutral\n$cn", "auto"))
        val label = "特別入口。\nいらっしゃい。"
        assertEquals(listOf(label), GameLanguage.scriptBlocks(label, "auto"))
    }

    @Test fun separateCommandsAndCommonVerbsFromAdjacentForeignSentences() {
        val parts = listOf("ここで待って。", "快別碰他！", "いいですか？", "别拿书包！",
            "Wir warten hier.", "They want food.", "Je veux partir.", "Necesito tu ayuda.")
        val segments = GameLanguage.scriptBlocks(parts.joinToString("\n"), "auto")
        assertEquals(parts, segments)
        assertEquals(listOf("ja", "zh-TW", "ja", "zh-CN", "de", "en", "fr", "es"),
            segments.map { GameLanguage.detect(it, "auto") })
        val label = "特別任務。\nまたね。"
        assertEquals(listOf(label), GameLanguage.scriptBlocks(label, "auto"))
    }

    @Test fun mandarinParticlesSeparateFinishedSentencesWithoutSplittingJapaneseLabels() {
        val lines = listOf("客人来了！", "本当ですか？", "天亮了。", "待ってね。", "你想走嗎？", "はい。")
        val page = lines.joinToString("\n")
        val split = GameLanguage.scriptBlocks(page, "auto")
        assertEquals(lines, split)
        assertEquals(listOf("zh-CN", "ja", "zh-CN", "ja", "zh-TW", "ja"),
            split.map { GameLanguage.detect(it, "auto") })
        assertEquals(listOf(page), GameLanguage.scriptBlocks(page, "ja"))
        for (text in listOf("作戦完了。\nよかった。", "依頼終了。\nおめでとう！",
            "まもなく\n準備完了。", "時間。\n先に行く。", "下雨了\nいいですか？")) {
            assertEquals(listOf(text), GameLanguage.scriptBlocks(text, "auto"))
        }
    }

    @Test fun sharedDeterminersAndConjunctionsDoNotForceALanguageSwitch() {
        for (page in listOf(
            "Nous sommes partis.\nSon vélo est si rapide !\nIls ont gagné.",
            "Tu as la carte.\nSon manteau si blanc !\nJe suis là.",
            "Elle est dans la rue.\nSon amie a disparu.\nVous avez vu ?",
        )) {
            assertEquals("fr", GameLanguage.detect(page, "auto"))
            assertEquals(listOf(page), GameLanguage.scriptBlocks(page, "auto"))
        }
        val spanish = "Ellos son mis vecinos."
        assertEquals("es", GameLanguage.detect(spanish, "auto"))
        val french = "Mes amis sont là."
        assertEquals(listOf(french, spanish), GameLanguage.scriptBlocks("$french\n$spanish", "auto"))
    }

    @Test fun softWrapsAccentedNamesAndShortSharedWordsStayWithTheParagraph() {
        for (page in listOf("I am looking for\nLa casa de Isabel.", "We are here.\nRené!\nYou are safe.",
            "A tower to the west.\nLa Tour.\nThe key is here.", "出発。\n先に行って。\n東京駅開業。", "물과\n나무가 있어요.")) {
            assertEquals(listOf(page), GameLanguage.scriptBlocks(page, "auto"))
        }
    }

    @Test fun finishedWrapsSwitchAtTheFirstLineOfEachSentence() {
        val paragraphs = listOf("We have the map.", "Necesito encontrar\nla llave del pueblo.",
            "We will follow\nthe road to the camp.", "Quiero\nvolver al\npueblo.")
        val page = paragraphs.joinToString("\n")
        val split = GameLanguage.scriptBlocks(page, GameLanguage.AUTO)
        assertEquals(paragraphs, split)
        assertEquals(listOf("en", "es", "en", "es"), split.map { GameLanguage.detect(it, GameLanguage.AUTO) })
        for (language in listOf("en", "es")) assertEquals(listOf(page), GameLanguage.scriptBlocks(page, language))
    }

    @Test fun kanaAndMandarinParticlesCanBeOnDifferentRowsFromTheRestOfTheirSentence() {
        val paragraphs = listOf("ここだよ。", "天亮\n了。", "あそこで待つのは\n誰？", "請給我\n一個小時。")
        val page = paragraphs.joinToString("\n")
        val split = GameLanguage.scriptBlocks(page, GameLanguage.AUTO)
        assertEquals(paragraphs, split)
        assertEquals(listOf("ja", "zh-CN", "ja", "zh-TW"), split.map { GameLanguage.detect(it, GameLanguage.AUTO) })
        for (language in listOf("ja", "zh-CN")) assertEquals(listOf(page), GameLanguage.scriptBlocks(page, language))
    }

    @Test fun unfinishedTextOrNamesInAnotherLanguageDoNotCreateABoundary() {
        for (page in listOf("Here is the key.\nWe spoke with\nRené de la Tour.",
            "Here is the key.\nI met\nCarlos del Pueblo.",
            "Here is the key.\nRené de la\nTour!",
            "The town is safe.\nSeñor García!\nYou may come in.",
            "We have the key.\nNecesito encontrar\nla llave del pueblo",
            "特別任務。\n私たちの\n任務完了。")) {
            assertEquals(listOf(page), GameLanguage.scriptBlocks(page, GameLanguage.AUTO))
        }
        val switched = listOf("We have the map.", "Quiero encontrar\nEl Paso.")
        assertEquals(switched, GameLanguage.scriptBlocks(switched.joinToString("\n"), GameLanguage.AUTO))
    }

    @Test fun glossaryHasEveryLanguageAndStableRowIdentity() = runBlocking {
        assertEquals(SettingKeys.assistLangs.toSet(), MenuTerms.languages.toSet())
        for (row in MenuTerms.rows) {
            assertEquals(MenuTerms.languages.size, row.size)
            for ((src, lang) in MenuTerms.languages.withIndex()) {
                val output = MenuTerms.translate(row[src], lang, "zh-CN")
                assertTrue(output is AssistResult.Text)
                assertEquals(row[2], (output as AssistResult.Text).text)
            }
        }
    }

    @Test fun twoScreensDoNotShareLanguageOrDropAnUnsupportedBlock() = runBlocking {
        val input = listOf("Ouvrez la fenêtre", "海に行く", "进入城内", "Bitte öffne das Tor")
        val translated = translateBlocks(input, "zh-CN") { _, lang ->
            when (lang) {
                "fr" -> "打开窗户"
                "ja" -> "去海边"
                "de" -> null
                else -> error("unexpected source $lang")
            }
        }
        assertEquals("打开窗户\n去海边\n进入城内\nBitte öffne das Tor", translated)
    }

    @Test fun selectedSourceJoinsWrappedRowsOnlyInsideTheirOwnBlock() = runBlocking {
        val input = listOf("Un voyageur\nattend toujours", "sous les arches.")
        val text = translateBlocks(input, "zh-CN", "fr") { row, lang -> "$lang:$row" }
        assertEquals("fr:Un voyageur attend toujours\nfr:sous les arches.", text)
        val japanese = listOf("遠くの町を", "見つけました。")
        assertEquals("ja:遠くの町を\nja:見つけました。",
            translateBlocks(japanese, "en", "ja") { row, lang -> "$lang:$row" })
    }

    @Test fun systemFallbackBatchesOnlyRowsOfTheSameLanguageInOriginalOrder() = runBlocking {
        val input = listOf("Ouvrez la fenêtre\nVous êtes ici", "Bitte öffne das Tor", "Il faut attendre la nuit")
        val result = translateBlocks(input, "zh-CN", fallback = { rows, lang ->
            when (lang) {
                "fr" -> {
                    assertEquals("Ouvrez la fenêtre\nVous êtes ici\nIl faut attendre la nuit", rows)
                    "打开窗户\n你在这里\n须等到夜晚"
                }
                "de" -> null
                else -> error("unexpected source $lang")
            }
        }) { _, _ -> null }
        assertEquals("打开窗户\n你在这里\nBitte öffne das Tor\n须等到夜晚", result)
        assertEquals(null, translateBlocks(input, "zh-CN", fallback = { _, _ -> null }) { _, _ -> null })
    }

    @Test fun fallbackFillsOnlyMissingPanelsAndPreservesTheOriginalOnIncompleteRows() = runBlocking {
        val input = listOf("进入城内", "Ouvrez la fenêtre\nVous êtes ici", "海に行く", "Il faut attendre la nuit")
        val calls = mutableListOf<Pair<String, String>>()
        val result = translateBlocks(input, "zh-CN", fallback = { rows, lang ->
            calls.add(lang to rows)
            "打开窗户\n你在这里\n须等到夜晚"
        }) { _, lang -> if (lang == "ja") "去海边" else null }
        assertEquals(listOf("fr" to "Ouvrez la fenêtre\nVous êtes ici\nIl faut attendre la nuit"), calls)
        assertEquals("进入城内\n打开窗户\n你在这里\n去海边\n须等到夜晚", result)
        for (bad in listOf("漏了两行", "第一行\n\n第三行")) {
            val partial = translateBlocks(input, "zh-CN", fallback = { _, _ -> bad }) { _, lang ->
                if (lang == "ja") "去海边" else null
            }
            assertEquals("进入城内\nOuvrez la fenêtre\nVous êtes ici\n去海边\n" +
                (if ('\n' in bad) "第三行" else input.last()), partial)
        }
    }

    @Test fun recognizedBlocksNeverIncludeTheHiddenPartOfTheTextField() {
        val first = "a".repeat(3996)
        assertEquals(listOf(first, "abc"), visibleAssistBlocks(listOf(first, "abcdef", "hidden")))
        val ending = "a".repeat(3999)
        assertEquals(listOf(ending, ""), visibleAssistBlocks(listOf(ending, "hidden")))
    }
}
