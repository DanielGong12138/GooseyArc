// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import xyz.goosegba.arc.core.gamedata.Cheat
import xyz.goosegba.arc.core.gamedata.CheatStore
import xyz.goosegba.arc.core.gamedata.NoSpaceException
import xyz.goosegba.arc.core.gamedata.WriteStep

class CheatEditsTest {
    @get:Rule val folder = TemporaryFolder()
    private val code = Cheat("counter", "GBA_RAW", "02000010:03", false)

    @Test fun rapidDeleteAndToggleKeepBothChangesEvenAfterLeavingSheet() = runBlocking {
        val store = CheatStore(folder.newFile())
        val original = listOf(code, code, code.copy(name = "last"))
        store.save(original)
        val release = CompletableDeferred<Unit>()
        val applied = mutableListOf<List<Cheat>>()
        val edits = CheatEdits(this, Dispatchers.Unconfined, store) {
            release.await()
            applied.add(it)
        }
        edits.loaded(original)
        val rows = edits.rows.value
        val sheet = launch(start = CoroutineStart.UNDISPATCHED) { edits.update(rows[0]) { null } }
        val enabled = code.copy(enabled = true)
        val toggle = async(start = CoroutineStart.UNDISPATCHED) { edits.update(rows[1]) { it.copy(enabled = true) } }
        sheet.cancelAndJoin()
        release.complete(Unit)
        assertEquals(CheatSave.SAVED, toggle.await())
        val expected = listOf(enabled, original.last())
        assertEquals(listOf(original.drop(1), expected), applied)
        assertEquals(expected, store.list())
        assertEquals(CheatSave.FAILED, edits.update(rows[0]) { null })
        assertEquals(expected, store.list())
        assertEquals(CheatSave.SAVED, edits.update(rows[1]) { null })
        assertEquals(listOf(original.last()), store.list())
    }

    @Test fun disabledAndMemorySearchEntriesUseSlotsAndLegacyOverflowCanBeFixed() = runBlocking {
        val store = CheatStore(folder.newFile())
        val original = List(65) { code.copy(name = "entry$it") }
        store.save(original)
        val edits = CheatEdits(this, Dispatchers.Unconfined, store) {}
        edits.loaded(original)
        assertEquals(CheatSave.FULL, edits.add(code))
        val corrected = code.copy(name = "changed")
        assertEquals(CheatSave.SAVED, edits.update(edits.rows.value.last()) { corrected })
        assertEquals(CheatSave.SAVED, edits.update(edits.rows.value.first()) { null })
        assertEquals(corrected, store.list()[63])
        assertEquals(CheatSave.FULL, edits.add(code.copy(enabled = true)))
        assertEquals(CheatSave.SAVED, edits.update(edits.rows.value.first()) { null })
        assertEquals(CheatSave.SAVED, edits.add(code))
        assertEquals(64, store.list().size)
        assertFalse(store.list().last().enabled)
    }

    @Test fun failedWriteKeepsOldRowAndCanRetryWithoutApplyingFailedEdit() = runBlocking {
        var full = false
        val store = CheatStore(folder.newFile()) { step, _ ->
            if (full && step == WriteStep.RENAME) throw NoSpaceException()
        }
        store.save(listOf(code))
        val applied = mutableListOf<List<Cheat>>()
        val edits = CheatEdits(this, Dispatchers.Unconfined, store) { applied.add(it) }
        edits.loaded(store.list())
        val old = edits.rows.value.single()
        val draft = code.copy(name = "edited")
        full = true
        assertEquals(CheatSave.FAILED, edits.update(old) { draft })
        assertEquals(old, edits.rows.value.single())
        assertEquals(listOf(code), store.list())
        assertEquals(0, applied.size)
        full = false
        assertEquals(CheatSave.SAVED, edits.update(old) { draft })
        assertEquals(listOf(draft), store.list())
        assertEquals(listOf(listOf(draft)), applied)
    }
}
