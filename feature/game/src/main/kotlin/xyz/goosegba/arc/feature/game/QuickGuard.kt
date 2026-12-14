// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/**
 * GooseyArc anti-mis-touch (X-PLAY-03, E3-C): which quick functions are locked, the one check every shortcut entry goes
 * through, and the separate 1000 ms hold that unlocks a locked item. Pure Kotlin (no Compose, no Android) so every rule
 * and every time boundary is checked by JVM tests with a deterministic clock.
 *
 * This is a protection of *functions*, not of saves: it never reads or changes the save vault (X-SAVE-03). Unlocking a
 * function never unlocks a save, and a quick save that passes this check still goes through every vault check.
 */

/** Stored configuration. [enabled] is the master switch; [locked] the functions it protects when on. */
data class GuardConfig(val enabled: Boolean = false, val locked: Set<QuickAction> = DEFAULT_LOCKED) {
    /** Locked by this configuration (the master switch decides; the full menu is never lockable). */
    fun isLocked(a: QuickAction): Boolean = enabled && a in locked && a in LOCKABLE

    /** Functions that are really protected now (shown as "当前锁定 N 项功能"). */
    fun lockedNow(): List<QuickAction> = if (!enabled) emptyList() else LOCKABLE.filter { it in locked }

    fun toJson(): String = "{\"v\":1,\"on\":$enabled,\"locked\":[" + LOCKABLE.filter { it in locked }.joinToString(",") { "\"${it.id}\"" } + "]}"

    companion object {
        /** Portable settings key (settings.json, E0-S sync, full backup); this game's own copy is in its prefs. */
        const val KEY = "guard.default"
        /** Per-game key in [xyz.goosegba.arc.core.gamedata.PrefsStore]; absent = follow [KEY]. */
        const val GAME_KEY = "guard"

        /** In the menu list but without effect in this version. E5-C: mute works now (game audio output). */
        private val NOT_RUNNABLE = emptySet<QuickAction>()
        /** Functions the player can lock: every quick function that exists in this version, never the full menu. */
        val LOCKABLE: List<QuickAction> = QuickAction.entries.filter { it != QuickAction.FULL_MENU && it != QuickAction.KEY_LOCK && it.ready && it !in NOT_RUNNABLE }
        /** Shown as "以后提供": not runnable in this version, so never shown as a working lock. */
        val RESERVED: List<QuickAction> get() = QuickAction.entries.filter { it != QuickAction.FULL_MENU && it != QuickAction.KEY_LOCK && (!it.ready || it in NOT_RUNNABLE) }
        /** Preselected when the player first turns the protection on (the master switch itself is off by default). */
        val DEFAULT_LOCKED = setOf(QuickAction.QUICK_LOAD, QuickAction.REWIND, QuickAction.LIBRARY, QuickAction.RESET)

        /** Never fails: anything missing or unknown falls back to the default; unknown ids are dropped. */
        fun fromJson(s: String?): GuardConfig {
            if (s.isNullOrBlank()) return GuardConfig()
            val on = Regex(""""on"\s*:\s*(true|false)""").find(s)?.groupValues?.get(1)?.toBoolean() ?: return GuardConfig()
            val list = Regex(""""locked"\s*:\s*\[([^\]]*)\]""").find(s)?.groupValues?.get(1) ?: return GuardConfig(enabled = on)
            val ids = Regex(""""([^"]*)"""").findAll(list).mapNotNull { QuickAction.of(it.groupValues[1]) }.filter { it in LOCKABLE }.toSet()
            return GuardConfig(on, ids)
        }

        /** This game's own configuration wins; otherwise the default for all games. */
        fun resolve(default: GuardConfig, game: String?): GuardConfig = if (game.isNullOrBlank()) default else fromJson(game)
    }
}

/** Where a call came from (logged; the rule is the same for every shortcut entry). */
enum class GuardSource { RING, LIST, PAD_KEY, FF_SWITCH, CONTROLLER }

/**
 * The single check (X-PLAY-03 统一执行层). Every shortcut entry calls [allows] right before running; a locked function
 * does not run, whatever the entry. [unlocked] are the functions unlocked for this game session by the 1000 ms hold: kept
 * in memory only, so leaving the game, a restart or a crash brings every lock back.
 *
 * Speed: lowering the speed back to normal is always allowed (a lock must never keep the game fast); only turning the
 * speed up is protected. [allowsSpeed] carries that rule.
 */
class QuickGuard(var config: GuardConfig = GuardConfig()) {
    private val unlocked = mutableSetOf<QuickAction>()

