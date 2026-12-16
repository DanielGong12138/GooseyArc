// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/** SAVE_SPEC rules, normal and failure paths (batch 4 §5–§9, §14). All data is synthetic. */
class GameDataTest {
    private lateinit var root: File
    private var now = 1_700_000_000_000L
    private val clock = { now }
    private val mock = CoreStamp("mock", "MockCore", "1.0.0", 1, isTestCore = true)

    @Before fun setUp() { root = Files.createTempDirectory("gadata").toFile() }
    @After fun tearDown() { root.deleteRecursively() }

    private fun store(id: String = "game-a", faults: FaultInjector = FaultInjector.None) = GameDataStore(root, id, faults, clock)
    private fun sav(seed: Int, size: Int = 1024) = ByteArray(size) { ((it * 31 + seed) and 0xFF).toByte() }
    private fun header(id: String = "game-a", core: CoreStamp = mock) = newStateHeader(id, "Test game $id", Platform.GBA, core)
    private fun failAt(step: WriteStep, noSpace: Boolean = false) = FaultInjector { s, _ -> if (s == step) throw if (noSpace) NoSpaceException() else IOException("injected") }

    // ---- atomic writes -------------------------------------------------------------------------

    @Test fun atomicWrite_failureAtEveryStepKeepsOldFile() {
        for (step in WriteStep.entries) {
            val f = File(root, "x-$step")
            AtomicFiles.write(f, "old".toByteArray())
            try { AtomicFiles.write(f, "new".toByteArray(), failAt(step)); fail("expected failure at $step") } catch (e: IOException) {}
            assertEquals(step.name, "old", f.readText())
            assertEquals("no temp left at $step", 0, root.listFiles()!!.count { it.name.startsWith(AtomicFiles.TEMP_PREFIX) })
        }
    }

    @Test fun crashMidWrite_leavesOnlyTemp_cleanedNextTime() {
        val good = store()
        good.sav.write(sav(1))
        // the "process" dies right before the rename: no clean-up runs at all
        val crashing = store(faults = { st, _ -> if (st == WriteStep.RENAME) throw SimulatedCrash(st) })
        try { crashing.sav.write(sav(2)); fail() } catch (e: SimulatedCrash) {}
        assertArrayEquals("old SAV intact after the crash", sav(1), good.sav.read())
        assertTrue(File(good.dir, "sav").listFiles()!!.any { it.name.startsWith(AtomicFiles.TEMP_PREFIX) })
        // next session: the leftover temp is removed, the SAV still reads
        assertTrue(good.cleanInterrupted() >= 1)
        assertArrayEquals(sav(1), good.sav.read())
        assertEquals(0, File(good.dir, "sav").listFiles()!!.count { it.name.startsWith(AtomicFiles.TEMP_PREFIX) })
    }

    @Test fun noSpace_isRecognised() {
        val s = store(faults = failAt(WriteStep.WRITE, noSpace = true))
        try { s.sav.write(sav(1)); fail() } catch (e: IOException) { assertTrue(isNoSpace(e)) }
        assertFalse(s.sav.exists())
    }

    // ---- state container -------------------------------------------------------------------------

    @Test fun stateFile_roundTrip_andOneFlippedByteIsRejected() {
        val f = StateFile(header(), sav(7, 4096), byteArrayOf(1, 2, 3))
        val bytes = StateContainer.encode(f)
        val ok = StateContainer.decode(bytes) as StateDecode.Ok
        assertArrayEquals(f.state, ok.file.state)
        assertEquals("game-a", ok.file.header.contentId)
        assertEquals("mock", ok.file.header.core.id)
        assertTrue(ok.file.header.core.isTestCore)
        for (pos in listOf(10, bytes.size / 2, bytes.size - 1)) {
            val bad = bytes.copyOf(); bad[pos] = (bad[pos].toInt() xor 1).toByte()
            assertTrue("byte $pos", StateContainer.decode(bad) is StateDecode.Invalid)
        }
        assertEquals(StateProblem.NOT_A_STATE, (StateContainer.decode("hello world, not a state".toByteArray()) as StateDecode.Invalid).problem)
        assertEquals(StateProblem.TRUNCATED, (StateContainer.decode(bytes.copyOf(12)) as StateDecode.Invalid).problem)
        assertEquals(StateProblem.TOO_LARGE, (StateContainer.decode(ByteArray((StateContainer.MAX_BYTES + 1).toInt())) as StateDecode.Invalid).problem)
    }

