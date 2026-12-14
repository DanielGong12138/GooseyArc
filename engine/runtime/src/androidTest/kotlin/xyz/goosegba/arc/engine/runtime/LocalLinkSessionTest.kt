// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.engine.runtime

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import xyz.goosegba.arc.engine.api.CoreRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(AndroidJUnit4::class)
class LocalLinkSessionTest {
    private fun LocalLinkSession.word(side: Int, offset: Int): Int =
        ByteBuffer.wrap(checkNotNull(readRam(side, offset, 4))).order(ByteOrder.LITTLE_ENDIAN).int

    private fun runPair(ext: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val nds = ext == "nds"
        val gba = ext == "gba"
        val scratch = File.createTempFile("local-link-", ".bin", instrumentation.targetContext.cacheDir)
        fun load(room: LocalLinkSession, side: Int) {
            val name = if (nds) "ds$side.nds" else "peer$side.$ext"
            instrumentation.context.assets.open(name).use { input ->
                scratch.outputStream().use { output -> input.copyTo(output) }
            }
            ParcelFileDescriptor.open(scratch, ParcelFileDescriptor.MODE_READ_ONLY).use {
                val save = if (nds) ByteArray(8192).apply { this[lastIndex] = (0xa0+side).toByte() } else null
                room.load(side, it.fd, scratch.length(), save)
            }
        }
        try {
            LocalLinkSession(nds).use { room ->
                assertTrue(runCatching { NativeCoreSession.open(CoreRegistry.MGBA).close() }.isFailure)
                for (side in 0..1) load(room, side)
                val previous = IntArray(2)
                val pcm = ShortArray(8192)
                val pixels = IntArray(256*384)
                val size = IntArray(2)
                for (phase in 0..2) {
                    room.connect(phase != 1)
                    val audio = IntArray(2)
                    repeat(if (phase == 1) 5 else 180) {
                        if (phase == 2) room.step(2,1) else room.step(1,2)
                        for (side in 0..1) audio[side] += room.readAudio(side, pcm)
                    }
                    for (side in 0..1) {
                        assertTrue(audio[side] > 0)
                        assertTrue(room.readFrame(side, pixels, size) > 0)
                        val keys = if (nds) room.word(side,0x200108) else room.word(side,8).inv()
                        assertEquals(if ((side==1) xor (phase==2)) 2 else 1, keys and 3)
                        val result = room.word(side,if (nds) 0x200710 else 0)
                        val seq = room.word(side,if (nds) 0x200714 else 4)
                        if (nds) {
                            assertEquals(0xabc1-side,result)
                            if (phase == 1) assertEquals(previous[side],seq) else assertTrue(seq > previous[side])
                        } else if (gba) {
                            if (phase != 1) assertEquals(if (phase==2) 0x56671234 else 0x5678122b, result)
                        } else {
                            assertEquals(if (side==0) 0x5a else 0xa5, result and 255)
                        }
                        previous[side] = seq
                        val save = checkNotNull(room.save(side))
                        assertEquals(if (gba) 32768 else 8192, save.size)
                        val expected = when {
                            nds -> 0xa0 + side
                            gba -> if (side==0) 0x34 else 0x78
                            else -> if (side==0) 0xa5 else 0x5a
                        }
                        assertEquals(expected, (if (nds) save.last() else save.first()).toInt() and 255)
                        android.util.Log.i("GA-link", "$ext phase=$phase side=$side data=${result.toUInt().toString(16)} seq=$seq keys=${keys and 3} save=${save.size}")
                    }
                }
            }
            NativeCoreSession.open(CoreRegistry.MGBA).use {
                assertTrue(runCatching { LocalLinkSession(nds).close() }.isFailure)
            }
        } finally { scratch.delete() }
    }

    @Test fun gbSerial() = runPair("gb")
    @Test fun gbcSerial() = runPair("gbc")
    @Test fun gbaCable() = runPair("gba")
    @Test fun ndsLocalRadio() = runPair("nds")
}
