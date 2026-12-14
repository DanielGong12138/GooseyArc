// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.engine.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import xyz.goosegba.arc.engine.api.Buttons
import xyz.goosegba.arc.engine.api.CoreRegistry
import xyz.goosegba.arc.engine.api.CoreResult
import xyz.goosegba.arc.engine.api.InputState

/** Exercises Kotlin → JNI → dlopen → ga_core ABI → MockCore. Proves plumbing only, not emulation. */
@RunWith(AndroidJUnit4::class)
class MockCoreChainTest {

    @Test fun fullChain_frames_saveRam_states_singleInstance() {
        val session = NativeCoreSession.open(CoreRegistry.MOCK)
        session.use { s ->
            assertTrue(s.info.isTestCore)
            assertEquals("mock", s.info.id)
            assertEquals(CoreResult.OK, s.loadGame(ByteArray(16)))
            val av = s.avInfo()
            assertEquals(240, av.width)
            assertEquals(160, av.height)

            // Second concurrent session must be refused.
            val second = runCatching { NativeCoreSession.open(CoreRegistry.MOCK) }
            assertTrue(second.isFailure)

            val pixels = IntArray(240 * 160)
            assertEquals(CoreResult.OK, s.runFrame(InputState()))
            assertEquals(240 * 160, s.readFrame(pixels))
            val first = pixels.copyOf()
            s.runFrame(InputState())
            s.readFrame(pixels)
            assertNotEquals("frames must change", first.toList(), pixels.toList())

            // Press A once → save RAM counter increments and becomes dirty.
            s.runFrame(InputState(buttons = Buttons.A))
            s.runFrame(InputState())
            assertTrue(s.saveRamDirty())
            val ram = s.saveRam()
            assertNotNull(ram)
            assertEquals(1, ram!![0].toInt())

            // Save state, change, restore → identical frame.
            val state = s.saveState()!!
            s.runFrame(InputState()); s.readFrame(pixels); val atSave = pixels.copyOf()
            repeat(30) { s.runFrame(InputState(buttons = Buttons.RIGHT)) }
            assertEquals(CoreResult.OK, s.loadState(state))
            s.runFrame(InputState()); s.readFrame(pixels)
            assertArrayEquals(atSave, pixels)

            assertEquals(CoreResult.INVALID, s.loadState(ByteArray(3)))
            assertTrue(s.audioFramesProduced() > 0)
        }
        // After close a new session can be opened again.
        NativeCoreSession.open(CoreRegistry.MOCK).close()
    }
}
