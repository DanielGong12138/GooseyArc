// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.playstats.PlayClock
import xyz.goosegba.arc.core.playstats.PlaySession
import xyz.goosegba.arc.core.playstats.PlayStore
import xyz.goosegba.arc.core.playstats.PlayTracker
import xyz.goosegba.arc.core.playstats.SessionKind
import java.time.ZoneOffset
import xyz.goosegba.arc.feature.game.PauseChange.NONE
import xyz.goosegba.arc.feature.game.PauseChange.PAUSED
import xyz.goosegba.arc.feature.game.PauseChange.RESUMED
import xyz.goosegba.arc.feature.game.PauseChange.UPDATED
import xyz.goosegba.arc.feature.game.PauseReason.AUDIO_FOCUS
import xyz.goosegba.arc.feature.game.PauseReason.BACKGROUND
import xyz.goosegba.arc.feature.game.PauseReason.CORE_ERROR
import xyz.goosegba.arc.feature.game.PauseReason.EXIT
import xyz.goosegba.arc.feature.game.PauseReason.GAMEPAD
import xyz.goosegba.arc.feature.game.PauseReason.PLAYER
import xyz.goosegba.arc.feature.game.PauseReason.SCREEN_LOCK

/**
 * E3-D auto pause (X-PLAY-04): the unified pause-reason rules, JVM only and deterministic (no timers, no UI). Numbers in
 * the names follow the owner's test list (2026-12-04). MockCore / device checks of the same flows are in the app tests.
 */
class AutoPauseLogicTest {
    private val manual = AutoPauseConfig()
    private val auto = AutoPauseConfig(resume = ResumeMode.AUTO)

    @Test fun t01_backgroundPauses_manualWaitsForContinue() {
        val c = PauseController(manual)
        assertTrue(c.running)
        assertEquals(PAUSED, c.add(BACKGROUND))
        assertFalse(c.running)
        assertEquals(UPDATED, c.clear(BACKGROUND)) // back in the foreground: still paused, waiting for the player
        assertFalse(c.running)
        assertTrue(c.awaitingContinue)
        assertEquals(BACKGROUND, c.cause)
    }

    @Test fun t02_manualContinue() {
        val c = PauseController(manual)
        c.add(BACKGROUND); c.clear(BACKGROUND)
        assertEquals(RESUMED, c.playerContinue())
        assertTrue(c.running)
        assertFalse(c.awaitingContinue)
    }

    @Test fun t03_autoResume() {
        val c = PauseController(auto)
        assertEquals(PAUSED, c.add(BACKGROUND))
        assertFalse(c.awaitingContinue)
        assertEquals(RESUMED, c.clear(BACKGROUND))
        assertTrue(c.running)
    }

    @Test fun t04_screenLockAndUnlock() {
        for (cfg in listOf(manual, auto)) {
            val c = PauseController(cfg)
            // screen off: the lock reason and the background both hold; screen on with the keyguard still up = foreground only
            c.add(SCREEN_LOCK); c.add(BACKGROUND)
            c.clear(BACKGROUND)
            assertFalse("still locked", c.running)
            assertEquals(setOf(SCREEN_LOCK), c.blockers())
            c.clear(SCREEN_LOCK) // unlocked
            assertEquals(cfg.resume == ResumeMode.AUTO, c.running)
        }
    }

    @Test fun t05_audioFocusLossAndGain() {
        val c = PauseController(auto)
        assertEquals(PAUSED, c.add(AUDIO_FOCUS))
        assertEquals(RESUMED, c.clear(AUDIO_FOCUS))
        // switched off in the settings: ignored, and an active one is dropped
        val off = PauseController(auto.copy(audioFocus = false))
        assertEquals(NONE, off.add(AUDIO_FOCUS)); assertTrue(off.running)
        val on = PauseController(auto); on.add(AUDIO_FOCUS)
        on.config = on.config.copy(audioFocus = false)
        assertTrue(on.running)
        // manual: focus back = still waiting
        val m = PauseController(manual); m.add(AUDIO_FOCUS); m.clear(AUDIO_FOCUS)
        assertFalse(m.running); assertEquals(RESUMED, m.playerContinue())
    }

    @Test fun t06_gamepadDisconnectAndReconnect() {
        val c = PauseController(auto)
        assertEquals("no controller ever: nothing to lose", NONE, c.padsConnected(0))
        assertEquals(NONE, c.padsConnected(1))
        assertEquals(PAUSED, c.padsConnected(0))
        assertEquals(setOf(GAMEPAD), c.blockers())
        assertEquals(RESUMED, c.padsConnected(1))
        // two connected, one leaves: one is still there
        c.padsConnected(2); assertEquals(NONE, c.padsConnected(1)); assertTrue(c.running)
        // switched off
        val off = PauseController(auto.copy(gamepad = false)); off.padsConnected(1)
        assertEquals(NONE, off.padsConnected(0)); assertTrue(off.running)
    }

