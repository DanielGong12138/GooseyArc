// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/**
 * GooseyArc auto pause (X-PLAY-04, E3-D): why the game is held, and when it may run again. Pure Kotlin (no Compose, no
 * Android) so every rule is checked by JVM tests; the game screen only reports events and applies [PauseController.running].
 *
 * Not a single boolean: every reason is kept on its own and several can hold at once (for example in the background with
 * the controller gone). The game runs only when no reason is left — and, in the manual mode, only after the player said
 * "继续" for an interruption that stopped a running game.
 */
enum class PauseReason(val id: String, val interrupt: Boolean, val terminal: Boolean = false) {
    /** The player paused (quick menu "暂停"); only the player continues it, never an automatic resume. */
    PLAYER("player", false),
    /** The app left the foreground (home, recents, another app on top, the call screen). Always on (lifecycle). */
    BACKGROUND("background", true),
    /** The screen went off / the lock screen is up; cleared when the device is unlocked. Always on (lifecycle). */
    SCREEN_LOCK("screen_lock", true),
    /** Another app took the audio focus (calls, alarms, navigation, music): configurable. No phone permission is used. */
    AUDIO_FOCUS("audio_focus", true),
    /** A physical controller that was connected during this game is gone and none is left: configurable. */
    GAMEPAD("gamepad", true),
    /** A page over the game: menus, quick menu, tool pages (dex, notes), settings, the layout editor. Always on. */
    PAGE("page", false),
    /** E3-E timed pause (reserved, not raised in E3-D). */
    TIMER("timer", true),
    /** The session is closing: nothing resumes any more. */
    EXIT("exit", false, terminal = true),
    /** The core failed: nothing resumes. */
    CORE_ERROR("core_error", false, terminal = true),
    ;

    companion object {
        /** Reasons the settings can switch off; every other reason is forced (lifecycle, resources, safety). */
        val CONFIGURABLE = listOf(AUDIO_FOCUS, GAMEPAD)
        /** Shown in the settings as "始终暂停" (cannot be turned off). */
        val FORCED = listOf(BACKGROUND, SCREEN_LOCK, PAGE)
    }
}

/** After an interruption: wait for the player's "继续" (default) or run again by itself once every reason is gone. */
enum class ResumeMode(val id: String) { MANUAL("manual"), AUTO("auto") }

/**
 * Stored auto-pause settings (one value for all games; portable settings: settings.json, E0-S sync, full backup).
 * Only configuration is stored — never a reason or a waiting state of a session.
 */
