// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Test

class JapaneseContextTest {
    @Test fun sameCounterUsesTheImmediateSubjectAcrossDifferentDialogues() {
        val line = "もう一本あるよ。"
        assertEquals("ベルトがもう一本あるよ。", JapaneseContext.expand("ベルトが長すぎる。", line))
        assertEquals("ペンがもう一本あるよ。", JapaneseContext.expand("ペンは細いね。", line))
        assertEquals(line, JapaneseContext.expand(null, line))
    }

    @Test fun preservesCountPolitenessAndPunctuation() {
        assertEquals("タオルがもう二枚ありますか？", JapaneseContext.expand("タオルが汚い。", "もう二枚ありますか？"))
        assertEquals("カメラがもう１台ある！", JapaneseContext.expand("カメラが新しいです。", "もう１台ある！"))
        assertEquals("リンゴがもう一つあるね。", JapaneseContext.expand("リンゴは甘かった。", "もう一つあるね。"))
        assertEquals("ボールがもう3個ある。", JapaneseContext.expand("ボールが大きすぎた！", "もう3個ある。"))
    }

    @Test fun isolatedBooksAndExplicitNounsStayIntact() {
        val line = "もう一本ある。"
        assertEquals(line, JapaneseContext.expand("本が薄い。", line))
        for (current in listOf("本がある。", "もう一冊ある。", "もう一本の鉛筆がある。", "もう一本橋がある。")) {
            assertEquals(current, JapaneseContext.expand("ペンが細い。", current))
        }
    }

    @Test fun rejectsSpeakerChangesListsAndPartialRows() {
        val line = "もう一個ある。"
        for (previous in listOf(
            "", "リンゴが赤い", "リンゴが赤い？", "客：リンゴが赤い。", "「リンゴが赤い。」",
            "ナシとリンゴが赤い。", "ナシ、リンゴが赤い。", "リンゴが赤い。次は？", "リンゴが赤い。\n",
        )) assertEquals(previous, line, JapaneseContext.expand(previous, line))
        for (current in listOf(
            "店員：もう一個ある。", "「もう一個ある。」", "もう一個ある", "もう一個ある。帰ろう。",
            "もう一人いる。", "もう一匹いる。", "もう一回ある。", "もう二日ある。", "もう一つもない。",
        )) assertEquals(current, JapaneseContext.expand("リンゴは赤い。", current))
    }
}
