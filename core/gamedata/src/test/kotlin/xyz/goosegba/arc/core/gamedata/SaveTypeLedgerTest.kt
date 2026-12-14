// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import xyz.goosegba.arc.core.model.Platform
import java.io.File
import java.nio.file.Files

/** D-125 §十三 (M8-NOTE-01): the save type each snapshot was made under. All data is synthetic. */
class SaveTypeLedgerTest {
    private lateinit var root: File
    private var now = 1_700_000_000_000L
    private val mgba = CoreStamp("mgba", "mGBA", "0.10.5", 1, isTestCore = false)

    @Before fun setUp() { root = Files.createTempDirectory("ledger").toFile() }
    @After fun tearDown() { root.deleteRecursively() }

    private fun store() = GameDataStore(root, "game-a", FaultInjector.None) { now }
    private fun header() = newStateHeader("game-a", "Test game", Platform.GBA, mgba)
    private fun bytes(seed: Int) = ByteArray(256) { (it + seed).toByte() }
    private fun setType(d: GameDataStore, t: GbaSaveType) = d.prefs.set(PrefsStore.GBA_SAVE_TYPE, t.name.takeIf { t != GbaSaveType.AUTO })
    private fun changeType(d: GameDataStore, to: GbaSaveType) {
        val from = d.saveTypes.current()
        d.saveTypes.beforeTypeChange(d.snapshotIds(), from, to)
        setType(d, to)
    }

    @Test fun snapshotsMadeBeforeAChangeAreMarked_newOnesAreNot() {
        val d = store()
        val old = d.slots.save(1, header(), bytes(1), ByteArray(0))
        changeType(d, GbaSaveType.FLASH_128K)
        assertEquals(GbaSaveType.AUTO, d.saveTypes.mismatch(old.stableId))
        now += 1000
        val fresh = d.slots.save(2, header(), bytes(2), ByteArray(0))
        assertNull("made under the current type", d.saveTypes.mismatch(fresh.stableId))
    }

    @Test fun continuePointIsMarkedToo() {
        val d = store()
        d.resume.write(StateFile(header(), bytes(3), ByteArray(0)))
        val id = (d.resume.read() as StateDecode.Ok).file.header.stableId
        setType(d, GbaSaveType.SRAM_32K)
        changeType(d, GbaSaveType.EEPROM_8K)
        assertEquals(GbaSaveType.SRAM_32K, d.saveTypes.mismatch(id))
    }

    @Test fun changingBackMakesThemMatchAgain_andAThirdTypeKeepsTheFirstRecord() {
        val d = store()
        setType(d, GbaSaveType.SRAM_32K)
        val s = d.slots.save(1, header(), bytes(1), ByteArray(0))
        changeType(d, GbaSaveType.FLASH_64K)
        assertEquals(GbaSaveType.SRAM_32K, d.saveTypes.mismatch(s.stableId))
        changeType(d, GbaSaveType.FLASH_128K)
        assertEquals("still the type it was made under", GbaSaveType.SRAM_32K, d.saveTypes.mismatch(s.stableId))
        changeType(d, GbaSaveType.SRAM_32K)
        assertNull("back to its own type", d.saveTypes.mismatch(s.stableId))
        assertNull(d.saveTypes.typeOf(s.stableId))
    }

    @Test fun recordForARunOnAnOlderType() {
        val d = store()
        setType(d, GbaSaveType.FLASH_128K)
        d.saveTypes.record("s-x", GbaSaveType.SRAM_32K)
        assertEquals(GbaSaveType.SRAM_32K, d.saveTypes.mismatch("s-x"))
        d.saveTypes.record("s-y", GbaSaveType.FLASH_128K)
        assertNull("same as the setting: nothing stored", d.saveTypes.typeOf("s-y"))
    }

    @Test fun entriesOfDeletedSnapshotsAreDropped() {
        val d = store()
        val s = d.slots.save(1, header(), bytes(1), ByteArray(0))
        changeType(d, GbaSaveType.SRAM_32K)
        assertTrue(d.saveTypes.all().containsKey(s.stableId))
        d.slots.delete(1)
        assertTrue(d.slots.headers().none { it.stableId == s.stableId })
        changeType(d, GbaSaveType.FLASH_64K)
        assertTrue("dropped with the next change", s.stableId !in d.saveTypes.all())
    }

