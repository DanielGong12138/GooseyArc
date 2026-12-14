// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import xyz.goosegba.arc.core.model.Platform
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * Save-safety acceptance list (batch 4 supplement §1), one test per point. All data is synthetic;
 * failures are injected at every write step (write / fsync / read-back / rename) or as a simulated crash.
 */
class SaveSafetyTest {
    private lateinit var root: File
    private var now = 1_800_000_000_000L
    private val clock = { now }
    private val mock = CoreStamp("mock", "MockCore", "1.0.0", 1, isTestCore = true)

    @Before fun setUp() { root = Files.createTempDirectory("gasafety").toFile() }
    @After fun tearDown() { root.deleteRecursively() }

    private fun store(id: String = "g", faults: FaultInjector = FaultInjector.None) = GameDataStore(root, id, faults, clock)
    private fun bytes(seed: Int, n: Int = 2048) = ByteArray(n) { ((it * 13 + seed) and 0xFF).toByte() }
    private fun header(id: String = "g", p: Platform = Platform.GBA, core: CoreStamp = mock) = newStateHeader(id, "Game $id", p, core)
    private fun failAt(step: WriteStep, inDir: String? = null, noSpace: Boolean = false) = FaultInjector { s, target ->
        if (s == step && (inDir == null || target.parentFile?.name == inDir)) throw if (noSpace) NoSpaceException() else IOException("injected at $s")
    }
    private fun crashAt(step: WriteStep) = FaultInjector { s, _ -> if (s == step) throw SimulatedCrash(s) }
    private fun stateOf(s: GameDataStore, slot: Int) = (s.slots.load(slot, mock) as SlotLoad.Ok).file.state

    /** ① A damaged main file never overwrites the last good fall-back copy, however often it is saved over. */
    @Test fun p1_damagedMainNeverReplacesGoodFallback() {
        val s = store()
        s.slots.save(1, header(), bytes(1), ByteArray(0)); now += 1
        s.slots.save(1, header(), bytes(2), ByteArray(0)) // fall-back = 1, main = 2
        val main = File(s.dir, "states/slot-1.${StateContainer.EXTENSION}")
        main.writeBytes(ByteArray(100))                     // main destroyed
        // a failed save on top of it must not touch the fall-back either
        for (step in WriteStep.entries) {
            try { store(faults = failAt(step)).slots.save(1, header(), bytes(3), ByteArray(0)); fail() } catch (e: IOException) {}
            assertArrayEquals("$step", bytes(1), stateOf(s, 1))
        }
        now += 1
        s.slots.save(1, header(), bytes(4), ByteArray(0))  // successful save: damaged main is replaced, fall-back kept
        assertArrayEquals(bytes(4), stateOf(s, 1))
        main.writeBytes(ByteArray(5))
        assertArrayEquals(bytes(1), stateOf(s, 1))
    }

    /** ② A failed save state keeps the previous one, at every step and on a full disk. */
    @Test fun p2_failedSaveStateKeepsOriginal() {
        val s = store()
        s.slots.save(0, header(), bytes(1), ByteArray(0))
        for (step in WriteStep.entries) for (full in listOf(false, true)) {
            if (full && step != WriteStep.WRITE && step != WriteStep.SYNC) continue
            try { store(faults = failAt(step, noSpace = full)).slots.save(0, header(), bytes(9), ByteArray(0)); fail() } catch (e: IOException) {
                if (full) assertTrue(isNoSpace(e))
            }
            assertArrayEquals("$step full=$full", bytes(1), stateOf(s, 0))
            assertEquals(0, File(s.dir, "states").listFiles()!!.count { it.name.startsWith(AtomicFiles.TEMP_PREFIX) })
        }
    }

