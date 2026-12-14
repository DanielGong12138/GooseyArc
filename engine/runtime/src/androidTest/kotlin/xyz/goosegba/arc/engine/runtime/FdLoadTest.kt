// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.engine.runtime

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import xyz.goosegba.arc.engine.api.CoreRegistry
import xyz.goosegba.arc.engine.api.CoreResult
import xyz.goosegba.arc.engine.api.InputState
import java.io.File

@RunWith(AndroidJUnit4::class)
class FdLoadTest {
    @Test fun borrowedFile_survivesCloseTruncateSwitchAndStateRestore() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val scratch = File.createTempFile("ga-abi-", ".bin", instrument.targetContext.cacheDir)
        try {
            for ((core, name) in listOf(
                CoreRegistry.MGBA to "ga-test-gba.gba",
                CoreRegistry.MELONDS to "ga-test-nds.nds",
                CoreRegistry.MGBA to "ga-test-gb.gb",
            )) NativeCoreSession.open(core).use { s ->
                assertEquals(2, s.negotiatedAbi)
                val data = instrument.context.assets.open(name).use { it.readBytes() }
                scratch.writeBytes(data)
                val size = scratch.length()
                assertEquals(CoreResult.INVALID, s.loadGameFd(-1, size))
                val pair = ParcelFileDescriptor.createPipe()
                pair[0].use { read ->
                    pair[1].use { assertEquals(CoreResult.INVALID, s.loadGameFd(read.fd, size)) }
                }
                ParcelFileDescriptor.open(scratch, ParcelFileDescriptor.MODE_READ_ONLY).use {
                    assertEquals(CoreResult.INVALID, s.loadGameFd(it.fd, size - 1))
                    assertEquals(CoreResult.OK, s.loadGameFd(it.fd, size))
                    assertEquals(size, it.statSize)
                }
                scratch.writeBytes(byteArrayOf())
                repeat(12) { assertEquals(CoreResult.OK, s.runFrame(InputState())) }
                assertTrue(s.readFrame(IntArray(256 * 384)) > 0)
                assertTrue(s.frameWidth() > 0)
                val state = checkNotNull(s.saveState())
                assertEquals(CoreResult.OK, s.runFrame(InputState()))
                assertEquals(CoreResult.OK, s.loadState(state))
                assertEquals(CoreResult.OK, s.loadGame(data))
            }
        } finally {
            scratch.delete()
        }
    }
}