    @Test fun keepOldContinuePoint_goesToTheFirstEmptySlot_namedAndStillMarked_nothingDeleted() {
        val d = store()
        d.slots.save(1, header(), bytes(1), ByteArray(0))
        val held = StateFile(header().copy(kind = SaveKind.RESUME), bytes(7), byteArrayOf(9))
        d.resume.write(held)
        setType(d, GbaSaveType.SRAM_32K)
        changeType(d, GbaSaveType.FLASH_128K)
        val slot = d.keepOldContinuePoint(held, "修改存档类型前的继续点", GbaSaveType.SRAM_32K)
        assertEquals("slot 0 (quick save) and the used slot 1 are skipped", 2, slot)
        val h = d.slots.info(2).state!!
        assertEquals(GbaSaveType.SRAM_32K, d.saveTypes.mismatch(h.stableId))
        assertEquals("修改存档类型前的继续点", d.vault.entry(h.stableId)?.name)
        assertArrayEquals(bytes(7), (d.slots.load(2, mgba, Platform.GBA) as SlotLoad.Ok).file.state)
        assertTrue("the continue point itself is untouched", d.resume.exists())
    }

    @Test fun keepOldContinuePoint_withNoEmptySlotKeepsAFile() {
        val d = store()
        for (i in 1 until SlotStore.COUNT) d.slots.save(i, header(), bytes(i), ByteArray(0))
        val held = StateFile(header().copy(kind = SaveKind.RESUME), bytes(7), ByteArray(0))
        // ASSERTION-CHANGE-D127-01: was one fixed file resume/before-type-change.gadevstate. A second type change with
        // no free slot then replaced the first kept copy (D-127 §八 audit). The standard is kept (the continue point is
        // kept as a file, bytes intact) and made stricter: every kept copy is its own file, an earlier one survives.
        // The old implementation fails the second half of this test (one file only, holding bytes(8)).
        assertEquals(-1, d.keepOldContinuePoint(held, "x", GbaSaveType.SRAM_32K))
        val held2 = StateFile(header().copy(kind = SaveKind.RESUME), bytes(8), ByteArray(0))
        assertEquals(-1, d.keepOldContinuePoint(held2, "x", GbaSaveType.FLASH_64K))
        val kept = File(d.dir, "resume").listFiles { f -> f.name.startsWith("before-type-change") }!!.sortedBy { it.name }
        assertEquals("two kept copies", 2, kept.size)
        assertEquals(setOf(bytes(7).toList(), bytes(8).toList()), kept.map { (StateContainer.decode(it.readBytes()) as StateDecode.Ok).file.state.toList() }.toSet())
    }

    /** D-127 §八: type changed back and forth several times; every snapshot keeps the type it was made under. */
    @Test fun repeatedChanges_eachSnapshotKeepsItsOwnType() {
        val d = store()
        setType(d, GbaSaveType.AUTO)
        val a = d.slots.save(1, header(), bytes(1), ByteArray(0))            // made under AUTO
        changeType(d, GbaSaveType.SRAM_32K)
        val b = d.slots.save(2, header(), bytes(2), ByteArray(0))            // made under SRAM
        changeType(d, GbaSaveType.FLASH_128K)
        changeType(d, GbaSaveType.SRAM_32K)
        assertEquals(GbaSaveType.AUTO, d.saveTypes.mismatch(a.stableId))
        assertEquals(null, d.saveTypes.mismatch(b.stableId))
        changeType(d, GbaSaveType.AUTO)
        assertEquals(null, d.saveTypes.mismatch(a.stableId))
        assertEquals(GbaSaveType.SRAM_32K, d.saveTypes.mismatch(b.stableId))
        assertEquals("the player's setting is never changed by the ledger", null, d.prefs[PrefsStore.GBA_SAVE_TYPE])
    }

    /** D-127 §八: data from before the ledger existed (no gbaStateTypes key): nothing is assumed until the first change. */
    @Test fun oldConfigWithoutLedger_migratesAtTheFirstChange() {
        val d = store()
        setType(d, GbaSaveType.SRAM_32K)
        val a = d.slots.save(1, header(), bytes(1), ByteArray(0))
        d.prefs.set(SaveTypeLedger.KEY, null) // as written by a version without the ledger
        assertEquals(null, d.saveTypes.mismatch(a.stableId))
        changeType(d, GbaSaveType.FLASH_64K)
        assertEquals(GbaSaveType.SRAM_32K, d.saveTypes.mismatch(a.stableId))
    }

    @Test fun encodingRoundTrip_ignoresJunk() {
        val m = mapOf("s-a" to GbaSaveType.SRAM_32K, "h-0123" to GbaSaveType.EEPROM_512)
        assertEquals(m, SaveTypeLedger.decode(SaveTypeLedger.encode(m)))
        assertEquals(mapOf("s-a" to GbaSaveType.SRAM_32K), SaveTypeLedger.decode("s-a:SRAM_32K,broken,s-b:NOT_A_TYPE,:SRAM_32K"))
    }
}
