// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import xyz.goosegba.arc.core.gamedata.Cheat
import xyz.goosegba.arc.core.gamedata.CheatStore
import java.io.IOException

class CheatStoreIntegrityTest {
    @get:Rule val folder = TemporaryFolder()
    private val first = Cheat("篝火\nA=B", "GBA_RAW", "02000010:03\n02000011:04", false)
    private val second = Cheat("second", "GBA_CB", "32000010 0007", true)

    @Test fun missingSlotCannotMoveTheNextEntryOrLetAnEditOverwriteTheFile() = runBlocking {
        val file = folder.newFile()
        val store = CheatStore(file)
        store.save(listOf(first, second))
        file.writeText(file.readLines().filterNot { it.startsWith("0.name=") }.joinToString("\n"))
        val damaged = file.readBytes()
        val applied = mutableListOf<List<Cheat>>()
        val edits = CheatEdits(this, Dispatchers.Unconfined, store) { applied.add(it) }
        val startup = runCatching { store.list() }.getOrDefault(emptyList())
        edits.loaded(startup)
        val outcome = edits.add(first)
        assertEquals(CheatSave.FAILED, outcome)
        assertEquals(emptyList<Cheat>(), startup)
        assertEquals(0, edits.rows.value.size)
        assertEquals(0, applied.size)
        assertArrayEquals(damaged, file.readBytes())
    }

    @Test fun invalidRecordsDoNotReplaceAPreviouslyLoadedList() = runBlocking {
        val file = folder.newFile()
        val store = CheatStore(file)
        store.save(listOf(first))
        val original = file.readText()
        val edits = CheatEdits(this, Dispatchers.Unconfined, store) { error("unexpected core update") }
        edits.loaded(store.list())
        val row = edits.rows.value.single()
        for (damaged in listOf(
            original.replace("count=1", "count=0"),
            original.replace("count=1", "count=999"),
            original.replace("count=1", "count=?"),
            original.substringBefore("0.code="),
            original.substringBefore("false") + "fal",
            original + "\n0.enabled=true",
            original + "\n1.name=orphan",
            original + "\n0.code",
        )) {
            file.writeText(damaged)
            assertThrows(IOException::class.java) { store.list() }
            assertThrows(IOException::class.java) { store.add(second) }
            assertThrows(IOException::class.java) { store.save(emptyList()) }
            assertEquals(CheatSave.FAILED, edits.update(row) { null })
            assertEquals(row, edits.rows.value.single())
            assertEquals(damaged, file.readText())
        }
    }

    @Test fun malformedUtf8CannotBeRewrittenWithReplacementCharacters() {
        val file = folder.newFile()
        val store = CheatStore(file)
        val broken = "count=1\n0.code=value\n0.name=".toByteArray() + 0xE5.toByte()
        file.writeBytes(broken)
        assertThrows(IOException::class.java) { store.save(listOf(first)) }
        assertArrayEquals(broken, file.readBytes())
    }

    @Test fun aReopenedSessionCannotBeOverwrittenByAStaleEditor() = runBlocking {
        val file = folder.newFile()
        val store = CheatStore(file)
        store.save(listOf(first))
        val applied = mutableListOf<List<Cheat>>()
        val edits = CheatEdits(this, Dispatchers.Unconfined, store) { applied.add(it) }
        edits.loaded(store.list())
        val stale = edits.rows.value.single()
        CheatStore(file).add(second)
        assertEquals(CheatSave.FAILED, edits.update(stale) { null })
        assertEquals(0, applied.size)
        assertEquals(listOf(first, second), store.list())
        edits.loaded(store.list())
        assertEquals(CheatSave.SAVED, edits.update(edits.rows.value.first()) { null })
        assertEquals(listOf(second), store.list())
        assertEquals(listOf(second), applied.single())
    }

    @Test fun emptyAndLegacyEntriesRetainTheirOriginalSlots() {
        val file = folder.newFile()
        val store = CheatStore(file)
        assertEquals(emptyList<Cheat>(), store.list())
        file.writeText("count=1\r\n0.name=older\r\n0.code=02000010:03\r\n")
        val legacy = Cheat("older", "AUTO", "02000010:03", false)
        assertEquals(listOf(legacy), store.list())
        val expected = listOf(legacy, first) + List(CHEAT_SLOTS) { second.copy(name = "slot\\$it") }
        store.save(expected)
        assertEquals(expected, store.list())
    }
}
