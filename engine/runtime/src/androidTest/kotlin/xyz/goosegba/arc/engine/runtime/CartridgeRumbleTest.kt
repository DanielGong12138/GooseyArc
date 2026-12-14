// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.engine.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import xyz.goosegba.arc.engine.api.CoreRegistry
import xyz.goosegba.arc.engine.api.CoreResult
import xyz.goosegba.arc.engine.api.InputState

/** Check the cartridge edge through JNI. This cannot certify physical haptics. */
@RunWith(AndroidJUnit4::class)
class CartridgeRumbleTest {
    @Test fun mbc5PulsesOncePerRisingEdgeAndReloadClearsPendingPulse() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        fun rom(name: String) = assets.open(name).use { it.readBytes() }
        NativeCoreSession.open(CoreRegistry.MGBA).use { session ->
            assertEquals(2, session.negotiatedAbi)
            assertEquals(CoreResult.OK, session.loadGame(rom("ga-test-gb-rumble.gb")))
            val edges = mutableListOf<Int>()
            repeat(155) { frame ->
                assertEquals(CoreResult.OK, session.runFrame(InputState()))
                if (session.takeRumble()) edges += frame
                assertFalse("pulse consumed twice at frame $frame", session.takeRumble())
            }
            // SM83 loop in tools/make_rumble_test.py writes high twice, holds it for ~7 frames,
            // then low. A frame-level repeat or a missing edge must fail this cadence check.
            assertEquals("mGBA edge frames = $edges", 3, edges.size)
            assertTrue("mGBA edge frames = $edges", edges.zipWithNext().all { (a, b) -> b - a in 55..65 })
            repeat(50) { assertEquals(CoreResult.OK, session.runFrame(InputState())) }
            assertEquals(CoreResult.OK, session.loadGame(rom("ga-test-gb.gb")))
            assertFalse("previous cartridge edge leaked into replacement", session.takeRumble())
            repeat(65) {
                assertEquals(CoreResult.OK, session.runFrame(InputState()))
                assertFalse("plain GB cartridge emitted rumble", session.takeRumble())
            }
        }
    }
}
