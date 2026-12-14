// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.engine.runtime

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import xyz.goosegba.arc.engine.api.AvInfo
import xyz.goosegba.arc.engine.api.CoreCapability
import xyz.goosegba.arc.engine.api.CoreRegistry
import xyz.goosegba.arc.engine.api.CoreResult
import xyz.goosegba.arc.engine.api.InputState
import xyz.goosegba.arc.engine.api.MemoryRegion
import xyz.goosegba.arc.engine.api.MotionInput
import kotlin.math.abs

/**
 * D-126 on the REAL mGBA core: the phone's motion reaches cartridge motion sensors, read by the self-made programs
 * (tools/make_code_test_roms.py) exactly as a game reads them: a GBA tilt sensor (0x0E008200..), a GBA GPIO gyro sensor
 * (bit-serial on 0x080000C4) and a GB MBC7 accelerometer (0xA020..). Expected values follow the scale the adapter
 * documents (mGBA's libretro scale): GBA tilt 0x3A0 - (tiltX >> 22), MBC7 0x81D0 + (-tiltX >> 21), gyro
 * (gyroZ >> 21) + 0x700, with tiltX = accelX[m/s²] * -2e8, tiltY = accelY * 2e8, gyroZ = gyroZ[rad/s] * -5.5e8.
 */