    @Test fun compatibility_neverAcrossGamesCoresOrVersions() {
        val h = header()
        assertEquals(StateCompat.Ok, StateContainer.compat(h, "game-a", mock))
        assertTrue(StateContainer.compat(h, "game-b", mock) is StateCompat.OtherGame)
        assertTrue(StateContainer.compat(h, "game-a", CoreStamp("real-x", "Real", "1.0.0", 1, false)) is StateCompat.OtherCore)
        assertTrue(StateContainer.compat(h, "game-a", mock.copy(isTestCore = false)) is StateCompat.OtherCore)
        assertTrue(StateContainer.compat(h, "game-a", mock.copy(version = "1.0.1")) is StateCompat.OtherCoreVersion)
        assertTrue(StateContainer.compat(h, "game-a", mock.copy(abi = 2)) is StateCompat.OtherCoreVersion)
    }

    // ---- slots -------------------------------------------------------------------------------------

    @Test fun slots_saveLoad_overwriteKeepsFallback_corruptMainUsesFallback() {
        val s = store()
        s.slots.save(3, header(), sav(1), byteArrayOf(9))
        now += 1000
        s.slots.save(3, header(), sav(2), byteArrayOf(9))
        assertArrayEquals(sav(2), (s.slots.load(3, mock) as SlotLoad.Ok).file.state)
        // damage the main file: the previous good copy is used
        val main = File(s.dir, "states/slot-3.${StateContainer.EXTENSION}")
        main.writeBytes(main.readBytes().also { it[40] = (it[40] + 1).toByte() })
        val l = s.slots.load(3, mock) as SlotLoad.Ok
        assertTrue(l.fromPrevious); assertArrayEquals(sav(1), l.file.state)
        // saving again must not let the damaged main overwrite the good fall-back
        now += 1000
        s.slots.save(3, header(), sav(3), byteArrayOf(9))
        assertArrayEquals(sav(3), (s.slots.load(3, mock) as SlotLoad.Ok).file.state)
        main.writeBytes(ByteArray(10))
        assertArrayEquals(sav(1), (s.slots.load(3, mock) as SlotLoad.Ok).file.state)
        // both broken → precise reason, no crash
        File(s.dir, "states/slot-3.prev").writeBytes(ByteArray(10))
        assertTrue(s.slots.load(3, mock) is SlotLoad.Invalid)
        assertEquals(SlotLoad.Empty, s.slots.load(5, mock))
    }

    @Test fun slots_failedWriteKeepsOldState_noSpace() {
        val ok = store()
        ok.slots.save(1, header(), sav(1), ByteArray(0))
        val full = store(faults = failAt(WriteStep.WRITE, noSpace = true))
        try { full.slots.save(1, header(), sav(2), ByteArray(0)); fail() } catch (e: IOException) { assertTrue(isNoSpace(e)) }
        assertArrayEquals(sav(1), (ok.slots.load(1, mock) as SlotLoad.Ok).file.state)
    }

    @Test fun slots_otherCoreOrGameRefused() {
        val s = store()
        s.slots.save(0, header(), sav(1), ByteArray(0))
        assertTrue(s.slots.load(0, CoreStamp("real", "Real core", "2", 1, false)) is SlotLoad.Incompatible)
        // a file of game A cannot be imported into game B
        val bytes = s.slots.exportBytes(0)!!
        val b = store("game-b")
        assertTrue(b.slots.import(0, bytes) is SlotImport.OtherGame)
        assertTrue(b.slots.import(0, "not a state".toByteArray()) is SlotImport.Invalid)
        // re-import into the same game works and keeps the snapshot bytes
        s.slots.delete(0)
        assertTrue(s.slots.import(2, bytes) is SlotImport.Ok)
        assertArrayEquals(sav(1), (s.slots.load(2, mock) as SlotLoad.Ok).file.state)
    }