    @Test fun t07_playerPauseIsNeverResumedAutomatically() {
        val c = PauseController(auto)
        c.playerPause()
        c.add(BACKGROUND); c.add(AUDIO_FOCUS); c.padsConnected(1); c.padsConnected(0)
        c.clear(BACKGROUND); c.clear(AUDIO_FOCUS); c.padsConnected(1)
        c.openPage("menu"); c.closePage("menu")
        assertFalse(c.running)
        assertEquals(setOf(PLAYER), c.active())
        assertEquals(RESUMED, c.playerContinue())
    }

    @Test fun t08_severalReasonsAtOnce_backgroundAndGamepad() {
        // the owner's example: background + controller gone; back in the foreground with no controller → stays paused
        for (cfg in listOf(manual, auto)) {
            val c = PauseController(cfg)
            c.padsConnected(1)
            c.add(BACKGROUND); c.padsConnected(0)
            c.clear(BACKGROUND)
            assertFalse(c.running)
            assertEquals(setOf(GAMEPAD), c.blockers())
            assertEquals("continue refused while the controller is missing", NONE, c.playerContinue())
            assertEquals(cfg.resume == ResumeMode.MANUAL, c.awaitingContinue)
            assertFalse(c.running)
            c.padsConnected(1)
            if (cfg.resume == ResumeMode.AUTO) assertTrue(c.running) else { assertFalse(c.running); assertEquals(RESUMED, c.playerContinue()) }
        }
    }

    @Test fun t09_partialClearStaysPaused() {
        val c = PauseController(auto)
        c.add(BACKGROUND); c.add(SCREEN_LOCK); c.add(AUDIO_FOCUS)
        assertEquals(UPDATED, c.clear(BACKGROUND)); assertFalse(c.running)
        assertEquals(UPDATED, c.clear(AUDIO_FOCUS)); assertFalse(c.running)
        assertEquals(RESUMED, c.clear(SCREEN_LOCK)); assertTrue(c.running)
    }

    @Test fun t10_layoutEditorInAndOut() {
        val c = PauseController(manual)
        assertEquals(PAUSED, c.openPage("editor"))
        assertEquals("the editor is the player's own page: its close brings the run back", RESUMED, c.closePage("editor"))
        // paused by the player before: still paused after the editor
        c.playerPause(); c.openPage("editor"); c.closePage("editor")
        assertFalse(c.running)
    }

    @Test fun t11_toolPagesOpenAndClose_doNotClearOtherReasons() {
        val c = PauseController(auto)
        c.openPage("menu"); c.openPage("dex")
        c.padsConnected(1); c.padsConnected(0) // controller lost while the dex is open
        c.closePage("dex"); assertFalse(c.running)
        c.closePage("menu"); assertFalse("closing pages must not clear the controller reason", c.running)
        assertEquals(setOf(GAMEPAD), c.blockers())
        // manual mode: an interruption while a page was open still waits for the player's continue after the page closes;
        // the full menu's "继续游戏" is that continue (it clears the wait while the menu page still holds)
        val m = PauseController(manual)
        m.openPage("menu"); m.padsConnected(1); m.padsConnected(0); m.padsConnected(1)
        assertTrue(m.awaitingContinue)
        assertEquals(UPDATED, m.closePage("menu")); assertFalse("reconnecting must not continue by itself", m.running)
        assertEquals(RESUMED, m.playerContinue())
        val m2 = PauseController(manual)
        m2.openPage("menu"); m2.add(BACKGROUND); m2.clear(BACKGROUND)
        assertEquals("menu's 继续游戏 while the menu is still open", UPDATED, m2.playerContinue())
        assertEquals(RESUMED, m2.closePage("menu"))
    }

    @Test fun t12_repeatedEventsAreIdempotent() {
        val c = PauseController(manual)
        assertEquals(PAUSED, c.add(BACKGROUND))
        repeat(5) { assertEquals(NONE, c.add(BACKGROUND)) }
        assertEquals(UPDATED, c.clear(BACKGROUND))
        repeat(5) { assertEquals(NONE, c.clear(BACKGROUND)) }
        repeat(3) { c.openPage("menu") }
        assertEquals(UPDATED, c.closePage("menu"))
        assertEquals(NONE, c.closePage("menu"))
        assertEquals(RESUMED, c.playerContinue())
        assertEquals(NONE, c.playerContinue())
        // a whole stream of duplicated system events produces exactly one PAUSED and one RESUMED
        val a = PauseController(auto)
        val seen = listOf(BACKGROUND, BACKGROUND, SCREEN_LOCK, BACKGROUND, SCREEN_LOCK).map { a.add(it) } +
            listOf(BACKGROUND, SCREEN_LOCK, BACKGROUND, SCREEN_LOCK).map { a.clear(it) }
        assertEquals(1, seen.count { it == PAUSED }); assertEquals(1, seen.count { it == RESUMED })
    }

