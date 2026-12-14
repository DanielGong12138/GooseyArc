// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import xyz.goosegba.arc.core.model.RecState

/**
 * P6 §8.3 one back protection for the game screen, whatever way a back arrives: the system back key or gesture, a
 * controller's back, a back dispatched straight to the Activity (the path of REVIEW-E5F-02 / b08), or the pause menu's
 * own back (its window's dismiss).
 *
 * While an operation that must finish is running — a save state being written or read (load / save / undo load), a
 * reset, a game switch, leaving the game, a recording being checked and saved — a back is refused (logged "GA-back
 * refused: <reason>") and nothing is closed: the operation ends by itself, then the next back works as usual. No menu
 * is closed underneath a running operation (no race between the menu closing, the game resuming and the operation).
 * Otherwise a back that reaches the game while a menu is open closes the menu, like the menu's own back, and never
 * leaves the game. With no menu open the game's own handler (opens the menu) has priority; this one is registered
 * first, so it only gets what nothing else took.
 */
class BackGuard internal constructor(
    private val session: () -> GameSession?,
    /** "leaving", "reset" or "switch" while the game screen runs one of these, else null. */
    private val screenBusy: () -> String?,
) {
    /** Why a back must be refused right now, or null when it may act. */
    fun busyReason(): String? = screenBusy() ?: when {
        (session()?.busy?.value ?: 0) > 0 -> "save state operation"
        RecordControl.active?.recorder?.state?.value == RecState.Finishing -> "recording being saved"
        else -> null
    }

    /** For a menu's own dismiss: true when it may close; logs a refusal. */
    fun allowClose(what: String): Boolean {
        val r = busyReason() ?: return true
        Log.i("GA-back", "refused ($what): $r"); BackGuardProbe.refused.incrementAndGet()
        return false
    }
}

@Composable
fun rememberBackGuard(session: GameSession?, screenBusy: () -> String?, menuOpen: () -> Boolean, closeMenu: () -> Unit): BackGuard {
    val s = rememberUpdatedState(session); val b = rememberUpdatedState(screenBusy)
    val m = rememberUpdatedState(menuOpen); val close = rememberUpdatedState(closeMenu)
    val guard = remember { BackGuard({ s.value }, { b.value() }) }
    // always enabled (an enabled flag would follow the next composition, the c05 lesson); decides on the live state.
    // With no menu open the game's own handler (registered later, so asked first) opens the menu.
    BackHandler(enabled = true) {
        val reason = guard.busyReason()
        when {
            reason != null -> { Log.i("GA-back", "refused (game): $reason"); BackGuardProbe.refused.incrementAndGet() }
            m.value() -> { Log.i("GA-back", "menu open, back reached the game -> close menu"); close.value() }
            else -> Log.i("GA-back", "fallback: nothing to do")
        }
    }
    return guard
}

/** Device-test hook (read only by tests): every refused back counts, so a test can prove a back really arrived. */
object BackGuardProbe { val refused = java.util.concurrent.atomic.AtomicInteger() }

/** The reset overlay's own back (it covers the whole screen while a reset runs): refused, logged and counted. */
fun backRefusedDuringReset() { Log.i("GA-back", "refused (reset overlay): reset"); BackGuardProbe.refused.incrementAndGet() }