    @Test fun slotOrder_isSeparateFromContents() {
        val s = store()
        s.slots.save(1, header(), sav(1), ByteArray(0)); now += 10
        s.slots.save(2, header(), sav(2), ByteArray(0)); now += 10
        s.slots.save(0, header(), sav(0), ByteArray(0))
        assertEquals(listOf(0, 2, 1, 3, 4, 5, 6, 7, 8, 9), s.slots.displayOrder())
        val user = listOf(2, 1, 0, 3, 4, 5, 6, 7, 8, 9)
        assertTrue(s.slots.setOrder(user))
        assertEquals(user, s.slots.displayOrder())
        // contents untouched by re-ordering
        for (i in 0..2) assertArrayEquals(sav(i), (s.slots.load(i, mock) as SlotLoad.Ok).file.state)
        // new save keeps the user's order
        now += 10; s.slots.save(5, header(), sav(5), ByteArray(0))
        assertEquals(user, s.slots.displayOrder())
        // invalid order data → refused / falls back to time order
        assertFalse(s.slots.setOrder(listOf(1, 1, 2)))
        File(s.dir, "states/order").writeText("9,9,9")
        assertEquals(5, s.slots.displayOrder().first())
    }

    @Test fun reserve_emptySlots_andReleaseOnSave() {
        val s = store()
        assertTrue(s.slots.reserveEmpty(1000))
        assertEquals(10 * (1000 + SlotStore.RESERVE_EXTRA), s.slots.reservedBytes())
        s.slots.save(4, header(), sav(1), ByteArray(0))
        assertEquals(9 * (1000 + SlotStore.RESERVE_EXTRA), s.slots.reservedBytes())
        assertFalse(store(faults = failAt(WriteStep.WRITE, noSpace = true)).slots.reserveEmpty(2000))
    }

    // ---- backups --------------------------------------------------------------------------------

    @Test fun backups_sevenStartsKeepFive_manualMaxFive_dedupe() {
        val s = store()
        repeat(7) { i -> now += 1000; assertTrue(s.backups.create(sav(i), BackupSource.START) is BackupResult.Created) }
        val autos = s.backups.list()
        assertEquals(5, autos.size)
        assertEquals("newest kept", sha256(sav(6)), autos.first().sha256)
        // same content → no new file
        assertTrue(s.backups.create(sav(6), BackupSource.START) is BackupResult.SameAsExisting)
        assertEquals(5, s.backups.list().size)
        // manual: 5 allowed, not rotated away
        repeat(5) { i -> now += 1000; assertTrue(s.backups.create(sav(100 + i), BackupSource.MANUAL) is BackupResult.Created) }
        assertTrue(s.backups.create(sav(200), BackupSource.MANUAL) is BackupResult.ManualFull)
        repeat(6) { i -> now += 1000; s.backups.create(sav(300 + i), BackupSource.START) }
        val all = s.backups.list()
        assertEquals(5, all.count { it.source == BackupSource.MANUAL })
        assertEquals(5, all.count { it.source.rotates })
    }

    @Test fun backups_manualOnSameContentMarksExisting() {
        val s = store()
        s.backups.create(sav(1), BackupSource.START)
        val r = s.backups.create(sav(1), BackupSource.MANUAL) as BackupResult.SameAsExisting
        assertTrue(r.markedManual)
        assertEquals(BackupSource.MANUAL, s.backups.list().single().source)
    }

    @Test fun backups_failureAnywhereLeavesEverythingAsItWas() {
        val s = store()
        s.backups.create(sav(1), BackupSource.START)
        for (step in WriteStep.entries) {
            now += 1000
            val bad = store(faults = failAt(step, noSpace = step == WriteStep.WRITE))
            val r = bad.backups.create(sav(50), BackupSource.START)
            assertTrue("$step → $r", r is BackupResult.Failed)
            if (step == WriteStep.WRITE) assertTrue((r as BackupResult.Failed).noSpace)
            assertEquals(1, s.backups.list().size)
            assertEquals(BackupHealth.OK, s.backups.list().single().health)
        }
    }

    @Test fun backups_corruptAndLostDescriptionAreMarked() {
        val s = store()
        s.backups.create(sav(1), BackupSource.START); now += 1000
        s.backups.create(sav(2), BackupSource.START)
        val (newest, older) = s.backups.list()
        newest.file.writeBytes(sav(99))
        File(older.file.path + ".meta").delete()
        val l = s.backups.list()
        assertEquals(BackupHealth.CORRUPT, l.first { it.id == newest.id }.health)
        val rebuilt = l.first { it.id == older.id }
        assertEquals(BackupHealth.UNVERIFIED, rebuilt.health)
        assertEquals(BackupSource.RECOVERED, rebuilt.source)
        assertEquals(RestoreResult.Corrupt, s.backups.restore(l.first { it.id == newest.id }, s.sav, gameRunning = false))
    }

