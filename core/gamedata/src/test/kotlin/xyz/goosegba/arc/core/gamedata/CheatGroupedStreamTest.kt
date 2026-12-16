// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.gamedata.CheatLines.Check
import xyz.goosegba.arc.core.gamedata.CheatLines.Kind

class CheatGroupedStreamTest {
    @Test fun groupedSlideParametersSurviveMissingClipboardLineBreaks() {
        val expected = Check.Ok(Kind.GBA_CB,
            listOf("74000130 03FD", "42000240 0123", "00050003 0006", "32000252 005A"))
        for (kind in listOf(Kind.GBA_AUTO, Kind.GBA_CB)) {
            for (input in listOf(
                "74000130 03FD 42000240 0123 0005 0003 0006 32000252005a",
                "7400 0130 03fd 4200 0240 0123\n0005 0003 0006 3200 0252 005a",
                "7400013003FD+４２００　０２４０　０１２３\t0005 0003 0006 3200 0252 005A"
            )) {
                assertEquals(expected, CheatLines.checkInput(kind, input))
                assertTrue(CheatLines.check(kind, input) is Check.Bad)
            }
        }
    }

    @Test fun groupedLongActionsKeepExplicitDialectAndRawUsesMarkedWidths() {
        for (kind in listOf(Kind.GBA_AUTO, Kind.GBA_V12, Kind.GBA_V3, Kind.GBA_GS_V12_RAW,
                Kind.GBA_GS_V12, Kind.GBA_AR_V3_RAW, Kind.GBA_AR_V3)) {
            assertEquals(Check.Ok(kind, listOf("22000240 0000F010", "22000244 10000000")),
                CheatLines.checkInput(kind, "2200 0240 0000 f010 2200 0244 1000 0000"))
        }
        val raw = "0200 0243 : feed 0200 0246:01020304 0300 7fff：af"
        for (kind in listOf(Kind.GBA_AUTO, Kind.GBA_RAW)) {
            assertEquals(Check.Ok(Kind.GBA_RAW, listOf("02000243:FEED","02000246:01020304","03007FFF:AF")),
                CheatLines.checkInput(kind, raw))
            assertTrue(CheatLines.check(kind, raw) is Check.Bad)
        }
    }

    @Test fun ambiguousLengthsAndUnmarkedRamWritesStayRejectedInAuto() {
        val groups = "7400 0130 03FD 4200 0240 0123 0005 0003 0006 3200 0252 005A"
        assertEquals(Check.Bad(2, groups), CheatLines.checkInput(Kind.GBA_AUTO, "\n$groups"))
        assertEquals(4, (CheatLines.checkInput(Kind.GBA_CB, groups) as Check.Ok).lines.size)
        assertEquals(3, (CheatLines.checkInput(Kind.GBA_V12, groups) as Check.Ok).lines.size)
        assertEquals(Check.Ambiguous(1), CheatLines.checkInput(Kind.GBA_AUTO,
            "0200 0240 0000 0034 0200 0244 0000 0012"))
        for (bad in listOf("3200 0010 00AB 3200 0011", "3200 0010 00AB 32G0 0011 00AB",
            "3200 0010 00AB 3200 0011 00 AB","3200 0010 00AB 3200 0011 00AB 0000")) {
            assertEquals(Check.Bad(1, bad), CheatLines.checkInput(Kind.GBA_CB, bad))
        }
        assertTrue(CheatLines.checkInput(Kind.GBA_RAW, "0200 0243:FEED 0E00 0246:01020304") is Check.Bad)
    }

    @Test fun actionCountStillAppliesToOnePhysicalLine() {
        val full = List(128) { "3200 03FF 00A5" }.joinToString(" ")
        assertEquals(128, (CheatLines.checkInput(Kind.GBA_CB, full) as Check.Ok).lines.size)
        val tooLong = "$full 3200 03FF 00AA"
        assertEquals(Check.Bad(2, tooLong), CheatLines.checkInput(Kind.GBA_CB, "\n$tooLong"))
    }
}
