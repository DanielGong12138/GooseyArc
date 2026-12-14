// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.engine.api.Buttons

/** E3-G key lock (X-INPUT-02): targets, toggling, D-pad rules, bits with turbo, release. */
class KeyLockLogicTest {
    private val place = Placement(0.5f, 0.5f)
    private val combo = CustomKey("c1", CustomKind.COMBO, Buttons.A or Buttons.B, "A+B", place)
    private val turbo = CustomKey("t1", CustomKind.TURBO, Buttons.A, "A", place)
    private val single = CustomKey("s1", CustomKind.BUTTON, Buttons.R, "R", place)
    private val empty = CustomKey("e1", CustomKind.BUTTON, 0, "?", place)
    private val slots = listOf(PadKey.DPAD, PadKey.A, PadKey.B, PadKey.L, PadKey.R, PadKey.SELECT, PadKey.START, PadKey.MENU, PadKey.REWIND, PadKey.FF, PadKey.SWAP)
        .map { KeySlotRef(it.name, it, null) } + listOf(combo, turbo, single, empty).map { KeySlotRef(it.id, null, it) }

    @Test fun targetsAreGameKeysCustomKeysAndDpadDirections() {
        val t = KeyLocks.targets(slots)
        assertEquals(setOf("A", "B", "L", "R", "SELECT", "START", "c1", "t1", "s1") + KeyLocks.DIRS.keys, t)
        for (f in listOf("MENU", "REWIND", "FF", "SWAP", "DPAD", "e1")) assertFalse(f, f in t)
    }

    @Test fun toggleAndOppositeDirections() {
        val k = KeyLocks()
        assertTrue(k.toggle("B")); assertTrue(k.toggle(KeyLocks.DPAD_RIGHT))
        assertTrue(k.toggle(KeyLocks.DPAD_LEFT)) // replaces RIGHT
        assertEquals(setOf("B", KeyLocks.DPAD_LEFT), k.locked)
        assertTrue(k.toggle(KeyLocks.DPAD_UP))
        assertEquals(Buttons.LEFT or Buttons.UP, k.dpadBits())
        assertTrue(k.hasDpad)
        assertFalse(k.toggle("B")) // second tap releases
        assertEquals(setOf(KeyLocks.DPAD_LEFT, KeyLocks.DPAD_UP), k.locked)
        assertTrue(k.unlock(KeyLocks.DPAD_UP)); assertFalse(k.unlock(KeyLocks.DPAD_UP))
        assertTrue(k.releaseAll()); assertTrue(k.isEmpty); assertFalse(k.releaseAll())
        assertEquals(0, k.dpadBits())
    }

    @Test fun setDropsImpossibleTargetsAndRetainFollowsTheLayout() {
        val k = KeyLocks()
        val lockable = KeyLocks.targets(slots)
        k.set(listOf("A", "MENU", "FF", "gone", KeyLocks.DPAD_DOWN, KeyLocks.DPAD_UP, "t1"), lockable)
        assertEquals(setOf("A", KeyLocks.DPAD_UP, "t1"), k.locked)
        // the layout changed (rotation, other variant): locks on keys that are gone are dropped
        assertTrue(k.retain(setOf("A") + KeyLocks.DIRS.keys))
        assertEquals(setOf("A", KeyLocks.DPAD_UP), k.locked)
        assertFalse(k.retain(setOf("A") + KeyLocks.DIRS.keys))
    }

    @Test fun lockedBitsAndTurboPulse() {
        val (steady, tb) = lockedBits(setOf("B", "c1", "t1", KeyLocks.DPAD_RIGHT, "MENU", "gone"), slots)
        assertEquals(Buttons.B or Buttons.A or Buttons.B or Buttons.RIGHT, steady)
        assertEquals(Buttons.A, tb)
        // fingers and locks together; turbo (finger or lock) only in the on-phase
        assertEquals(Buttons.START or steady or Buttons.A, padButtons(Buttons.START, 0, steady, tb, turboOn = true))
        assertEquals(Buttons.START or steady, padButtons(Buttons.START, 0, steady, tb, turboOn = false))
        assertEquals(Buttons.L or Buttons.X, padButtons(0, Buttons.X, Buttons.L, 0, turboOn = true))
        assertEquals(Buttons.L, padButtons(0, Buttons.X, Buttons.L, 0, turboOn = false))
        // a locked turbo key alone: nothing steady, pulses
        val (s2, t2) = lockedBits(setOf("t1"), slots)
        assertEquals(0, s2); assertEquals(Buttons.A, t2)
        assertEquals(0, padButtons(0, 0, s2, t2, false)); assertEquals(Buttons.A, padButtons(0, 0, s2, t2, true))
    }

    @Test fun labels() {
        assertEquals("→", lockLabel(KeyLocks.DPAD_RIGHT, slots))
        assertEquals("A+B", lockLabel("c1", slots))
        assertEquals("START", lockLabel("START", slots))
        assertEquals(KeyLocks.DPAD_UP, KeyLocks.dirOf(Buttons.UP))
    }
}
