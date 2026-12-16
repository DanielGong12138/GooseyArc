// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.gamedata.Cheat
import xyz.goosegba.arc.core.gamedata.CheatLines
import xyz.goosegba.arc.core.gamedata.CheatLines.Kind
import xyz.goosegba.arc.core.gamedata.MemorySearch
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.engine.api.CoreInfo
import xyz.goosegba.arc.engine.api.CoreSession
import xyz.goosegba.arc.engine.api.MemoryRegion

class CheatSearchTest {
    private fun core(bytes: Int, test: Boolean = false): CoreSession {
        val info = CoreInfo("fixture", "fixture", "1", "", emptySet(), test)
        return Proxy.newProxyInstance(CoreSession::class.java.classLoader, arrayOf(CoreSession::class.java)) { _, method, args ->
            when (method.name) {
                "getInfo" -> info
                "saveRam" -> { check(test); ByteArray(bytes) }
                "readMemory" -> {
                    assertEquals(if (test) MemoryRegion.SAVE_RAM else MemoryRegion.WORK_RAM, args[0])
                    assertEquals(0, args[1])
                    assertEquals(bytes, args[2])
                    ByteArray(bytes).also { it[bytes - 1] = 0x4F }
                }
                else -> error(method.name)
            }
        } as CoreSession
    }

    @Test fun gbAndGbcLastWordIsSearchableAndProducesTwoLittleEndianGameSharkLines() {
        for (platform in listOf(Platform.GB, Platform.GBC)) {
            val memory = checkNotNull(CheatSearch.read(platform, core(8192)))
            val search = MemorySearch(16)
            search.start(memory, 0x4F00)
            val (offset, value) = search.top().single()
            assertEquals(8190, offset)
            val draft = CheatSearch.draft(platform, false, offset, value, search.width)
            assertEquals(Kind.GB_GAMESHARK, draft.kind)
            assertEquals("0xDFFE", draft.name)
            assertEquals("0100FEDF\n014FFFDF", draft.code)
            assertTrue(CheatLines.checkInput(checkNotNull(draft.kind), draft.code) is CheatLines.Check.Ok)
            assertTrue(CheatLines.checkInput(Kind.GB_GAMESHARK, "010000E0") is CheatLines.Check.Bad)
        }
    }

    @Test fun gbaSearchOpensRawWithEveryFormatAvailableAndPersistsTheSelectedDialect() {
        for (platform in listOf(Platform.GBA, Platform.GBA_EXTENDED)) {
            val memory = checkNotNull(CheatSearch.read(platform, core(256 * 1024)))
            val draft = CheatSearch.draft(platform, false, memory.lastIndex, 0x4F, 8)
            assertEquals("0203FFFF:4F", draft.code)
            assertEquals(Kind.GBA_RAW, CheatEditorInput.initial(draft.kind, null))
            assertEquals(CheatEditorInput.formats(Kind.GBA_AUTO), CheatEditorInput.formats(draft.kind))
            val selected = CheatEditorInput.formats(draft.kind).single { it == Kind.GBA_CB }
            val program = CheatLines.checkInput(selected, "32000341 00A5") as CheatLines.Check.Ok
            assertTrue(program.kind.needsCoreCheck)
            val entry = Cheat("fixture", selected.name, program.lines.single(), false)
            assertEquals(selected, CheatLines.storedKind(Kind.GBA_AUTO, entry))
            assertNull(CheatLines.storedKind(Kind.GBA_AUTO, entry.copy(format = "AUTO")))
            assertTrue(CheatLines.checkInput(Kind.GBA_RAW, "02040000:11") is CheatLines.Check.Bad)
        }
    }

    @Test fun fcRetainsItsOwnRawFormatAndOnlyMockReadsTheTestSave() {
        assertEquals(2048, CheatSearch.read(Platform.FC, core(2048))!!.size)
        val draft = CheatSearch.draft(Platform.FC, false, 2046, 0x4F00, 16)
        assertEquals(Kind.FC_RAW, draft.kind)
        assertEquals("07FE:00\n07FF:4F", draft.code)
        assertNull(CheatSearch.read(Platform.NDS, core(0)))
        assertEquals(8192, CheatSearch.read(Platform.TEST, core(8192, test = true))!!.size)
        assertNull(CheatSearch.draft(Platform.GBA, true, 0, 0, 8).kind)
    }
}
