// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.gamedata.CheatLines.Check
import xyz.goosegba.arc.core.gamedata.CheatLines.Kind

class CheatWrappedSeparatorTest {
    @Test fun guardFillOperandsAndWriteRemainSeparateInAutoAndCb() {
        val expected = Check.Ok(Kind.GBA_CB, listOf(
            "74000130 03FE", "42000110 0012", "00020003 0004", "3200011C 00A1"))
        val source = "7400013003fe +\r\n4200 0110 0012\n + 0002 0003 0004\u2028＋\u20293200011c00a1"
        for (kind in listOf(Kind.GBA_AUTO, Kind.GBA_CB)) {
            assertEquals(expected, CheatLines.checkInput(kind, source))
            assertTrue(CheatLines.check(kind, source) is Check.Bad)
        }
    }

    @Test fun wrappedSeparatorsKeepTheSelectedLongCodeDialect() {
        for (kind in listOf(Kind.GBA_AUTO, Kind.GBA_V12, Kind.GBA_V3, Kind.GBA_GS_V12_RAW,
                Kind.GBA_GS_V12, Kind.GBA_AR_V3_RAW, Kind.GBA_AR_V3)) {
            val actions = listOf("22000240 0000F010", "22000244 10000000")
            for (sep in listOf(" +\n", "\r\n+ ", "\n + \n", "\n\n＋\n\n")) {
                val input = actions.joinToString(sep)
                assertEquals(Check.Ok(kind, actions), CheatLines.checkInput(kind, input))
                assertTrue(CheatLines.check(kind, input) is Check.Bad)
            }
        }
    }

    @Test fun rejectDoubledOrDanglingSeparatorsAndReportPhysicalLines() {
        val code = "32000010 00AA"
        for ((line, input) in listOf(1 to "+$code", 2 to "\n+\n$code", 2 to "\n$code +\n\n",
                3 to "$code\n\n+\n ", 2 to "$code+\n+$code", 3 to "$code\n+\n+\n$code",
                2 to "$code\n++\n$code", 2 to "$code\n+ +\n$code", 1 to "$code++\n$code")) {
            assertEquals(input, Check.Bad(line, ""), CheatLines.checkInput(Kind.GBA_AUTO, input))
            assertFalse(CheatLines.canSeparateInput(Kind.GBA_CB, input))
        }
        assertEquals(Check.Bad(4, "4200"), CheatLines.checkInput(Kind.GBA_CB, "$code\n\n+\n4200"))
        assertTrue(CheatLines.canSeparateInput(Kind.GBA_CB, "$code+\n$code"))
    }

    @Test fun noImplicitWidthsOverflowOrLegacyActivation() {
        assertEquals(Check.Ambiguous(1),
            CheatLines.checkInput(Kind.GBA_AUTO, "02000000 00000001+\n02000004 00000002"))
        val raw = "02000200:AA\n＋ 02000202:1234"
        assertEquals(Check.Ok(Kind.GBA_RAW, listOf("02000200:AA", "02000202:1234")),
            CheatLines.checkInput(Kind.GBA_RAW, raw))
        assertTrue(CheatLines.check(Kind.GBA_RAW, raw) is Check.Bad)
        assertTrue(CheatLines.checkInput(Kind.GBA_RAW, "02000200:AA+\n0E000210:AA") is Check.Bad)
        val full = List(128) { "32000010 00AA" }.joinToString("\n+\n")
        assertEquals(128, (CheatLines.checkInput(Kind.GBA_AUTO, full) as Check.Ok).lines.size)
        assertEquals(Check.Bad(257, "32000011 00BB"),
            CheatLines.checkInput(Kind.GBA_AUTO, "$full\n+\n32000011 00BB"))
        assertTrue(CheatLines.checkInput(Kind.NDS_AR,
            "22000000 00000001+\n22000001 00000002") is Check.Bad)
    }
}
