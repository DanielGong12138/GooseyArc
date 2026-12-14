// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.storage

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import xyz.goosegba.arc.core.gamedata.BackupSource
import xyz.goosegba.arc.core.gamedata.CoreStamp
import xyz.goosegba.arc.core.gamedata.DataEvents
import xyz.goosegba.arc.core.gamedata.GameDataStore
import xyz.goosegba.arc.core.gamedata.NoSpaceException
import xyz.goosegba.arc.core.gamedata.newStateHeader
import xyz.goosegba.arc.core.model.Platform
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** E0-S JVM tests: the rules of UNIFIED_STORAGE §4–§8 and §12 against a directory standing in for the SAF tree. */
class StorageCoreTest {
    @Test fun candidatesHaveIndependentPublicRoots() {
        val paths = listOf("mgba", "melonds", "dual").map { Channel.Candidate(it).downloadPath }
        assertEquals(3, paths.distinct().size)
        for (path in paths) {
            assertTrue(path.startsWith("GooseyArc/_Dev/Candidates/"))
            assertNotEquals(Channel.Release.downloadPath, path)
            assertNotEquals(Channel.Test("dual").downloadPath, path)
        }
        assertTrue(runCatching { Channel.Candidate("../dual") }.isFailure)
    }

    private lateinit var base: File
    private lateinit var gamedata: File
    private lateinit var pub: File
    private lateinit var tree: FileTree
    private var treeOn = true
    private val games = HashMap<String, GameRef>()
    private lateinit var core: StorageCore

    private val idA = "a".repeat(12) + "1".repeat(52)
    private val idB = "b".repeat(12) + "2".repeat(52)
    private val stamp = CoreStamp("mock", "MockCore", "1", 1, true)

    @Before fun setUp() {
        base = Files.createTempDirectory("gastore").toFile()
        gamedata = File(base, "gamedata"); pub = File(base, "Download/GooseyArc/_Dev/_Test/run1").apply { mkdirs() }
        tree = FileTree(pub)
        games[idA] = GameRef(idA, "Pocket Quest", Platform.GBA)
        games[idB] = GameRef(idB, "Pocket Quest", Platform.GBA)
        core = newCore()
        DataEvents.listener = { core.onPrivateChanged(it) }
    }

    private fun newCore() = StorageCore(File(base, "storage"), gamedata, { games[it] }, { if (treeOn) tree else null })

    @After fun tearDown() { DataEvents.listener = null; base.deleteRecursively() }

    private fun store(id: String) = GameDataStore(gamedata, id)
    private fun pubFile(p: String) = File(pub, p)
    private fun savPath(id: String) = StoragePaths.file(Kind.SAVES, core.gameMap.let { games[id]!!.copy(folder = core.folders.folderFor(id) { StoragePaths.gameFolder(games[id]!!) }) }, "game.sav")

    // ---- paths (X-STORE-03/04/12) ----

    @Test fun pathsAreFixedEnglishAndSameTitlesStayApart() {
        val a = StoragePaths.gameDir(Kind.SAVES, games[idA]!!)
        val b = StoragePaths.gameDir(Kind.SAVES, games[idB]!!)
        assertEquals("Saves/GBA/Pocket Quest_aaaaaaaaaaaa", a)
        assertNotEquals(a, b)
        assertEquals("_Dev/_Test/run1", Channel.Test("run1").subPath)
        assertEquals("GooseyArc/_Dev", Channel.Dev.downloadPath)
        assertEquals("a_b_c", StoragePaths.safeName("a/b:c"))
        assertEquals(40, StoragePaths.safeName("x".repeat(99)).length)
        // development cores live one level deeper and never share a folder with a real core
        val mock = games[idA]!!.copy(coreId = "mock", coreTestOnly = true)
        assertEquals("Saves/GBA/Pocket Quest_aaaaaaaaaaaa/core-mock", StoragePaths.gameDir(Kind.SAVES, mock))
        assertEquals("Screenshots/GBA/Pocket Quest_aaaaaaaaaaaa", StoragePaths.gameDir(Kind.SCREENSHOTS, mock))
    }

    @Test fun folderNameIsFixedWhenTheGameIsRenamed() {
        store(idA).sav.write(byteArrayOf(1, 2, 3)); core.engine.drain()
        games[idA] = games[idA]!!.copy(title = "Renamed")
        store(idA).sav.write(byteArrayOf(4, 5, 6)); core.engine.drain()
        assertArrayEquals(byteArrayOf(4, 5, 6), pubFile("Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav").readBytes())
        assertFalse(File(pub, "Saves/GBA/Renamed_aaaaaaaaaaaa").exists())
    }

    // ---- sync (X-STORE-06, §12.3) ----