    @Test fun t15_playClockCountsOnlyWhileRunning_noDoubleCount() {
        var mono = 1_000_000L
        val store = object : PlayStore {
            override fun save(s: PlaySession) = Unit
            override fun addDay(gameId: String, day: String, kind: SessionKind, ms: Long) = Unit
            override fun openSessions() = emptyList<PlaySession>()
        }
        val t = PlayTracker(store, "g", "GBA", "mock", SessionKind.TEST, { mono }, { 1_796_000_000_000L + mono }, { ZoneOffset.UTC }); t.begin()
        val clock = PlayClock(t)
        val c = PauseController(auto)
        // the game screen: the core runs exactly when the controller says so
        fun apply() = clock.core(c.running)
        fun pass(ms: Long) { mono += ms; t.tick() }
        pass(4_000)                                 // loading
        apply(); pass(1_000)                        // core runs, no first frame yet
        assertEquals(0, t.activeMs)
        clock.firstFrame(); pass(5_000)             // 5 s of play
        c.add(BACKGROUND); clock.foreground(false); apply(); pass(10_000)
        c.add(SCREEN_LOCK); apply(); pass(10_000)   // a second reason must not change anything
        c.padsConnected(1); c.padsConnected(0); apply(); pass(10_000)
        c.clear(BACKGROUND); clock.foreground(true); apply(); pass(3_000)  // foreground, still locked + no controller
        c.clear(SCREEN_LOCK); apply(); pass(3_000)  // controller still missing
        assertEquals(5_000, t.activeMs)
        c.padsConnected(1); apply(); pass(2_000)    // auto resume: counts again
        assertEquals(7_000, t.activeMs)
        c.openPage("dex"); apply(); pass(8_000); c.closePage("dex"); apply(); pass(1_000)
        assertEquals(8_000, t.activeMs)
        t.end()
        assertEquals(8_000, t.activeMs)
    }

    @Test fun t16_configRoundTrip_onlyConfigurationIsStored() {
        val cfg = AutoPauseConfig(audioFocus = false, gamepad = true, resume = ResumeMode.AUTO, hints = false)
        assertEquals(cfg, AutoPauseConfig.fromJson(cfg.toJson()))
        assertEquals(AutoPauseConfig(), AutoPauseConfig.fromJson(null))
        assertEquals(AutoPauseConfig(), AutoPauseConfig.fromJson("{broken"))
        assertEquals(AutoPauseConfig(), AutoPauseConfig.fromJson("{\"resume\":\"later\"}"))
        // a session's state never goes into the stored value and a new session starts clean
        val c = PauseController(cfg); c.add(BACKGROUND); c.playerPause()
        val json = c.config.toJson()
        val keys = Regex(""""(\w+)"\s*:""").findAll(json).map { it.groupValues[1] }.toSet()
        assertEquals("configuration keys only", setOf("v", "audioFocus", "gamepad", "resume", "hints"), keys)
        val next = PauseController(AutoPauseConfig.fromJson(json))
        assertTrue(next.running); assertTrue(next.active().isEmpty())
    }

    @Test fun t17_exitAndCoreErrorAreFinal() {
        for (end in listOf(EXIT, CORE_ERROR)) {
            val c = PauseController(auto)
            c.add(BACKGROUND)
            assertEquals(UPDATED, c.add(end))
            c.clear(BACKGROUND); c.clear(end); c.playerContinue(); c.closePage("x")
            assertEquals(NONE, c.add(AUDIO_FOCUS))
            assertFalse(c.running); assertTrue(c.ended)
            // a lifecycle start after the exit began does not run the core again
            assertEquals(NONE, c.clear(BACKGROUND))
            assertFalse(c.running)
        }
        val r = PauseController(auto)
        assertEquals(PAUSED, r.add(EXIT))
    }

    @Test fun manualWaitClearedWhenSwitchingToAuto_andLateInterruptCause() {
        val c = PauseController(manual)
        c.add(AUDIO_FOCUS); c.clear(AUDIO_FOCUS)
        assertTrue(c.awaitingContinue)
        c.config = auto
        assertTrue(c.running)
        // in auto mode the cause is still reported for the hint
        c.add(SCREEN_LOCK); assertEquals(SCREEN_LOCK, c.cause)
    }
}