data class AutoPauseConfig(
    val audioFocus: Boolean = true,
    val gamepad: Boolean = true,
    val resume: ResumeMode = ResumeMode.MANUAL,
    /** Show a short in-app note when the game was paused or continued by itself (no system notification). */
    val hints: Boolean = true,
) {
    fun allows(r: PauseReason): Boolean = when (r) {
        PauseReason.AUDIO_FOCUS -> audioFocus
        PauseReason.GAMEPAD -> gamepad
        else -> true
    }

    fun toJson(): String = "{\"v\":1,\"audioFocus\":$audioFocus,\"gamepad\":$gamepad,\"resume\":\"${resume.id}\",\"hints\":$hints}"

    companion object {
        const val KEY = "autopause.default"

        /** Never fails: anything missing or unknown keeps its default; session states are never read from here. */
        fun fromJson(s: String?): AutoPauseConfig {
            if (s.isNullOrBlank()) return AutoPauseConfig()
            fun b(k: String, d: Boolean) = Regex(""""$k"\s*:\s*(true|false)""").find(s)?.groupValues?.get(1)?.toBoolean() ?: d
            val mode = Regex(""""resume"\s*:\s*"([^"]*)"""").find(s)?.groupValues?.get(1)
            return AutoPauseConfig(b("audioFocus", true), b("gamepad", true), ResumeMode.entries.firstOrNull { it.id == mode } ?: ResumeMode.MANUAL, b("hints", true))
        }
    }
}

/** What one event did to the game: NONE = nothing changed (a repeated event); PAUSED / RESUMED = the run state flipped. */
enum class PauseChange { NONE, UPDATED, PAUSED, RESUMED }

/**
 * The single place that decides whether the game runs (E3-D unified pause-reason management). Every event is idempotent:
 * a repeated event changes nothing and returns [PauseChange.NONE], so the game screen never saves twice for it.
 *
 *  - [add] / [clear]: system reasons. A reason the settings switched off is ignored (and dropped when switched off).
 *  - [openPage] / [closePage]: pages over the game, each by its own key; closing one never clears another reason, and
 *    the run state before the page comes back by itself (the page was the player's own action).
 *  - Manual mode: every interruption leaves [awaitingContinue] set — also one that came while a page was open — so when
 *    every reason is gone the game still waits for [playerContinue] (the paused note's tap, or the full menu's
 *    "继续游戏", which is the same explicit choice). Auto mode never waits.
 *  - [playerPause] holds until [playerContinue]; it is never resumed automatically.
 *  - [playerContinue] does nothing while a blocking reason is left (e.g. the controller is still missing).
 *  - EXIT and CORE_ERROR are final.
 */
class PauseController(config: AutoPauseConfig = AutoPauseConfig()) {
    private val reasons = linkedSetOf<PauseReason>()
    private val pages = linkedSetOf<String>()
    private var padSeen = false

    var awaitingContinue = false; private set
    /** The interruption that stopped the running game last (for the "已自动暂停 · …" note). */
    var cause: PauseReason? = null; private set

    var config: AutoPauseConfig = config
        set(v) {
            field = v
            for (r in PauseReason.CONFIGURABLE) if (!v.allows(r)) reasons.remove(r)
            if (v.resume == ResumeMode.AUTO) awaitingContinue = false
        }

    val ended: Boolean get() = PauseReason.EXIT in reasons || PauseReason.CORE_ERROR in reasons
    val running: Boolean get() = !ended && reasons.isEmpty() && pages.isEmpty() && !awaitingContinue

    /** Every reason holding now (PAGE when any page is open). */
    fun active(): Set<PauseReason> = reasons + (if (pages.isEmpty()) emptySet() else setOf(PauseReason.PAGE))

    /** Reasons the player cannot continue past (everything but the player's own pause and open pages). */
    fun blockers(): Set<PauseReason> = reasons - PauseReason.PLAYER

    /** The game is held by something other than a page (the pad is then disabled and the paused note shown). */
    val heldBeyondPages: Boolean get() = ended || reasons.isNotEmpty() || awaitingContinue

    fun pages(): Set<String> = pages.toSet()

    private inline fun change(block: () -> Unit): PauseChange {
        val wasRunning = running
        val before = Snapshot(reasons.toSet(), pages.toSet(), awaitingContinue)
        block()
        val now = running
        return when {
            wasRunning && !now -> PauseChange.PAUSED
            !wasRunning && now -> PauseChange.RESUMED
            before != Snapshot(reasons.toSet(), pages.toSet(), awaitingContinue) -> PauseChange.UPDATED
            else -> PauseChange.NONE
        }
    }

    private data class Snapshot(val r: Set<PauseReason>, val p: Set<String>, val w: Boolean)

    fun add(r: PauseReason): PauseChange {
        require(r != PauseReason.PAGE) { "pages use openPage" }
        if (ended || !config.allows(r) || r in reasons) return PauseChange.NONE
        return change {
            if (r.interrupt) {
                if (config.resume == ResumeMode.MANUAL) awaitingContinue = true
                cause = r // the latest interruption
            }
            reasons += r
        }
    }

    fun clear(r: PauseReason): PauseChange {
        if (r.terminal || ended || r !in reasons) return PauseChange.NONE
        return change { reasons -= r }
    }

    fun has(r: PauseReason): Boolean = r in active()

    fun openPage(key: String): PauseChange = if (ended || key in pages) PauseChange.NONE else change { pages += key }
    fun closePage(key: String): PauseChange = if (key !in pages) PauseChange.NONE else change { pages -= key }

    fun playerPause(): PauseChange = add(PauseReason.PLAYER)

    /**
     * The player's "继续": clears their own pause and the manual wait, but only when no system reason still holds (an
     * open page does not block it: the page itself keeps holding until it closes, e.g. the menu's "继续游戏").
     */
    fun playerContinue(): PauseChange {
        if (ended || blockers().isNotEmpty()) return PauseChange.NONE
        return change { reasons -= PauseReason.PLAYER; awaitingContinue = false }
    }

    /**
     * The timed pause's own "继续 / 再计时" (E3-E): removes only the TIMER reason. The manual wait ends only when nothing
     * else holds — the player's own pause, the background, a lost controller and any other reason stay as they are.
     */
    fun timerDone(): PauseChange {
        if (ended || PauseReason.TIMER !in reasons) return PauseChange.NONE
        return change { reasons -= PauseReason.TIMER; if (reasons.isEmpty()) awaitingContinue = false }
    }

    /** Physical controllers connected now. Losing the last one after one was connected holds the game; any new one clears it. */
    fun padsConnected(count: Int): PauseChange = when {
        count > 0 -> { padSeen = true; clear(PauseReason.GAMEPAD) }
        padSeen -> add(PauseReason.GAMEPAD)
        else -> PauseChange.NONE
    }
}
