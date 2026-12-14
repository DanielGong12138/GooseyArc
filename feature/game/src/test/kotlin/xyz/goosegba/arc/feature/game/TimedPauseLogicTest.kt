// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * E3-E timed pause and continuous-play reminder (X-PLAY-05): deterministic, a test clock only. Test plan row: 计时、剩余
 * 时间、到时暂停、继续、重计、取消 — plus play-time-only counting, the gap cap, and the TIMER reason in the pause controller.
 */
class TimedPauseLogicTest {
    private var now = 10_000_000L
    /** [ms] pass with a reading every second (as the game screen does). */
    private fun PlayTimer.pass(ms: Long, running: Boolean): List<TimerEvent> {
        val out = mutableListOf<TimerEvent>()
        var left = ms
        while (left > 0) { val d = minOf(1_000L, left); now += d; tick(now, running)?.let(out::add); left -= d }
        return out
    }

    @Test fun countsAndRemaining() {
        val t = PlayTimer()
        t.start(15, now, running = true)
        assertEquals(15 * 60_000L, t.remainingMs)
        t.pass(60_000, true)
        assertEquals(14 * 60_000L, t.remainingMs)
        assertEquals("14:00", clockText(t.remainingMs))
    }

    @Test fun onlyPlayTimeCounts() {
        val t = PlayTimer()
        t.start(15, now, running = true)
        t.pass(10_000, true)
        t.tick(now, false)                 // paused (menu, background, controller…)
        t.pass(5 * 60_000, false)
        t.tick(now, true)                  // resumed
        t.pass(5_000, true)
        assertEquals(15_000, t.playedMs)
    }

    @Test fun exactAtPauseEdges() {
        val t = PlayTimer()
        t.start(15, now, running = true)
        now += 400; t.tick(now, false)     // paused 400 ms after the last reading: those 400 ms count
        now += 30_000; t.tick(now, false)
        now += 250; t.tick(now, true)      // resumed: the paused 250 ms do not
        now += 600; t.tick(now, true)
        assertEquals(1_000, t.playedMs)
    }

    @Test fun warnOnceThenExpireOnce() {
        val t = PlayTimer()
        t.start(15, now, true)
        val ev = t.pass(15 * 60_000 + 5_000, true)
        assertEquals(listOf(TimerEvent.WARN, TimerEvent.EXPIRED), ev)
        assertTrue(t.expired); assertEquals(0, t.remainingMs)
        assertNull("nothing after the end", t.tick(now + 1_000, true))
        // no warning when switched off
        val q = PlayTimer(); q.start(15, now, true)
        var w = 0; repeat(15 * 60 + 1) { now += 1_000; if (q.tick(now, true, warnOn = false) == TimerEvent.WARN) w++ }
        assertEquals(0, w); assertTrue(q.expired)
    }

    @Test fun restartAndCancel() {
        val t = PlayTimer()
        t.start(15, now, true); t.pass(15 * 60_000, true)
        assertTrue(t.expired)
        t.restart(now, true)                       // 重计: same duration from zero
        assertFalse(t.expired); assertEquals(15 * 60_000L, t.remainingMs)
        t.pass(60_000, true); assertEquals(14 * 60_000L, t.remainingMs)
        t.cancel()                                 // 取消
        assertFalse(t.active); assertEquals(0, t.remainingMs)
        assertTrue(t.pass(20 * 60_000, true).isEmpty())
    }

    @Test fun gapsAreCappedAndBackwardsIgnored() {
        val t = PlayTimer()
        t.start(15, now, true)
        now += 3_600_000; t.tick(now, true)        // a frozen process: one reading an hour later
        assertEquals(10_000, t.playedMs)
        now -= 5_000; t.tick(now, true)            // clock went back: nothing
        assertEquals(10_000, t.playedMs)
    }

    @Test fun expiryHoldsTheGameWithTheTimerReason() {
        for (mode in ResumeMode.entries) {
            val c = PauseController(AutoPauseConfig(resume = mode))
            val t = PlayTimer(); t.start(15, now, c.running)
            val ev = t.pass(15 * 60_000, c.running)
            assertTrue(TimerEvent.EXPIRED in ev)
            c.add(PauseReason.TIMER)
            assertFalse(c.running)
            assertEquals(setOf(PauseReason.TIMER), c.blockers())
            assertEquals("the player's continue alone does not pass the timer", PauseChange.NONE, c.playerContinue())
            // "继续游戏" on the timer note: the timer ends and only the TIMER reason goes
            t.cancel()
            assertEquals(PauseChange.RESUMED, c.timerDone())
            assertTrue(c.running)
        }
    }