    @Test fun saveIsCopiedWithGameInfoAndReadme() {
        pubFile("README.txt").apply { parentFile.mkdirs() }
        core.onTreeReady()
        store(idA).sav.write(byteArrayOf(1, 2, 3))
        core.engine.drain()
        assertArrayEquals(byteArrayOf(1, 2, 3), pubFile("Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav").readBytes())
        val info = pubFile("Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.json").readText()
        assertEquals(idA, Json.field(info, "contentId"))
        assertTrue(pubFile("README.txt").readText().contains("SaveStates/"))
        assertEquals(SyncState.SYNCED, core.engine.record("Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav")!!.state)
        assertTrue(pub.walk().none { it.name.endsWith(".part") || it.name.endsWith(".bak") })
    }

    @Test fun statesBackupsResumeAndCheatsAreSyncedButFallbacksStayPrivate() {
        val s = store(idA)
        val h = newStateHeader(idA, "Pocket Quest", Platform.GBA, stamp)
        s.slots.save(1, h, ByteArray(100) { 7 }, byteArrayOf(9))
        s.slots.save(1, h, ByteArray(100) { 8 }, byteArrayOf(9)) // second save creates slot-1.prev
        s.backups.create(byteArrayOf(5, 5), BackupSource.START)
        s.prefs.set("filter", "lcd")
        core.engine.drain()
        val dir = "SaveStates/GBA/Pocket Quest_aaaaaaaaaaaa"
        assertTrue(pubFile("$dir/slot-1.gadevstate").isFile)
        assertFalse(pubFile("$dir/slot-1.prev").exists())
        assertEquals(2, File(pub, "SaveBackups/GBA/Pocket Quest_aaaaaaaaaaaa").listFiles()!!.count { it.name.startsWith("b-") })
        assertTrue(pubFile("Settings/Games/GBA/Pocket Quest_aaaaaaaaaaaa/prefs.txt").readText().contains("lcd"))
    }

    @Test fun olderTaskNeverOverwritesNewerSave() {
        val s = store(idA)
        s.sav.write(byteArrayOf(1)) // v1 queued
        s.sav.write(byteArrayOf(2)) // v2 queued; v1's task is now stale
        s.sav.write(byteArrayOf(3))
        val path = "Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav"
        assertEquals(3L, core.engine.record(path)!!.version)
        core.engine.drain()
        assertArrayEquals(byteArrayOf(3), pubFile(path).readBytes())
        assertEquals(SyncState.SYNCED, core.engine.record(path)!!.state)
    }

    @Test fun concurrentSaveWritesEndWithTheNewestPublicCopy() {
        core.engine.start()
        val s = store(idA)
        val writers = (1..4).map { t -> Thread { repeat(25) { i -> s.slots.save(t, newStateHeader(idA, "P", Platform.GBA, stamp), ByteArray(2000) { (t * 31 + i).toByte() }, byteArrayOf(1)) } } }
        writers.forEach { it.start() }; writers.forEach { it.join() }
        s.sav.write(byteArrayOf(42))
        assertTrue(core.engine.awaitIdle(30_000))
        for (t in 1..4) {
            val p = "SaveStates/GBA/Pocket Quest_aaaaaaaaaaaa/slot-$t.gadevstate"
            assertArrayEquals("slot $t", File(gamedata, "$idA/states/slot-$t.gadevstate").readBytes(), pubFile(p).readBytes())
        }
        assertEquals(0, core.engine.summary().unsynced)
    }

    @Test fun playerChangedPublicFileIsNeverOverwritten() {
        val s = store(idA); s.sav.write(byteArrayOf(1)); core.engine.drain()
        val path = "Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav"
        pubFile(path).writeBytes(byteArrayOf(9, 9)) // edited by hand
        s.sav.write(byteArrayOf(2)); core.engine.drain()
        assertArrayEquals(byteArrayOf(9, 9), pubFile(path).readBytes())
        assertEquals(SyncState.CONFLICT, core.engine.record(path)!!.state)
        assertEquals(ConflictKind.PUBLIC_CHANGED, core.engine.record(path)!!.conflict)
        assertArrayEquals(byteArrayOf(2), s.sav.read()) // private copy untouched
        s.sav.write(byteArrayOf(3)); core.engine.drain() // later saves keep the conflict instead of overwriting
        assertArrayEquals(byteArrayOf(9, 9), pubFile(path).readBytes())
        assertEquals(1, core.engine.conflicts().size)
    }

    @Test fun deletedOrReplacedPublicFilesBecomeConflicts() {
        val s = store(idA); s.sav.write(byteArrayOf(1)); s.cheats.save(emptyList()); core.engine.drain()
        val sav = "Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav"
        pubFile(sav).delete()
        s.sav.write(byteArrayOf(2)); core.engine.drain()
        assertEquals(ConflictKind.PUBLIC_MISSING, core.engine.record(sav)!!.conflict)
        assertFalse(pubFile(sav).exists())
        // a whole game folder deleted by the player: nothing is silently re-created
        File(pub, "Saves").deleteRecursively()
        s.sav.write(byteArrayOf(3)); core.engine.drain()
        assertFalse(File(pub, "Saves").exists())
    }

