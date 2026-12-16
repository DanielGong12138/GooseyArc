// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.engine.api.CoreCapability
import xyz.goosegba.arc.engine.api.Buttons
import xyz.goosegba.arc.core.datastore.GamepadState
import xyz.goosegba.arc.core.datastore.PadFunction

class FcLayoutTest {
    @Test fun leavingOnlyPromisesWhatTheCurrentCartridgeCanKeep() {
        assertEquals(R.string.fc_leave_battery, fcLeaveNotice(Platform.FC, false, true))
        assertEquals(R.string.fc_leave_volatile, fcLeaveNotice(Platform.FC, false, false))
        assertEquals(null, fcLeaveNotice(Platform.FC, true, true))
        assertEquals(null, fcLeaveNotice(Platform.FC, true, false))
        for (platform in Platform.entries.filterNot { it == Platform.FC }) {
            assertEquals(null, fcLeaveNotice(platform, false, true))
            assertEquals(null, fcLeaveNotice(platform, false, false))
        }
    }

    @Test fun editingFcKeysKeepsTheGameAliveAndDoesNotChangeGbLayouts() {
        assertEquals(LayoutFamily.FC, LayoutFamily.of(Platform.FC))
        assertTrue(editLayoutInGame(Platform.FC))
        assertTrue(editLayoutInGame(Platform.NDS))
        assertTrue(!editLayoutInGame(Platform.GB))
        assertTrue(!editLayoutInGame(Platform.GBA))
    }

    @Test fun singleScreenAndTwoFaceButtonsInBothOrientations() {
        assertEquals(256f / 240f, screenAspect(Platform.FC), 0.0001f)
        for (wide in listOf(false, true)) {
            val keys = PadLayout.default(LayoutFamily.of(Platform.FC), wide).keys.keys
            val custom = PadLayout.default(LayoutFamily.FC, wide).custom
            assertEquals(listOf(Buttons.A, Buttons.B), custom.filter { it.kind == CustomKind.TURBO }.map { it.bits })
            assertTrue(keys.containsAll(setOf(PadKey.DPAD, PadKey.A, PadKey.B, PadKey.SELECT, PadKey.START)))
            assertTrue(keys.none { it in setOf(PadKey.L, PadKey.R, PadKey.X, PadKey.Y, PadKey.SWAP) })
        }
    }

    @Test fun fcPadLeavesPictureAndSafeInsetsClearOnPhoneTabletAndFoldable() {
        for ((w, h) in listOf(840f to 380f, 640f to 320f, 1240f to 780f, 712f to 690f, 360f to 800f, 300f to 506f,
            690f to 712f, 768f to 1024f)) {
            val wide = w > h
            val c = LayoutCanvas(w, h, 1f, 17f, 22f, 6f, 14f)
            val layout = FittedLayouts.fitted(LayoutFamily.FC, wide, c)
            val picture = machineGeometry(w, h, 1f, Platform.FC, wide, screen = layout.screen).screen
            val keys = resolveSlots(layout, LayoutFamily.FC, wide, w, h, 1f, 1f)
            for ((i, a) in keys.withIndex()) {
                assertTrue("$w x $h " + a.id, !picture.overlaps(a.rect))
                assertTrue(a.rect.left >= c.safeLeft && a.rect.top >= c.safeTop)
                assertTrue(a.rect.right <= w - c.safeRight && a.rect.bottom <= h - c.safeBottom)
                for (b in keys.drop(i + 1)) assertTrue("$w x $h " + a.id + " & " + b.id, !a.rect.overlaps(b.rect))
            }
        }
    }

    @Test fun fcControllersAreStableAcrossPauseDisconnectAndExtraControllers() {
        val state = GamepadState(fcPorts = true)
        state.axes(6, emptySet())
        state.key(8, PadFunction.MENU, true)
        state.key(9, PadFunction.A, true)
        state.axes(4, setOf(PadFunction.LEFT))
        state.key(4, PadFunction.B, true)
        state.key(7, PadFunction.START, true)
        assertEquals(Buttons.A or ((Buttons.LEFT or Buttons.B) shl 16), state.buttons(::padFunctionBits))
        state.releaseAll()
        assertEquals(0, state.buttons(::padFunctionBits))
        state.key(4, PadFunction.A, true)
        assertEquals(Buttons.A shl 16, state.buttons(::padFunctionBits))
        state.release(9)
        state.axes(7, setOf(PadFunction.RIGHT))
        assertEquals(Buttons.RIGHT or (Buttons.A shl 16), state.buttons(::padFunctionBits))
        state.release(4)
        assertEquals(Buttons.RIGHT, state.buttons(::padFunctionBits))
        val shared = GamepadState()
        shared.axes(7, setOf(PadFunction.RIGHT))
        shared.key(4, PadFunction.A, true)
        assertEquals(Buttons.RIGHT or Buttons.A, shared.buttons(::padFunctionBits))
    }

    @Test fun batteryCapabilityDoesNotEnableStateOrMemoryTools() {
        val caps = setOf(CoreCapability.SAVE_RAM)
        assertTrue(capable(PauseAction.ExportSav, caps))
        for (action in listOf(PauseAction.QuickSave, PauseAction.QuickLoad, PauseAction.MemorySearch, PauseAction.Cheats)) {
            assertTrue(!capable(action, caps))
        }
    }
}
