// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.gamedata.CheatLines
import xyz.goosegba.arc.core.gamedata.CheatLines.Check
import xyz.goosegba.arc.core.gamedata.CheatLines.Kind

class CheatAppendTest {
    private val guard = "74000130 03FB"
    private val slide = "42000330 0201"
    private val params = "00040003 0008"
    private val byte = "32000344 00C4"

    @Test fun separatePasteTapsKeepGuardSlideOperandsAndWrite() {
        val expected = Check.Ok(Kind.GBA_CB, listOf(guard, slide, params, byte))
        for (kind in listOf(Kind.GBA_AUTO, Kind.GBA_CB)) {
            for (parts in listOf(
                listOf(guard, slide, "0004 0003 0008", byte),
                listOf("７４０００１３００３ｆｂ", "420003300201\r\n000400030008", "3200034400c4")
            )) {
                val code = parts.fold("") { old, part ->
                    old + CheatEditorInput.insertion(kind, old, old.length, part)
                }
                assertEquals(expected, CheatLines.checkInput(kind, code))
            }
        }
    }

    @Test fun preserveExplicitLineBreaksReplacementAndPartialFields() {
        for (separator in listOf("\r", "\n", "\r\n", "\u2028", "\u2029")) {
            val end = guard + separator
            assertEquals(slide, CheatEditorInput.insertion(Kind.GBA_CB, end, end.length, slide))
            val beginning = separator + slide
            assertEquals(beginning, CheatEditorInput.insertion(Kind.GBA_AUTO, guard, guard.length, beginning))
        }
        assertEquals(slide, CheatEditorInput.insertion(Kind.GBA_AUTO, guard + byte, guard.length, slide))
        assertEquals("03FB", CheatEditorInput.insertion(Kind.GBA_CB, "74000130 ", 9, "03FB"))
        assertEquals("0008", CheatEditorInput.insertion(Kind.GBA_CB, slide, slide.length, "0008"))
    }

    @Test fun invalidInputAndMismatchedDialectsRemainLiteral() {
        for (kind in Kind.entries.filter { it != Kind.GBA_AUTO && it != Kind.GBA_CB } + null)
            assertEquals(byte, CheatEditorInput.insertion(kind, guard, guard.length, byte))
        for (bad in listOf("32000344 00C", "420003300201+", "not code")) {
            val insert = CheatEditorInput.insertion(Kind.GBA_AUTO, guard, guard.length, bad)
            assertEquals(bad, insert)
            assertTrue(CheatLines.checkInput(Kind.GBA_AUTO, guard + insert) is Check.Bad)
        }
        val raw = "02000330:AA"
        assertEquals("BB", CheatEditorInput.insertion(Kind.GBA_AUTO, raw, raw.length, "BB"))
        assertEquals("\n$raw", CheatEditorInput.insertion(Kind.GBA_AUTO, raw, raw.length, raw))
    }

    @Test fun completeLinesAcrossAllDialectsAreSeparatedOnlyAtEnd() {
        for ((format, line) in listOf(
            Kind.GBA_AUTO to "22000080 00000FFF", Kind.GBA_RAW to "02000081:C4",
            Kind.GBA_V12 to "22000080 00000FFF", Kind.GBA_V3 to "04200080 00000FFF",
            Kind.GBA_GS_V12_RAW to "22000080 00000FFF", Kind.GBA_AR_V3_RAW to "04200080 00000FFF",
            Kind.GBA_GS_V12 to "43672D3B9656ADF0", Kind.GBA_AR_V3 to "C573BD97D19015C3",
            Kind.GB_GAMESHARK to "01 5A 19 C0", Kind.FC_GAME_GENIE to "APZ-LGI",
            Kind.FC_RAW to "0039:07", Kind.NDS_AR to "02000080 0000A120"
        )) {
            val appended = line + CheatEditorInput.insertion(format, line, line.length, line)
            assertEquals(format.name, "$line\n$line", appended)
            val program = CheatLines.checkInput(format, appended) as Check.Ok
            assertEquals(2, program.lines.size)
            assertEquals(line, CheatEditorInput.insertion(format, line, 0, line))
            assertEquals("6", CheatEditorInput.insertion(format, line, line.length, "6"))
        }
    }

    @Test fun ndsGuardCanBePastedInStagesButIncompleteProgramCannotBeSaved() {
        val kind = Kind.NDS_AR
        val guard = "94000130 000003FD"
        val write = "22000040 00000057"
        val end = "D0000000 00000000"
        val partial = guard + CheatEditorInput.insertion(kind, guard, guard.length, write)
        assertEquals("$guard\n$write", partial)
        assertTrue(CheatLines.checkInput(kind, partial) is Check.Bad)
        assertTrue(CheatLines.check(kind, partial) is Check.Bad)
        val closed = partial + CheatEditorInput.insertion(kind, partial, partial.length, end)
        assertEquals(Check.Ok(kind, listOf(guard, write, end)), CheatLines.checkInput(kind, closed))
        assertEquals(end, CheatEditorInput.insertion(kind, closed, closed.length, end))
    }
}
