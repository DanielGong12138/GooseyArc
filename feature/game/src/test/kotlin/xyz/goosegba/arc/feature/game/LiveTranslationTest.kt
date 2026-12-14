// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTranslationTest {
    private val bottom = PxRect(0, 192, 256, 384)
    private val top = PxRect(0, 0, 256, 192)

    @Test fun offlineInstructionsKeepOcrBreaksAndMenuTerms() = runBlocking {
        val requests = mutableListOf<String>()
        val result = translateLiveLines("Start\r\nTAKE THE KEY\n\nOPEN THE DOOR", "en", "zh-CN") {
            requests += it
            "[$it]"
        }
        assertEquals(listOf("TAKE THE KEY", "OPEN THE DOOR"), requests)
        assertEquals("开始\n[TAKE THE KEY]\n\n[OPEN THE DOOR]", result)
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

    @Test fun longDialogueKeepsShortMiddleRowsButResetsAtEachBreak() = runBlocking {
        val examples = listOf(
            Triple("en", "Look for the\nsilver\nkey.\nnorth\nsouth", "[Look for the silver key.]\n[north]\n[south]"),
            Triple("es", "Sigue el\ncamino\nrojo.\n¡Corre!", "[Sigue el camino rojo.]\n[¡Corre!]"),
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

    @Test fun incompleteTranslationLeavesWholeBlockUntouched() = runBlocking {
        for (missing in listOf(null, "  ")) {
            assertNull(translateLiveLines("Première\nDeuxième", "fr", "en") {
                if (it == "Première") "First" else missing
            })
        }
        val phonetic = PINYIN_LABEL + "ni hao"
        assertEquals(phonetic, translateLiveLines(phonetic, "zh-CN", "ja") { error("phonetic") })
        assertNull(translateLiveLines("X\n".repeat(257), "en", "ja") { error("too long") })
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
}
