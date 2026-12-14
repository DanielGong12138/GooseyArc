// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/**
 * GooseyArc timed pause and continuous-play reminder (X-PLAY-05, E3-E). Pure Kotlin, monotonic milliseconds passed in by
 * the caller, so every boundary is checked by JVM tests with a test clock.
 *
 * Both count PLAY time only — the same rule as the play-time clock (X-LIB-01): the time the game really runs. Loading,
 * menus, pages, the background, a lost controller or any other pause never count. Local only: no alarm, no notification,
 * no background work; when the game is not open nothing runs.
 */

/** Stored settings (portable settings: settings.json, E0-S sync, full backup). Never a running timer. */
data class PlayTimerConfig(
    /** The duration offered for "开始计时" (minutes): one of [DURATIONS] or a custom whole number in [CUSTOM]. */
    val minutes: Int = 30,
    /** Continuous-play reminder interval in minutes; 0 = off (default); one of [REMINDERS] or a custom value in [CUSTOM]. */
    val remindMinutes: Int = 0,
    /** A short in-game note one minute before the timer ends. */
    val warn: Boolean = true,
) {
    fun toJson(): String = "{\"v\":1,\"minutes\":$minutes,\"remind\":$remindMinutes,\"warn\":$warn}"

    companion object {
        const val KEY = "playtimer.default"
        val DURATIONS = listOf(15, 30, 45, 60, 90, 120)
        val REMINDERS = listOf(0, 30, 45, 60, 90, 120)
        /** Custom durations and reminder intervals: whole minutes, 1 to 120. */
        val CUSTOM = 1..120
        /** A pause or a time away at least this long is a break: the continuous-play count starts again. */
        const val BREAK_MS = 5 * 60_000L

        /** A typed custom value: whole minutes in [CUSTOM], else null (the page shows the hint and keeps the old value). */
        fun parseCustom(text: String): Int? {
            val t = text.trim()
            if (t.isEmpty() || t.length > 3 || !t.all { it in '0'..'9' }) return null
            return t.toInt().takeIf { it in CUSTOM }
        }

        fun fromJson(s: String?): PlayTimerConfig {
            if (s.isNullOrBlank()) return PlayTimerConfig()
            fun i(k: String) = Regex(""""$k"\s*:\s*(-?\d+)""").find(s)?.groupValues?.get(1)?.toIntOrNull()
            val warn = Regex(""""warn"\s*:\s*(true|false)""").find(s)?.groupValues?.get(1)?.toBoolean() ?: true
            return PlayTimerConfig(
                i("minutes")?.takeIf { it in CUSTOM } ?: 30,
                i("remind")?.takeIf { it == 0 || it in CUSTOM } ?: 0,
                warn,
            )
        }
    }
}

enum class TimerEvent { WARN, EXPIRED }

/**
 * The timed pause of one game session: counts play time from [start] until the set duration is used up, then reports
 * [TimerEvent.EXPIRED] once (the game screen holds the game with the TIMER reason). [WARN] comes once, one minute before
 * (only for durations longer than that). Gaps between two readings are capped at [maxGapMs] (a frozen process or a
 * suspended device never adds a chunk of play time); a reading going backwards counts as nothing.
 */
class PlayTimer(private val maxGapMs: Long = 10_000) {
    var totalMs = 0L; private set
    var playedMs = 0L; private set
    var active = false; private set
    var expired = false; private set
    private var warned = false
    private var last: Long? = null
    private var lastRunning = false

    val remainingMs: Long get() = if (!active) 0 else (totalMs - playedMs).coerceAtLeast(0)

    /** Start (or start again) with [minutes]; [now] and [running] are the current reading. */
    fun start(minutes: Int, now: Long, running: Boolean) = startMs(minutes * 60_000L, now, running)

    fun startMs(ms: Long, now: Long, running: Boolean) {
        totalMs = ms; playedMs = 0; active = true; expired = false; warned = false
        last = now; lastRunning = running
    }

    /** "重计": the same duration from zero. */
    fun restart(now: Long, running: Boolean) { if (totalMs > 0) startMs(totalMs, now, running) }

    /** "取消" or "继续（结束计时）": no timer any more. */
    fun cancel() { active = false; expired = false; warned = false; playedMs = 0; totalMs = 0; last = null }

    /**
     * A reading: the time since the last one counts if the game was running then. [running] is the state from now on.
     * Called every second and at every pause / resume, so the count is exact at the edges.
     */
    fun tick(now: Long, running: Boolean, warnOn: Boolean = true): TimerEvent? {
        val prev = last
        last = now
        val wasRunning = lastRunning
        lastRunning = running
        if (!active || expired || prev == null) return null
        if (wasRunning) playedMs += (now - prev).coerceIn(0, maxGapMs)
        return when {
            playedMs >= totalMs -> { expired = true; playedMs = totalMs; TimerEvent.EXPIRED }
            warnOn && !warned && totalMs > 60_000 && totalMs - playedMs <= 60_000 -> { warned = true; TimerEvent.WARN }
            else -> null
        }
    }
}

/**
 * Continuous-play reminder: after [intervalMin] minutes of play without a break, one reminder, then the count starts
 * again. A pause (any reason) or time away of at least [PlayTimerConfig.BREAK_MS] is a break and starts the count over.
 * Only a note — it never holds the game.
 */
class ContinuousPlay(private val maxGapMs: Long = 10_000) {
    var playedMs = 0L; private set
    private var idleMs = 0L
    private var last: Long? = null
    private var lastRunning = false

    fun tick(now: Long, running: Boolean, intervalMin: Int): Boolean {
        val prev = last
        last = now
        val wasRunning = lastRunning
        lastRunning = running
        if (prev == null) return false
        val d = now - prev
        if (d < 0) return false
        if (wasRunning) { playedMs += d.coerceAtMost(maxGapMs); idleMs = 0 }
        else { idleMs += d; if (idleMs >= PlayTimerConfig.BREAK_MS) playedMs = 0 }
        if (intervalMin <= 0) return false
        if (playedMs >= intervalMin * 60_000L) { playedMs = 0; return true }
        return false
    }
}

/** "12:34" for a remaining time (rounded up to whole seconds, so it reaches 0:00 exactly at the end). */
fun clockText(ms: Long): String {
    val s = (ms + 999) / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
