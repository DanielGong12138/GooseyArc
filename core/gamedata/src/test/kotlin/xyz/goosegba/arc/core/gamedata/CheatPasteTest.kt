// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.gamedata.CheatLines.Check
import xyz.goosegba.arc.core.gamedata.CheatLines.Kind

class CheatPasteTest {
    private fun roundTrip(kind: Kind, text: String, vararg expected: String) {
        val entry = Check.Ok(kind, expected.toList())
        assertEquals(entry, CheatLines.checkInput(kind, text))
        assertEquals(entry, CheatLines.check(kind, expected.joinToString("\n")))
        assertTrue(CheatLines.check(kind, text) is Check.Bad)
    }

    @Test fun dsKeepsKeyConditionActionAndEndInOrder() {
        roundTrip(Kind.NDS_AR, "\uFEFF９４００　０１３０：ＦＦＦＥ　００００\u2028" +
            "2200 1000\u00a0000000aF\r\nd2000000 0000 0000",
            "94000130 FFFE0000", "22001000 000000AF", "D2000000 00000000")
        val bad = "2200 1000 0000 0100"
        assertEquals(Check.Bad(2, bad), CheatLines.checkInput(Kind.NDS_AR, "9400 0130 FFFE 0000\n$bad\nD2000000 00000000"))
        for (line in listOf("2200 1000 000 000AF", "2200 1000 0000", "2200 1000 0000 0000+",
            "0200 1001 0000 0000", "9400 0130 FFFE 0000\n2200 1000 0000 0001",
            "2200 1000 0000 0001\n".repeat(129)))
            assertTrue(line, CheatLines.checkInput(Kind.NDS_AR, line) is Check.Bad)
    }

    @Test fun gameSharkByteAndHalfwordGroupsPreserveAddressByteOrder() {
        roundTrip(Kind.GB_GAMESHARK, "０１　６３　１８　Ｃ０\u2029010a\u202f19df", "016318C0", "010A19DF")
        for (line in listOf("01 63 c0 18", "01 63 00 e0", "01 6318 c0", "01 63 18\u200bc0"))
            assertTrue(line, CheatLines.checkInput(Kind.GB_GAMESHARK, line) is Check.Bad)
    }

    @Test fun fcSeparatesLetterCodesFromCompareAndWrite() {
        roundTrip(Kind.FC_GAME_GENIE, "ＡＰＺ－ＬＧＩ\nTYEO  XUKS\napz\u00a0lgi", "APZLGI", "TYEOXUKS", "APZLGI")
        roundTrip(Kind.FC_RAW, "００１０：０Ａ：ＦＦ\u2028６０００　Ｃｄ", "0010:0A:FF", "6000:CD")
        for (bad in listOf("AP ZLGI", "AP-Z-LGI", "APZ-QLI", "ＡＰＺ\u200bＬＧＩ", "００１０：ＡＡ"))
            assertTrue(bad, CheatLines.checkInput(Kind.FC_GAME_GENIE, bad) is Check.Bad)
        for (bad in listOf("２０００：０Ａ", "５ＦＦＦ　００　０１", "ＡＰＺ　ＬＧＩ"))
            assertTrue(bad, CheatLines.checkInput(Kind.FC_RAW, bad) is Check.Bad)
    }
}