    @Test fun continuousReminder() {
        val r = ContinuousPlay()
        var hits = 0
        fun pass(ms: Long, running: Boolean, every: Int = 30) { var left = ms; while (left > 0) { val d = minOf(1_000L, left); now += d; if (r.tick(now, running, every)) hits++; left -= d } }
        r.tick(now, true, 30)
        pass(29 * 60_000, true); assertEquals(0, hits)
        pass(4 * 60_000, false)                    // a short pause (< 5 min) is not a break
        pass(60_000, true); assertEquals(1, hits)
        pass(20 * 60_000, true)
        pass(5 * 60_000, false)                    // a break: the count starts again
        // (the first reading of the break still closes a second of play; the first reading after it is the break)
        pass(29 * 60_000, true); assertEquals(1, hits)
        pass(61_000, true); assertEquals(2, hits)
        // off
        val off = ContinuousPlay(); off.tick(now, true, 0)
        var n = 0; repeat(200) { now += 60_000; if (off.tick(now, true, 0)) n++ }
        assertEquals(0, n)
    }

    @Test fun configOnlyStoresConfiguration() {
        val c = PlayTimerConfig(minutes = 45, remindMinutes = 60, warn = false)
        assertEquals(c, PlayTimerConfig.fromJson(c.toJson()))
        assertEquals(PlayTimerConfig(), PlayTimerConfig.fromJson("{\"minutes\":0,\"remind\":121}"))
        assertEquals(PlayTimerConfig(), PlayTimerConfig.fromJson("{\"minutes\":-5,\"remind\":-1}"))
        assertEquals(PlayTimerConfig(), PlayTimerConfig.fromJson("garbage"))
        val keys = Regex(""""(\w+)"\s*:""").findAll(c.toJson()).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("v", "minutes", "remind", "warn"), keys)
    }

    /** E3-E follow-up: custom whole minutes 1–120 for the duration and the reminder; stored like the fixed choices. */
    @Test fun customMinutes() {
        for (ok in listOf("1" to 1, "7" to 7, " 25 " to 25, "120" to 120, "045" to 45)) assertEquals(ok.first, ok.second, PlayTimerConfig.parseCustom(ok.first))
        for (bad in listOf("", " ", "0", "121", "999", "1000", "-5", "2.5", "10m", "abc", "１０")) assertNull(bad, PlayTimerConfig.parseCustom(bad))
        val c = PlayTimerConfig(minutes = 7, remindMinutes = 13, warn = true)
        assertEquals(c, PlayTimerConfig.fromJson(c.toJson()))
        assertEquals(1, PlayTimerConfig.fromJson(PlayTimerConfig(minutes = 1).toJson()).minutes)
        assertEquals(120, PlayTimerConfig.fromJson(PlayTimerConfig(remindMinutes = 120).toJson()).remindMinutes)
        // a custom reminder works like a fixed one
        val r = ContinuousPlay(); var hits = 0
        r.tick(now, true, 13)
        repeat(13 * 60) { now += 1_000; if (r.tick(now, true, 13)) hits++ }
        assertEquals(1, hits)
    }

    /** Changing the choice never resets a running timer; "再计时" uses the duration this round started with. */
    @Test fun choiceChangeKeepsTheRunningTimer() {
        var cfg = PlayTimerConfig(minutes = 7)
        val t = PlayTimer(); t.start(cfg.minutes, now, true)
        t.pass(60_000, true)
        cfg = cfg.copy(minutes = 30)                 // the page's choice changes while the timer runs
        assertEquals(6 * 60_000L, t.remainingMs)     // untouched
        assertTrue(TimerEvent.EXPIRED in t.pass(6 * 60_000, true))
        t.restart(now, false)                        // the note's "再计时 7 分钟"
        assertEquals(7 * 60_000L, t.totalMs)
        assertEquals(7 * 60_000L, t.remainingMs)
        t.start(cfg.minutes, now, false)             // the page's explicit "按 30 分钟重新计时"
        assertEquals(30 * 60_000L, t.remainingMs)
    }

    /** The timer's own continue removes only TIMER: the player's pause, background, lock and a lost pad stay. */
    @Test fun timerDoneKeepsOtherReasons() {
        for (mode in ResumeMode.entries) for (other in listOf(PauseReason.PLAYER, PauseReason.BACKGROUND, PauseReason.SCREEN_LOCK, PauseReason.GAMEPAD)) {
            val c = PauseController(AutoPauseConfig(resume = mode))
            c.add(PauseReason.TIMER)
            if (other == PauseReason.GAMEPAD) { c.padsConnected(1); c.padsConnected(0) } else c.add(other)
            assertTrue(c.has(other))
            c.timerDone()
            assertFalse("$mode $other", c.running)
            assertFalse(c.has(PauseReason.TIMER))
            assertTrue("$mode $other", c.has(other))
            // the other reason ends: the player still continues where the mode asks for it
            if (other == PauseReason.PLAYER) c.playerContinue()
            else if (other == PauseReason.GAMEPAD) c.padsConnected(1) else c.clear(other)
            if (mode == ResumeMode.MANUAL && other != PauseReason.PLAYER) { assertFalse(c.running); c.playerContinue() }
            assertTrue("$mode $other", c.running)
        }
        // nothing to do without a TIMER reason
        assertEquals(PauseChange.NONE, PauseController().timerDone())
    }

    @Test fun clockTextFormats() {
        assertEquals("0:00", clockText(0)); assertEquals("0:01", clockText(1)); assertEquals("1:00:00", clockText(3_600_000))
        assertEquals("29:59", clockText(29 * 60_000L + 59_000))
    }
}
