// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import xyz.goosegba.arc.core.gamedata.Cheat
import xyz.goosegba.arc.core.gamedata.CheatStore
import java.io.IOException

/** Both mGBA (GB/GBC/GBA) and melonDS index entries 0..63, including disabled entries. */
internal const val CHEAT_SLOTS = 64
internal enum class CheatSave { SAVED, FULL, FAILED }

/** One queue per running game. Leaving a sheet can cancel its wait, but not the write or core update. */
internal class CheatEdits(
    private val session: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val store: CheatStore,
    private val apply: suspend (List<Cheat>) -> Unit,
) {
    // UI indices may shift after a delete. Keep separate identities even for duplicate codes.
    class Row(val cheat: Cheat, val id: Any = Any())
    private val current = MutableStateFlow<List<Row>>(emptyList())
    val rows = current.asStateFlow()
    private val lock = Mutex()

    fun loaded(list: List<Cheat>) { current.value = list.map { Row(it) } }

    suspend fun add(cheat: Cheat) = commit { list ->
        if (list.size >= CHEAT_SLOTS) return@commit CheatSave.FULL
        list.add(Row(cheat))
        CheatSave.SAVED
    }

    /** Transform the latest version of this row. Returning null deletes it, even in a legacy overflow list. */
    suspend fun update(row: Row, edit: (Cheat) -> Cheat?) = commit { list ->
        val index = list.indexOfFirst { it.id === row.id }
        if (index < 0) return@commit CheatSave.FAILED
        val next = edit(list[index].cheat)
        if (next == null) list.removeAt(index) else list[index] = Row(next, row.id)
        CheatSave.SAVED
    }

    private suspend fun commit(change: (MutableList<Row>) -> CheatSave): CheatSave = session.async(io) {
        lock.withLock {
            val before = current.value
            val updated = before.toMutableList()
            val result = change(updated)
            if (result != CheatSave.SAVED) return@withLock result
            val list = updated.map { it.cheat }
            try {
                // Never overwrite a list we could not read on startup, or an externally replaced file.
                if (!store.replaceIfUnchanged(before.map { it.cheat }, list)) return@withLock CheatSave.FAILED
            } catch (_: IOException) {
                return@withLock CheatSave.FAILED
            } catch (_: SecurityException) {
                return@withLock CheatSave.FAILED
            }
            current.value = updated
            apply(list)
            CheatSave.SAVED
        }
    }.await()
}