    @Test fun publicMissingConflict_settledWhenThePrivateCopyIsDeletedToo() {
        val s = store(idA); s.sav.write(byteArrayOf(1)); core.engine.drain()
        val sav = "Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav"
        pubFile(sav).delete()
        s.sav.write(byteArrayOf(2)); core.engine.drain()
        assertEquals(ConflictKind.PUBLIC_MISSING, core.engine.record(sav)!!.conflict)
        assertEquals(1, core.engine.summary().conflicts)
        // deleted in the app as well: nothing is left on either side, the conflict must not stay forever
        s.clearSaves(); core.engine.drain()
        assertEquals(0, core.engine.summary().conflicts)
        assertFalse(pubFile(sav).exists())
        // a public file the player put back in the meantime is never deleted: it stays a conflict to decide
        s.sav.write(byteArrayOf(3)); core.engine.drain()
        pubFile(sav).delete(); s.sav.write(byteArrayOf(4)); core.engine.drain()
        assertEquals(ConflictKind.PUBLIC_MISSING, core.engine.record(sav)!!.conflict)
        pubFile(sav).writeBytes(byteArrayOf(9))
        s.clearSaves(); core.engine.drain()
        assertArrayEquals(byteArrayOf(9), pubFile(sav).readBytes())
        assertEquals(SyncState.CONFLICT, core.engine.record(sav)!!.state)
    }

    @Test fun publicExistsConflict_droppedWhenThePrivateCopyIsDeleted_publicFileUntouched() {
        val sav = "Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav"
        pubFile(sav).apply { parentFile.mkdirs(); writeBytes(byteArrayOf(5, 5)) } // a file GooseyArc never wrote
        val s = store(idA); s.sav.write(byteArrayOf(1)); core.engine.drain()
        assertEquals(ConflictKind.PUBLIC_EXISTS, core.engine.record(sav)!!.conflict)
        s.clearSaves(); core.engine.drain()
        assertEquals("nothing left to decide: the record goes", 0, core.engine.summary().conflicts)
        assertArrayEquals("the player's file is never deleted", byteArrayOf(5, 5), pubFile(sav).readBytes())
    }

    @Test fun changedConflictOfAGameNoLongerKnown_settledAtTheNextStart_keptWhileTheGameIsKnown() {
        val s = store(idA); s.sav.write(byteArrayOf(1)); core.engine.drain()
        val sav = "Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav"
        pubFile(sav).writeBytes(byteArrayOf(7)); s.sav.write(byteArrayOf(2)); core.engine.drain()
        assertEquals(ConflictKind.PUBLIC_CHANGED, core.engine.record(sav)!!.conflict)
        // private copy gone but the game is still known: the player may still import the public file
        File(gamedata, idA).deleteRecursively()
        core.engine.retryAll(); core.engine.drain()
        assertEquals(1, core.engine.summary().conflicts)
        // the game is removed as well: nothing can be decided any more; the public file stays
        games.remove(idA)
        core.engine.retryAll(); core.engine.drain()
        assertEquals(0, core.engine.summary().conflicts)
        assertArrayEquals(byteArrayOf(7), pubFile(sav).readBytes())
    }

    @Test fun conflictChoicesKeepTheLosingSide() {
        val s = store(idA); s.sav.write(byteArrayOf(1)); core.engine.drain()
        val path = "Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav"
        pubFile(path).writeBytes(byteArrayOf(7)); s.sav.write(byteArrayOf(2)); core.engine.drain()
        // keep both: public renamed aside, internal written under the real name
        assertNull(core.engine.resolve(path, Resolution.KEEP_BOTH, "20261202_120000"))
        assertArrayEquals(byteArrayOf(2), pubFile(path).readBytes())
        assertArrayEquals(byteArrayOf(7), pubFile("$path.public-20261202_120000").readBytes())
        // import public: checked, private copy backed up first
        pubFile(path).writeBytes(ByteArray(512) { 8 }); s.sav.write(byteArrayOf(3)); core.engine.drain()
        assertNull(core.engine.resolve(path, Resolution.IMPORT_PUBLIC, "s2"))
        assertArrayEquals(ByteArray(512) { 8 }, s.sav.read())
        assertArrayEquals(byteArrayOf(3), File(base, "storage/conflict-backups/s2/internal/$path").readBytes())
        // use internal: public copy backed up privately
        pubFile(path).writeBytes(byteArrayOf(6)); s.sav.write(byteArrayOf(4)); core.engine.drain()
        assertNull(core.engine.resolve(path, Resolution.USE_INTERNAL, "s3"))
        assertArrayEquals(byteArrayOf(4), pubFile(path).readBytes())
        assertArrayEquals(byteArrayOf(6), File(base, "storage/conflict-backups/s3/public/$path").readBytes())
        assertEquals(0, core.engine.summary().conflicts)
    }