    @Test fun restore_refusedWhileRunning_protectsCurrent_thenReplaces() {
        val s = store()
        s.sav.write(sav(1))
        s.backups.create(sav(1), BackupSource.START); now += 1000
        s.sav.write(sav(2))
        val b = s.backups.list().single()
        assertEquals(RestoreResult.GameRunning, s.backups.restore(b, s.sav, gameRunning = true))
        assertArrayEquals(sav(2), s.sav.read())
        now += 1000
        assertEquals(RestoreResult.Restored, s.backups.restore(b, s.sav, gameRunning = false))
        assertArrayEquals(sav(1), s.sav.read())
        // the replaced SAV is in the list as "恢复前"
        assertTrue(s.backups.list().any { it.source == BackupSource.BEFORE_RESTORE && it.sha256 == sha256(sav(2)) })
    }

    @Test fun restore_whenProtectingCurrentFails_changesNothing() {
        val s = store()
        s.sav.write(sav(1)); s.backups.create(sav(1), BackupSource.START); now += 1000
        s.sav.write(sav(2))
        val b = s.backups.list().single()
        // fail only the backup copy of the current SAV (in backups/), not the staging copy (in sav/)
        val bad = store(faults = { st, target -> if (st == WriteStep.WRITE && target.parentFile.name == "backups") throw NoSpaceException() })
        val r = bad.backups.restore(b, bad.sav, gameRunning = false)
        assertTrue(r is RestoreResult.ProtectFailed)
        assertArrayEquals(sav(2), s.sav.read())
        assertEquals(0, File(s.dir, "sav").listFiles()!!.count { it.name.startsWith(AtomicFiles.TEMP_PREFIX) })
    }

    @Test fun clearSaves_keepsPrefsAndCheats_isolatedPerGame() {
        val a = store("game-a"); val b = store("game-b")
        a.sav.write(sav(1)); b.sav.write(sav(2))
        a.slots.save(0, header("game-a"), sav(3), ByteArray(0))
        a.prefs.set(PrefsStore.GBA_SAVE_TYPE, GbaSaveType.FLASH_128K.name)
        a.cheats.add(Cheat("x", "RAW", "02000000:01", true))
        assertTrue(a.hasSaves())
        a.clearSaves()
        assertFalse(a.hasSaves())
        assertEquals(GbaSaveType.FLASH_128K.name, a.prefs[PrefsStore.GBA_SAVE_TYPE])
        assertEquals(1, a.cheats.list().size)
        assertArrayEquals("other game untouched", sav(2), b.sav.read())
    }

    // ---- SAV export / import rules ----------------------------------------------------------------

    @Test fun export_onlyTrimsBlank() {
        val gb = ByteArray(32 * 1024) { 0xFF.toByte() }.also { for (i in 0 until 3000) it[i] = 1 }
        assertEquals(4 * 1024, SavRules.exportBytes(gb, Platform.GB, null, GbaSaveType.AUTO, GbaDetected.NONE).size)
        val tiny = ByteArray(8 * 1024) { 0xFF.toByte() }.also { it[0] = 1 }
        assertEquals(2 * 1024, SavRules.exportBytes(tiny, Platform.GBC, null, GbaSaveType.AUTO, GbaDetected.NONE).size)
        val gba = ByteArray(128 * 1024).also { it[100] = 5 }
        assertEquals(32 * 1024, SavRules.exportBytes(gba, Platform.GBA, null, GbaSaveType.AUTO, GbaDetected.SRAM).size)
        assertEquals(64 * 1024, SavRules.exportBytes(gba, Platform.GBA, null, GbaSaveType.FLASH_64K, GbaDetected.SRAM).size)
        assertEquals(512, SavRules.exportBytes(gba, Platform.GBA, null, GbaSaveType.AUTO, GbaDetected.EEPROM).size)
        gba[600] = 1
        assertEquals(8 * 1024, SavRules.exportBytes(gba, Platform.GBA, null, GbaSaveType.AUTO, GbaDetected.EEPROM).size)
        // data beyond the inferred size → never cut
        gba[70 * 1024] = 9
        assertEquals(128 * 1024, SavRules.exportBytes(gba, Platform.GBA, null, GbaSaveType.AUTO, GbaDetected.SRAM).size)
        assertEquals(128 * 1024, SavRules.exportBytes(gba, Platform.GBA, null, GbaSaveType.AUTO, GbaDetected.NONE).size)
        assertEquals(1000, SavRules.exportBytes(ByteArray(4096), Platform.GBA, 1000, GbaSaveType.AUTO, GbaDetected.NONE).size)
    }

