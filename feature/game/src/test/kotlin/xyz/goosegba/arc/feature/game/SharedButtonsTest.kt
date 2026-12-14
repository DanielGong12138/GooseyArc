// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.goosegba.arc.core.datastore.GamepadState
import xyz.goosegba.arc.core.datastore.PadFunction.*

class SharedButtonsTest {
    @Test fun aliasesAndFastHoldHaveIndependentOwners() {
        val state = GamepadState()
        state.key(1, A, true, 96)
        state.key(1, A, true, 52)
        state.key(1, A, false, 96)
        assertEquals(setOf(A), state.held())
        state.key(2, HOLD_FAST, true, 99)
        state.key(3, HOLD_FAST, true, 99)
        state.release(2)
        assertEquals(setOf(A, HOLD_FAST), state.held())
        state.release(3)
        assertEquals(setOf(A), state.held())
        state.key(1, A, false, 52)
        assertEquals(0, state.held().size)
    }

    @Test fun disconnectAndReconnectDoNotClearAnotherSource() {
        val state = GamepadState()
        state.key(1, A, true)
        state.key(2, A, true)
        state.key(2, B, true)
        state.axes(1, setOf(UP))
        state.key(2, UP, true)
        state.key(1, A, false)
        state.axes(1, emptySet())
        assertEquals(setOf(A, B, UP), state.held())
        state.key(1, A, true)
        state.release(2)
        assertEquals(setOf(A), state.held())
        state.key(2, X, true)
        assertEquals(setOf(A, X), state.held())
        state.releaseAll()
        assertEquals(emptySet<xyz.goosegba.arc.core.datastore.PadFunction>(), state.held())
    }
}
