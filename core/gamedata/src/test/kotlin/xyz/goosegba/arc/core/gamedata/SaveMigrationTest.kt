// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import xyz.goosegba.arc.core.model.Game
import xyz.goosegba.arc.core.model.Platform
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SaveMigrationTest {
    @get:Rule val temp = TemporaryFolder()
    private val dataRoot get() = File(temp.root,"gamedata")
    private val workspace get() = File(temp.root,"workspace")
    private val migration get() = SaveMigrator(workspace,dataRoot)
    private val inbox get() = migration.inbox
    private val id = "a".repeat(64)
    private val core = CoreStamp("mgba","mGBA","test-version",2,false)
    private val game = Game(id,"Skyroad v1.1",Platform.GBA,"B123",1024,0,null,false,false,false)
    private val target = MigrationGame(game,null,"mgba",core)
    private val data get() = GameDataStore(dataRoot,id)
    private fun image(seed: Int, n: Int=8192) = ByteArray(n) { (it*7+seed).toByte() }
    private fun state() = StateFile(newStateHeader(id,game.title,game.platform,core),image(6,0x61000).apply { java.nio.ByteBuffer.wrap(this).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(0x01000007) },byteArrayOf(3))
    private fun expect(issue: TransferIssue, block: () -> Unit) {
        try { block(); fail("Expected $issue") } catch (e: TransferFailure) { assertEquals(issue,e.issue) }
    }
    private fun initial() {
        data.prepareSavForCore(core.id)
        data.sav.write(image(1))
        data.sav.rememberReportedSize(8192)
        data.resume.write(state())
    }
    private fun zip(path: String, bytes: ByteArray): ByteArray {
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { it.putNextEntry(ZipEntry(path)); it.write(bytes); it.closeEntry() }
        return buffer.toByteArray()
    }

    @Test fun pendingAndMatching() {
        val file = inbox.stage("Skyroad [汉化版] v2.0.gba.srm",image(2))
        assertNull(SaveRecognition.best(file,emptyList()))
        assertEquals(file,inbox.list().single())
        assertEquals(target,SaveRecognition.best(file,listOf(target)))
        val other = target.copy(game=game.copy(id="b".repeat(64)))
        assertNull(SaveRecognition.best(file,listOf(target,other)))
        val selected = other.copy(capacity=8192)
        assertEquals(selected,SaveRecognition.best(file,listOf(target,selected)))
        assertEquals(target,SaveRecognition.best(inbox.stage("Saves/GBA/old_"+id.take(12)+"/game.sav",image(2)),listOf(target,other)))
        assertEquals(target,SaveRecognition.best(inbox.stage("B123.sav",image(3)),listOf(target)))
        assertNull(SaveRecognition.best(inbox.stage("game.sav",image(3),other.game.id),listOf(target)))
    }

    @Test fun prepareBackupUndoAndOriginal() {
        initial()
        val resume = data.resume.file.readBytes()
        val file = inbox.stage("renamed.sav.bak",image(2))
        val preview = migration.preview(file,target)
        assertTrue(preview.replacing)
        assertArrayEquals(image(1),data.sav.read())
        inbox.retain(file,true)
        assertArrayEquals(image(1),data.sav.read())
        assertTrue(inbox.list().single().archived)
        val record = migration.apply(preview,target)
        assertArrayEquals(image(2),data.sav.read())
        assertArrayEquals(image(1),data.backups.list().single().file.readBytes())
        assertFalse(data.resume.exists())
        assertEquals(record,migration.history().single())
        migration.undo(record)
        assertArrayEquals(image(1),data.sav.read())
        assertArrayEquals(resume,data.resume.file.readBytes())
        assertArrayEquals(image(2),inbox.read(file))
        assertTrue(migration.history().isEmpty())
    }

    @Test fun progressAfterPreviewOrAfterImportWins() {
        initial()
        val file = inbox.stage("new.sav",image(4))
        val p = migration.preview(file,target)
        data.sav.write(image(3))
        expect(TransferIssue.CHANGED) { migration.apply(p,target) }
        val h = migration.apply(migration.preview(file,target),target)
        data.sav.write(image(5))
        expect(TransferIssue.CHANGED) { migration.undo(h) }
        assertArrayEquals(image(5),data.sav.read())
    }

    @Test fun failureAfterBackup() {
        initial()
        val before = data.resume.file.readBytes()
        val broken = SaveMigrator(workspace,dataRoot,FaultInjector { step,f ->
            if (f==data.sav.file && step==WriteStep.RENAME) throw IOException("test")
        })
        val file = inbox.stage("new.srm",image(4))
        try { broken.apply(broken.preview(file,target),target); fail() } catch (_: IOException) {}
        assertArrayEquals(image(1),data.sav.read())
        assertArrayEquals(before,data.resume.file.readBytes())
    }

    @Test fun archiveRulesAndRoundTrip() {
        initial()
        val bytes = ByteArrayOutputStream()
        assertEquals(2,inbox.export(bytes,listOf(game),dataRoot,false))
        val scan = SaveScan(inbox)
        scan.archive(bytes.toByteArray().inputStream())
        assertEquals(2,scan.added)
        assertTrue(scan.errors.toString(),scan.errors.isEmpty())
        assertTrue(inbox.list().all { SaveRecognition.best(it,listOf(target))==target })
        expect(TransferIssue.ZIP) { scan.archive(zip("../fake.sav",image(7)).inputStream()) }
        expect(TransferIssue.ZIP) { scan.archive(zip("only.nes",image(9)).inputStream()) }
        assertArrayEquals(image(1),data.sav.read())
    }

    @Test fun rejectUnsupportedAndDamaged() {
        expect(TransferIssue.EMPTY) { inbox.stage("x.srm",ByteArray(8192)) }
        expect(TransferIssue.FORMAT) { inbox.stage("x.state",image(1)) }
        expect(TransferIssue.SIZE) { inbox.stage("x.sav",image(1,1234)) }
        expect(TransferIssue.CORRUPT) { inbox.stage("x.dsv",image(1)) }
        expect(TransferIssue.CORRUPT) { inbox.stage("x.bak",StateContainer.encode(state()).apply { this[100]=7 }) }
        expect(TransferIssue.ROM) { migration.preview(inbox.stage("x.sav",image(9),"b".repeat(64)),target) }
    }

    @Test fun exactStateOnlyInVacantSlot() {
        val file = inbox.stage("state.bak",StateContainer.encode(state()))
        expect(TransferIssue.CORE) { migration.preview(file,target.copy(stamp=null)) }
        expect(TransferIssue.CORE) { migration.preview(file,target.copy(stamp=core.copy(version="wrong"))) }
        data.slots.save(1,state().header,image(5),byteArrayOf(1))
        val original = data.slots.exportBytes(1)
        val record = migration.apply(migration.preview(file,target),target)
        assertEquals(2,record.slot)
        assertTrue(data.slots.load(2,core,game.platform) is SlotLoad.Ok)
        migration.undo(record)
        assertArrayEquals(original,data.slots.exportBytes(1))
        assertNull(data.slots.info(2).state)
    }

    @Test fun dsvFooterAndWrongPlatform() {
        val body = image(7)
        val dsv = body+ByteArray(106)+"|-DESMUME SAVE-|".toByteArray()
        val file = inbox.stage("notes.dsv",dsv)
        expect(TransferIssue.ROM) { migration.preview(file,target) }
        val nds = target.copy(game=game.copy(platform=Platform.NDS),coreId="melonds")
        val p = migration.preview(file,nds)
        assertEquals(SavImport.Note.FOOTER_REMOVED,p.note)
        val h = migration.apply(p,nds)
        assertArrayEquals(body,data.sav.read())
        migration.undo(h)
        assertFalse(data.sav.exists())
        assertArrayEquals(dsv,inbox.read(file))
    }

    @Test fun rawClockNeedsExistingClockImage() {
        initial()
        val tail = byteArrayOf(0x26,0x12,0x15,2,0x18,0x24,0x09,0x40)+ByteArray(8)
        val rtc = inbox.stage("Skyroad.rtc",tail)
        expect(TransferIssue.RTC) { migration.preview(rtc,target) }
        data.sav.write(image(1)+ByteArray(16))
        val h = migration.apply(migration.preview(rtc,target),target)
        assertArrayEquals(image(1)+tail,data.sav.read())
        migration.undo(h)
        assertArrayEquals(image(1)+ByteArray(16),data.sav.read())
    }

    @Test fun incompatibleSnapshotPayloadIsNotAnImport() {
        val malformed = state().copy(state=image(2,100))
        val file = inbox.stage("wrong.gadevstate",StateContainer.encode(malformed))
        expect(TransferIssue.CORE) { migration.preview(file,target) }
        assertFalse(data.hasSaves())
    }

    @Test fun protectedAndMultipleSaves() {
        val item = inbox.stage("Skyroad.save.sav",image(4))
        data.sav.write(image(3))
        expect(TransferIssue.OWNER) { migration.preview(item,target) }
        assertArrayEquals(image(3),data.sav.read())
        data.prefs.set(PrefsStore.SAV_CORE,"mgba")
        val first = migration.apply(migration.preview(item,target),target)
        val secondItem = inbox.stage("Skyroad.saved.sav",image(6))
        val second = migration.apply(migration.preview(secondItem,target),target)
        expect(TransferIssue.CHANGED) { migration.undo(first) }
        assertArrayEquals(image(6),data.sav.read())
        migration.undo(second)
        assertArrayEquals(image(4),data.sav.read())
        migration.undo(first)
        assertArrayEquals(image(3),data.sav.read())
    }

    @Test fun matchedBackupsDoNotAuthorizeAnOverwrite() {
        initial()
        val file = inbox.stage("game.sav",image(3))
        assertNull(SaveRecognition.best(file,listOf(target.copy(game=game.copy(title="Game")))))
        val preview = migration.preview(file,target)
        val h = migration.apply(preview,target)
        data.resume.write(state().copy(state=image(7)))
        expect(TransferIssue.CHANGED) { migration.undo(h) }
        assertArrayEquals(image(3),data.sav.read())
        assertTrue(data.resume.exists())
    }

    @Test fun powerInterruptionKeepsRecoverableJournal() {
        initial()
        val old = data.resume.file.readBytes()
        val source = inbox.stage("Skyroad.sav",image(4))
        val h = migration.apply(migration.preview(source,target),target)
        // Simulate loss of the final completion marker, after the save changed but before cleanup finished.
        val marker = File(workspace,"history/"+h.id+"/committed")
        assertTrue(marker.delete())
        val interrupted = migration.history().single()
        assertTrue(interrupted.interrupted)
        migration.undo(interrupted)
        assertArrayEquals(old,data.resume.file.readBytes())
        assertArrayEquals(image(1),data.sav.read())
    }

    @Test fun newProgressAndLockedSlotNeverLost() {
        val slot = inbox.stage("Skyroad.gadevstate",StateContainer.encode(state()))
        val ticket = migration.apply(migration.preview(slot,target),target)
        val stamp = data.slots.info(ticket.slot).state!!.stableId
        data.vault.lock(stamp,sha256(data.slots.exportBytes(ticket.slot)!!))
        expect(TransferIssue.LOCKED) { migration.undo(ticket) }
        assertEquals(stamp,data.slots.info(ticket.slot).state?.stableId)
    }

    @Test fun fcRequiresBatteryAndCorrectSize() {
        val fc = target.copy(game=game.copy(platform=Platform.FC),coreId="fc")
        val file = inbox.stage("Skyline.srm",image(1))
        expect(TransferIssue.CORE) { migration.preview(file,fc) }
        data.prepareSavForCore("fc")
        data.sav.rememberReportedSize(8192)
        expect(TransferIssue.SIZE) { migration.preview(inbox.stage("Skyline.bak",image(1,4096)),fc) }
        assertFalse(data.sav.exists())
    }
}