    @Test fun import_padsTrimsStripsRtcAndRejects() {
        val game = 32 * 1024
        assertEquals(game, (SavRules.importBytes(ByteArray(8 * 1024) { 1 }, game) as SavImport.Ok).data.size)
        assertEquals(0xFF.toByte(), (SavRules.importBytes(ByteArray(8 * 1024) { 1 }, game) as SavImport.Ok).data.last())
        val rtc = ByteArray(game + 16) { 2 }
        assertEquals(SavImport.Note.RTC_REMOVED, (SavRules.importBytes(rtc, game) as SavImport.Ok).note)
        val bigBlank = ByteArray(128 * 1024).also { it[0] = 3 }
        assertEquals(game, (SavRules.importBytes(bigBlank, game) as SavImport.Ok).data.size)
        bigBlank[64 * 1024] = 7
        val r = SavRules.importBytes(bigBlank, game) as SavImport.Rejected
        assertEquals(SavImport.Reason.SIZE_MISMATCH, r.reason)
        assertEquals(SavImport.Reason.NOT_A_SAVE, (SavRules.importBytes(ByteArray(3 * 1024 * 1024), game) as SavImport.Rejected).reason)
        assertEquals(SavImport.Reason.EMPTY, (SavRules.importBytes(ByteArray(0), game) as SavImport.Rejected).reason)
    }

    @Test fun gbaSaveTypeDetection() {
        fun rom(tag: String) = ByteArray(4096).also { tag.toByteArray().copyInto(it, 1000) }
        assertEquals(GbaDetected.FLASH_128K, SavRules.detectGba(rom("FLASH1M_V103")))
        assertEquals(GbaDetected.FLASH_64K, SavRules.detectGba(rom("FLASH512_V131")))
        assertEquals(GbaDetected.SRAM, SavRules.detectGba(rom("SRAM_V113")))
        assertEquals(GbaDetected.EEPROM, SavRules.detectGba(rom("EEPROM_V124")))
        assertEquals(GbaDetected.NONE, SavRules.detectGba(ByteArray(4096)))
    }

    // ---- rewind / memory search / cheats ----------------------------------------------------------

    /** D-125 RD-FIND-02: rewinding is measured from now, not from the newest snapshot (2 s apart on the phone). */
    @Test fun rewind_measuredFromNow() {
        val r = RewindBuffer(budgetBytes = 100_000)
        for (s in 0..5) r.push(s * 2000L, ByteArray(100) { s.toByte() }) // snapshots at 0, 2 … 10 s
        // now = 11.5 s, 3 s back -> target 8.5 s -> the snapshot at 8 s, 3.5 s back (from the newest it was 4 s)
        val ok = r.rewind(3_000, now = 11_500) as RewindBuffer.Result.Ok
        assertEquals(4.toByte(), ok.snapshot[0])
        assertEquals(3_500, ok.wentBackMillis)
        // without a clock: the old meaning (from the newest snapshot)
        val r2 = RewindBuffer(budgetBytes = 100_000)
        for (s in 0..5) r2.push(s * 2000L, ByteArray(100) { s.toByte() })
        assertEquals(3.toByte(), (r2.rewind(3_000) as RewindBuffer.Result.Ok).snapshot[0])
    }

    /**
     * D-127 §四: one rule for every case - the snapshot chosen is the newest one at least [millis] before now, so the
     * distance gone back is in [asked, asked + interval]; never less than asked, never more than one interval over.
     */
    private fun checkRewind(snapTimes: List<Long>, now: Long, ask: Long, interval: Long) {
        val r = RewindBuffer(budgetBytes = 1_000_000)
        snapTimes.forEachIndexed { i, t -> r.push(t, ByteArray(10) { i.toByte() }) }
        val ok = r.rewind(ask, now) as RewindBuffer.Result.Ok
        val chosen = snapTimes[ok.snapshot[0].toInt()]
        assertEquals("reported = now - chosen snapshot", now - chosen, ok.wentBackMillis)
        assertTrue("never less than asked ($ask, went ${ok.wentBackMillis})", ok.wentBackMillis >= ask)
        assertTrue("at most one interval more ($ask + $interval, went ${ok.wentBackMillis})", ok.wentBackMillis < ask + interval)
    }

