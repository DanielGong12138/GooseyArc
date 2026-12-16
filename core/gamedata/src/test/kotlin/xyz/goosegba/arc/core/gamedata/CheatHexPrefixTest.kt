// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.gamedata.CheatLines.Check
import xyz.goosegba.arc.core.gamedata.CheatLines.Kind

class CheatHexPrefixTest {
    @Test fun preservesGuardSlideParametersAndByteAction() {
        val program = Check.Ok(Kind.GBA_CB,
            listOf("74000130 03FD", "42000AA0 1234", "00010003 0002", "32000AA8 00CF"))
        val text = "0x74000130 0X03fd +\n０ｘ４２０００ａａ０：０ｘ１２３４\n0x0001 0x0003 0x0002 0x32000aa800cf"
        for (kind in listOf(Kind.GBA_AUTO, Kind.GBA_CB)) {
            assertEquals(program, CheatLines.checkInput(kind, text))
            assertTrue(CheatLines.check(kind, text) is Check.Bad)
        }
    }

    @Test fun rawRetainsWidthAndUnmarkedWordRemainsAmbiguous() {
        assertEquals(Check.Ok(Kind.GBA_RAW, listOf("02000011:7F", "02000012:0007", "02000014:00000007")),
            CheatLines.checkInput(Kind.GBA_AUTO, "0x02000011:0x7f 0x02000012:0x0007 0x02000014:0x00000007"))
        val word = "0x02000010 0x00000011"
        assertEquals(Check.Ambiguous(2), CheatLines.checkInput(Kind.GBA_AUTO, "\n$word"))
        assertEquals(Check.Ok(Kind.GBA_RAW, listOf("02000010:00000011")),
            CheatLines.checkInput(Kind.GBA_RAW, word))
        assertEquals(Check.Ok(Kind.GBA_GS_V12_RAW, listOf("02000010 00000011")),
            CheatLines.checkInput(Kind.GBA_GS_V12_RAW, word))
    }

    @Test fun groupedAndCompactLongCodesKeepSelectedDialect() {
        for (kind in listOf(Kind.GBA_AUTO, Kind.GBA_V12, Kind.GBA_V3, Kind.GBA_GS_V12_RAW,
            Kind.GBA_GS_V12, Kind.GBA_AR_V3_RAW, Kind.GBA_AR_V3)) {
            val text = "0x2200 0x0240 0x0000 0xf010 + 0X2200024410000000"
            assertEquals(Check.Ok(kind, listOf("22000240 0000F010", "22000244 10000000")),
                CheatLines.checkInput(kind, text))
        }
    }

    @Test fun malformedAndLegacyInputStayInactive() {
        for (bad in listOf("0x020000100x7f", "0x0x02000010:0x7f", "0200x00010:0x7f",
            "0x02000010:0x", "0x02000010:0x 7F", "0x02000010:0x7", "0x02000010:0x0_7",
            "0x0203ffff:0x0102", "0x0e000000:0x7F")) {
            val check = CheatLines.checkInput(Kind.GBA_RAW, "0x02000020:0x22\r\n$bad")
            assertTrue(bad, check is Check.Bad && check.line == 2)
        }
        assertTrue(CheatLines.check(Kind.GBA_RAW, "0x02000020:0x22") is Check.Bad)
        assertTrue(CheatLines.checkInput(Kind.GB_GAMESHARK, "0x016318C0") is Check.Bad)
        assertTrue(CheatLines.checkInput(Kind.FC_RAW, "0x6010:0x22") is Check.Bad)
        val full = List(128) { "0x32000020 0x0022" }.joinToString(" ")
        assertEquals(128, (CheatLines.checkInput(Kind.GBA_CB, full) as Check.Ok).lines.size)
        assertTrue(CheatLines.checkInput(Kind.GBA_CB, "$full 0x32000021 0x0033") is Check.Bad)
    }
}