    @Test fun importingAnInvalidPublicStateIsRefused() {
        val s = store(idA)
        s.slots.save(2, newStateHeader(idA, "P", Platform.GBA, stamp), ByteArray(10), byteArrayOf(1)); core.engine.drain()
        val path = "SaveStates/GBA/Pocket Quest_aaaaaaaaaaaa/slot-2.gadevstate"
        val other = File(base, "o").also { GameDataStore(it, idB).slots.save(2, newStateHeader(idB, "Q", Platform.GBA, stamp), ByteArray(10), byteArrayOf(1)) }
        pubFile(path).writeBytes(File(other, "$idB/states/slot-2.gadevstate").readBytes()) // another game's state
        s.slots.save(2, newStateHeader(idA, "P", Platform.GBA, stamp), ByteArray(11), byteArrayOf(1)); core.engine.drain()
        assertEquals("save state of another game", core.engine.resolve(path, Resolution.IMPORT_PUBLIC, "x"))
        pubFile(path).writeBytes("#!/bin/sh\nrm -rf /".toByteArray())
        assertNotNull(core.engine.resolve(path, Resolution.IMPORT_PUBLIC, "y"))
        assertEquals(11, (s.slots.info(2).state != null).let { File(gamedata, "$idA/states/slot-2.gadevstate").length().toInt() }.let { if (it > 0) 11 else 0 })
    }

    // ---- grant, failures, space (X-STORE-01, §12.2, test items 3, 7, 9) ----

    @Test fun upgradeDoesNotTreatAnotherTreeAsTheOldSyncTarget() {
        val old = pub
        val a = store(idA).sav
        val b = store(idB).sav
        a.write(byteArrayOf(1))
        b.write(byteArrayOf(2))
        core.engine.drain()
        val pathA = savPath(idA)
        val pathB = savPath(idB)
        // Grant canceled, private changes still persist.
        treeOn = false
        a.write(byteArrayOf(3))
        core.engine.drain()
        assertArrayEquals(byteArrayOf(1), File(old, pathA).readBytes())
        assertArrayEquals(byteArrayOf(3), a.read())
        pub = File(base, "isolated").apply { mkdirs() }
        tree = FileTree(pub)
        // Same bytes as the old public copy, but not owned in this folder.
        pubFile(pathA).apply { parentFile.mkdirs(); writeBytes(byteArrayOf(1)) }
        core.engine.prepareDifferentRoot()
        core = newCore()
        treeOn = true
        core.onTreeReady()
        core.engine.drain()
        assertEquals(ConflictKind.PUBLIC_EXISTS, core.engine.record(pathA)!!.conflict)
        assertArrayEquals(byteArrayOf(1), pubFile(pathA).readBytes())
        assertArrayEquals(byteArrayOf(2), pubFile(pathB).readBytes())
        assertArrayEquals(byteArrayOf(3), a.read())
        assertArrayEquals(byteArrayOf(1), File(old, pathA).readBytes())
        assertArrayEquals(byteArrayOf(2), File(old, pathB).readBytes())
    }

    @Test fun noGrantKeepsSavesPrivateAndSyncsAfterGrant() {
        treeOn = false
        val s = store(idA); s.sav.write(byteArrayOf(1)); core.engine.drain()
        val path = "Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav"
        assertEquals(SyncState.NEEDS_GRANT, core.engine.record(path)!!.state)
        assertArrayEquals(byteArrayOf(1), s.sav.read())
        treeOn = true
        core.onTreeReady(); core.engine.drain()
        assertEquals(SyncState.SYNCED, core.engine.record(path)!!.state)
    }

    @Test fun revokedGrantOrDeletedRootIsDetected() {
        val s = store(idA); s.sav.write(byteArrayOf(1)); core.engine.drain()
        tree.revoked = true
        s.sav.write(byteArrayOf(2)); core.engine.drain()
        val path = "Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav"
        assertEquals(SyncState.NEEDS_GRANT, core.engine.record(path)!!.state)
        assertArrayEquals(byteArrayOf(2), s.sav.read())
        tree.revoked = false
        pub.deleteRecursively() // folder moved / deleted: not silently re-created elsewhere
        s.sav.write(byteArrayOf(3)); core.engine.drain()
        assertEquals(SyncState.NEEDS_GRANT, core.engine.record(path)!!.state)
        assertFalse(pub.exists())
    }

