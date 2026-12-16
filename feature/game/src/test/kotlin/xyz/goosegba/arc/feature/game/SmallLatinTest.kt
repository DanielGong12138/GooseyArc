// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmallLatinTest {
    @Test fun capitalsWithAlternateStrokesAndBothPolarities() {
        val letters = listOf(
            intArrayOf(17, 25, 21, 19, 17, 17, 17),
            intArrayOf(17, 27, 21, 17, 17, 17, 17),
            intArrayOf(14, 17, 16, 16, 16, 17, 14),
            intArrayOf(14, 17, 17, 17, 17, 17, 14),
            intArrayOf(14, 17, 16, 23, 17, 17, 14),
            intArrayOf(14, 17, 16, 14, 1, 17, 14),
            intArrayOf(17, 25, 25, 21, 19, 19, 17),
            intArrayOf(17, 27, 21, 21, 17, 17, 17),
            intArrayOf(17, 25, 21, 21, 19, 17, 17),
        )
        for (scale in 1..3) for (bg in listOf(0xff121821.toInt(), 0xfff7edcb.toInt())) {
            val width = (letters.size * 6 + 4) * scale
            val height = 11 * scale
            val pixels = IntArray(width * height) { bg }
            for ((i, glyph) in letters.withIndex()) for (y in 0 until 7 * scale) for (x in 0 until 5 * scale) {
                if (glyph[y / scale] and (16 shr (x / scale)) != 0) {
                    pixels[(2 * scale + y) * width + (2 + 6 * i) * scale + x] = bg xor 0xffffff
                }
            }
            assertEquals("NMCOGSNMN", GlyphReader.compact(AssistImage(width, height, pixels), "auto"))
        }
    }

    @Test fun distinguishesCasePossessiveAndNarrowWordGap() {
        // Synthetic asymmetric strokes on a nine-pixel baseline.
        val w = 35
        val mask = BooleanArray(12 * w)
        val cap = intArrayOf(14, 17, 17, 31, 17, 17, 17)
        fun put(x: Int, y: Int, vararg bits: Int) {
            for ((row, b) in bits.withIndex()) for (j in 0..4)
                mask[(y + row) * w + x + j] = b and (16 shr j) != 0
        }
        put(0, 2, 14, 17, 17, 17, 31, 17, 17, 17, 17)
        put(6, 5, 14, 1, 15, 17, 17, 15)
        put(12, 0, 16, 16, 16)
        put(14, 5, 14, 17, 24, 6, 1, 30)
        put(23, 5, 14, 17, 17, 17, 17, 14)
        assertEquals("Aa's o", SmallLatin.read(mask, w, listOf(0..10), listOf(cap)))
        assertNull(SmallLatin.read(mask, w, listOf(0..6), listOf(cap)))
        // One fewer column between the possessive and the next word.
        val shifted = BooleanArray(mask.size) { i -> if (i % w in 22..27) mask[i + 1] else mask[i] }
        assertEquals("Aa's o", SmallLatin.read(shifted, w, listOf(0..10), listOf(cap)))
    }

    @Test fun compactTextOnOnePanelSharesTheFullParagraph() {
        val w = 160
        val px = IntArray(w * 96) { -1 }
        for (row in 0..4) for (column in 0..13) for (y in 0..8) {
            val i = (3 + row * 16 + y) * w + 5 + column * 6
            px[i] = 0
            px[i + 4] = 0
            if (y == 4) px.fill(0, i, i + 5)
        }
        assertEquals(listOf(PxRect(4, 2, 89, 77)), DialogueRegions.detect(AssistImage(w, 96, px)))
    }

    @Test fun possessiveKeepsSpellingAndCommonContractionStillTranslates() = runBlocking {
        assertEquals("Aria的挑战", translateLiveLines("Aria ’ s challenge", "en", "zh-CN") {
            assertEquals("challenge", it)
            "挑战"
        })
        assertEquals("天气晴朗。", translateLiveLines("It's sunny.", "en", "zh-CN") {
            assertEquals("It's sunny.", it)
            "天气晴朗。"
        })
    }

    @Test fun joinSoftWrapsWithoutSwallowingFollowingSentences() = runBlocking {
        val input = "At the gate, Aria\nlives in Room No. 4,\nnear the lake. Wait\nfor her."
        val requests = mutableListOf<String>()
        val actual = translateLiveLines(input, "en", "zh-CN") {
            requests += it
            when {
                it.startsWith("At the gate, ") -> "大门旁，" + it.substringAfter(", ").substringBefore(" lives") + "住在湖边的4号房间。"
                it == "Wait for her." -> "等她。"
                else -> null
            }
        }
        assertEquals(2, requests.size)
        assertEquals("大门旁，Aria住在湖边的4号房间。等她。", actual)
    }

    @Test fun properNameAfterVerbCanStartWrappedLine() = runBlocking {
        val output = translateLiveLines("Go talk to\nAria today.", "en", "zh-CN") {
            assertEquals("Go talk to", it.substringBefore(" ["))
            "今天去找" + it.substringAfter("to ").substringBefore(" today") + "谈谈。"
        }
        assertEquals("今天去找Aria谈谈。", output)
    }

    @Test fun discardedMarkersRetryInPartsAndRestoreOriginalCase() = runBlocking {
        assertEquals("找到Aria.", translateLiveLines("Find Aria.", "en", "zh-CN") {
            if (it == "Find") "找到" else "。"
        })
    }

    @Test fun mixedCaseQuestionAndShortLowercaseRowOnDitheredPaper() {
        val w = 52
        val px = IntArray(w * 42) { 0xfffafafa.toInt() - it % 4 * 0x010101 }
        fun ink(x: Int, y: Int, vararg bits: Int) {
            for ((row, value) in bits.withIndex()) for (j in 0..4) {
                if (value and (16 shr j) != 0) px[(y + row) * w + x + j] = 0xff151515.toInt()
            }
        }
        ink(3, 2, 14, 17, 17, 17, 31, 17, 17, 17, 17)
        ink(9, 5, 14, 1, 15, 17, 17, 15)
        ink(15, 2, 14, 17, 1, 2, 4, 4, 0, 4, 4)
        for (x in listOf(3, 9, 15)) ink(x, 25, 14, 17, 17, 17, 17, 14)
        for (pixels in listOf(px, IntArray(px.size) { px[it] xor 0xffffff })) {
            val boxes = DialogueRegions.detect(AssistImage(w, 42, pixels))
            assertEquals(listOf("Aa?", "ooo"), boxes.map { box ->
                val crop = AssistImage(box.width, box.height, AssistRegion.crop(pixels, w, 42, box))
                GlyphReader.compact(crop, "en")
            })
        }
    }
}
