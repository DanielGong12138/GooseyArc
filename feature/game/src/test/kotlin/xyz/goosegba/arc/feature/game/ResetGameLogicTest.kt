// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.datastore.GamepadMapping
import xyz.goosegba.arc.core.datastore.PadFunction
import xyz.goosegba.arc.core.model.SettingKeys
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Reset Game (D-103): the rules that need no device — one reset at a time, entries, protection, mapping, defaults. */
class ResetGameLogicTest {
    @Test fun t01_oneResetAtATime_evenFromManyThreads() {
        val g = ResetGate()
        val won = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(8); val go = CountDownLatch(1)
        repeat(64) { pool.execute { go.await(); if (g.begin()) won.incrementAndGet() } }
        go.countDown(); pool.shutdown(); assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
        assertEquals("rapid taps start exactly one reset", 1, won.get())
        assertTrue(g.running)
        g.end(); assertFalse(g.running)
        assertTrue("after it ends the next one may start (retry)", g.begin())
    }

    @Test fun t02_quickMenuEntry_isAddable_notInTheDefaultRing() {
        assertEquals(QuickAction.RESET, QuickAction.of("reset"))
        assertTrue(QuickAction.RESET in QuickAction.choosable)
        assertFalse("the player adds it; the default ring is unchanged", QuickAction.RESET in QuickMenuConfig.DEFAULT_ITEMS)
        // a ring the player configured keeps it, and the 5–8 count rule still holds (full menu always last)
        val c = QuickMenuConfig(count = 5, items = listOf(QuickAction.RESET) + QuickMenuConfig.DEFAULT_ITEMS)
        val shown = c.shown { true }  // (JSON round trip is covered on device: org.json is not available in JVM tests)
        assertEquals(5, shown.size); assertEquals(QuickAction.RESET, shown.first()); assertEquals(QuickAction.FULL_MENU, shown.last())
    }

    @Test fun t03_clockwiseIcon_differsFromRewind() {
        assertEquals("↻", QuickAction.RESET.icon)
        assertEquals("↺", QuickAction.REWIND.icon)
        assertNotEquals(QuickAction.RESET.icon, QuickAction.REWIND.icon)
    }

    @Test fun t04_guard_canLockReset_recommendedOnlyForNewConfigurations() {
        assertTrue(QuickAction.RESET in GuardConfig.LOCKABLE)
        assertTrue("recommended when the protection is first turned on", QuickAction.RESET in GuardConfig.DEFAULT_LOCKED)
        // a configuration the player already saved keeps exactly its own list
        val saved = "{\"v\":1,\"on\":true,\"locked\":[\"ql\",\"rewind\"]}"
        val c = GuardConfig.fromJson(saved)
        assertFalse(c.isLocked(QuickAction.RESET))
        assertEquals(setOf(QuickAction.QUICK_LOAD, QuickAction.REWIND), c.locked)
        // locked alone, round trip
        val only = GuardConfig(true, setOf(QuickAction.RESET))
        assertTrue(GuardConfig.fromJson(only.toJson()).isLocked(QuickAction.RESET))
        // the shared check refuses it and the 1000 ms hold unlocks it without running it
        val g = QuickGuard(only)
        assertFalse(g.allows(QuickAction.RESET))
    }

    @Test fun t05_controllerMapping_bindable_neverDefault() {
        assertTrue(PadFunction.RESET in PadFunction.bindable)
        assertFalse(PadFunction.RESET.game)
        for (code in 0..300) for (nds in listOf(true, false)) assertNotEquals(PadFunction.RESET, GamepadMapping.default(code, nds))
        val m = mapOf(103 to PadFunction.RESET, 96 to PadFunction.A)
        assertEquals(m, GamepadMapping.decode(GamepadMapping.encode(m)))
        // existing bindings are read exactly as before
        assertEquals(PadFunction.QUICK_SAVE, GamepadMapping.decode("100=QUICK_SAVE")[100])
    }

    @Test fun t06_confirmationIsOnByDefault() {
        assertTrue(SettingKeys.resetConfirm.default)
        assertEquals(SettingKeys.all.size, SettingKeys.all.map { it.key }.toSet().size)
    }
}
