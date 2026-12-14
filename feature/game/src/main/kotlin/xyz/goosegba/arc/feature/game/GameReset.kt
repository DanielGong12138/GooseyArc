// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/*
 * Reset Game (重置, D-103; safety supplement D-104): restart the current game from power-on without leaving it, through
 * the core's own reset (ga_core_api.reset, ABI v1 unchanged). Saves, save states, the vault, backups, notes, layouts,
 * backgrounds, cheats, controller mapping, settings and play statistics are never deleted or rewritten.
 * Order (GameSession.resetGame):
 *   1. the screen holds the game (page "ui"): input released, key locks, turbo, touch, stylus and controller state cleared;
 *   2. the core is asked whether it has a reset at all — if not, nothing has changed and the game goes on (UNSUPPORTED);
 *   3. the in-game SAV is written to disk and checked — if that fails nothing is reset (SAV_FAILED);
 *   4. the core resets, the stored SAV is put back into it, the rewind buffer is emptied and one frame of the fresh start
 *      is drawn (the old picture is never shown as the new one);
 *   5. only then: the undo-load copy of this session ends and the continue point is replaced by the fresh start (written
 *      over the old one; if that write fails the old one is removed, so it can never be read as the state after a reset);
 *   6. the screen lets go of the game: it runs again only when nothing else holds it (pause reasons stay as they were).
 * Failures are kept apart:
 *   - not done (UNSUPPORTED, SAV_FAILED): nothing changed;
 *   - FAILED: the core refused before changing anything — its state is still valid; continue / retry / safe exit;
 *   - UNKNOWN: the reset started but did not finish cleanly (an error after the core reset, the SAV not taken back, the
 *     core thread gone) — the session stops writing anything (SAV, continue point, save states) and only offers a safe
 *     exit; the old continue point, the SAV on disk, save states and backups stay as they were before the reset.
 */

/** Result of one reset. */
enum class ResetOutcome {
    OK,
    /** The SAV could not be written before the reset: nothing was reset. */
    SAV_FAILED,
    /** The core has no reset of its own: refused before anything changed. */
    UNSUPPORTED,
    /** The core refused the reset before changing anything: the game is as it was. */
    FAILED,
    /** The reset started but its result cannot be confirmed: nothing more is written, only a safe exit is offered. */
    UNKNOWN,
}

/** What the screen shows while a reset runs or after it went wrong. */
enum class ResetPhase { RUNNING, SAV_FAILED, FAILED, UNKNOWN, SYNC_RISK }

/** One reset at a time: rapid taps, two entries at once or a retry during a reset never start a second one. */
class ResetGate {
    private val busy = AtomicBoolean(false)
    fun begin(): Boolean = busy.compareAndSet(false, true)
    fun end() { busy.set(false) }
    val running: Boolean get() = busy.get()
}

/** Device-test hooks (never set by the app). */
object GameResetProbe {
    @Volatile var failSav = false
    @Volatile var failCore = false
    @Volatile var delayMs = 0L
    /** Behave as a core without reset (the supportsReset check). */
    @Volatile var noReset = false
    /** Fail right after the core reset ran (the SAV is not taken back): the state cannot be confirmed. */
    @Volatile var failAfterReset = false
    /** Report the old public continue point as not yet replaced (sync pending / failed / no grant). */
    @Volatile var syncRisk = false
    /** Resets really sent to the core (counts every one; tests check that rapid taps make only one). */
    val coreResets = AtomicInteger(0)
    /** Resets running at the same time (never above 1). */
    val running = AtomicInteger(0)
    val maxRunning = AtomicInteger(0)
    fun clear() { failSav = false; failCore = false; delayMs = 0; noReset = false; failAfterReset = false; syncRisk = false; coreResets.set(0); running.set(0); maxRunning.set(0) }
}
