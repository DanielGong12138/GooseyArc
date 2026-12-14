// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** E3-C (X-PLAY-03): lock rules, the stored form and the 1000 ms unlock hold, all on a deterministic clock. */
class QuickGuardLogicTest {

    @Test fun g1_defaults_offUntilTurnedOn_fullMenuNeverLockable() {
        val d = GuardConfig()
        assertFalse(d.enabled)
        assertTrue(QuickAction.entries.none { d.isLocked(it) })
        // Reset Game (D-103) joins the recommended list for protection turned on for the first time
        assertEquals(setOf(QuickAction.QUICK_LOAD, QuickAction.REWIND, QuickAction.LIBRARY, QuickAction.RESET), d.locked)
        val on = d.copy(enabled = true, locked = QuickAction.entries.toSet())
        assertFalse(on.isLocked(QuickAction.FULL_MENU))
        assertFalse(QuickAction.FULL_MENU in GuardConfig.LOCKABLE)
        // E5-C: mute works (game audio output), so it can be locked like any other function and is no longer reserved
        assertTrue(QuickAction.MUTE in GuardConfig.LOCKABLE); assertFalse(QuickAction.MUTE in GuardConfig.RESERVED)
        // E3-I: random play and game switching exist now and go through the same check (not locked by default)
        for (a in listOf(QuickAction.RANDOM, QuickAction.SWITCH)) {
            assertTrue(a.id, on.isLocked(a)); assertTrue(a.id, a in GuardConfig.LOCKABLE); assertFalse(a.id, a in GuardConfig.RESERVED)
            assertFalse(a.id, d.copy(enabled = true).isLocked(a))
        }
        assertEquals(GuardConfig.LOCKABLE, on.lockedNow())
    }

    @Test fun g2_json_roundTrip_unknownAndBroken() {
        val c = GuardConfig(true, setOf(QuickAction.SPEED, QuickAction.SCREENSHOT, QuickAction.LIBRARY))
        assertEquals(c, GuardConfig.fromJson(c.toJson()))
        assertEquals(GuardConfig(), GuardConfig.fromJson(null))
        assertEquals(GuardConfig(), GuardConfig.fromJson("{oops"))
        assertEquals(GuardConfig(true, setOf(QuickAction.QUICK_SAVE)), GuardConfig.fromJson("""{"v":9,"on":true,"locked":["qs","menu","nope"]}"""))
        assertEquals(GuardConfig(true, setOf(QuickAction.QUICK_SAVE, QuickAction.RANDOM, QuickAction.SWITCH)), GuardConfig.fromJson("""{"on":true,"locked":["qs","random","switch","menu"]}"""))
        assertEquals(GuardConfig(false, emptySet()), GuardConfig.fromJson("""{"on":false,"locked":[]}"""))
        // per game wins, blank follows the default
        assertEquals(c, GuardConfig.resolve(GuardConfig(), c.toJson()))
        assertEquals(c, GuardConfig.resolve(c, null))
        assertEquals(c, GuardConfig.resolve(c, ""))
    }

    @Test fun g3_guard_sessionUnlock_onlyLockedItem_resetBringsLocksBack() {
        val g = QuickGuard(GuardConfig(true, setOf(QuickAction.QUICK_LOAD, QuickAction.SPEED)))
        assertFalse(g.allows(QuickAction.QUICK_LOAD))
        assertTrue(g.allows(QuickAction.QUICK_SAVE))
        g.unlock(QuickAction.QUICK_SAVE) // not locked: nothing to remember
        assertTrue(g.unlockedNow().isEmpty())
        g.unlock(QuickAction.QUICK_LOAD)
        assertTrue(g.allows(QuickAction.QUICK_LOAD))
        assertFalse(g.allows(QuickAction.SPEED))
        g.resetSession()
        assertFalse(g.allows(QuickAction.QUICK_LOAD))
        // master switch off: nothing locked
        g.config = g.config.copy(enabled = false)
        assertTrue(QuickAction.entries.all { g.allows(it) })
    }

    @Test fun g4_speed_lowerAlwaysAllowed_upOnlyWhenUnlocked() {
        val g = QuickGuard(GuardConfig(true, setOf(QuickAction.SPEED)))
        assertTrue(g.allowsSpeed(toFast = false))
        assertFalse(g.allowsSpeed(toFast = true))
        g.unlock(QuickAction.SPEED)
        assertTrue(g.allowsSpeed(toFast = true))
    }

    @Test fun g5_unlockHold_exactBoundary_neverRunsOnRelease() {
        val h = UnlockHold()
        h.down(1000, 2, locked = true)
        assertEquals(UnlockHold.Result.NONE, h.tick(1999))
        assertEquals(0.999f, h.progress(1999), 0.0001f)
        assertEquals(UnlockHold.Result.UNLOCKED, h.tick(2000))
        assertEquals(UnlockHold.Result.NONE, h.tick(2500)) // once only
        assertFalse(h.active)
        assertEquals(UnlockHold.Result.NONE, h.up(2600)) // the lift after unlocking reports nothing to run
    }

    @Test fun g6_unlockHold_shortPress_rapidTaps_neverAddUp() {
        val h = UnlockHold()
        var t = 0L
        repeat(20) { // twenty quick taps of 900 ms each: 18 s in total, still nothing
            h.down(t, 1, locked = true); t += 900
            assertEquals(UnlockHold.Result.NONE, h.up(t)); t += 50
        }
        assertFalse(h.active)
    }

    @Test fun g7_unlockHold_leaveItem_cancel_unlockedItemIsNoHold() {
        val h = UnlockHold()
        h.down(0, 3, locked = true)
        assertEquals(UnlockHold.Result.NONE, h.move(3))
        assertEquals(UnlockHold.Result.CANCELLED, h.move(4))
        assertEquals(UnlockHold.Result.NONE, h.tick(5000))
        h.down(0, 3, locked = true)
        assertEquals(UnlockHold.Result.CANCELLED, h.cancel()) // system cancel
        assertEquals(UnlockHold.Result.NONE, h.timerFired())
        h.down(0, 3, locked = false) // an item that is not locked never starts a hold
        assertFalse(h.active)
        assertEquals(UnlockHold.Result.NONE, h.tick(5000))
    }

    @Test fun g8_lateTimer_stillAFullHold_earlyLiftIsNot() {
        val h = UnlockHold()
        h.down(100, 0, locked = true)
        assertEquals(UnlockHold.Result.UNLOCKED, h.up(1100)) // timer was late, the hold was complete
        h.down(100, 0, locked = true)
        assertEquals(UnlockHold.Result.NONE, h.up(1099))
    }

    @Test fun g9_menuKeyAndUnlock_haveSeparateClocks() {
        // The menu key is held 5 s (the quick menu opened at 200 ms): that time never counts for an unlock,
        // because an unlock can only begin with a new press after the menu is open.
        val k = MenuKeyPress(); val h = UnlockHold()
        k.down(0)
        assertEquals(MenuKeyPress.Result.QUICK_MENU, k.tick(200))
        assertEquals(MenuKeyPress.Result.RELEASE_AFTER_QUICK, k.up(5000))
        assertFalse(h.active)
        h.down(5100, 1, locked = true)
        assertEquals(UnlockHold.Result.NONE, h.tick(5100 + 999))
        assertEquals(UnlockHold.Result.UNLOCKED, h.tick(5100 + 1000))
        assertEquals(200L, MenuKeyPress.LONG_MS)
        assertEquals(1000L, UnlockHold.HOLD_MS)
    }
}