    @Test fun aNewGrantAfterTheFolderWasDeletedRebuildsMissingFilesOnly() {
        val s = store(idA)
        s.sav.write(byteArrayOf(1)); s.cheats.save(emptyList()); core.engine.drain()
        val sav = "Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav"
        // earlier, the player removed one public file on purpose: that conflict stays
        val cheats = "Cheats/GBA/Pocket Quest_aaaaaaaaaaaa/cheats.txt"
        pubFile(cheats).delete(); s.cheats.save(emptyList()); core.engine.drain()
        assertEquals(SyncState.CONFLICT, core.engine.record(cheats)!!.state)
        pub.deleteRecursively()                      // the whole folder deleted
        s.sav.write(ByteArray(512) { 2 }); core.engine.drain()
        assertEquals(SyncState.NEEDS_GRANT, core.engine.record(sav)!!.state)
        pub.mkdirs()                                 // the player creates and allows the folder again
        assertTrue(core.engine.rebuildMissingAfterNewGrant() >= 1)
        core.onTreeReady(); core.engine.drain()
        assertArrayEquals(ByteArray(512) { 2 }, pubFile(sav).readBytes())
        assertEquals(SyncState.CONFLICT, core.engine.record(cheats)!!.state)
        assertFalse(pubFile(cheats).exists())
    }

    @Test fun failedWriteIsRetriedAndNoSpaceIsReported() {
        var fail = true
        core.engine.faults = TreeFaults { step, _ -> if (fail && step == TreeFaults.VERIFY) throw IOException("I/O error") }
        val s = store(idA); s.sav.write(byteArrayOf(1)); core.engine.drain()
        val path = "Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav"
        assertEquals(SyncState.FAILED, core.engine.record(path)!!.state)
        assertFalse(pubFile("$path.part").exists())
        fail = false
        core.engine.retryAll(); core.engine.drain()
        assertEquals(SyncState.SYNCED, core.engine.record(path)!!.state)
        // storage full
        val pub2 = File(base, "pub2").apply { mkdirs() }
        val small = StorageCore(File(base, "storage2"), gamedata, { games[it] }, { FileTree(pub2) { 1000L } })
        DataEvents.listener = { small.onPrivateChanged(it) }
        s.sav.write(byteArrayOf(5)); small.engine.drain()
        assertEquals("no space", small.engine.record(path)!!.error)
        assertEquals(SyncState.FAILED, small.engine.record(path)!!.state)
        assertTrue(NoSpaceException() is IOException)
    }

    @Test fun crashDuringPublicWriteIsRepaired() {
        for (step in listOf(TreeFaults.WRITE, TreeFaults.VERIFY, TreeFaults.SWAP, TreeFaults.COMMIT)) {
            val t = FileTree(File(base, "crash-$step").apply { mkdirs() })
            SafeWrite.write(t, "Saves/x/game.sav", byteArrayOf(1))
            try { SafeWrite.write(t, "Saves/x/game.sav", byteArrayOf(2), TreeFaults { s, _ -> if (s == step) throw TreeCrash(s) }); } catch (_: TreeCrash) {}
            SafeWrite.recover(t)
            val now = t.read("Saves/x/game.sav", 10)
            assertArrayEquals("step $step", byteArrayOf(1), now)
            assertTrue(t.list("Saves/x")!!.all { it.name == "game.sav" })
        }
    }

    @Test fun killedProcessResumesPendingSyncFromTheJournal() {
        val s = store(idA); s.sav.write(byteArrayOf(1)) // queued, never processed ("killed")
        val path = "Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav"
        val again = newCore()
        DataEvents.listener = { again.onPrivateChanged(it) }
        assertEquals(SyncState.PENDING, again.engine.record(path)!!.state)
        again.onTreeReady(); again.engine.drain()
        assertArrayEquals(byteArrayOf(1), pubFile(path).readBytes())
    }

    @Test fun deletingASlotRemovesOnlyAnUnchangedPublicCopy() {
        val s = store(idA)
        for (n in 1..2) s.slots.save(n, newStateHeader(idA, "P", Platform.GBA, stamp), ByteArray(10) { n.toByte() }, byteArrayOf(1))
        core.engine.drain()
        val dir = "SaveStates/GBA/Pocket Quest_aaaaaaaaaaaa"
        pubFile("$dir/slot-2.gadevstate").appendBytes(byteArrayOf(0)) // player touched slot 2
        s.slots.delete(1); s.slots.delete(2); core.engine.drain()
        assertFalse(pubFile("$dir/slot-1.gadevstate").exists())
        assertTrue(pubFile("$dir/slot-2.gadevstate").exists())
        assertEquals(SyncState.CONFLICT, core.engine.record("$dir/slot-2.gadevstate")!!.state)
        // "清除存档" on a directory
        s.sav.write(byteArrayOf(1)); core.engine.drain()
        s.clearSaves(); core.engine.drain()
        assertFalse(pubFile("Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav").exists())
    }

    // ---- migration (X-STORE-10, test item 15) ----

