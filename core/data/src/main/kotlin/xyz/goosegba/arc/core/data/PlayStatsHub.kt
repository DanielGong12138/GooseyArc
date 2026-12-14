// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.database.LibraryExtrasDao
import xyz.goosegba.arc.core.database.GameDao
import xyz.goosegba.arc.core.database.PlayDayEntity
import xyz.goosegba.arc.core.database.PlaySessionEntity
import xyz.goosegba.arc.core.playstats.PlayClock
import xyz.goosegba.arc.core.playstats.PlaySession
import xyz.goosegba.arc.core.playstats.PlayStats
import xyz.goosegba.arc.core.playstats.PlayStore
import xyz.goosegba.arc.core.playstats.PlayTracker
import xyz.goosegba.arc.core.playstats.SessionKind
import xyz.goosegba.arc.core.storage.RestoreReport
import java.time.LocalDate
import java.util.concurrent.Executors

/**
 * Play time and history (X-LIB-01/02) on top of Room, with the public copy `PlayHistory/play-history.json` (schema 1,
 * REAL sessions only) through the unified storage. Tracking runs on its own single thread, never on the core thread.
 */
object PlayStatsHub {
    const val HISTORY_JSON = "PlayHistory/play-history.json"
    const val FORMAT = "gooseyarc-play-history"
    const val SCHEMA = 1

