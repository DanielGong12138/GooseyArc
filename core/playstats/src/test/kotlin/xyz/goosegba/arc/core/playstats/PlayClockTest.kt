// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.playstats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Deterministic play-time checks (owner, Phase 1 follow-up 2.1): the whole chain the game screen uses — [PlayClock]
 * (core state, first frame, foreground) driving [PlayTracker] — with a test clock that only moves when the test says
 * so. Every expected value is exact; no tolerance.
 */
class PlayClockTest {
    private class MemStore : PlayStore {
        val sessions = LinkedHashMap<String, PlaySession>()
        val days = HashMap<Triple<String, String, SessionKind>, Long>()
        override fun save(s: PlaySession) { sessions[s.id] = s }
        override fun addDay(gameId: String, day: String, kind: SessionKind, ms: Long) { val k = Triple(gameId, day, kind); days[k] = (days[k] ?: 0) + ms }
        override fun openSessions() = sessions.values.filter { it.open }
        fun dayList() = days.map { (k, v) -> PlayStats.Day(k.first, k.second, k.third, v) }
    }

    private var mono = 5_000_000L
    private var wall = 1_796_000_000_000L
    private val zone: ZoneId = ZoneOffset.UTC
    private val store = MemStore()
    private val today get() = LocalDate.ofInstant(java.time.Instant.ofEpochMilli(wall), zone)

    private fun session(game: String = "g1", kind: SessionKind = SessionKind.REAL): Pair<PlayTracker, PlayClock> {
        val t = PlayTracker(store, game, "GBA", "mgba", kind, { mono }, { wall }, { zone }); t.begin()
        return t to PlayClock(t)
    }

    /** Time passes with a checkpoint every second (the screen does one every 30 s; more often must not change sums). */
    private fun PlayTracker.pass(ms: Long) { var left = ms; while (left > 0) { val d = minOf(1_000L, left); mono += d; wall += d; tick(); left -= d } }

    @Test fun ownerExample_load10_run3_pause20_resume5_background30_is8s() {
        val (t, c) = session()
        t.pass(10_000)                  // loading: core not running yet
        assertEquals(0, t.activeMs)
        c.core(true); t.pass(2_000)     // core running, first frame not out yet (boot screen)
        assertEquals(0, t.activeMs)
        c.firstFrame(); t.pass(3_000)   // first frame: the clock starts
        assertEquals(3_000, t.activeMs)
        c.core(false); t.pass(20_000)   // pause menu
        assertEquals(3_000, t.activeMs)
        c.core(true); t.pass(5_000)     // resumed
        assertEquals(8_000, t.activeMs)
        c.foreground(false)             // home button: the clock stops at once…
        t.pass(400); c.core(false)      // …even though the core only pauses a moment later
        t.pass(29_600)                  // 30 s in the background in all
        assertEquals(8_000, t.activeMs)
        c.foreground(true)              // back in the foreground, but the core is still paused (pause menu shown)
        t.pass(3_000)
        t.end()
        assertEquals(8_000, t.activeMs)
        assertEquals(8_000, store.sessions.values.single().activeMs)
        assertEquals(8_000, store.days.values.sum())
        assertEquals(5_000, t.longestRunMs)
        assertEquals(8_000, PlayStats.summary(store.sessions.values.toList(), store.dayList(), today).totalMs)
    }

    @Test fun firstFrameBeforeCoreRunningState_startsOnlyWhenBothAreTrue() {
        val (t, c) = session()
        c.firstFrame(); t.pass(4_000)   // a frame reported while the state is still "loading"
        assertEquals(0, t.activeMs)
        c.core(true); t.pass(6_000)
        t.end()
        assertEquals(6_000, t.activeMs)
    }

    @Test fun backgroundWhileLoading_andReturning_countsOnlyRunningForegroundTime() {
        val (t, c) = session()
        t.pass(2_000); c.foreground(false); t.pass(10_000) // left during loading
        c.core(true); c.firstFrame(); t.pass(5_000)        // the core finished loading in the background
        assertEquals(0, t.activeMs)
        c.foreground(true); t.pass(7_000)
        t.end()
        assertEquals(7_000, t.activeMs)
    }

    @Test fun systemTimeChanges_doNotChangeTheDuration() {
        val (t, c) = session()
        c.core(true); c.firstFrame()
        mono += 4_000; wall -= 5 * 86_400_000L; t.tick()    // clock set five days back
        mono += 4_000; wall += 40 * 86_400_000L; t.tick()   // …then forty days forward
        c.core(false); t.end()
        assertEquals(8_000, t.activeMs)
        assertEquals(8_000, store.days.values.sum())
    }

    @Test fun mockCoreDemo_andTestRuns_neverEnterTheStatistics() {
        for (kind in listOf(SessionKind.DEMO, SessionKind.TEST)) {
            val (t, c) = session("g-$kind", kind); c.core(true); c.firstFrame(); t.pass(60_000); t.end()
            assertEquals(60_000, t.activeMs) // measured and kept apart…
        }
        val (r, rc) = session("g-real"); rc.core(true); rc.firstFrame(); r.pass(8_000); r.end()
        val s = PlayStats.summary(store.sessions.values.toList(), store.dayList(), today)
        assertEquals(8_000, s.totalMs)       // …but only the REAL session counts
        assertEquals(8_000, s.todayMs)
        assertEquals(listOf("g-real"), s.perGame.map { it.gameId })
        assertTrue(PlayStats.history(store.sessions.values.toList()).all { it.gameId == "g-real" })
    }

    @Test fun abnormalExit_keepsLastCheckpoint_andIsNeverCountedTwice() {
        val (t, c) = session()
        c.core(true); c.firstFrame()
        repeat(3) { mono += 30_000; wall += 30_000; t.tick() } // 90 s confirmed by checkpoints
        mono += 20_000; wall += 20_000                          // 20 s more, then the process dies (no tick, no end)
        assertTrue(store.sessions.values.single().open)
        assertEquals(1, PlayTracker.closeInterrupted(store, wall))
        assertEquals(0, PlayTracker.closeInterrupted(store, wall))  // a second start adds nothing
        val s = store.sessions.values.single()
        assertFalse(s.open)
        assertEquals(90_000, s.activeMs)
        assertEquals(90_000, store.days.values.sum())
        assertEquals(90_000, PlayStats.summary(store.sessions.values.toList(), store.dayList(), today).totalMs)
        // still one launch with play time
        assertEquals(1, PlayStats.summary(store.sessions.values.toList(), store.dayList(), today).perGame.single().launches)
    }
}
