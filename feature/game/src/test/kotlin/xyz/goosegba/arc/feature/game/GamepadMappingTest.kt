// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import xyz.goosegba.arc.core.datastore.GamepadMapping
import xyz.goosegba.arc.core.datastore.PadFunction

class GamepadMappingTest {
    @Test fun faceSwapRoundTripsWithoutChangingKeyboardOrShortcuts() {
        val initial = mapOf(KeyEvent.KEYCODE_BUTTON_L2 to PadFunction.HOLD_FAST)
        val swapped = GamepadMapping.swapFaces(initial, false)!!
        val restored = GamepadMapping.decode(GamepadMapping.encode(swapped))
        assertEquals(PadFunction.B, GamepadMapping.resolve(KeyEvent.KEYCODE_BUTTON_A, restored, false))
        assertEquals(PadFunction.A, GamepadMapping.resolve(KeyEvent.KEYCODE_BUTTON_B, restored, false))
        assertEquals(PadFunction.A, GamepadMapping.resolve(KeyEvent.KEYCODE_X, restored, false))
        assertEquals(initial, GamepadMapping.swapFaces(restored, false))
        assertEquals(PadFunction.HOLD_FAST, restored[KeyEvent.KEYCODE_BUTTON_L2])
    }

    @Test fun xyRemainDsOnlyAndCanBeRebound() {
        val m = GamepadMapping.swapFaces(emptyMap(), true)!!
        val saved = GamepadMapping.decode(GamepadMapping.encode(m))
        assertEquals(PadFunction.Y, GamepadMapping.resolve(KeyEvent.KEYCODE_BUTTON_X, saved, true))
        assertEquals(PadFunction.X, GamepadMapping.resolve(KeyEvent.KEYCODE_BUTTON_Y, saved, true))
        assertNull(GamepadMapping.resolve(KeyEvent.KEYCODE_BUTTON_X, saved, false))
    }

    @Test fun shortcutOrCustomizedTargetIsNotOverwrittenBySwap() {
        assertNull(GamepadMapping.swapFaces(mapOf(KeyEvent.KEYCODE_BUTTON_A to PadFunction.RESET), false))
        assertNull(GamepadMapping.swapFaces(mapOf(KeyEvent.KEYCODE_BUTTON_L2 to PadFunction.B), false))
    }
}