    @Test fun rewind_intervalsAndQuantisation() {
        val one = (0..20).map { it * 1000L }          // 1 s interval
        val two = (0..10).map { it * 2000L }          // 2 s interval
        val mixed = (0..5).map { it * 1000L } + (1..6).map { 5000L + it * 2000L } // 1 s, then slowed to 2 s at 5 s
        for (now in listOf(20_000L, 20_400L, 20_999L)) for (ask in 1..8) checkRewind(one, now, ask * 1000L, 1000)
        for (now in listOf(20_000L, 21_000L, 21_999L)) for (ask in 1..8) checkRewind(two, now, ask * 1000L, 2000)
        for (now in listOf(17_000L, 18_500L)) for (ask in 1..14) checkRewind(mixed, now, ask * 1000L, 2000)
    }

    @Test fun rewind_notEnough_full_consecutive() {
        // not enough: asking further back than the oldest snapshot is refused and keeps the history untouched
        val r = RewindBuffer(budgetBytes = 1_000_000)
        for (s in 0..4) r.push(s * 1000L, ByteArray(10) { s.toByte() })
        assertEquals(RewindBuffer.Result.NotEnoughHistory, r.rewind(5_000, now = 4_500))
        assertEquals(5, r.count)
        // full: the budget drops the oldest, so the reachable range shrinks but never breaks the rule above
        val f = RewindBuffer(budgetBytes = 50)
        for (s in 0..20) f.push(s * 1000L, ByteArray(10) { s.toByte() })
        assertEquals(5, f.count)
        assertEquals(RewindBuffer.Result.NotEnoughHistory, f.rewind(5_000, now = 20_000))
        val ok = f.rewind(3_000, now = 20_500) as RewindBuffer.Result.Ok
        assertEquals(17.toByte(), ok.snapshot[0]); assertEquals(3_500, ok.wentBackMillis)
        // consecutive: after a rewind the history ends at the restored point; the next rewind counts from the new now
        val c = RewindBuffer(budgetBytes = 1_000_000)
        for (s in 0..10) c.push(s * 1000L, ByteArray(10) { s.toByte() })
        val a = c.rewind(3_000, now = 10_200) as RewindBuffer.Result.Ok      // -> 7 s
        assertEquals(7.toByte(), a.snapshot[0]); assertEquals(8, c.count)
        // the recorder restarts its clock at the rewind; the game runs 1 s from 7 s, new snapshot at real time 11.2 s
        c.push(11_200, ByteArray(10) { 70 })
        val b = c.rewind(2_000, now = 11_700) as RewindBuffer.Result.Ok      // target 9.7 s real -> the 7 s snapshot
        assertEquals(7.toByte(), b.snapshot[0]); assertEquals(11_700 - 7_000, b.wentBackMillis)
    }

    @Test fun rewind_policySlowsAfterFiveSlowSnapshots() {
        val p = RewindPolicy(availableMemoryBytes = 1_000_000_000)
        repeat(4) { p.recordCost(8_000_000) }; assertEquals(1000, p.intervalMillis)
        p.recordCost(1_000_000); repeat(4) { p.recordCost(8_000_000) }; assertEquals("a fast one resets the count", 1000, p.intervalMillis)
        p.recordCost(8_000_000); assertEquals(2000, p.intervalMillis)
        // the 64 MiB cap and the heap share stay in force
        val app = RewindPolicy(8_000_000_000, heapMaxBytes = 512L * 1024 * 1024, capBytes = RewindPolicy.APP_CAP_BYTES)
        assertEquals(RewindPolicy.APP_CAP_BYTES, app.budgetBytes)
        assertEquals(32L * 1024 * 1024, RewindPolicy(8_000_000_000, heapMaxBytes = 128L * 1024 * 1024, capBytes = RewindPolicy.APP_CAP_BYTES).budgetBytes)
    }

