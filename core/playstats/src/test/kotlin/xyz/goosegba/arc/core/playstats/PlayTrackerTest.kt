// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.playstats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** X-LIB-01 / X-LIB-02 rules with a test clock (owner test list items 1–5). */
class PlayTrackerTest {
    private class MemStore : PlayStore {
        val sessions = LinkedHashMap<String, PlaySession>()
        val days = HashMap<Triple<String, String, SessionKind>, Long>()
        var saves = 0
        override fun save(s: PlaySession) { sessions[s.id] = s; saves++ }
        override fun addDay(gameId: String, day: String, kind: SessionKind, ms: Long) { val k = Triple(gameId, day, kind); days[k] = (days[k] ?: 0) + ms }
        override fun openSessions() = sessions.values.filter { it.open }
        fun dayList() = days.map { (k, v) -> PlayStats.Day(k.first, k.second, k.third, v) }
    }

    private var mono = 1_000_000L
    private var wall = 1_796_000_000_000L // 2026-12 (UTC)
    private val zone: ZoneId = ZoneOffset.UTC
    private val store = MemStore()

    private fun tracker(game: String = "g1", kind: SessionKind = SessionKind.REAL) =
        PlayTracker(store, game, "GBA", "mgba", kind, { mono }, { wall }, { zone }).also { it.begin() }

    private fun advance(ms: Long) { mono += ms; wall += ms }

    /** Runs for [ms] the way the game screen does: a checkpoint every 30 s. */
    private fun PlayTracker.play(ms: Long) { setRunning(true); var left = ms; while (left > 0) { val d = minOf(30_000L, left); advance(d); tick(); left -= d } }

    @Test fun t1_onlyRunningTimeIsCounted() {
        val t = tracker()
        advance(5_000)                 // loading: not running
        t.setRunning(true); advance(60_000); t.tick(); advance(30_000)
        t.setRunning(false)            // pause menu
        advance(120_000)               // paused for two minutes
        t.setRunning(true); advance(15_000); t.end()
        assertEquals(105_000, t.activeMs)
        assertEquals(90_000, t.longestRunMs)
        assertEquals(105_000, store.sessions.values.single().activeMs)
        assertFalse(store.sessions.values.single().open)
    }

    @Test fun t2_backgroundEditorAndToolsStopTheClock() {
        val t = tracker()
        t.setRunning(true); advance(10_000)
        t.setRunning(false); advance(600_000)   // app in the background for 10 minutes
        t.setRunning(true); advance(10_000)
        t.setRunning(false); advance(300_000)   // layout editor / dex / pause-type tools
        t.setRunning(true); advance(10_000); t.end()
        assertEquals(30_000, t.activeMs)
    }

    @Test fun t3_mockCoreAndTestSessionsAreNeverCounted() {
        val real = tracker("g1"); real.setRunning(true); advance(60_000); real.end()
        val demo = tracker("g2", SessionKind.DEMO); demo.setRunning(true); advance(600_000); demo.end()
        val test = tracker("g3", SessionKind.TEST); test.setRunning(true); advance(600_000); test.end()
        val s = PlayStats.summary(store.sessions.values.toList(), store.dayList(), LocalDate.ofInstant(java.time.Instant.ofEpochMilli(wall), zone))
        assertEquals(60_000, s.totalMs)
        assertEquals(listOf("g1"), s.perGame.map { it.gameId })
        assertEquals(60_000, s.todayMs)
        assertTrue(PlayStats.history(store.sessions.values.toList()).all { it.gameId == "g1" })
    }

    @Test fun t4_changingTheSystemTimeChangesNoDuration() {
        val t = tracker()
        t.setRunning(true)
        mono += 20_000; wall -= 3 * 86_400_000L  // the player sets the clock three days back
        t.tick()
        mono += 20_000; wall += 30 * 86_400_000L // …and a month forward
        t.end()
        assertEquals(40_000, t.activeMs)
        assertEquals(40_000, store.days.values.sum())
        // a monotonic clock never runs backwards, but if a reading did, nothing negative is added
        val u = tracker("g2"); u.setRunning(true); mono -= 50_000; u.end()
        assertEquals(0, u.activeMs)
    }

    @Test fun t4b_frozenProcessGapIsCapped() {
        val t = tracker()
        t.setRunning(true); advance(30_000); t.tick()
        mono += 3_600_000 // process frozen for an hour while marked running
        t.tick(); t.end()
        assertEquals(90_000, t.activeMs)
    }

    @Test fun t5_killedProcessKeepsOnlyCheckpointedTime() {
        val t = tracker()
        t.setRunning(true)
        repeat(4) { advance(30_000); t.tick() } // 2 minutes confirmed
        advance(25_000)                           // played 25 s more, then the process was killed (no end())
        val stored = store.sessions.values.single()
        assertTrue(stored.open)
        assertEquals(120_000, stored.activeMs)
        assertEquals(1, PlayTracker.closeInterrupted(store, wall))
        val closed = store.sessions.values.single()
        assertFalse(closed.open)
        assertEquals(120_000, closed.activeMs)
        assertEquals(0, PlayTracker.closeInterrupted(store, wall)) // repeated start: nothing counted twice
        assertEquals(120_000, store.days.values.sum())
    }

    @Test fun launchesWeeksMonthsPlatformsAndMostPlayed() {
        val today = LocalDate.of(2026, 12, 2) // a Wednesday
        fun at(day: LocalDate) { wall = day.atStartOfDay(zone).toInstant().toEpochMilli() + 3_600_000 }
        at(today.minusDays(40)); tracker("old").apply { play(1_000_000); end() }
        at(today.minusDays(2)); tracker("g1").apply { play(200_000); end() } // Monday, this week
        at(today); tracker("g1").apply { play(100_000); end() }
        tracker("g2").apply { begin() } // launched, never ran: not a launch with play time
        val nds = PlayTracker(store, "n1", "NDS", "melonds", SessionKind.REAL, { mono }, { wall }, { zone }).apply { begin(); play(50_000); end() }
        val s = PlayStats.summary(store.sessions.values.toList(), store.dayList(), today)
        assertEquals(1_350_000, s.totalMs)
        assertEquals(150_000, s.todayMs)
        assertEquals(350_000, s.weekMs)
        assertEquals(150_000, s.monthMs) // Monday 30 Nov is this week but last month
        assertEquals(mapOf("GBA" to 1_300_000L, "NDS" to 50_000L), s.byPlatform)
        val g1 = s.perGame.single { it.gameId == "g1" }
        assertEquals(2, g1.launches); assertEquals(300_000, g1.totalMs); assertEquals(200_000, g1.longestSessionMs); assertEquals(100_000, g1.lastSessionMs)
        assertEquals(0, s.perGame.single { it.gameId == "g2" }.launches)
        assertEquals(listOf("old", "g1", "n1"), s.mostPlayed.map { it.gameId })
        assertEquals(50_000, nds.activeMs)
    }
}
