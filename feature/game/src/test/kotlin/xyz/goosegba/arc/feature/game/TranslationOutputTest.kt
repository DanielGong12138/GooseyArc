// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.*
import org.junit.Test

class TranslationOutputTest {
    @Test fun invalidModelCandidatesDoNotPoisonFollowingFrames() {
        val recent = RecentTranslations()
        for (bad in listOf("", "   ", "<unk>", "one\uE128two", "end\uF8FF", "\udb80\udc00",
            "end\u0000", "\ufffd", "\udbff", "hi\udc01")) {
            assertFalse(TranslationEcho.usable(bad))
            recent["key"] = bad
            assertNull(recent["key"])
        }
        val ok = "界面，一緒に\nGo! \uD83E\uDD86 \uD842\uDFB7"
        assertTrue(TranslationEcho.usable(ok))
        recent["key"] = ok
        assertEquals(ok, recent["key"])
    }

    @Test fun aStatementAndANewQuestionStaySeparate() {
        assertTrue(separateQuestion("鍵を拾いました", "開けてもいい？", "ja"))
        assertTrue(separateQuestion("여기가 학교예요", "학생은 몇 명인가요?", "ko"))
        assertTrue(separateQuestion("下课了", "谁要去操场？", "zh-CN"))
        assertTrue(separateQuestion("飯做好了", "您今天好嗎？", "zh-TW"))
        assertFalse(separateQuestion("この本を読みます", "か？", "ja"))
        assertFalse(separateQuestion("「森で見つけました", "次は？", "ja"))
        assertFalse(separateQuestion("교실에서", "공을 찾았나요?", "ko"))
        assertFalse(separateQuestion("如果到了", "你还去吗？", "zh-CN"))
        assertFalse(separateQuestion("我昨天刚买了", "一件外套吗？", "zh-CN"))
    }
}
