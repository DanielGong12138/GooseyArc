// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import xyz.goosegba.arc.core.model.Game
import xyz.goosegba.arc.core.model.Platform
import java.io.File

/** Optional bridge to the native Skyline homebrew test. All game data here lives in an isolated temporary directory. */
class SaveNativeRoundTripTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun nativeHomebrewImportArchiveUndoAndSnapshot() {
        val path = System.getenv("GA_SAVE_PROOF")
        assumeTrue("Needs host-only Skyline fixtures",!path.isNullOrBlank())
        val lab = File(requireNotNull(path))
        val rom = File(lab,"Skyline.nes").readBytes()
        val id = sha256(rom)
        assertEquals("5e3917ebea8ed494cb6055a7ad34f5106bd1c029af783816f21e6cb4693a0afa",id)
        val before = File(lab,"before.sav").readBytes()
        val after = File(lab,"Skyline.srm").readBytes()
        val state = File(lab,"state.bin").readBytes()
        assertFalse(before.contentEquals(after))
        val core = CoreStamp("fc","binjnes","e2f5871a28ff",1,false)
        val game = Game(id,"Skyline",Platform.FC,null,rom.size.toLong(),0,null,false,false,false)
        val target = MigrationGame(game,8192,"fc",core)
        val root = File(temp.root,"gamedata")
        val privateFiles = File(temp.root,"transfer")
        val migration = SaveMigrator(privateFiles,root)
        val data = GameDataStore(root,id)
        val file = migration.inbox.stage("Skyline.srm",after)
        assertNull(SaveRecognition.best(file,emptyList()))
        assertFalse(data.sav.exists())
        assertArrayEquals(after,SaveInbox(privateFiles).read(file))
        assertEquals(target,SaveRecognition.best(file,listOf(target)))
        data.prepareSavForCore("fc")
        data.sav.rememberReportedSize(8192)
        data.sav.write(before)
        migration.inbox.retain(file,true)
        assertTrue(migration.inbox.list().single().archived)
        assertArrayEquals(before,data.sav.read())
        assertArrayEquals(after,migration.inbox.read(file))
        migration.inbox.retain(file,false)
        val plan = migration.preview(file,target)
        assertTrue(plan.replacing)
        assertArrayEquals(before,data.sav.read())
        val record = migration.apply(plan,target)
        assertArrayEquals(before,data.backups.list().single().file.readBytes())
        val applied = data.sav.read()!!
        assertArrayEquals(after,applied)
        SaveMigrator(privateFiles,root).undo(record)
        val undone = data.sav.read()!!
        assertArrayEquals(before,undone)
        assertArrayEquals(after,File(lab,"Skyline.srm").readBytes())
        val wrapped = StateContainer.encode(StateFile(newStateHeader(id,game.title,game.platform,core),state,byteArrayOf()))
        val slotItem = migration.inbox.stage("Skyline.gadevstate",wrapped)
        val slotTicket = migration.apply(migration.preview(slotItem,target),target)
        val fromSlot = (data.slots.load(slotTicket.slot,core,game.platform) as SlotLoad.Ok).file.state
        assertArrayEquals(state,fromSlot)
        migration.undo(slotTicket)
        assertTrue(data.slots.load(slotTicket.slot,core,game.platform) is SlotLoad.Empty)
        val result = mapOf("applied.sav" to applied,"undone.sav" to undone,"reloaded.state" to fromSlot)
        for ((name,bytes) in result) {
            val output = File(lab,name)
            if (!output.exists()) java.nio.file.Files.write(output.toPath(),bytes,java.nio.file.StandardOpenOption.CREATE_NEW)
            assertArrayEquals(bytes,output.readBytes())
        }
        println("Skyline capture → pending across reopen → ROM match → preserve both → preview → import + backup → reopen + undo → exact snapshot reload + undo.")
        println("Source unchanged: "+sha256(after)+" / undo: "+sha256(undone)+" / native snapshot: "+sha256(fromSlot))
    }
}