    private var dao: LibraryExtrasDao? = null
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "GaPlayStats").apply { isDaemon = true } }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var exportJob: Job? = null

    /** Instrumented tests only: a clock the test moves itself (the tracker never reads the real clock then). */
    @Volatile var testClock: (() -> Long)? = null

    private lateinit var games: GameDao

    fun init(dao: LibraryExtrasDao, games: GameDao) {
        this.games = games
        this.dao = dao
        thread.execute { runCatching { if (PlayTracker.closeInterrupted(store, System.currentTimeMillis()) > 0) scheduleExport() } }
    }

    private fun d() = checkNotNull(dao) { "PlayStatsHub not initialised" }

    private fun PlaySessionEntity.model() = PlaySession(id, gameId, platform, coreId, runCatching { SessionKind.valueOf(kind) }.getOrDefault(SessionKind.TEST), startedAt, endedAt, activeMs, longestRunMs, open, updatedAt)
    private fun PlaySession.entity() = PlaySessionEntity(id, gameId, platform, coreId, kind.name, startedAt, endedAt, activeMs, longestRunMs, open, updatedAt)

    val store = object : PlayStore {
        override fun save(s: PlaySession) = runBlocking { d().upsertSession(s.entity()) }
        override fun addDay(gameId: String, day: String, kind: SessionKind, ms: Long) = runBlocking { d().addDay(gameId, day, kind.name, ms) }
        override fun openSessions(): List<PlaySession> = runBlocking { d().openSessions().map { it.model() } }
    }

    /**
     * A running game session. [testCore]: MockCore or another development core → DEMO; an instrumented test run → TEST;
     * only an approved core gives a REAL session that counts.
     */
    class Session internal constructor(private val t: PlayTracker) {
        private var ticker: Job? = null
        val kind get() = t.kind
        val id get() = t.id
        private val clock = PlayClock(t)
        /** The game screen: the core's running state, its first frame, foreground / background (see [PlayClock]). */
        private var marked = false
        private fun update(event: PlayClock.() -> Unit) = thread.execute {
            clock.event()
            if (!marked && clock.counting && kind == SessionKind.REAL) {
                runBlocking { games.markPlayed(t.gameId, System.currentTimeMillis()) }
                marked = true
            }
        }
        fun core(running: Boolean) = update { core(running) }
        fun firstFrame() = update { firstFrame() }
        fun foreground(on: Boolean) = update { foreground(on) }
        /** Tests: the same events, applied before returning. */
        fun clockNow(block: (xyz.goosegba.arc.core.playstats.PlayClock) -> Unit) { val f = java.util.concurrent.FutureTask { block(clock) }; thread.execute(f); f.get() }
        internal fun startTicker() { ticker = scope.launch { while (true) { delay(t.checkpointMs); thread.execute { t.tick() } } } }
        fun end() { ticker?.cancel(); thread.execute { t.end(); if (t.kind == SessionKind.REAL) scheduleExport() } }
        /** Tests: like [running], but returns only after the tracker thread has applied it. */
        fun runningNow(on: Boolean) { val f = java.util.concurrent.FutureTask { t.setRunning(on) }; thread.execute(f); f.get() }
        /** Tests: drop the session like a killed process would (no end(), no further checkpoints). */
        fun abandonForTest() { ticker?.cancel() }
        /** Tests: force a checkpoint now and wait for it. */
        fun checkpointNow() { val f = java.util.concurrent.FutureTask { t.tick() }; thread.execute(f); f.get() }
        fun activeMs(): Long { val f = java.util.concurrent.FutureTask { t.activeMs }; thread.execute(f); return f.get() }
    }

    fun begin(gameId: String, platform: String, coreId: String, testCore: Boolean): Session {
        val kind = when {
            StorageHub.testRun != null -> SessionKind.TEST
            testCore -> SessionKind.DEMO
            else -> SessionKind.REAL
        }
        return beginAs(gameId, platform, coreId, kind)
    }

    /** Tests: a session of a chosen kind with the test clock. */
    fun beginAs(gameId: String, platform: String, coreId: String, kind: SessionKind): Session {
        val mono = testClock ?: { SystemClock.elapsedRealtime() }
        val t = PlayTracker(store, gameId, platform, coreId, kind, mono, { System.currentTimeMillis() })
        thread.execute { t.begin() }
        return Session(t).also { it.startTicker() }
    }

    suspend fun sessions(): List<PlaySession> = withContext(Dispatchers.IO) { d().sessions().map { it.model() } }

    suspend fun summary(today: LocalDate = LocalDate.now()) = withContext(Dispatchers.IO) {
        PlayStats.summary(d().sessions().map { it.model() }, d().days().map { PlayStats.Day(it.gameId, it.day, runCatching { SessionKind.valueOf(it.kind) }.getOrDefault(SessionKind.TEST), it.ms) }, today)
    }

    // ---- public copy (PlayHistory/) ----

    fun scheduleExport() {
        exportJob?.cancel()
        exportJob = scope.launch { delay(800); export() }
    }

    suspend fun export() = withContext(Dispatchers.IO) {
        val sessions = d().sessions().filter { it.kind == SessionKind.REAL.name && !it.open }
        val days = d().days().filter { it.kind == SessionKind.REAL.name }
        val o = JSONObject().put("format", FORMAT).put("schema", SCHEMA)
            .put("sessions", JSONArray().apply {
                sessions.sortedBy { it.startedAt }.forEach { s ->
                    put(JSONObject().put("id", s.id).put("gameId", s.gameId).put("platform", s.platform).put("coreId", s.coreId)
                        .put("startedAt", s.startedAt).put("endedAt", s.endedAt ?: JSONObject.NULL).put("activeMs", s.activeMs).put("longestRunMs", s.longestRunMs))
                }
            })
            .put("days", JSONArray().apply { days.sortedWith(compareBy({ it.day }, { it.gameId })).forEach { put(JSONObject().put("gameId", it.gameId).put("day", it.day).put("ms", it.ms)) } })
        StorageHub.export(HISTORY_JSON, o.toString(1).toByteArray())
    }

    /**
     * Recovery: sessions merged by id, day totals take the larger value — running it twice adds nothing twice. A file of
     * another format or a newer schema is refused.
     */
    suspend fun restore(): RestoreReport = withContext(Dispatchers.IO) {
        val text = StorageHub.core.readPublicText(HISTORY_JSON) ?: return@withContext RestoreReport()
        val o = runCatching { JSONObject(text) }.getOrNull()
        if (o == null || o.optString("format") != FORMAT) return@withContext RestoreReport(rejected = listOf(HISTORY_JSON to "not a play history file"))
        if (o.optInt("schema") > SCHEMA) return@withContext RestoreReport(rejected = listOf(HISTORY_JSON to "newer schema ${o.optInt("schema")}"))
        var added = 0
        val ss = o.optJSONArray("sessions") ?: JSONArray()
        for (i in 0 until ss.length()) {
            val s = ss.getJSONObject(i)
            val id = s.optString("id").takeIf { it.isNotEmpty() } ?: continue
            if (d().session(id) != null) continue
            val active = s.optLong("activeMs").coerceAtLeast(0)
            d().upsertSession(PlaySessionEntity(id, s.getString("gameId"), s.optString("platform"), s.optString("coreId"), SessionKind.REAL.name,
                s.optLong("startedAt"), if (s.isNull("endedAt")) null else s.optLong("endedAt"), active, s.optLong("longestRunMs").coerceIn(0, active), false, System.currentTimeMillis()))
            added++
        }
        val ds = o.optJSONArray("days") ?: JSONArray()
        for (i in 0 until ds.length()) {
            val x = ds.getJSONObject(i)
            val cur = d().day(x.getString("gameId"), x.getString("day"), SessionKind.REAL.name)?.ms ?: 0
            val ms = x.optLong("ms").coerceAtLeast(0)
            if (ms > cur) d().upsertDay(PlayDayEntity(x.getString("gameId"), x.getString("day"), SessionKind.REAL.name, ms))
        }
        StorageHub.onEvents { StorageHub.core.adoptPublicText(HISTORY_JSON, text.toByteArray()) }
        if (added > 0) RestoreReport(restored = listOf("$HISTORY_JSON ($added sessions)")) else RestoreReport(identical = listOf(HISTORY_JSON))
    }

}