    @Test fun rewind_budgetRingAndRestorePoint() {
        val r = RewindBuffer(budgetBytes = 10_000)
        for (s in 0..20) r.push(s * 1000L, ByteArray(1000) { s.toByte() })
        assertTrue(r.usedBytes <= 10_000)
        assertEquals(10, r.count)
        assertEquals(9_000, r.availableMillis())
        val ok = r.rewind(5_000) as RewindBuffer.Result.Ok
        assertEquals(15.toByte(), ok.snapshot[0])
        assertEquals(5_000, ok.wentBackMillis)
        assertEquals(RewindBuffer.Result.NotEnoughHistory, r.rewind(30_000))
        r.push(99_000, ByteArray(20_000)) // larger than the whole budget: not kept
        assertTrue(r.usedBytes <= 10_000)
        r.clear(); assertEquals(0, r.usedBytes); assertEquals(RewindBuffer.Result.NotEnoughHistory, r.rewind(1))
        val p = RewindPolicy(availableMemoryBytes = 1_000_000_000)
        assertEquals(120_000_000, p.budgetBytes)
        repeat(5) { p.recordCost(7_000_000) }
        assertEquals(2000, p.intervalMillis)
    }

    @Test fun memorySearch_threeRoundsToOneAddress() {
        val mem = ByteArray(256)
        mem[0x40] = 10; mem[0x80] = 10; mem[0x90] = 10
        val s = MemorySearch(8)
        s.start(mem, 10)
        assertEquals(3, s.remaining)
        mem[0x40] = 11; mem[0x80] = 9
        s.next(mem, MemorySearch.Filter.INCREASED)
        assertEquals(listOf(0x40 to 11L), s.top())
        assertFalse(MemorySearch(8).inRange(256))
        val w = MemorySearch(16); w.start(ByteArray(8).also { it[2] = 0x34; it[3] = 0x12 }, 0x1234)
        assertEquals(2, w.top().single().first)
        assertEquals("02000040:0B", MemorySearch.gbaRaw(0x02000000, 0x40, 11, 8))
        assertEquals(listOf("010B40C0"), MemorySearch.gbGameShark(0xC000, 0x40, 11, 8))
    }

    @Test fun cheats_persist() {
        val s = store()
        s.cheats.add(Cheat("多行\n测试", "RAW", "02000000:01\n02000004:02", false))
        val c = s.cheats.list().single()
        assertEquals("多行\n测试", c.name); assertEquals("02000000:01\n02000004:02", c.code); assertFalse(c.enabled)
    }

    @Test fun cheatFormatSurvivesEditDisableAndReopen() {
        val initial = Cheat("填充", "GBA_CB", "42000010 0001\n00010003 0008", true)
        store().cheats.add(initial)
        val edited = store().cheats.list().single().copy(name = "修改后", enabled = false)
        store().cheats.save(listOf(edited))
        val restored = store().cheats.list().single()
        assertEquals(initial.copy(name = "修改后", enabled = false), restored)
        assertEquals(CheatLines.Kind.GBA_CB, CheatLines.storedKind(CheatLines.Kind.GBA_AUTO, restored))
    }

    @Test fun prefs_resumeAndSavSize() {
        val s = store()
        assertNull(s.prefs[PrefsStore.FILTER])
        s.prefs.set(PrefsStore.FILTER, "crisp"); assertEquals("crisp", s.prefs[PrefsStore.FILTER])
        s.resume.write(StateFile(header(), sav(1), ByteArray(0)))
        assertEquals(SaveKind.RESUME, (s.resume.read() as StateDecode.Ok).file.header.kind)
        s.sav.write(sav(1)); s.sav.rememberReportedSize(512); assertEquals(512, s.sav.reportedSize())
        assertNotNull(s.sav.lastModified())
    }

    @Test fun rewindBudget_cappedByHeapAndFixedCeiling() {
        // X-GPQ-07-R1: 4 GB free used to give 480 MB of Java heap snapshots; now at most a quarter of the heap limit and 64 MB
        val big = RewindPolicy(4_000_000_000, heapMaxBytes = 192L * 1024 * 1024, capBytes = RewindPolicy.APP_CAP_BYTES)
        assertEquals(48L * 1024 * 1024, big.budgetBytes)
        val largeHeap = RewindPolicy(4_000_000_000, heapMaxBytes = 512L * 1024 * 1024, capBytes = RewindPolicy.APP_CAP_BYTES)
        assertEquals(RewindPolicy.APP_CAP_BYTES, largeHeap.budgetBytes)
        // little free memory: the 12 % rule still decides
        val small = RewindPolicy(100_000_000, heapMaxBytes = 512L * 1024 * 1024, capBytes = RewindPolicy.APP_CAP_BYTES)
        assertEquals(12_000_000, small.budgetBytes)
    }
}
