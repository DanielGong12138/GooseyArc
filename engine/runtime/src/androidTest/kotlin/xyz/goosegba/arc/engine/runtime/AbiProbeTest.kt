// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.engine.runtime

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import xyz.goosegba.arc.engine.api.CoreRegistry
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** JNI entry of the debug-only probe (engine/runtime/src/main/cpp/abi_probe.cpp, in libga_runtime of Debug builds). */
object AbiProbe {
    init { System.loadLibrary("ga_runtime") }
    @JvmStatic external fun nativeProbe(lib: String, rom: ByteArray, newHost: Boolean, tail: ByteArray, frames: Int, memOffset: Int, out: IntArray)
}

/**
 * D-127 §七: D-126 old/new host and core combinations, run against the real libraries. The core is driven through
 * ga_core_api directly (no NativeCoreSession: that is always the new host). An old host is played by passing the
 * pre-D-126 sizes and not sending GA_OPT_HOST_MOTION; its bytes after the old structures are filled with a strong
 * motion (+500 mg x, valid) that a core reading past the old size would show in the test program.
 */
@RunWith(AndroidJUnit4::class)
class AbiProbeTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().context
    private fun asset(name: String) = ctx.assets.open(name).use { it.readBytes() }
    private fun report(m: String) = InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "GA-abi $m\n") })

    /** The D-126 fields as bytes (ga_input_state from offset 16): accel x/y/z, motion_valid, gyro x/y/z. */
    private fun tail(ax: Int, ay: Int, az: Int, valid: Boolean, gz: Int = 0) = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
        .putShort(ax.toShort()).putShort(ay.toShort()).putShort(az.toShort()).putShort(if (valid) 1 else 0)
        .putInt(0).putInt(0).putInt(gz).array()

    private data class R(val intact: Boolean, val sensors: Int, val x: Int, val y: Int, val run: Int, val load: Int)
    private fun probe(lib: String, rom: String, newHost: Boolean, t: ByteArray, frames: Int = 8, mem: Int = 4): R {
        // D-133 round 2 (H-5): like the formal path (NativeCoreSession.open), the library is loaded by name first
        runCatching { System.loadLibrary(lib) }
        val o = IntArray(6); AbiProbe.nativeProbe(lib, asset(rom), newHost, t, frames, mem, o)
        return R(o[0] == 1, o[1], o[2], o[3], o[4], o[5]).also { report("$lib $rom newHost=$newHost -> $it") }
    }

    private val mgba = CoreRegistry.MGBA.libraryName
    private val mock = CoreRegistry.MOCK.libraryName
    private val strong = tail(500, 0, 1000, true)

    @Test fun a01_newHostNewCore_sensorsAndMotion() {
        val r = probe(mgba, "ga-test-gb-mbc7.gb", true, strong)
        assertEquals(0, r.load); assertEquals(0, r.run)
        assertEquals("nothing written past sizeof(ga_av_info)", true, r.intact)
        assertEquals("MBC7 reported", 1, r.sensors)
        assertEquals("motion reaches the program", 0x81D0 + 467, r.x)
    }

    @Test fun a02_oldHostNewCore_noAccessPastOldSizes() {
        val r = probe(mgba, "ga-test-gb-mbc7.gb", false, strong)
        assertEquals(0, r.load); assertEquals(0, r.run)
        assertEquals("nothing written past the old 32-byte ga_av_info", true, r.intact)
        assertEquals("the bytes after the old ga_input_state are not read: program at rest", 0x81D0 to 0x81D0, r.x to r.y)
    }

    @Test fun a03_newHostCoreWithoutSensors_mock() {
        val r = probe(mock, "ga-test-gb-mbc7.gb", true, strong, frames = 2, mem = 0)
        assertEquals("nothing written past sizeof(ga_av_info)", true, r.intact)
        assertEquals("no sensors from a core that does not know them", 0, r.sensors)
    }

    @Test fun a04_invalidOrMissingData_isRest() {
        assertEquals("motion_valid = 0 ignored", 0x81D0 to 0x81D0, probe(mgba, "ga-test-gb-mbc7.gb", true, tail(500, 500, 1000, false)).let { it.x to it.y })
        assertEquals("no reading (all zero) = rest", 0x81D0 to 0x81D0, probe(mgba, "ga-test-gb-mbc7.gb", true, ByteArray(20)).let { it.x to it.y })
    }

    @Test fun a05_gameWithoutSensorHardware_reportsNone() {
        val r = probe(mgba, "ga-test-gba.gba", true, strong)
        assertEquals(0, r.load); assertEquals(true, r.intact); assertEquals(0, r.sensors)
    }

    private val melonds = CoreRegistry.MELONDS.libraryName

    /** D-133 round 2 (H-5): the melonDS library through the probe, as a new and as an old host. */
    @Test fun a06_melonDs_newAndOldHost() {
        val n = probe(melonds, "ga-test-nds.nds", true, strong, frames = 4, mem = 0)
        assertEquals(0, n.load); assertEquals(0, n.run)
        assertEquals("nothing written past sizeof(ga_av_info)", true, n.intact)
        assertEquals("NDS: no motion sensor", 0, n.sensors)
        val o = probe(melonds, "ga-test-nds.nds", false, strong, frames = 4, mem = 0)
        assertEquals(0, o.load); assertEquals(0, o.run)
        assertEquals("nothing written past the old 32-byte ga_av_info", true, o.intact)
    }

    /** D-133 round 2 (H-5): the probe uses the formal checks: a library without the table is refused before any call. */
    @Test fun a07_libraryWithoutTable_isRefusedLikeTheFormalPath() {
        val r = probe("ga_runtime", "ga-test-nds.nds", true, strong, frames = 1, mem = 0)
        assertEquals("kErrAbiMismatch, nothing called", -100, r.load)
        assertEquals(-999, r.run)
        val missing = probe("ga_no_such_core", "ga-test-nds.nds", true, strong, frames = 1, mem = 0)
        assertEquals("kErrLoadFailed", -101, missing.load)
    }

    /** D-133 round 2 (H-5): the probe takes the same single-instance slot as a session. */
    @Test fun a08_probeWhileASessionIsOpen_isRefused() {
        val s = NativeCoreSession.open(CoreRegistry.MOCK)
        try {
            val r = probe(melonds, "ga-test-nds.nds", true, strong, frames = 1, mem = 0)
            assertEquals("GA_ERR_STATE: a core is already open", -3, r.load)
        } finally { s.close() }
        assertEquals("free again after the session closed", 0, probe(melonds, "ga-test-nds.nds", true, strong, frames = 1, mem = 0).load)
    }
}