    /** ③ Old backups are cleaned up only after the new one is written and verified. */
    @Test fun p3_pruneOnlyAfterVerifiedNewBackup() {
        val s = store()
        repeat(5) { i -> now += 1000; s.backups.create(bytes(i), BackupSource.START) }
        val before = s.backups.list().map { it.id }
        for (step in WriteStep.entries) {
            now += 1000
            val r = store(faults = failAt(step, inDir = "backups")).backups.create(bytes(50 + step.ordinal), BackupSource.START)
            assertTrue("$step → $r", r is BackupResult.Failed)
            assertEquals("nothing pruned when $step failed", before, s.backups.list().map { it.id })
        }
        // a crash before the rename: no new backup, nothing pruned, the temp is removed next time
        try { store(faults = crashAt(WriteStep.RENAME)).backups.create(bytes(77), BackupSource.START); fail() } catch (e: SimulatedCrash) {}
        assertEquals(before, s.backups.list().map { it.id })
        now += 1000
        assertTrue(s.backups.create(bytes(78), BackupSource.START) is BackupResult.Created)
        assertEquals(5, s.backups.list().size)
        assertTrue("oldest dropped only now", before.last() !in s.backups.list().map { it.id })
        assertEquals(0, File(s.dir, "backups").listFiles()!!.count { it.name.startsWith(AtomicFiles.TEMP_PREFIX) })
    }

    /** ④ A full disk never damages existing data: SAV, states, backups, restore, import, reservation. */
    @Test fun p4_noSpaceNeverDamagesExisting() {
        val ok = store()
        ok.sav.write(bytes(1)); ok.slots.save(2, header(), bytes(2), ByteArray(0)); ok.backups.create(bytes(3), BackupSource.MANUAL)
        val full = store(faults = failAt(WriteStep.WRITE, noSpace = true))
        try { full.sav.write(bytes(9)); fail() } catch (e: IOException) { assertTrue(isNoSpace(e)) }
        try { full.slots.save(2, header(), bytes(9), ByteArray(0)); fail() } catch (e: IOException) { assertTrue(isNoSpace(e)) }
        assertTrue((full.backups.create(bytes(9), BackupSource.MANUAL) as BackupResult.Failed).noSpace)
        assertTrue(full.backups.restore(ok.backups.list().single(), full.sav, gameRunning = false) is RestoreResult.Failed)
        assertTrue((full.slots.import(5, ok.slots.exportBytes(2)!!) as SlotImport.Failed).noSpace)
        assertTrue(!full.slots.reserveEmpty(1000))
        assertArrayEquals(bytes(1), ok.sav.read())
        assertArrayEquals(bytes(2), stateOf(ok, 2))
        assertEquals(1, ok.backups.list().size); assertEquals(BackupHealth.OK, ok.backups.list().single().health)
    }

    /** ⑤ The process dying at any write step leaves the old data readable; the next session cleans up. */
    @Test fun p5_crashAtEveryStepRecovers() {
        val ok = store()
        ok.sav.write(bytes(1)); ok.slots.save(0, header(), bytes(2), ByteArray(0))
        for (step in WriteStep.entries) {
            val dying = store(faults = crashAt(step))
            runCatching { dying.sav.write(bytes(8)) }
            runCatching { dying.slots.save(0, header(), bytes(8), ByteArray(0)) }
            runCatching { dying.backups.create(bytes(8), BackupSource.MANUAL) }
            val next = store()
            next.cleanInterrupted()
            assertArrayEquals("$step", bytes(1), next.sav.read())
            assertArrayEquals("$step", bytes(2), stateOf(next, 0))
            assertTrue(next.backups.list().all { it.health == BackupHealth.OK })
            for (d in listOf("sav", "states", "backups")) {
                assertEquals("$step $d", 0, File(next.dir, d).listFiles()?.count { it.name.startsWith(AtomicFiles.TEMP_PREFIX) } ?: 0)
            }
        }
    }

