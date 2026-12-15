// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.engine.runtime

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import xyz.goosegba.arc.engine.api.CoreRegistry
import xyz.goosegba.arc.engine.api.CoreResult
import xyz.goosegba.arc.engine.api.InputState
import xyz.goosegba.arc.engine.api.MemoryRegion

@RunWith(AndroidJUnit4::class)
class MgbaClockTest {
    // Independent ARM program. Read all seven BCD date/time bytes from GPIO
    // on every pass, storing each individual sampled SIO bit in work RAM.
    private fun rom(id: String, marker: Boolean): ByteArray {
        val buf = ByteBuffer.allocate(32768).order(ByteOrder.LITTLE_ENDIAN)
        fun arm(op: Long) { buf.putInt(op.toInt()) }
        arm(0xea00003e) // branch to 0x100
        buf.position(0xac)
        buf.put(id.toByteArray())
        buf.put(0xb2, 0x96.toByte())
        if (marker) { buf.position(0x2000); buf.put("SIIRTC_V001".toByteArray()) }
        buf.position(0x100)
        arm(0xe3a00302) // r0 = 0x08000000
        arm(0xe28000c4) // GPIO base
        arm(0xe3a01402) // r1 = 0x02000000
        val start = buf.position()
        fun write(v: Int, offset: Int = 0) {
            arm(0xe3a02000L + v)
            arm(0xe1c020b0L + offset)
        }
        write(1, 4)
        write(7, 2)
        write(1)
        write(5)
        repeat(8) {
            val lo = 4 or (((0xa6 shr it) and 1) shl 1)
            write(lo)
            write(lo or 1)
        }
        write(5, 2)
        repeat(56) {
            write(4)
            write(5)
            arm(0xe1d030b0) // ldrh r3, [r0]
            arm(0xe5c13000L + it)
        }
        write(1)
        arm(0xea000000L or (((start - buf.position() - 8) / 4).toLong() and 0xffffff))
        return buf.array()
    }

    private fun read(s: NativeCoreSession): List<Int> {
        repeat(3) { assertEquals(CoreResult.OK, s.runFrame(InputState())) }
        val ram = s.readMemory(MemoryRegion.WORK_RAM, 0, 56)!!
        return List(7) { byte ->
            val bcd = (0..7).sumOf { bit -> ((ram[byte * 8 + bit].toInt() and 2) shr 1) shl bit }
            (bcd shr 4) * 10 + (bcd and 15)
        }
    }

    private fun checkClock(s: NativeCoreSession) {
        val fields = read(s)
        val now = System.currentTimeMillis()
        assertTrue("GPIO clock $fields", (-2..1).any { delta ->
            val c = Calendar.getInstance().apply { timeInMillis = now + delta * 1000L }
            fields == listOf(c.get(Calendar.YEAR) % 100, c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH),
                c.get(Calendar.DAY_OF_WEEK) - 1, c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), c.get(Calendar.SECOND))
        })
    }

    @Test fun derivativeClockOnBootAndBatteryReload() {
        NativeCoreSession.open(CoreRegistry.MGBA).use { s ->
            assertEquals(CoreResult.OK, s.loadGame(rom("BPRE", false)))
            checkClock(s)
            val save = ByteArray(131072) { -1 }
            assertEquals(CoreResult.OK, s.loadSaveRam(save))
            checkClock(s)
            assertTrue(save.contentEquals(s.saveRam()))
        }
    }

    @Test fun replacedIdAndOldStateDoNotLoseClock() {
        NativeCoreSession.open(CoreRegistry.MGBA).use { s ->
            assertEquals(CoreResult.OK, s.loadGame(rom("ZRTC", false)))
            assertEquals(List(7) { 0 }, read(s))
            val old = s.saveState()!!
            assertEquals(CoreResult.OK, s.loadGame(rom("ZRTC", true)))
            checkClock(s)
            assertEquals(CoreResult.OK, s.loadState(old))
            checkClock(s)
            assertEquals(CoreResult.OK, s.reset())
            checkClock(s)
            assertEquals(CoreResult.OK, s.loadGame(rom("ZRTC", false)))
            assertEquals(List(7) { 0 }, read(s))
        }
    }

    @Test fun builtInClockContinuesAfterStateRestore() {
        NativeCoreSession.open(CoreRegistry.MGBA).use { s ->
            assertEquals(CoreResult.OK, s.loadGame(rom("BPEE", false)))
            checkClock(s)
            val state = s.saveState()!!
            Thread.sleep(2400)
            assertEquals(CoreResult.OK, s.loadState(state))
            checkClock(s)
        }
    }
}