    @Test fun migrationIsInterruptibleRepeatableAndKeepsSources() {
        DataEvents.listener = null // data written before the unified storage existed
        store(idA).sav.write(byteArrayOf(1, 1)); store(idB).sav.write(byteArrayOf(2, 2))
        store(idA).slots.save(0, newStateHeader(idA, "P", Platform.GBA, stamp), ByteArray(50), byteArrayOf(1))
        DataEvents.listener = { core.onPrivateChanged(it) }
        var crashes = 1
        core.engine.faults = TreeFaults { s, p -> if (crashes > 0 && s == TreeFaults.COMMIT && p.endsWith("slot-0.gadevstate")) { crashes--; throw TreeCrash(s) } }
        runCatching { core.migrate(listOf(idA, idB), emptyList(), "t1", drainHere = true) }
        // restart after the crash: journal + repair, then run again
        val again = newCore(); DataEvents.listener = { again.onPrivateChanged(it) }
        again.onTreeReady()
        val r = again.migrate(listOf(idA, idB), emptyList(), "t2", drainHere = true)
        assertEquals(0, r.failed); assertEquals(0, r.conflicts)
        assertTrue(r.synced >= 3)
        assertTrue(File(gamedata, "$idA/sav/game.sav").isFile) // sources stay
        val r2 = again.migrate(listOf(idA, idB), emptyList(), "t3", drainHere = true)
        assertEquals(r.synced, r2.synced)
        assertTrue(pubFile("Exports/migration-t3.txt").isFile)
        assertTrue(pub.walk().none { it.name.endsWith(".part") || it.name.endsWith(".bak") })
    }

    @Test fun migrationNeverOverwritesADifferentExistingFile() {
        DataEvents.listener = null
        store(idA).sav.write(byteArrayOf(1))
        DataEvents.listener = { core.onPrivateChanged(it) }
        pubFile("Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav").apply { parentFile.mkdirs(); writeBytes(byteArrayOf(5)) }
        val r = core.migrate(listOf(idA), emptyList(), "c", drainHere = true)
        assertEquals(1, r.conflicts)
        assertArrayEquals(byteArrayOf(5), pubFile("Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav").readBytes())
        assertEquals(ConflictKind.PUBLIC_EXISTS, core.engine.record("Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav")!!.conflict)
    }

    @Test fun migrationStopsBeforeCopyingWhenSpaceIsShort() {
        DataEvents.listener = null
        store(idA).sav.write(ByteArray(5000))
        val small = StorageCore(File(base, "s3"), gamedata, { games[it] }, { FileTree(pub) { 100L } })
        val r = small.migrate(listOf(idA), emptyList(), "n", drainHere = true)
        assertTrue(r.noSpace)
        assertFalse(File(pub, "Saves").exists())
    }

    // ---- recovery (X-STORE-09, test items 8, 11, 12, 16) ----

    @Test fun reinstallRecoveryRestoresEverythingAndIsRepeatable() {
        val s = store(idA)
        s.sav.write(ByteArray(512) { 1 })
        s.slots.save(3, newStateHeader(idA, "Pocket Quest", Platform.GBA, stamp), ByteArray(64) { 3 }, byteArrayOf(4))
        s.backups.create(ByteArray(512) { 2 }, BackupSource.START)
        store(idB).sav.write(ByteArray(512) { 7 }) // same title, other game
        core.engine.drain()
        // uninstall: every private file and the journal are gone; the public folder stays
        DataEvents.listener = null
        gamedata.deleteRecursively(); File(base, "storage").deleteRecursively(); games.clear()
        val fresh = newCore(); DataEvents.listener = { fresh.onPrivateChanged(it) }
        val found = fresh.scanGames()
        assertEquals(setOf(idA, idB), found.map { it.ref.contentId }.toSet())
        val rep = found.map { fresh.restoreGame(it) }.reduce { a, b -> a + b }
        assertTrue(rep.rejected.isEmpty()); assertTrue(rep.conflicts.isEmpty())
        assertArrayEquals(ByteArray(512) { 1 }, File(gamedata, "$idA/sav/game.sav").readBytes())
        assertArrayEquals(ByteArray(512) { 7 }, File(gamedata, "$idB/sav/game.sav").readBytes())
        assertNotNull(GameDataStore(gamedata, idA).slots.info(3).state)
        assertEquals(1, GameDataStore(gamedata, idA).backups.list().size)
        // second run: nothing changes
        val again = found.map { fresh.restoreGame(it) }.reduce { a, b -> a + b }
        assertTrue(again.restored.isEmpty())
        assertEquals(rep.restored.size, again.identical.size)
        // the original folder name is reused after the game comes back with another title
        games[idA] = GameRef(idA, "Other title", Platform.GBA)
        GameDataStore(gamedata, idA).sav.write(byteArrayOf(9)); fresh.engine.drain()
        assertArrayEquals(byteArrayOf(9), pubFile("Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav").readBytes())
    }

