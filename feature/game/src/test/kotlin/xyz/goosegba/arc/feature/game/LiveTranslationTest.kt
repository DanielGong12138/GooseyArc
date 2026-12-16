// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTranslationTest {
    @Test fun omittedObjectChangesOnlyTheModelKeyAndDoesNotLeakToANewPage() = runBlocking {
        val source = "カメラが古い。\nもう一台あるよ。"
        val requests = mutableListOf<String>()
        val parts = translatePageParts(source, "ja", "en") {
            requests.add(it)
            if (it.contains("もう")) null else "Old camera."
        }
        assertEquals(listOf("カメラが古い。", "カメラがもう一台あるよ。"), requests)
        assertEquals(source.lines(), parts.map { it.source })
        assertEquals("Old camera.\nもう一台あるよ。", parts.renderTranslation())
        val newPage = translatePageParts("もう一台あるよ。", "ja", "en") { it }
        assertEquals("もう一台あるよ。", newPage.single().translated)
    }

    @Test fun independentShortCjkRowsDoNotAbsorbTheNextSentence() = runBlocking {
        for ((src, lines) in listOf(
            "zh-CN" to listOf("集齐徽章", "灯亮了吗？", "广场入口", "大门开了！"),
            "ja" to listOf("装備を確認", "もう帰る？", "北の広場", "急いで！"),
            "ko" to listOf("낚시 시작", "다 왔어?", "보물 찾기", "비가 그쳤어!"),
        )) {
            val parts = translatePageParts(lines.joinToString("\n"), src, "fr") { "[$it]" }
            assertEquals(src, lines, parts.map { it.source })
        }
    }

    @Test fun grammaticalContinuationsSurviveAmongShortListItems() = runBlocking {
        for ((src, left, right) in listOf(
            Triple("zh-TW","如果船到了","就點燈！"), Triple("ja","その扉を","開けて！"),
            Triple("ko","마을에서","기다려!"),
        )) {
            val parts = translatePageParts("A!\n$left\n$right\nC!", src, "fr") { "[$it]" }
            assertEquals(src, listOf("A!", "$left\n$right", "C!"), parts.map { it.source })
        }
    }

    @Test fun speakerLabelsStayOutOfTheDecoderButSubjectsStillHaveMarkers() = runBlocking {
        val requests = mutableListOf<String>()
        assertEquals("IAN:  请Nara留下。", translateEnglish("IAN:  Ask Nara to stay.", "zh-CN") {
            requests += it
            "请[5100]留下。"
        })
        assertEquals(listOf("Ask [5100] to stay."), requests)
        requests.clear()
        assertEquals("Ivo: 船来了！", translateEnglish("Ivo: The boat is here!", "zh-CN") {
            requests += it
            "船来了！"
        })
        assertEquals(listOf("The boat is here!"), requests)
        assertNull(translateEnglish("Ada: Are we there?", "zh-TW") { null })
        assertNull(translateEnglish("Ada: Are we there?", "zh-CN") { it })
        assertEquals("Ada: 請告訴Ada來到5100號。", translateEnglish("Ada: Tell Ada to come to 5100.", "zh-TW") {
            assertEquals("Tell [5110] to come to 5100.", it)
            "請告訴[5110]來到5100號。"
        })
        assertEquals("Warning: Take cover!", translateEnglish("Warning: Take cover!", "fr") { it })
        assertEquals("Nara says no.", translateEnglish("Nara says no.", "fr") {
            assertEquals("[5100] says no.", it)
            it
        })
    }

    @Test fun whQuestionsProtectNamedSubjectsOnly() = runBlocking {
        var masked = ""
        assertEquals("Comment Keira?", translateEnglish("How did Keira escape?", "fr") {
            masked = it
            "Comment [5100]?"
        })
        assertEquals("How did [5100] escape?", masked)
        for (s in listOf("How did they escape?", "What did the guard say?", "WHEN DID WE LEAVE?")) {
            assertEquals(s, translateEnglish(s, "fr") { it })
        }
    }

    @Test fun neighbouringThresholdsPreservePolarityAndContrast() {
        for (negative in listOf(false, true)) {
            fun grey(t: Int) = -0x1000000 or ((if (negative) 255 - t else t) * 0x010101)
            val page = AssistImage(8, 1, intArrayOf(24, 139, 155, 246, 246, 246, 246, 246).map(::grey).toIntArray())
            val original = GlyphReader.mask(page)!!
            assertTrue(original[0])
            assertFalse(original[1])
            val tolerant = GlyphReader.thresholdMask(page, if (negative) -5 else 5)!!
            assertTrue(tolerant[0] && tolerant[1])
            assertFalse(tolerant[2])
            assertFalse(tolerant[7])
            assertNull(GlyphReader.thresholdMask(AssistImage(8, 1, IntArray(8) { grey(128) }), 5))
        }
    }

    private val bottom = PxRect(0, 192, 256, 384)
    private val top = PxRect(0, 0, 256, 192)

    @Test fun sameLineSentencesQueueTogetherAndKeepOrder() = runBlocking {
        val ready = CompletableDeferred<Unit>()
        val requests = mutableListOf<String>()
        val text = "The rain has stopped. Can we leave? Hurry!"
        val result = withTimeout(2_000) {
            translateLiveLines(text, "en", "fr") {
                requests += it
                if (it == "Hurry!") ready.complete(Unit) else ready.await()
                "[$it]"
            }
        }
        assertEquals(listOf("The rain has stopped.", "Can we leave?", "Hurry!"), requests)
        assertEquals("[The rain has stopped.] [Can we leave?] [Hurry!]", result)
        assertNull(translateLiveLines(text, "en", "fr") { if (it.endsWith("?")) null else "ok" })
        assertEquals("[No. 12 won.] [Go!]", translateLiveLines("No. 12 won. Go!", "en", "fr") { "[$it]" })
    }

    @Test fun offlineInstructionsKeepOcrBreaksAndMenuTerms() = runBlocking {
        val requests = mutableListOf<String>()
        val result = translateLiveLines("Start\r\nTAKE THE KEY\nBREAK THE SEAL\n\nOPEN THE DOOR\nCROSS THE HALL", "en", "zh-CN") {
            requests += it
            "[$it]"
        }
        assertEquals(listOf("BREAK THE SEAL", "CROSS THE HALL"), requests)
        assertEquals("开始\n拿上钥匙\n[BREAK THE SEAL]\n\n开门\n[CROSS THE HALL]", result)
    }

    @Test fun wrappedDialogueUsesContextWithoutJoiningMenuOrSpeakerChanges() = runBlocking {
        val tests = listOf(
            Triple("en", "Start\nYou need the\nsilver key.\nWait!\nCome here.", "开始\n[You need the silver key.]\n[Wait!]\n[Come here.]"),
            Triple("en", "GET THE KEY,\nTHEN RETURN.\n\nSave", "[GET THE KEY, THEN RETURN.]\n\n保存"),
            Triple("es", "¿Puedes abrir\nla puerta?\n¡Gracias!", "[¿Puedes abrir la puerta?]\n[¡Gracias!]"),
            Triple("ja", "「この鍵で\n扉を開けて！」\n「はい。」", "[「この鍵で扉を開けて！」]\n[「はい。」]"),
            Triple("zh-CN", "从这里往前，\n一直走到\n河边。\n地图", "[从这里往前，一直走到河边。]\nMap"),
            Triple("en", "You found a\nred stone!\nWait...\nnow go.", "[You found a red stone!]\n[Wait...]\n[now go.]"),
            Triple("en", "You have to\nSave\nand retry", "[You have to]\n保存\n[and retry]"),
        )
        for ((src, text, expected) in tests) {
            val dst = if (src == "zh-CN") "en" else "zh-CN"
            assertEquals(text, expected, translateLiveLines(text, src, dst) { "[$it]" })
        }
    }

    @Test fun longChineseClausesKeepOrderAndDependentSpeechKeepsContext() = runBlocking {
        val left = "镇外那座桥昨天终于修好了，"
        val right = "北边村子里的商人也回来了。"
        assertEquals("[$left]\n[$right]", translateLiveLines("$left\n$right", "zh-CN", "en") { "[$it]" })
        for ((a, b) in listOf(
            "如果你想回到港口的灯塔，" to "沿着海岸线一直向东走。",
            "那位船长留下来的信上写着，" to "只有勇敢的人才能出海。",
            "我聽說這間客棧很快就要開門，" to "但是還沒有人找到那把鑰匙。",
            "她说：“那条船马上就要出发，" to "镇上的人都已经赶到码头。”",
            "回去以后，" to "我想和你一起去找那个老人。"
        )) assertEquals("[$a$b]", translateLiveLines("$a\n$b", "zh-CN", "de") { "[$it]" })
    }

    @Test fun standaloneSentencesAfterAmbiguousVerbsKeepTheirSubjects() = runBlocking {
        val text = "The miners need help\nAn owl is calling\nThey asked for help\nA cart is waiting\nPlease visit\nOlivia."
        val calls = mutableListOf<String>()
        translatePage(text, "en", "de") { calls.add(it); it }
        assertEquals(listOf("The miners need help", "An owl is calling", "They asked for help",
            "A cart is waiting"), calls.take(4))
        assertEquals(5, calls.size)
        assertTrue(calls.last().startsWith("Please visit "))
    }

    @Test fun distinguishACommandFromAPlaceAfterAnAdverb() = runBlocking {
        val text = "Our bags are outside\nFollow the path\nWe camped inside\nLinden Forest."
        assertEquals("[Our bags are outside]\n[Follow the path]\n[We camped inside Linden Forest.]",
            translateLiveLines(text, "en", "es") { "[$it]" })
    }

    @Test fun longDialogueKeepsShortMiddleRowsButResetsAtEachBreak() = runBlocking {
        val examples = listOf(
            Triple("en", "Look for the\nsilver\nkey.\nnorth\nsouth", "[Look for the silver key.]\n[north]\n[south]"),
            Triple("es", "Sigue el\ncamino\nrojo.\n¡Corre!", "[Sigue el camino rojo.]\n跑！"),
            Triple("es", "Sigue el\ncamino\nrojo.\n¿Y luego?", "[Sigue el camino rojo.]\n[¿Y luego?]"),
            Triple("ja", "「君は\nまだ\n鍵を\n持っていない。」\n「待って！」", "[「君はまだ鍵を持っていない。」]\n[「待って！」]"),
            Triple("zh-CN", "“天黑前\n请沿着\n这条路\n一直走。”\n\n地图", "[“天黑前请沿着这条路一直走。”]\n\nMap"),
        )
        for ((src, text, expected) in examples) {
            val dst = if (src == "zh-CN") "en" else "zh-CN"
            assertEquals(text, expected, translateLiveLines(text, src, dst) { "[$it]" })
        }
    }

    @Test fun rejectedParagraphFallsBackToWholeLinesAndNeverShowsPartialOutput() = runBlocking {
        val calls = mutableListOf<String>()
        val text = "Follow the\nriver home."
        assertEquals("A\nB", translateLiveLines(text, "en", "ja") {
            calls.add(it)
            when (it) { "Follow the" -> "A"; "river home." -> "B"; else -> null }
        })
        assertEquals(listOf("Follow the river home.", "Follow the", "river home."), calls)
        assertNull(translateLiveLines(text, "en", "ja") { if (it == "Follow the") "A" else " " })
    }

    @Test fun accessibilityFollowsOnlyTheRowsDrawnAcrossBothScreens() {
        val rows = VisibleTranslations(listOf("Top", "Bottom", "Offscreen"))
        assertEquals("", rows.description)
        rows.mark(1)
        rows.mark(0)
        rows.finishFrame()
        assertEquals("Top\nBottom", rows.description)
        repeat(2) {
            rows.mark(1)
            rows.finishFrame()
            assertEquals("Bottom", rows.description)
        }
        rows.finishFrame()
        assertEquals("", rows.description)
    }

    // ASSERTION-CHANGE: an independent French row no longer cancels its
    // translated neighbour. A broken wrapped sentence still fails as a unit
    // (rejectedParagraphFallsBackToWholeLinesAndNeverShowsPartialOutput).
    @Test fun incompleteTranslationKeepsTheFailedRowAndItsSuccessfulNeighbour() = runBlocking {
        for (missing in listOf(null, "  ", "<unk>", "�")) {
            assertEquals("First\nDeuxième", translateLiveLines("Première\nDeuxième", "fr", "en") {
                if (it == "Première") "First" else missing
            })
            assertNull(translateLiveLines("Première\nDeuxième", "fr", "en") { missing })
        }
        val phonetic = PINYIN_LABEL + "ni hao"
        assertEquals(phonetic, translateLiveLines(phonetic, "zh-CN", "ja") { error("phonetic") })
        assertNull(translateLiveLines("X\n".repeat(257), "en", "ja") { error("too long") })
    }

    @Test fun untranslatedRowsInADensePanelUseOnlyTheirOwnManualFallback() = runBlocking {
        val rows = (1..8).map { "Le chemin numéro $it." }
        val text = rows.joinToString("\n")
        suspend fun model(input: String): String? = when (input) {
            rows[2] -> "tunnel <unk>"
            rows[5] -> error("decoder unavailable")
            else -> "local:$input"
        }
        val partial = rows.mapIndexed { i, s -> if (i == 2 || i == 5) s else "local:$s" }
        assertEquals(partial.joinToString("\n"), translatePage(text, "fr", "en", ::model))
        val calls = mutableListOf<Pair<String, String>>()
        val repaired = translateBlocks(listOf(text), "en", "fr", fallback = { input, lang ->
            calls.add(lang to input)
            "third\nsixth"
        }) { line, _ -> model(line) }
        assertEquals(listOf("fr" to (rows[2] + "\n" + rows[5])), calls)
        assertEquals(partial.toMutableList().apply { this[2] = "third"; this[5] = "sixth" }.joinToString("\n"), repaired)
        val parts = translatePageParts(text, "fr", "en", ::model)
        assertEquals(partial.joinToString("\n"), parts.fillTranslationGaps { _, _ -> "wrong row count" })
        assertEquals(partial.joinToString("\n"), parts.fillTranslationGaps { _, _ -> null })
    }

    @Test fun sameLineSentencesKeepTheirOrderAndOnlyRetryTheMissingSentence() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        // The simple four-word door state has a built-in translation.
        // The adjective keeps all three requests on the model path.
        val french = "La grande porte est fermée. Où est la clé ? Nous attendons ici."
        val pieces = withTimeout(2_000) {
            translatePageParts(french, "fr", "zh-CN") {
                when (it) {
                    "La grande porte est fermée." -> { gate.await(); "大门关了。" }
                    "Où est la clé ?" -> null
                    "Nous attendons ici." -> { gate.complete(Unit); "我们在这里等。" }
                    else -> throw AssertionError(it)
                }
            }
        }
        assertEquals("大门关了。Où est la clé ?我们在这里等。", pieces.renderTranslation())
        assertEquals("大门关了。钥匙在哪？我们在这里等。", pieces.fillTranslationGaps { input, lang ->
            assertEquals("Où est la clé ?", input)
            assertEquals("fr", lang)
            "钥匙在哪？"
        })
        val source = "小心！船已经离开了。我们回去吧。"
        assertEquals("[小心！] [船已经离开了。] [我们回去吧。]", translatePage(source, "zh-CN", "fr") { "[$it]" })
        assertEquals("[小心！][船已经离开了。][我们回去吧。]", translatePage(source, "zh-CN", "ja") { "[$it]" })
    }

    @Test fun missingWrappedGroupRetainsItsSourceAndNeverPartiallyReplacesIt() = runBlocking {
        val source = "Follow the\nriver home."
        val parts = translatePageParts("Look up!\n$source\nWe are safe.", "en", "fr") {
            when (it) {
                "Look up!" -> "Regarde !"
                "Follow the" -> "Ne pas afficher"
                "We are safe." -> "Sauvé !"
                else -> null
            }
        }
        assertEquals("Regarde !\n$source\nSauvé !", parts.fillTranslationGaps { input, _ ->
            assertEquals(source, input)
            "partial\n"
        })
    }

    @Test fun rejectedJoinAndLostNameMarkersAdmitTheirFragmentsTogether() = runBlocking {
        val admitted = CompletableDeferred<Unit>()
        val joined = withTimeout(2_000) {
            translateLiveLines("Follow the\nriver home.", "en", "ja") {
                when (it) {
                    "Follow the" -> { admitted.await(); "A" }
                    "river home." -> { admitted.complete(Unit); "B" }
                    else -> null
                }
            }
        }
        assertEquals("A\nB", joined)
        val tail = CompletableDeferred<Unit>()
        val names = withTimeout(2_000) {
            translateLiveLines("Find Jana and ask Lars tonight.", "en", "fr") {
                when (it) {
                    "Find" -> { tail.await(); "Trouve" }
                    "and ask" -> { tail.await(); "et interroge" }
                    "tonight." -> { tail.complete(Unit); "ce soir." }
                    else -> null
                }
            }
        }
        assertEquals("Trouve Jana et interroge Lars ce soir.", names)
    }

    @Test fun preloadingWithoutAConfirmedTapCannotEnableFrameReading() {
        val state = LiveTranslationState()
        state.preparing = Pair(GameLanguage.AUTO, "en")
        state.compare(true)
        assertFalse(state.enabled)
        assertFalse(state.translated)
        state.preparing = null
        assertFalse(state.enabled)
        state.preparing = Pair("ko", "zh-CN")
        state.toggle()
        state.preparing = null
        assertTrue(state.enabled)
        assertTrue(state.translated)
    }

    @Test fun offByDefaultCompareAndCloseAreLocalToThisSession() {
        val state = LiveTranslationState()
        assertFalse(state.enabled)
        assertFalse(state.translated)
        state.compare(true)
        assertFalse(state.translated)
        state.toggle()
        assertTrue(state.enabled)
        assertTrue(state.translated)
        state.compare(false)
        assertTrue(state.enabled)
        assertFalse(state.translated)
        state.compare(true)
        assertTrue(state.translated)
        state.toggle()
        assertFalse(state.enabled)
        assertFalse(state.translated)
        state.toggle()
        assertTrue(state.translated)
        assertFalse(LiveTranslationState().enabled)
    }

    @Test fun defaultFullFrameUsesBothNdsScreensWithoutManualSelection() {
        val all = LiveRegion.split(256, 384, true)
        assertEquals(listOf(NdsScreen.TOP, NdsScreen.BOTTOM), all.map { it.screen })
        assertEquals(listOf(top, bottom), all.map { it.crop })
        assertTrue(LiveRegion.split(256, 1, true).isEmpty())
    }

    @Test fun aBottomBlockUsesItsActualSwappedOrPipDestination() {
        val region = LiveRegion.split(256, 384, true).last()
        val block = region.subregion(PxRect(16, 20, 112, 36))
        assertEquals(PxRect(16, 212, 112, 228), block.crop)
        assertEquals(ScreenRect(42f, 60f, 192f, 32f),
            block.project(block.crop, ScreenRect(10f, 20f, 512f, 384f)))
        assertEquals(ScreenRect(208f, 310f, 48f, 8f),
            block.project(block.crop, ScreenRect(200f, 300f, 128f, 96f)))
    }

    @Test fun singleScreenSkipsLetterboxingAndUsesIntegerFit() {
        val region = LiveRegion.split(240, 160, false).single()
        assertNull(region.screen)
        assertEquals(PxRect(0, 0, 240, 160), region.crop)
        val fit = DisplayFit.fit(0f, 0f, 550f, 420f, 240, 160, ScaleMode.INTEGER).toScreenRect()
        assertEquals(ScreenRect(35f, 50f, 480f, 320f), region.project(region.crop, fit))
        assertEquals(ScreenRect(55f, 90f, 60f, 40f), region.project(PxRect(10, 20, 40, 40), fit))
    }

    @Test fun staleResultCannotPaintOtherPixelsOrFrameGeometry() {
        val block = LiveRegion.split(256, 384, true).last().subregion(PxRect(11, 22, 14, 24))
        val page = AssistImage(3, 2, IntArray(6) { it })
        assertTrue(block.fits(256, 384))
        assertFalse(block.fits(256, 192))
        assertFalse(block.fits(240, 384))
        assertTrue(block.matchesCrop(page, page.argb.copyOf(12)))
        for (i in page.argb.indices) {
            val next = page.argb.copyOf().apply { this[i]++ }
            assertFalse(block.matchesCrop(page, next))
        }
    }

    @Test fun unchangedCheckOnlyReadsPixelsInsideTheDetectedBlock() {
        val region = LiveRegion.split(8, 10, true).last().subregion(PxRect(2, 1, 6, 4))
        val pixels = IntArray(80) { it }
        val previous = AssistImage(4, 3, AssistRegion.crop(pixels, 8, 10, region.crop))
        assertTrue(region.unchanged(previous, pixels, 8))
        pixels[2]++
        pixels[6 * 8 + 6]++
        assertTrue(region.unchanged(previous, pixels, 8))
        pixels[8 * 8 + 5]++
        assertFalse(region.unchanged(previous, pixels, 8))
    }

    @Test fun detectParagraphOnBothLightAndDarkPaperWithCropOffset() {
        val light = 0xfffbf5dd.toInt()
        val dark = 0xff162438.toInt()
        val crop = PxRect(30, 208, 50, 228)
        for ((paper, ink) in listOf(light to dark, dark to light)) {
            val pixels = IntArray(20 * 20) { paper }
            for (y in (2..7) + (11..16)) for (x in listOf(3, 7, 10, 14)) pixels[y * 20 + x] = ink
            val detected = LiveInk.detect(AssistImage(20, 20, pixels), crop)
            assertEquals(LiveInk(PxRect(32, 209, 46, 226), paper, ink), detected)
            val moved = detected?.relocate(crop, PxRect(40, 200, 60, 220))
            assertEquals(LiveInk(PxRect(42, 201, 56, 218), paper, ink), moved)
        }
        assertNull(LiveInk.detect(AssistImage(20, 20, IntArray(400) { dark }), crop))
    }

    @Test fun dragUsesSeparateOrientationKeysAndRelativeSafeAreaCoordinates() {
        assertFalse(LivePosition.key(false) == LivePosition.key(true))
        val desired = LivePosition.fromPixels(75f, 25f, 300, 50)
        assertEquals(LivePosition(0.25f, 0.5f), LivePosition.decode(desired.encode()))
        assertEquals(100 to 80, desired.place(500, 200, 100, 40, emptyList(), 4))
        assertEquals(LivePosition(0f, 1f), LivePosition.fromPixels(-40f, 500f, 400, 160))
        assertNull(LivePosition.decode(null))
        assertNull(LivePosition.decode("NaN,0"))
        assertNull(LivePosition.decode("0,-0.4"))
        assertNull(LivePosition.decode("0,1,2"))
    }

    @Test fun manualPositionAvoidsHardTargetsAndDoesNotHideWhenOnlyPictureOverlaps() {
        val desired = LivePosition(0.5f, 0.5f)
        val picture = PerfObstacle(AvoidArea(0f, 0f, 300f, 160f), PerfAutoPlace.PICTURE)
        val key = PerfObstacle(AvoidArea(140f, 30f, 160f, 130f), PerfAutoPlace.KEY)
        assertEquals(110 to 60, desired.place(300, 160, 80, 40, listOf(picture), 4))
        val (x, y) = requireNotNull(desired.place(300, 160, 80, 40, listOf(key, picture), 4))
        assertTrue(x in 0..220 && y in 0..120)
        assertEquals(0.0, PerfAutoPlace.keyOverlap(x.toFloat(), y.toFloat(), 80f, 40f, listOf(key)), 0.0)
        assertNull(desired.place(300, 160, 80, 40, listOf(picture.copy(weight = PerfAutoPlace.KEY)), 4))
        assertNull(desired.place(70, 160, 80, 40, emptyList(), 4))
    }

    @Test fun capitalizedDemonstrativeIsNotAlwaysARelativeClause() = runBlocking {
        assertEquals("[My lantern broke]\n[That village is far away]",
            translateLiveLines("My lantern broke\nThat village is far away", "en", "de") { "[$it]" })
        assertEquals("[She told me That door was locked]",
            translateLiveLines("She told me\nThat door was locked", "en", "de") { "[$it]" })
    }

    @Test fun precipitationOnlyForCompleteClauses() = runBlocking {
        assertEquals("今天村里在下大雪！", translateLiveLines("오늘 마을에 눈이 많이 내립니다!", "ko", "zh-CN") { "other" })
        assertEquals("島上在下小雨嗎？", translateLiveLines("섬에는 비가 조금 와요?", "ko", "zh-TW") { "other" })
        assertEquals("山上在下雪", translateLiveLines("산 위에 눈이 와요", "ko", "zh-CN") { "other" })
        for (other in listOf("눈이 아파요", "눈이 안 와요", "비가 오면 멈춰", "왼쪽 눈이 커요")) {
            assertEquals("MT", translateLiveLines(other, "ko", "zh-CN") { "MT" })
        }
        assertEquals("MT", translateLiveLines("비가 옵니다", "ko", "ja") { "MT" })
    }

    @Test fun keepTheObjectOfALongWrappedClauseAndSplitAtANewTime() = runBlocking {
        val lines = listOf("A STRANGE LIGHT APPEARED", "OVER THE BROKEN BRIDGE", "AND RAN ALONG THE WALL", "UNTIL IT REACHED A", "LITTLE WOODEN WINDOW", "EVERY NIGHT IT RETURNED")
        assertEquals("[" + lines.take(5).joinToString(" ") + "]\n[" + lines.last() + "]",
            translateLiveLines(lines.joinToString("\n"), "en", "fr") { "[$it]" })
    }

    @Test fun denseAllCapsParagraphKeepsVerbWithSubjectAcrossRows() = runBlocking {
        val lines = listOf("THE LITTLE BROWN DOG", "RAN THROUGH THE WOODS",
            "THEN A FLOCK OF BIRDS", "FLEW OVER THE HOUSES")
        val text = lines.joinToString("\n")
        assertEquals("[THE LITTLE BROWN DOG RAN THROUGH THE WOODS]\n[THEN A FLOCK OF BIRDS FLEW OVER THE HOUSES]",
            translateLiveLines(text, "en", "ja") { "[$it]" })
        val menu = listOf("OPEN THE LARGE CHEST", "RETURN HOME AT DAWN", "USE THE LONG LADDER", "PRESS ANY DIRECTION")
        assertEquals(menu.joinToString("\n") { "[$it]" },
            translateLiveLines(menu.joinToString("\n"), "en", "ja") { "[$it]" })
    }
}
