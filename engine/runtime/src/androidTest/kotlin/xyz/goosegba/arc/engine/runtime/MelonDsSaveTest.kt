// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.engine.runtime

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import xyz.goosegba.arc.engine.api.Buttons
import xyz.goosegba.arc.engine.api.CoreRegistry
import xyz.goosegba.arc.engine.api.CoreResult
import xyz.goosegba.arc.engine.api.InputState
import xyz.goosegba.arc.engine.api.MemoryRegion

/**
 * D-133 §八: the cartridge save (8 KiB EEPROM of the self-made test program) through the formal ABI: written by the
 * program over AUXSPI, reported dirty, collected, flushed, loaded back into a fresh session (raw .sav bytes, the
 * import / export format), and the upstream behaviour the host save design is built on: a save state carries the
 * cartridge save memory and replaces it on load.
 */
@RunWith(AndroidJUnit4::class)
class MelonDsSaveTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().context
    private val rom by lazy { ctx.assets.open("ga-test-nds.nds").use { it.readBytes() } }

    private fun open() = NativeCoreSession.open(CoreRegistry.MELONDS).also { assertEquals(CoreResult.OK, it.loadGame(rom)) }
    private fun run(s: NativeCoreSession, n: Int, b: Int = 0) = repeat(n) { assertEquals(CoreResult.OK, s.runFrame(InputState(buttons = b))) }
    private fun counter(s: NativeCoreSession): Int {
        val b = s.readMemory(MemoryRegion.WORK_RAM, 0x200100, 20)!!
        val bb = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x39544147, bb.getInt(0))
        return bb.getInt(12)
    }
    private fun pressStart(s: NativeCoreSession) { run(s, 2, Buttons.START); run(s, 3) }
    private fun savCount(sav: ByteArray): Int {
        assertArrayEquals("GATS".toByteArray(), sav.copyOfRange(0, 4))
        return java.nio.ByteBuffer.wrap(sav, 4, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
    }

    @Test fun cartridgeSaveIsWrittenReportedAndFlushed() {
        open().use { s ->
            val empty = s.saveRam()
            assertNotNull(empty)
            assertEquals("64 kbit EEPROM", 8192, empty!!.size)
            run(s, 60)
            assertFalse("nothing written yet", s.saveRamDirty())
            assertEquals(0, counter(s))
            pressStart(s)
            assertEquals(1, counter(s))
            assertTrue("the program wrote its save", s.saveRamDirty())
            assertEquals(CoreResult.OK, s.flushSave())
            val sav = s.saveRam()!!
            assertEquals(1, savCount(sav))
            assertArrayEquals("save memory region = save RAM", sav, s.readMemory(MemoryRegion.SAVE_RAM, 0, 8192))
            s.markSaveRamClean()
            assertFalse(s.saveRamDirty())
            pressStart(s)
            assertTrue(s.saveRamDirty())
            assertEquals(2, savCount(s.saveRam()!!))
        }
    }

    @Test fun dualScreenTransferMatchesLegacyAfterSaveAndSnapshotStaysIndependent() {
        fun capture(bgrx: String): IntArray = open().use { s ->
            assertEquals(CoreResult.OK, s.setOption("ga.host.bgrx", bgrx))
            run(s, 30)
            pressStart(s)
            val sav = s.saveRam()!!
            val copy = sav.copyOf()
            pressStart(s)
            assertEquals(2, savCount(s.saveRam()!!))
            assertEquals(1, savCount(sav))
            assertArrayEquals(copy, sav)
            val pixels = IntArray(256 * 384)
            assertEquals(pixels.size, s.readFrame(pixels))
            assertTrue(pixels.all { it ushr 24 == 255 })
            pixels
        }
        assertArrayEquals(capture("0"), capture("1"))
    }

    @Test fun rawSavLoadsIntoANewSessionAndWrongSizesAreRefused() {
        val sav = open().use { s -> run(s, 30); repeat(3) { pressStart(s) }; s.saveRam()!! }
        assertEquals(3, savCount(sav))
        open().use { s ->
            assertEquals(CoreResult.INVALID, s.loadSaveRam(ByteArray(8191)))
            assertEquals(CoreResult.INVALID, s.loadSaveRam(ByteArray(16384)))
            // host order: load_game, then the stored SAV, then the first frame (GameSession.onCoreLoaded)
            assertEquals(CoreResult.OK, s.loadSaveRam(sav))
            assertFalse("what was just loaded is not dirty", s.saveRamDirty())
            run(s, 30)
            assertEquals("the program read the imported save at boot", 3, counter(s))
            pressStart(s)
            assertEquals(4, savCount(s.saveRam()!!))
        }
    }

    /**
     * The upstream behaviour (CartRetail::DoSavestate) the host design answers: an older save state brings its older
     * cartridge save back and reports it as a write (dirty), so the host would write it to disk. GameSession therefore
     * flushes the current SAV and keeps a BEFORE_STATE_LOAD backup before every state load (D-133).
     */
    @Test fun loadingAnOlderStateRollsTheCartridgeSaveBack() {
        open().use { s ->
            run(s, 30); pressStart(s)
            val old = s.saveState()!!
            assertEquals(1, savCount(s.saveRam()!!))
            pressStart(s); pressStart(s)
            assertEquals(3, savCount(s.saveRam()!!))
            s.markSaveRamClean()
            assertEquals(CoreResult.OK, s.loadState(old))
            assertEquals("state brought the older cartridge save back", 1, savCount(s.saveRam()!!))
            assertTrue("and reported it as written", s.saveRamDirty())
            Log.i("GA-melonds", "state load replaced the cartridge save 3 -> 1 (dirty)")
            // a refused state leaves the newer cartridge save untouched
            pressStart(s)
            assertEquals(2, savCount(s.saveRam()!!))
            s.markSaveRamClean()
            assertEquals(CoreResult.INVALID, s.loadState(old.copyOf(old.size - 1)))
            assertEquals(2, savCount(s.saveRam()!!))
            assertFalse(s.saveRamDirty())
        }
    }
}