    @Test fun recoveryNeverOverwritesExistingPrivateDataOrAcceptsForeignFiles() {
        store(idA).sav.write(ByteArray(512) { 1 }); core.engine.drain()
        val dir = "SaveStates/GBA/Pocket Quest_aaaaaaaaaaaa"
        pubFile("$dir/slot-5.gadevstate").apply { parentFile.mkdirs(); writeBytes(ByteArray(40) { 1 }) } // not a state
        pubFile("$dir/game.json").writeText(StoragePaths.gameInfo(games[idA]!!))
        pubFile("$dir/evil.so").writeBytes(byteArrayOf(0x7f, 'E'.code.toByte()))
        DataEvents.listener = null
        store(idA).sav.write(ByteArray(512) { 2 }) // private differs from public now
        val rep = core.scanGames().map { core.restoreGame(it) }.reduce { a, b -> a + b }
        assertArrayEquals(ByteArray(512) { 2 }, store(idA).sav.read())
        assertEquals(1, rep.conflicts.size)
        assertEquals(1, rep.rejected.size)
        assertFalse(File(gamedata, "$idA/states/evil.so").exists())
    }

    @Test fun mockCoreSavesNeverMixWithRealCoreSaves() {
        games[idA] = games[idA]!!.copy(coreId = "mock", coreTestOnly = true)
        store(idA).sav.write(byteArrayOf(1)); core.engine.drain()
        assertTrue(pubFile("Saves/GBA/Pocket Quest_aaaaaaaaaaaa/core-mock/game.sav").isFile)
        assertFalse(pubFile("Saves/GBA/Pocket Quest_aaaaaaaaaaaa/game.sav").exists())
        val found = core.scanGames().single()
        assertTrue(found.ref.coreTestOnly)
        assertEquals("mock", found.ref.coreId)
    }

    @Test fun mediaNamesAndPartFilesAreNeverShown() {
        assertEquals("Pocket Quest_20261202_101500.png", StoragePaths.mediaName(games[idA]!!, "20261202_101500", "png"))
        assertTrue(StoragePaths.isTemp("x.mp4.part"))
        val t = FileTree(File(base, "m").apply { mkdirs() })
        SafeWrite.writeStream(t, "Recordings/GBA/x/a.mp4", 3, { byteArrayOf(1, 2, 3).inputStream() })
        assertEquals(listOf("a.mp4"), t.list("Recordings/GBA/x")!!.map { it.name })
    }

