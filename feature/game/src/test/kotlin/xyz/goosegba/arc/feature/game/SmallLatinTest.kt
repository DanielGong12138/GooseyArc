// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmallLatinTest {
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
}