@RunWith(AndroidJUnit4::class)
class MgbaMotionTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().context
    private fun asset(name: String) = ctx.assets.open(name).use { it.readBytes() }
    private fun report(m: String) = InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "GA-motion $m\n") })

    private fun accel(x: Int = 0, y: Int = 0, z: Int = 1000) = MotionInput(x, y, z, 0, 0, 0)
    private fun gyro(z: Int) = MotionInput(0, 0, 1000, 0, 0, z)

    private fun run(s: NativeCoreSession, m: MotionInput?, frames: Int = 4) =
        repeat(frames) { assertEquals(CoreResult.OK, s.runFrame(InputState(motion = m))) }

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF

    /** GBA program: tilt X, tilt Y (12 bits), ready bit, gyro sample, passes. */
    private data class Gba(val x: Int, val y: Int, val ready: Boolean, val gyro: Int, val passes: Long)
    private fun gba(s: NativeCoreSession): Gba {
        val b = s.readMemory(MemoryRegion.WORK_RAM, 0, 10)!!
        val passes = (u8(b, 0) or (u8(b, 1) shl 8) or (u8(b, 2) shl 16)).toLong() or (u8(b, 3).toLong() shl 24)
        return Gba(u8(b, 4) or ((u8(b, 5) and 0xF) shl 8), u8(b, 6) or ((u8(b, 7) and 0xF) shl 8), u8(b, 5) and 0x80 != 0, u8(b, 8) or (u8(b, 9) shl 8), passes)
    }

    private fun near(what: String, want: Int, got: Int, tol: Int = 2) = assertTrue("$what: want $want ±$tol, got $got", abs(want - got) <= tol)

    private fun openGbaMotion(hw: String?): NativeCoreSession {
        val s = NativeCoreSession.open(CoreRegistry.MGBA)
        assertTrue(CoreCapability.MOTION in s.info.capabilities)
        assertEquals(CoreResult.OK, s.setOption("gba.saveType", "eeprom"))
        if (hw != null) assertEquals(CoreResult.OK, s.setOption("gba.hardware", hw))
        assertEquals(CoreResult.OK, s.loadGame(asset("ga-test-gba-motion.gba")))
        return s
    }

    @Test fun gbaTiltCartridgeFollowsThePhone() {
        openGbaMotion("tilt,gyro").use { s ->
            assertEquals("tilt + gyro reported", AvInfo.SENSOR_ACCEL or AvInfo.SENSOR_GYRO, s.avInfo().sensors)
            run(s, null)
            val rest = gba(s); report("no reading: $rest")
            assertTrue("the program runs", rest.passes > 10)
            assertTrue("ready bit", rest.ready)
            assertEquals("no reading = resting", 0x3A0, rest.x); assertEquals(0x3A0, rest.y)
            run(s, accel()); val flat = gba(s); report("flat: $flat")
            assertEquals(0x3A0, flat.x); assertEquals(0x3A0, flat.y)
            // +500 mg along screen x: tiltX = -4.903 m/s² * 2e8 = -9.807e8; >> 22 = -234 -> 0x3A0 + 234
            run(s, accel(x = 500)); val right = gba(s); report("x +500 mg: $right")
            near("x +500 mg", 0x3A0 + 234, right.x); assertEquals(0x3A0, right.y)
            run(s, accel(x = -500)); val left = gba(s); report("x -500 mg: $left")
            near("x -500 mg", 0x3A0 - 233, left.x)
            run(s, accel(y = 500)); val up = gba(s); report("y +500 mg: $up")
            near("y +500 mg", 0x3A0 - 233, up.y); assertEquals(0x3A0, up.x)
            run(s, accel(y = -1000)); val down = gba(s); report("y -1000 mg: $down")
            near("y -1000 mg", 0x3A0 + 468, down.y)
        }
    }

    @Test fun gbaGyroCartridgeFollowsTheTurningRate() {
        openGbaMotion("tilt,gyro").use { s ->
            run(s, gyro(0)); val still = gba(s); report("gyro 0: $still")
            near("still", 0x700, still.gyro, 1)
            // +90 °/s (counter-clockwise): gyroZ = -(pi/2) * 5.5e8 = -8.639e8; >> 21 = -412 -> 0x700 - 412
            run(s, gyro(90_000)); val ccw = gba(s); report("gyro +90 dps: $ccw")
            near("+90 dps", 0x700 - 412, ccw.gyro)
            run(s, gyro(-90_000)); val cw = gba(s); report("gyro -90 dps: $cw")
            near("-90 dps", 0x700 + 411, cw.gyro)
            run(s, null); val none = gba(s); report("gyro none: $none")
            near("no reading", 0x700, none.gyro, 1)
        }
    }

    @Test fun gbaWithoutSensorHardwareReportsNone() {
        openGbaMotion(null).use { s -> assertEquals(0, s.avInfo().sensors) }
        NativeCoreSession.open(CoreRegistry.MGBA).use { s ->
            assertEquals(CoreResult.OK, s.loadGame(asset("ga-test-gba.gba")))
            assertEquals(0, s.avInfo().sensors)
        }
        NativeCoreSession.open(CoreRegistry.MGBA).use { s ->
            assertEquals(CoreResult.OK, s.loadGame(asset("ga-test-gb.gb")))
            assertEquals(0, s.avInfo().sensors)
        }
    }

    @Test fun gbMbc7AccelerometerFollowsThePhone() {
        NativeCoreSession.open(CoreRegistry.MGBA).use { s ->
            assertEquals(CoreResult.OK, s.loadGame(asset("ga-test-gb-mbc7.gb")))
            assertEquals("MBC7 = accelerometer", AvInfo.SENSOR_ACCEL, s.avInfo().sensors)
            fun read(): Pair<Int, Int> {
                val b = s.readMemory(MemoryRegion.WORK_RAM, 0, 8)!!
                return (u8(b, 4) or (u8(b, 5) shl 8)) to (u8(b, 6) or (u8(b, 7) shl 8))
            }
            run(s, accel()); val flat = read(); report("mbc7 flat: $flat passes=${u8(s.readMemory(MemoryRegion.WORK_RAM, 0, 1)!!, 0)}")
            assertEquals(0x81D0 to 0x81D0, flat)
            // +500 mg x: -tiltX = 9.807e8; >> 21 = 467 -> 0x81D0 + 467
            run(s, accel(x = 500)); val right = read(); report("mbc7 x +500 mg: $right")
            near("mbc7 x", 0x81D0 + 467, right.first); assertEquals(0x81D0, right.second)
            run(s, accel(y = 500)); val up = read(); report("mbc7 y +500 mg: $up")
            near("mbc7 y", 0x81D0 - 468, up.second)
        }
    }
}