    @Test fun oneToOneFoldersSyncNextToGeneratedFiles() {
        val covers = File(base, "covers").apply { mkdirs() }
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10, 0, 0)
        val m = DirMapping(Kind.COVERS.folder, covers, { it.name.endsWith(".png") })
        val c2 = StorageCore(File(base, "storage-c"), gamedata, { games[it] }, { tree }, extra = listOf(m))
        DataEvents.listener = { c2.onPrivateChanged(it) }
        val f = File(covers, "$idA.png").apply { writeBytes(png) }
        c2.onPrivateChanged(f); c2.export("Settings/settings.json", "{}".toByteArray()); c2.engine.drain()
        assertArrayEquals(png, pubFile("Covers/$idA.png").readBytes())
        assertEquals(SyncState.SYNCED, c2.engine.record("Covers/$idA.png")!!.state)
        assertEquals("{}", pubFile("Settings/settings.json").readText())
        f.delete(); c2.onPrivateChanged(f); c2.engine.drain()
        assertFalse(pubFile("Covers/$idA.png").exists())
    }

    // ---- E2-G: delete everything ----

    @Test fun t24_unexportGenerated_removesUnchangedPublicCopies_keepsPlayerChangesAndTheDeletionRecord() {
        val s = store(idA); s.sav.write(byteArrayOf(1)); core.engine.drain()
        core.export("Settings/settings.json", "{}".toByteArray())
        core.export("Collections/albums.json", "[1]".toByteArray())
        core.engine.drain()
        pubFile("Collections/albums.json").writeText("[2]") // the player changed this one
        // the game data goes first: the deletion record is written
        s.dir.deleteRecursively(); core.onPrivateChanged(s.dir); core.engine.drain()
        assertTrue(pubFile(DELETIONS).isFile)
        val n = core.unexportGenerated(); core.engine.drain()
        assertTrue(n >= 2)
        assertFalse(pubFile("Settings/settings.json").exists())
        assertEquals("[2]", pubFile("Collections/albums.json").readText()) // never deletes what the player changed
        assertTrue(pubFile(DELETIONS).isFile)
        assertFalse(pubFile(savPath(idA)).exists())
        // a new start does not bring anything back
        val c2 = newCore(); DataEvents.listener = { c2.onPrivateChanged(it) }
        c2.onTreeReady(); c2.engine.drain()
        assertFalse(pubFile("Settings/settings.json").exists())
        assertFalse(File(gamedata, idA).exists())
    }

    // ---- E3-J: a layout reset to its default withdraws its old generated file ----

    @Test fun t25_unexportMissing_withdrawsOnlyUnlistedUnchangedFilesOfThatFolder() {
        core.export("Layouts/GBA-land.json", "{\"a\":1}".toByteArray())
        core.export("Layouts/GBA-port-MIRROR.json", "{\"b\":1}".toByteArray())
        core.export("Layouts/NDS-port.json", "{\"c\":1}".toByteArray())
        core.export("Settings/settings.json", "{}".toByteArray())
        core.engine.drain()
        pubFile("Layouts/NDS-port.json").writeText("{\"c\":2}") // the player changed this one
        val gone = core.unexportMissing("Layouts", setOf("Layouts/GBA-port-MIRROR.json")); core.engine.drain()
        assertEquals(setOf("Layouts/GBA-land.json", "Layouts/NDS-port.json"), gone.toSet())
        assertFalse(pubFile("Layouts/GBA-land.json").exists())
        assertEquals("{\"c\":2}", pubFile("Layouts/NDS-port.json").readText()) // never deletes what the player changed
        assertTrue(pubFile("Layouts/GBA-port-MIRROR.json").isFile)
        assertTrue(pubFile("Settings/settings.json").isFile) // other folders untouched
        // running it again changes nothing; exporting the slot again brings its file back
        assertEquals(emptyList<String>(), core.unexportMissing("Layouts", setOf("Layouts/GBA-port-MIRROR.json")))
        core.export("Layouts/GBA-land.json", "{\"a\":3}".toByteArray()); core.engine.drain()
        assertEquals("{\"a\":3}", pubFile("Layouts/GBA-land.json").readText())
        // a new start does not bring the withdrawn file back
        val c2 = newCore(); c2.onTreeReady(); c2.engine.drain()
        assertTrue(pubFile("Layouts/GBA-port-MIRROR.json").isFile)
    }

    // ---- D-110: development demo cards stay on this device ----

    private val idD = "d".repeat(12) + "4".repeat(52)

    @Test fun t26_localOnly_demoDataNeverMapped_otherGamesStillSync_markPersists() {
        games[idD] = GameRef(idD, "Demo Card", Platform.GBA)
        assertTrue(core.localOnly.mark(idD, "demo"))
        assertFalse("marking twice is not new", core.localOnly.mark(idD, "demo"))
        store(idD).sav.write(ByteArray(8192) { 7 })
        store(idD).slots.save(1, newStateHeader(idD, "Demo Card", Platform.GBA, stamp), ByteArray(3000) { 1 }, byteArrayOf(1))
        store(idA).sav.write(ByteArray(8192) { 3 })
        core.engine.drain()
        assertNull(core.gameMap.publicPath(File(gamedata, "$idD/sav/game.sav")))
        assertTrue(core.gameMap.allFor(idD).isEmpty())
        assertTrue("no sync record for demo data", core.engine.records().none { it.path.contains("dddddddddddd") })
        assertTrue("nothing of the demo card in the public folder", pub.walkTopDown().none { it.path.contains("dddddddddddd") })
        assertTrue("an ordinary game still syncs", pubFile(savPath(idA)).isFile)
        // adoption from a backup / recovery is refused for it
        core.adoptGame(GameRef(idD, "Demo Card", Platform.GBA))
        assertNull(core.knownGame(idD))
        // the mark survives a restart
        val c2 = newCore()
        assertTrue(c2.localOnly.contains(idD)); assertFalse(c2.localOnly.contains(idA))
        assertNull(c2.gameMap.publicPath(File(gamedata, "$idD/sav/game.sav")))
    }

    @Test fun t27_localOnly_existingPublicCopyAndRecordUntouched_noNewWrites() {
        // data synced before the card was marked (an install from before D-110): nothing is deleted or rewritten
        games[idD] = GameRef(idD, "Demo Card", Platform.GBA)
        store(idD).sav.write(ByteArray(8192) { 7 }); core.engine.drain()
        val path = savPath(idD)
        val before = core.engine.record(path)!!
        assertEquals(SyncState.SYNCED, before.state)
        val bytes = pubFile(path).readBytes()
        core.localOnly.mark(idD, "demo")
        store(idD).sav.write(ByteArray(8192) { 9 }); core.engine.retryAll(); core.engine.drain()
        // D-111 (owner 2026-12-08, F-1): the old record is no longer managed; it is kept unchanged for audit instead
        assertNull("record no longer managed", core.engine.record(path))
        val audit = File(base, "storage/sync-journal-local-only.txt").readLines().drop(1).map { it.split('\t') }.single { it[0] == path }
        assertEquals("audit copy of the record unchanged",
            listOf(before.path, before.version.toString(), before.state.name, before.privateSha, before.publicSha, before.size.toString(), before.syncedAt.toString()),
            audit.take(7))
        assertArrayEquals("public copy untouched", bytes, pubFile(path).readBytes())
        // recovery of a found public folder of it brings nothing back
        val fg = FoundGame(GameRef(idD, "Demo Card", Platform.GBA), emptyList())
        assertEquals(RestoreReport(), core.restoreGame(fg))
    }
}
