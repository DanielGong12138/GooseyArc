// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.gamedata.CheatLines.Check
import xyz.goosegba.arc.core.gamedata.CheatLines.Kind

class CheatCollapsedPasteTest {
    @Test fun pastedGuardSlideAndByteKeepTheirOperandsAndOrder() {
        val actions = listOf("74000130 03FD", "42000240 0123", "00050003 0006", "32000252 005A")
        for (kind in listOf(Kind.GBA_AUTO, Kind.GBA_CB)) {
            for (text in listOf(
                actions.joinToString("\t"), actions.joinToString(" ") { it.replace(" ", "") },
                "７４０００１３０ 03FD\u00a0420002400123\u300000050003 : 0006＋32000252005a",
                "74000130:03fd\n420002400123 00050003 0006 32000252 005a"
            )) {
                assertEquals(Check.Ok(Kind.GBA_CB, actions), CheatLines.checkInput(kind, text))
                assertTrue("Do not activate legacy free text", CheatLines.check(kind, text) is Check.Bad)
            }
        }
    }

    @Test fun pairsAndCompactTokensDoNotChangeManualDialect() {
        val raw = listOf("02000243:FEED", "02000246:01020304", "03007FFF:AA")
        for (kind in listOf(Kind.GBA_RAW, Kind.GBA_AUTO)) {
            assertEquals(Check.Ok(Kind.GBA_RAW, raw),
                CheatLines.checkInput(kind, "02000243 feed 02000246 : 01020304 03007fffaa"))
        }
        val shortest = listOf("02000243:AF", "03007FFF:AA")
        assertEquals(Check.Ok(Kind.GBA_RAW, shortest), CheatLines.checkInput(Kind.GBA_AUTO, "02000243AF 03007FFFAA"))
        val lines = listOf("22000240 0000F010", "22000244 10000000")
        for (kind in listOf(Kind.GBA_AUTO, Kind.GBA_V12, Kind.GBA_V3, Kind.GBA_GS_V12_RAW,
                Kind.GBA_GS_V12, Kind.GBA_AR_V3_RAW, Kind.GBA_AR_V3)) {
            assertEquals(Check.Ok(kind, lines), CheatLines.checkInput(kind, "220002400000F010 22000244 10000000"))
        }
    }

    @Test fun missingOperandsUnmarkedBoundariesAndMixedFormatsAreRejected() {
        val kind = Kind.GBA_AUTO
        assertEquals(Check.Ambiguous(2), CheatLines.checkInput(kind, "\n02000010 00000001 02000011 00000002"))
        for (bad in listOf("32000010 0001 32000011", "32000010 320000110002", "320000100001320000110002",
                "32000010 0001 320000110002 +", "320000100001 32000011 0002 extra", "32000010 0001 0002 32000011 0002",
                "32000010 0001 22000010 00000001", "02000010:12345678 02000014 00000001")) {
            val result = CheatLines.checkInput(kind, "\r\n$bad")
            assertTrue(bad, result is Check.Bad && result.line == 2)
        }
    }

    @Test fun countActionsAcrossAllSeparatorsAndKeepPhysicalErrorLine() {
        val row = List(64) { "320000100001" }.joinToString(" ")
        val full = "$row+$row"
        assertEquals(128, (CheatLines.checkInput(Kind.GBA_AUTO, full) as Check.Ok).lines.size)
        assertEquals(Check.Bad(3, "320000120003"),
            CheatLines.checkInput(Kind.GBA_CB, "\n$full\n320000120003"))
    }
}