    /** ⑥ Isolation by game, platform, core and core version. */
    @Test fun p6_isolation() {
        val a = store("a"); val b = store("b")
        a.slots.save(0, header("a"), bytes(1), ByteArray(0)); a.sav.write(bytes(2))
        assertTrue(b.slots.load(0, mock) is SlotLoad.Empty)
        assertTrue(b.sav.read() == null)
        assertTrue(b.slots.import(0, a.slots.exportBytes(0)!!) is SlotImport.OtherGame)
        // platform: a GB snapshot is never loaded into the same id running as GBC
        a.slots.save(1, header("a", Platform.GB), bytes(3), ByteArray(0))
        assertTrue((a.slots.load(1, mock, Platform.GBC) as SlotLoad.Incompatible).compat is StateCompat.OtherPlatform)
        assertTrue(a.slots.load(1, mock, Platform.GB) is SlotLoad.Ok)
        // core / core version / test core vs real core
        assertTrue((a.slots.load(0, CoreStamp("real", "Real", "1.0.0", 1, false)) as SlotLoad.Incompatible).compat is StateCompat.OtherCore)
        assertTrue((a.slots.load(0, mock.copy(version = "1.0.1")) as SlotLoad.Incompatible).compat is StateCompat.OtherCoreVersion)
        assertTrue((a.slots.load(0, mock.copy(isTestCore = false)) as SlotLoad.Incompatible).compat is StateCompat.OtherCore)
    }

    /** ⑦ A failed restore keeps the data as it was before the restore (staging, protection and rename failures). */
    /** Found in the editor phase-2 full run: a reader on another store instance must never fail while a slot rotates. */
    @Test fun p8_readingWhileAnotherInstanceSavesNeverThrows() {
        val writer = store(); val reader = store()
        writer.slots.save(0, header(), bytes(1), ByteArray(0))
        var failure: Throwable? = null
        val t = Thread { try { repeat(300) { i -> writer.slots.save(0, header(), bytes(i % 7 + 1), ByteArray(0)); now += 1 } } catch (e: Throwable) { failure = e } }
        t.start()
        while (t.isAlive) assertNotNull("a slot that exists is always readable (main or fall-back)", reader.slots.info(0).state)
        t.join()
        assertNull(failure)
    }

    @Test fun p7_failedRestoreKeepsPreRestoreData() {
        val s = store()
        s.sav.write(bytes(1)); s.backups.create(bytes(1), BackupSource.START); now += 1000
        s.sav.write(bytes(2))
        val b = s.backups.list().single()
        // staging copy fails
        assertTrue(store(faults = failAt(WriteStep.VERIFY, inDir = "sav")).backups.restore(b, s.sav, false) is RestoreResult.Failed)
        assertArrayEquals(bytes(2), s.sav.read())
        // protecting the current SAV fails → nothing done
        assertTrue(store(faults = failAt(WriteStep.WRITE, inDir = "backups", noSpace = true)).backups.restore(b, s.sav, false) is RestoreResult.ProtectFailed)
        assertArrayEquals(bytes(2), s.sav.read())
        // the final rename fails → current SAV still intact
        now += 1000
        assertTrue(store(faults = failAt(WriteStep.RENAME, inDir = "sav")).backups.restore(b, s.sav, false) is RestoreResult.Failed)
        assertArrayEquals(bytes(2), s.sav.read())
        assertEquals(0, File(s.dir, "sav").listFiles()!!.count { it.name.startsWith(AtomicFiles.TEMP_PREFIX) })
        // and a successful restore still works afterwards
        assertEquals(RestoreResult.Restored, s.backups.restore(b, s.sav, false))
        assertArrayEquals(bytes(1), s.sav.read())
    }

    /** ⑧ Re-ordering never changes which snapshot a slot id holds (nor its checksum). */
    @Test fun p8_reorderKeepsIdentity() {
        val s = store()
        for (i in 0 until SlotStore.COUNT) { now += 1; s.slots.save(i, header(), bytes(i), ByteArray(0)) }
        val hashes = (0 until SlotStore.COUNT).associateWith { sha256(stateOf(s, it)) }
        val orders = listOf((9 downTo 0).toList(), listOf(3, 1, 4, 0, 5, 9, 2, 6, 8, 7), (0 until 10).toList())
        for (o in orders) {
            assertTrue(s.slots.setOrder(o))
            assertEquals(o, s.slots.displayOrder())
            for (i in 0 until SlotStore.COUNT) {
                assertEquals(hashes[i], sha256(stateOf(s, i)))
                assertEquals(i, (s.slots.load(i, mock) as SlotLoad.Ok).file.header.slot)
            }
        }
    }
}
