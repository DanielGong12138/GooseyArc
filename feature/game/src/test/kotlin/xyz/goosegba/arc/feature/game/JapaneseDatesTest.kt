// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Test

class JapaneseDatesTest {
    @Test fun calendarWordsKeepTheirContext() {
        assertEquals("明日までの旅", JapaneseDates.normalize("あしたまでの旅"))
        assertEquals("また来週ね", JapaneseDates.normalize("またらいしゅうね"))
        assertEquals("「去年の春、来月から」", JapaneseDates.normalize("「きょねんの春、らいげつから」"))
        assertEquals("また明日 海へ", JapaneseDates.normalize("またあした 海へ"))
    }

    @Test fun preserveLongerWordsAndUnrelatedReadings() {
        val original = "きょうりょく あしたば きょうだい きのうの一覧"
        assertEquals(original, JapaneseDates.normalize(original))
    }
}
