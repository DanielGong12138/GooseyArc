// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.saves

import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap

/**
 * Background save writes of games that were just left (D-048): a game screen hands its final SAV +
 * continue-point write to a background coroutine so the main thread never blocks. Anything that changes
 * the same game's saves (save manager, slot list, SAV import, GBA save type, "清除存档") first waits here,
 * so a late background write can never land after — and undo — a clear, restore or import.
 */
object SaveWriteGate {
    private val pending = ConcurrentHashMap<String, MutableSet<CompletableDeferred<Unit>>>()

    /** Registers a pending write for [contentId]; call the returned function when it has finished. */
    fun begin(contentId: String): () -> Unit {
        val d = CompletableDeferred<Unit>()
        pending.computeIfAbsent(contentId) { ConcurrentHashMap.newKeySet() }.add(d)
        return { d.complete(Unit); pending[contentId]?.remove(d) }
    }

    suspend fun await(contentId: String) { pending[contentId]?.toList()?.forEach { it.await() } }

    suspend fun awaitAll() { pending.values.flatMap { it.toList() }.forEach { it.await() } }

    fun isBusy(contentId: String) = pending[contentId]?.any { !it.isCompleted } == true
}
