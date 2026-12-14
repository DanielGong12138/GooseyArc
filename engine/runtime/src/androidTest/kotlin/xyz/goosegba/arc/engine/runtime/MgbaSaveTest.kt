// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.engine.runtime

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import xyz.goosegba.arc.engine.api.Buttons
import xyz.goosegba.arc.engine.api.CoreRegistry
import xyz.goosegba.arc.engine.api.CoreResult
import xyz.goosegba.arc.engine.api.InputState

/**
 * M-2 (D-123 §11): cartridge saves on the REAL mGBA core, with the self-made save test programs from
 * tools/make_code_test_roms.py (no game, no BIOS). Each program on start: save[0] += 1 (fresh memory is 0xFF, so the
 * first start stores 0x00), save[1] = 0x47; while running A -> save[2] = 0x5A, B -> save[2] = 0xA5.
 * "Reopen" = a new core session that gets the bytes of the old one through loadSaveRam, the same path the host uses
 * after a process restart (the host-side file handling is MockCore-tested; here only the core side is checked).
 * Internal development only (D-078); real core only in debug builds.
 */
@RunWith(AndroidJUnit4::class)
class MgbaSaveTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().context
    private fun asset(name: String) = ctx.assets.open(name).use { it.readBytes() }
    private fun run(s: NativeCoreSession, buttons: Int = 0, frames: Int = 10) =
        repeat(frames) { assertEquals(CoreResult.OK, s.runFrame(InputState(buttons = buttons))) }
    private fun sav(s: NativeCoreSession): ByteArray = s.saveRam() ?: throw AssertionError("no save memory")
    private fun u(b: Byte) = b.toInt() and 0xFF
    private fun open(rom: String, saveType: String? = null, data: ByteArray? = null): NativeCoreSession {
        val s = NativeCoreSession.open(CoreRegistry.MGBA)
        if (saveType != null) assertEquals(CoreResult.OK, s.setOption("gba.saveType", saveType))
        assertEquals(CoreResult.OK, s.loadGame(asset(rom)))
        if (data != null) assertEquals(CoreResult.OK, s.loadSaveRam(data))
        return s
    }

    /** Writes, dirty flag, A marker, then a second session continues from the saved bytes. Returns the log line. */
    private fun writeAndReopen(rom: String, size: Int, saveType: String? = null): String {
        val first: ByteArray
        open(rom, saveType).use { s ->
            run(s)
            val d = sav(s)
            assertEquals("$rom save size", size, d.size)
            assertEquals("$rom first start stores 0x00", 0x00, u(d[0]))
            assertEquals("$rom marker", 0x47, u(d[1]))
            assertEquals("$rom untouched byte", 0xFF, u(d[2]))
            assertTrue("$rom dirty after the program wrote", s.saveRamDirty())
            s.markSaveRamClean()
            assertFalse("$rom clean after mark", s.saveRamDirty())
            run(s, Buttons.A, 5)
            assertEquals("$rom A marker", 0x5A, u(sav(s)[2]))
            assertTrue("$rom dirty after A", s.saveRamDirty())
            s.markSaveRamClean()
            run(s, 0, 20)
            assertFalse("$rom no writes while idle", s.saveRamDirty())
            first = sav(s)
        }
        open(rom, saveType, first).use { s ->
            assertFalse("$rom clean right after loadSaveRam", s.saveRamDirty())
            run(s)
            val d = sav(s)
            assertEquals("$rom second start counts on", 0x01, u(d[0]))
            assertEquals("$rom A marker kept", 0x5A, u(d[2]))
            run(s, Buttons.B, 5)
            assertEquals("$rom B marker", 0xA5, u(sav(s)[2]))
        }
        return "$rom size=$size type=${saveType ?: "auto"} ok"
    }

    @Test fun s01_gbaSramDetectedWrittenAndReopened() { Log.i("GA-m2", writeAndReopen("ga-test-gba-sram.gba", 32 * 1024)) }

    @Test fun s02_gbaFlashDetected() { Log.i("GA-m2", writeAndReopen("ga-test-gba-flash.gba", 64 * 1024)) }

    @Test fun s03_gbaFlash1mChosen() { Log.i("GA-m2", writeAndReopen("ga-test-gba-flash.gba", 128 * 1024, "flash1m")) }

    @Test fun s04_gbMbc1BatterySave() { Log.i("GA-m2", writeAndReopen("ga-test-gb-save.gb", 8 * 1024)) }

    /** Other choices: forced SRAM on the flash program, EEPROM sizes, none, bad values. */
    @Test fun s05_saveTypeOptions() {
        NativeCoreSession.open(CoreRegistry.MGBA).use { s ->
            assertEquals(CoreResult.INVALID, s.setOption("gba.saveType", "floppy"))
            assertEquals(CoreResult.UNSUPPORTED, s.setOption("gba.unknown", "x"))
        }
        open("ga-test-gba-flash.gba", "sram").use { s ->
            run(s)
            val d = sav(s)
            assertEquals("forced SRAM size", 32 * 1024, d.size)
            assertEquals("forced SRAM: the program's byte writes land directly", 0x00, u(d[0]))
            assertEquals("forced SRAM: the flash command bytes are plain data", 0x55, u(d[0x2AAA]))
        }
        open("ga-test-gba-sram.gba", "eeprom512").use { s ->
            run(s)
            val d = sav(s)
            assertEquals("EEPROM 512 size", 512, d.size)
            assertTrue("EEPROM: SRAM-area writes do not reach it", d.all { u(it) == 0xFF })
        }
        open("ga-test-gba-sram.gba", "eeprom").use { s ->
            run(s)
            assertEquals("EEPROM 8K size", 8 * 1024, sav(s).size)
        }
        open("ga-test-gba-sram.gba", "none").use { s ->
            run(s)
            val n = s.saveRam()?.size ?: 0
            Log.i("GA-m2", "none: save size $n")
            assertTrue("none: nothing stored ($n)", s.saveRam()?.all { u(it) == 0xFF } ?: true)
        }
        // switching while running: GB ignores the option, GBA re-creates the save memory for the new type
        open("ga-test-gb-save.gb", "flash1m").use { s -> run(s); assertEquals("GB ignores gba.saveType", 8 * 1024, sav(s).size) }
        open("ga-test-gba-sram.gba").use { s ->
            run(s)
            assertEquals(CoreResult.OK, s.setOption("gba.saveType", "flash512"))
            assertEquals("switched to flash 512", 64 * 1024, sav(s).size)
        }
    }

    /** A save state taken before a save write, loaded after it: does the cartridge save go back too? (matrix §2 #2) */
    @Test fun s06_stateLoadDoesNotRollBackSave() {
        open("ga-test-gba-sram.gba").use { s ->
            run(s)
            val st = s.saveState() ?: throw AssertionError("no state")
            assertEquals(0xFF, u(sav(s)[2]))
            run(s, Buttons.A, 5)
            assertEquals(0x5A, u(sav(s)[2]))
            assertEquals(CoreResult.OK, s.loadState(st))
            run(s, 0, 3)
            val after = u(sav(s)[2])
            Log.i("GA-m2", "GBA SRAM after state load: save[2]=0x${after.toString(16)} (0x5a = not rolled back)")
            assertEquals("mGBA: loading a state keeps the newer cartridge save", 0x5A, after)
        }
        open("ga-test-gb-save.gb").use { s ->
            run(s)
            val st = s.saveState()!!
            run(s, Buttons.A, 5)
            assertEquals(CoreResult.OK, s.loadState(st))
            run(s, 0, 3)
            val after = u(sav(s)[2])
            Log.i("GA-m2", "GB MBC1 after state load: save[2]=0x${after.toString(16)}")
            assertEquals("GB: loading a state keeps the newer cartridge save", 0x5A, after)
        }
    }

    /** Reset: the save stays, the program starts again (counter + 1). */
    @Test fun s07_resetKeepsSave() {
        for ((rom, size) in listOf("ga-test-gba-sram.gba" to 32 * 1024, "ga-test-gba-flash.gba" to 64 * 1024, "ga-test-gb-save.gb" to 8 * 1024)) {
            open(rom).use { s ->
                assertTrue("$rom supports reset", s.supportsReset())
                run(s)
                run(s, Buttons.A, 5)
                assertEquals(CoreResult.OK, s.reset())
                run(s)
                val d = sav(s)
                assertEquals("$rom size after reset", size, d.size)
                assertEquals("$rom restarted: counter 1", 0x01, u(d[0]))
                assertEquals("$rom marker kept over reset", 0x5A, u(d[2]))
            }
        }
    }

    /** Game switch inside one session and across sessions: no save leaks from one game into the other. */
    @Test fun s08_gameSwitchKeepsSavesApart() {
        val gba: ByteArray
        NativeCoreSession.open(CoreRegistry.MGBA).use { s ->
            assertEquals(CoreResult.OK, s.loadGame(asset("ga-test-gba-sram.gba")))
            run(s); run(s, Buttons.A, 5)
            gba = sav(s)
            assertEquals(CoreResult.OK, s.loadGame(asset("ga-test-gb-save.gb")))
            run(s)
            val gb = sav(s)
            assertEquals("GB save is its own (fresh)", 8 * 1024, gb.size)
            assertEquals("GB fresh counter", 0x00, u(gb[0]))
            assertEquals("GB has no A marker from the GBA game", 0xFF, u(gb[2]))
            assertEquals(CoreResult.OK, s.loadGame(asset("ga-test-gba-sram.gba")))
            assertEquals(CoreResult.OK, s.loadSaveRam(gba))
            run(s)
            val d = sav(s)
            assertEquals("GBA continues", 0x01, u(d[0]))
            assertEquals("GBA marker", 0x5A, u(d[2]))
        }
        open("ga-test-gba-flash.gba").use { s -> run(s); assertEquals("a different GBA game starts fresh", 0x00, u(sav(s)[0])) }
    }

    /** Host-imported bytes must survive the last EEPROM address and a different core in between. */
    @Test fun eepromReopenAcrossDsSession() {
        for ((type, size) in listOf("eeprom512" to 512, "eeprom" to 8192)) {
            val expected = ByteArray(size) { (it * 31 + it / 256).toByte() }
            val snapshot = open("ga-test-gba-sram.gba", type, expected.copyOf()).use { gba ->
                run(gba)
                sav(gba).also { org.junit.Assert.assertArrayEquals(expected, it) }
            }
            NativeCoreSession.open(CoreRegistry.MELONDS).use { ds ->
                assertEquals(CoreResult.OK, ds.loadGame(asset("ga-test-nds.nds")))
                run(ds)
            }
            open("ga-test-gba-sram.gba", type, snapshot).use { gba ->
                run(gba)
                org.junit.Assert.assertArrayEquals(expected, sav(gba))
            }
        }
    }
}
