// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import xyz.goosegba.arc.core.gamedata.CheatLines
import xyz.goosegba.arc.core.gamedata.CheatLines.Kind

class CheatEditorInputTest {
    @Test fun formatOptionsAndInitialSelectionFollowTheCurrentEngine() {
        val choices = listOf(Kind.GBA_AUTO, Kind.GBA_CB, Kind.GBA_RAW, Kind.GBA_V12, Kind.GBA_V3,
            Kind.GBA_GS_V12_RAW, Kind.GBA_GS_V12, Kind.GBA_AR_V3_RAW, Kind.GBA_AR_V3)
        assertEquals(choices, CheatEditorInput.formats(Kind.GBA_AUTO))
        for (kind in choices) assertEquals(kind, CheatEditorInput.initial(Kind.GBA_AUTO, kind))
        assertEquals(listOf(Kind.FC_GAME_GENIE, Kind.FC_RAW), CheatEditorInput.formats(Kind.FC_RAW))
        assertEquals(Kind.FC_RAW, CheatEditorInput.initial(Kind.FC_RAW, null))
        assertEquals(Kind.FC_RAW, CheatEditorInput.initial(Kind.FC_GAME_GENIE, Kind.FC_RAW))
        for (kind in listOf(Kind.NDS_AR, Kind.GB_GAMESHARK)) {
            assertEquals(listOf(kind), CheatEditorInput.formats(kind))
            assertEquals(kind, CheatEditorInput.initial(kind, Kind.GBA_CB))
        }
        assertEquals(listOf(Kind.GBA_AUTO, Kind.GBA_RAW), CheatEditorInput.formats(null))
        assertEquals(Kind.GBA_AUTO, CheatEditorInput.initial(null, Kind.FC_RAW))
    }

    @Test fun multipleClipboardItemsPreserveTheCompleteGbaProgram() {
        val items = listOf("７４００ ０１３０ ０３ＦＥ", "\uFEFF42000110 0012\n0002 0003 0004", "3200011c 00a1")
        val pasted = requireNotNull(CheatEditorInput.paste(items.size, items::get))
        val expected = CheatLines.Check.Ok(Kind.GBA_CB,
            listOf("74000130 03FE", "42000110 0012", "00020003 0004", "3200011C 00A1"))
        for (format in listOf(Kind.GBA_AUTO, Kind.GBA_CB))
            assertEquals(expected, CheatLines.checkInput(format, pasted))
    }

    @Test fun emptyOrMixedContentNeverPastesOnlyAPrefix() {
        assertNull(CheatEditorInput.paste(0) { error("No item") })
        assertNull(CheatEditorInput.paste(1) { "\uFEFF  \n" })
        val mixed = listOf("32000001 00FF", null, "32000002 0000")
        assertNull(CheatEditorInput.paste(mixed.size, mixed::get))
        val malformed = listOf("32000001 00FF", "not a code")
        val pasted = requireNotNull(CheatEditorInput.paste(malformed.size, malformed::get))
        assertEquals(CheatLines.Check.Bad(2, malformed.last()), CheatLines.checkInput(Kind.GBA_AUTO, pasted))
    }
}
