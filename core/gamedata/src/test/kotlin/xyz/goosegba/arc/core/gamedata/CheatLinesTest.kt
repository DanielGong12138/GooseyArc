// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.gamedata.CheatLines.Check
import xyz.goosegba.arc.core.gamedata.CheatLines.Kind

class CheatLinesTest {
    @Test fun gbaRaw_widthsAndWorkRamOnly() {
        assertEquals(Check.Ok(Kind.GBA_RAW, listOf("02000010:63")), CheatLines.check(Kind.GBA_RAW, " 02000010:63 \n\n"))
        assertTrue(CheatLines.check(Kind.GBA_RAW, "02000010:0063\n0203FFFC:12345678\n03007FFF:01") is Check.Ok)
        assertEquals("lower case is normalised", Check.Ok(Kind.GBA_RAW, listOf("0200ABCD:FF")), CheatLines.check(Kind.GBA_RAW, "0200abcd:ff"))
        for (bad in listOf("02000010:063", "2000010:63", "02000010=63", "08000000:63", "04000000:00", "0E000000:01", "0203FFFE:12345678", "03008000:01", "02000010:63 ; x"))
            assertTrue(bad, CheatLines.check(Kind.GBA_RAW, bad) is Check.Bad)
        assertEquals(Check.Bad(2, "0800:1"), CheatLines.check(Kind.GBA_RAW, "02000000:01\n0800:1"))
        assertEquals(Check.Empty, CheatLines.check(Kind.GBA_RAW, " \n "))
    }

    @Test fun gbGameShark_type01_workRamOnly() {
        assertTrue(CheatLines.check(Kind.GB_GAMESHARK, "016318C0") is Check.Ok)
        assertTrue(CheatLines.check(Kind.GB_GAMESHARK, "01FFFFDF") is Check.Ok)
        for (bad in listOf("006318C0", "916318C0", "016300A0", "0163FFFF", "016318C", "016318C0F", "ABC-DEF-GHI", "02000010:63"))
            assertTrue(bad, CheatLines.check(Kind.GB_GAMESHARK, bad) is Check.Bad)
    }

    @Test fun memorySearchOutputIsAccepted() {
        // the memory search page offers codes in these formats; they must pass the check
        assertTrue(CheatLines.check(Kind.GBA_RAW, MemorySearch.gbaRaw(0x02000000, 0x10, 99, 32)) is Check.Ok)
        assertTrue(CheatLines.check(Kind.GBA_RAW, MemorySearch.gbaRaw(0x02000000, 0x10, 99, 8)) is Check.Ok)
        assertTrue(CheatLines.check(Kind.GB_GAMESHARK, MemorySearch.gbGameShark(0xC000, 0x18, 0x1234, 16).joinToString("\n")) is Check.Ok)
    }
}
