// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.backup

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/** Runs suspend code that never really suspends (this module has no coroutine library). */
fun <T> runSync(block: suspend () -> T): T {
    var result: Result<T>? = null
    block.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
    return checkNotNull(result) { "the block suspended" }.getOrThrow()
}