    fun isLocked(a: QuickAction): Boolean = config.isLocked(a) && a !in unlocked

    fun allows(a: QuickAction): Boolean = !isLocked(a)

    /** [toFast] = the call would make the game faster than normal speed. */
    fun allowsSpeed(toFast: Boolean): Boolean = !toFast || allows(QuickAction.SPEED)

    /** Unlocks [a] for this session. Changes the protection only; never runs anything. */
    fun unlock(a: QuickAction) { if (config.isLocked(a)) unlocked += a }

    fun unlockedNow(): Set<QuickAction> = unlocked.toSet()

    /** A new session (or a new game in the same screen) starts with every lock in place. */
    fun resetSession() { unlocked.clear() }
}

/**
 * The separate unlock hold (X-PLAY-03): a *new* press on a locked item that stays on that item for [HOLD_MS]. It has its
 * own clock, independent of the 200 ms menu-key rule ([MenuKeyPress]): it can only begin with a fresh press after the
 * menu is open, so the time the menu key was held never counts. It never runs a function — not when it completes, not
 * when the finger lifts. Leaving the item, a system cancel or a release before [HOLD_MS] unlocks nothing.
 * Times are monotonic milliseconds of the input events (MotionEvent / KeyEvent uptime), never wall time.
 */
class UnlockHold {
    enum class Result { NONE, UNLOCKED, CANCELLED }

    var target = -1; private set
    private var downAt = -1L
    private var done = false
    val active get() = downAt >= 0 && !done

    /** A fresh press on item [index]. [locked] false = not an unlock press at all. */
    fun down(t: Long, index: Int, locked: Boolean) {
        if (!locked) { clear(); return }
        target = index; downAt = t; done = false
    }

    /** The finger is now over [index] (−1 = no item): leaving the item ends the hold without unlocking. */
    fun move(index: Int): Result = if (active && index != target) { clear(); Result.CANCELLED } else Result.NONE

    /** Any later moment (timer or event): unlocks once when the hold reached [HOLD_MS]. */
    fun tick(t: Long): Result = if (active && t - downAt >= HOLD_MS) { done = true; Result.UNLOCKED } else Result.NONE

    /** The [HOLD_MS] timer of this press ran out (the caller's clock measured it): unlocks once. */
    fun timerFired(): Result = if (active) { done = true; Result.UNLOCKED } else Result.NONE

    /** Lift: a late timer still counts as a full hold; nothing ever runs on this release. */
    fun up(t: Long): Result {
        val r = if (active && t - downAt >= HOLD_MS) Result.UNLOCKED else Result.NONE
        clear(); return r
    }

    /** Taken away by the system or the menu closed: nothing unlocks, nothing runs. */
    fun cancel(): Result { val was = active; clear(); return if (was) Result.CANCELLED else Result.NONE }

    /** 0…1 for drawing the hold ring. */
    fun progress(t: Long): Float = if (!active) 0f else ((t - downAt).toFloat() / HOLD_MS).coerceIn(0f, 1f)

    private fun clear() { target = -1; downAt = -1L; done = false }

    /** Owner instruction 2026-12-03 (E3-C): 1000 ms, separate from the 200 ms quick-menu rule. */
    companion object { const val HOLD_MS = 1000L }
}
