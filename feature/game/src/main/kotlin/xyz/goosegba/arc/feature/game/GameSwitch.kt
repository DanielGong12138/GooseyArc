// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/**
 * X-PLAY-06 continuous game switching (E3-I, D-097). Pure Kotlin: the order of the steps that end the current session
 * before another game may start, so every rule (one switch at a time, stop at the first failure, the new game only after
 * the old session has fully ended) is checked by JVM tests. GameScreen supplies the real steps.
 *
 *  1. [SwitchSteps.releaseInput]: held keys, turbo, touch, stylus and controller state, temporary unlocks and notes end.
 *  2. [SwitchSteps.save]: the SAV and the continue point are written (strict: a failure stops the switch, the game stays
 *     paused with its play time, timers and undo copy, and the player may retry or go back to the game).
 *  3. [SwitchSteps.endPlay]: this session's play time ends.
 *  4. [SwitchSteps.release]: the core and audio are released and the core thread has ended (the single-session gate is
 *     free). A failure stops the switch for good: the only way on is back to the library.
 *  5. [SwitchPhase.INSERTING]: the insert animation plays, then the new game starts in a new screen with nothing of this one.
 */
enum class SwitchPhase { SAVING, SAVE_FAILED, RELEASING, RELEASE_FAILED, INSERTING }

/** How the strict save before a switch ended (only [OK] lets the switch go on). */
enum class SwitchSave { OK, SAV_FAILED, RESUME_FAILED, TIMEOUT, STILL_SAVING }

/** How long the switch waits for its save (the write itself is never cancelled by the wait). */
const val SWITCH_SAVE_MS = 5_000L

/** The game chosen to switch to. */
data class GameSwitchTarget(val id: String, val title: String)

interface SwitchSteps {
    fun releaseInput()
    suspend fun save(): SwitchSave
    fun endPlay()
    suspend fun release(): Boolean
}

class GameSwitcher {
    /** A switch is under way (from the first step until the screen is replaced): no second switch, exit or quick menu. */
    @Volatile var busy: Boolean = false
        private set
    @Volatile var phase: SwitchPhase? = null
        private set
    /** Why the last save stopped the switch (shown under the steps). */
    @Volatile var saveResult: SwitchSave? = null
        private set

    /** Claims the switch; false while another one is under way (rapid taps never start two). */
    fun begin(): Boolean = synchronized(this) { if (busy) false else { busy = true; true } }

    /** "继续游戏" after a failed save: the game goes on as before. Never after the core was released. */
    fun cancel(): Boolean = synchronized(this) {
        if (!busy || phase == SwitchPhase.RELEASING || phase == SwitchPhase.RELEASE_FAILED || phase == SwitchPhase.INSERTING) return false
        busy = false; phase = null; true
    }

    /**
     * Runs the steps from the start (also used for "重试" after [SwitchPhase.SAVE_FAILED]). Returns where it stopped:
     * [SwitchPhase.INSERTING] = the old session has ended and the new game may start.
     */
    suspend fun run(steps: SwitchSteps, onPhase: (SwitchPhase) -> Unit = {}): SwitchPhase {
        check(busy) { "begin() first" }
        check(phase == null || phase == SwitchPhase.SAVE_FAILED) { "already at $phase" }
        fun to(p: SwitchPhase): SwitchPhase { phase = p; onPhase(p); return p }
        steps.releaseInput()
        to(SwitchPhase.SAVING)
        saveResult = steps.save()
        if (saveResult != SwitchSave.OK) return to(SwitchPhase.SAVE_FAILED)
        steps.endPlay()
        to(SwitchPhase.RELEASING)
        if (!steps.release()) return to(SwitchPhase.RELEASE_FAILED)
        return to(SwitchPhase.INSERTING)
    }
}

/** Test probe (device tests only): makes the next switch's save or release fail, so the blocking paths are proven. */
object GameSwitchProbe {
    @Volatile @JvmField var failSave = false
    @Volatile @JvmField var failRelease = false
    /** Holds the save step this long (a slow write: previews, timeout and retry tests). */
    @Volatile @JvmField var saveDelayMs = 0L
    /** Switch saves running now / the most ever at once (must stay 1: never two writers of one game's files). */
    @JvmField val writers = java.util.concurrent.atomic.AtomicInteger(0)
    @JvmField val maxWriters = java.util.concurrent.atomic.AtomicInteger(0)
    fun reset() { failSave = false; failRelease = false; saveDelayMs = 0; maxWriters.set(0); GameRuntime.probeHoldGate(false) }
}
