// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.playstats

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Only REAL sessions are counted anywhere (X-LIB-01): DEMO = MockCore / test core, TEST = automated tests. */
enum class SessionKind { REAL, DEMO, TEST }

data class PlaySession(
    val id: String,
    val gameId: String,
    val platform: String,
    val coreId: String,
    val kind: SessionKind,
    val startedAt: Long,
    val endedAt: Long?,
    val activeMs: Long,
    val longestRunMs: Long,
    val open: Boolean,
    val updatedAt: Long,
)

/** Persistence used by the tracker (Room in the app, a map in JVM tests). Calls come from one background thread. */
interface PlayStore {
    fun save(s: PlaySession)
    fun addDay(gameId: String, day: String, kind: SessionKind, ms: Long)
    fun openSessions(): List<PlaySession>
}

/**
 * Times one game session by the MONOTONIC clock (X-LIB-01): only while the core really runs ([setRunning] true) —
 * pause, background, the layout editor, menus, tool sheets and loading all stop the clock. Wall-clock time is used
 * only to label the session start and the calendar day, so changing the system time cannot add or remove play time.
 *
 * Every [tick] (the caller calls it about every [checkpointMs]) the confirmed time is written, so a killed process
 * keeps everything up to the last checkpoint and never more. A gap between two readings longer than [maxGapMs]
 * (a frozen process, a suspended device) counts as [maxGapMs] at most; a negative gap counts as nothing.
 */
class PlayTracker(
    private val store: PlayStore,
    val gameId: String,
    private val platform: String,
    private val coreId: String,
    val kind: SessionKind,
    private val mono: () -> Long,
    private val wall: () -> Long,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    val checkpointMs: Long = 30_000,
    private val maxGapMs: Long = 60_000,
    val id: String = UUID.randomUUID().toString(),
) {
    private var session = PlaySession(id, gameId, platform, coreId, kind, wall(), null, 0, 0, true, wall())
    private var segStart: Long? = null
    private var runMs = 0L
    private var closed = false
    private var dirty = false

    val activeMs: Long get() = session.activeMs
    val longestRunMs: Long get() = session.longestRunMs
    val isRunning: Boolean get() = segStart != null

    /** Starts the session record (kept even if the game never runs: launches with no play time are not counted). */
    @Synchronized fun begin() { store.save(session) }

    @Synchronized fun setRunning(running: Boolean) {
        if (closed) return
        if (running && segStart == null) { segStart = mono(); runMs = 0 }
        else if (!running && segStart != null) { accumulate(); segStart = null; flush() }
    }

    /** Checkpoint: adds the running segment so far and writes it. */
    @Synchronized fun tick() {
        if (closed) return
        if (segStart != null) accumulate()
        flush()
    }

    @Synchronized fun end() {
        if (closed) return
        if (segStart != null) accumulate()
        segStart = null
        closed = true
        session = session.copy(endedAt = wall(), open = false, updatedAt = wall())
        store.save(session)
    }

    private fun accumulate() {
        val now = mono()
        val start = segStart ?: return
        var d = now - start
        if (d < 0) d = 0
        if (d > maxGapMs) d = maxGapMs
        segStart = now
        if (d == 0L) return
        runMs += d
        session = session.copy(activeMs = session.activeMs + d, longestRunMs = maxOf(session.longestRunMs, runMs), updatedAt = wall())
        store.addDay(gameId, dayOf(wall(), zone()), kind, d)
        dirty = true
    }

    private fun flush() { if (dirty) { store.save(session); dirty = false } }

    companion object {
        fun dayOf(wall: Long, zone: ZoneId): String = Instant.ofEpochMilli(wall).atZone(zone).toLocalDate().toString()

        /**
         * Start of the app: sessions still open were cut off (process killed). They are closed with what their last
         * checkpoint confirmed — nothing is added for the time after it.
         */
        fun closeInterrupted(store: PlayStore, wall: Long): Int {
            val open = store.openSessions()
            for (s in open) store.save(s.copy(open = false, endedAt = s.endedAt ?: s.updatedAt, updatedAt = wall))
            return open.size
        }
    }
}

data class GameTotals(
    val gameId: String,
    val platform: String,
    val totalMs: Long,
    val launches: Int,
    val lastPlayedAt: Long?,
    val lastSessionMs: Long,
    val longestSessionMs: Long,
    val longestRunMs: Long,
)

data class StatsSummary(
    val totalMs: Long,
    val todayMs: Long,
    val weekMs: Long,
    val monthMs: Long,
    val byPlatform: Map<String, Long>,
    val perGame: List<GameTotals>,
) {
    val mostPlayed: List<GameTotals> get() = perGame.filter { it.totalMs > 0 }.sortedByDescending { it.totalMs }
}

/** The numbers shown to the player — REAL sessions only (MockCore demos and test sessions are never counted). */
object PlayStats {
    data class Day(val gameId: String, val day: String, val kind: SessionKind, val ms: Long)

    fun summary(sessions: List<PlaySession>, days: List<Day>, today: LocalDate): StatsSummary {
        val real = sessions.filter { it.kind == SessionKind.REAL }
        val perGame = real.groupBy { it.gameId }.map { (id, list) ->
            val played = list.filter { it.activeMs > 0 }
            val last = played.maxByOrNull { it.startedAt }
            GameTotals(
                id, list.first().platform, list.sumOf { it.activeMs }, played.size, last?.startedAt, last?.activeMs ?: 0,
                list.maxOfOrNull { it.activeMs } ?: 0, list.maxOfOrNull { it.longestRunMs } ?: 0,
            )
        }
        val realDays = days.filter { it.kind == SessionKind.REAL }
        fun sumSince(from: LocalDate) = realDays.filter { runCatching { !LocalDate.parse(it.day).isBefore(from) && !LocalDate.parse(it.day).isAfter(today) }.getOrDefault(false) }.sumOf { it.ms }
        val weekStart = today.minusDays((today.dayOfWeek.value - 1).toLong())
        return StatsSummary(
            totalMs = perGame.sumOf { it.totalMs },
            todayMs = sumSince(today),
            weekMs = sumSince(weekStart),
            monthMs = sumSince(today.withDayOfMonth(1)),
            byPlatform = perGame.groupBy { it.platform }.mapValues { (_, v) -> v.sumOf { it.totalMs } },
            perGame = perGame,
        )
    }

    /** Session history (time line), newest first, REAL sessions with play time only. */
    fun history(sessions: List<PlaySession>, gameId: String? = null): List<PlaySession> =
        sessions.filter { it.kind == SessionKind.REAL && it.activeMs > 0 && (gameId == null || it.gameId == gameId) }.sortedByDescending { it.startedAt }
}
