// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.goosegba.arc.core.datastore.GamepadHub
import xyz.goosegba.arc.core.datastore.GamepadState
import xyz.goosegba.arc.core.datastore.PadFunction
import xyz.goosegba.arc.engine.api.Buttons

class FcControllerLifecycleTest {
    @Test fun bothControllersRefreshDuringPauseAndResumeInReverseOrder() {
        val state = GamepadState(fcPorts = true)
        state.key(11, PadFunction.A, true)
        state.axes(22, setOf(PadFunction.LEFT))
        state.releaseAll()
        val previous = GamepadHub.deviceGone
        try {
            GamepadHub.deviceGone = state::release
            GamepadHub.onDeviceGone(11, keepPort = true)
            GamepadHub.onDeviceGone(22, keepPort = true)
            state.key(22, PadFunction.START, true)
            assertEquals(Buttons.START shl 16, state.buttons(::padFunctionBits))
            state.key(11, PadFunction.SELECT, true)
            assertEquals(Buttons.SELECT or (Buttons.START shl 16), state.buttons(::padFunctionBits))
            GamepadHub.onDeviceGone(11)
            state.key(33, PadFunction.A, true)
            assertEquals(Buttons.A or (Buttons.START shl 16), state.buttons(::padFunctionBits))
        } finally {
            GamepadHub.deviceGone = previous
        }
    }

    @Test fun survivingPlayerTwoKeepsItsPortButLosesHeldKeysAndAxes() {
        val state = GamepadState(fcPorts = true)
        state.key(11, PadFunction.A, true)
        state.key(22, PadFunction.B, true)
        state.axes(22, setOf(PadFunction.RIGHT))
        state.release(11)
        state.release(22, keepPort = true)
        assertEquals(0, state.buttons(::padFunctionBits))
        state.axes(22, setOf(PadFunction.LEFT))
        assertEquals(Buttons.LEFT shl 16, state.buttons(::padFunctionBits))
        state.key(33, PadFunction.B, true)
        assertEquals(Buttons.B or (Buttons.LEFT shl 16), state.buttons(::padFunctionBits))
        state.release(22, keepPort = false)
        state.key(44, PadFunction.A, true)
        assertEquals(Buttons.B or (Buttons.A shl 16), state.buttons(::padFunctionBits))
    }

    @Test fun nonPortInputStillMergesAndReleasesKeysOnRefresh() {
        val state = GamepadState()
        state.key(11, PadFunction.B, true)
        state.axes(22, setOf(PadFunction.RIGHT))
        assertEquals(Buttons.B or Buttons.RIGHT, state.buttons(::padFunctionBits))
        state.release(22, keepPort = true)
        assertEquals(Buttons.B, state.buttons(::padFunctionBits))
    }
}
