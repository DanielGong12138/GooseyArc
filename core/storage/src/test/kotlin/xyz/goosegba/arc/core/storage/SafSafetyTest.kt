// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.storage

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import xyz.goosegba.arc.core.gamedata.CoreStamp
import xyz.goosegba.arc.core.gamedata.DataEvents
import xyz.goosegba.arc.core.gamedata.GameDataStore
import xyz.goosegba.arc.core.gamedata.NoSpaceException
import xyz.goosegba.arc.core.gamedata.newStateHeader
import xyz.goosegba.arc.core.model.Platform
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files

/**
 * E0-S owner supplement (2026-12-02) 二、三、四: SAF is not assumed to be atomic. A provider double ([QuirkTree]) can
 * refuse renames, rename to another name (as SafTree reports a changed document id), lose the grant in the middle
 * of a write, return corrupted data on read-back or run out of space. In every case the private save stays the
 * authoritative valid copy, the last valid public copy survives, and a task is only SYNCED after the final file was
 * read back and checked.
 */
class SafSafetyTest {
    private lateinit var base: File
    private lateinit var gamedata: File
    private lateinit var pubDir: File
    private lateinit var tree: QuirkTree
    private val games = HashMap<String, GameRef>()
    private lateinit var core: StorageCore
    private val id = "c".repeat(12) + "3".repeat(52)
    private val id2 = "d".repeat(12) + "4".repeat(52)
    private val stamp = CoreStamp("mock", "MockCore", "1", 1, true)
    private val sav = "Saves/GBA/Safe_cccccccccccc/game.sav"

    /** FileTree with provider quirks switched on by the tests. */
    class QuirkTree(val inner: FileTree) : PublicTree by inner {
        var noRename = false
        var renameElsewhere = false
        var corruptReadOf: String? = null
        var revokeAfterBlocks = -1
        var failDelete = false
        override fun delete(path: String): Boolean = if (failDelete) false else inner.delete(path)
        var blocks = 0
        override fun rename(path: String, newName: String) {
            if (noRename) throw RenameUnsupportedException("no rename")
            if (renameElsewhere) {
                inner.rename(path, "$newName (1)") // the provider picked another name: SafTree sees another document id
                throw IOException("provider renamed $path to $newName (1)")
            }
            inner.rename(path, newName)
        }
        override fun openRead(path: String): InputStream? {
            val s = inner.openRead(path) ?: return null
            if (corruptReadOf != null && path.endsWith(corruptReadOf!!)) return (s.use { it.readBytes() }.also { if (it.isNotEmpty()) it[0] = (it[0] + 1).toByte() }).inputStream()
            return s
        }
        override fun openWrite(path: String): OutputStream = inner.openWrite(path)
        override fun read(path: String, max: Long): ByteArray? = openRead(path)?.use { readLimited(it, max) }
        override fun write(path: String, bytes: ByteArray) { openWrite(path).use { it.write(bytes) } }
    }

    @Before fun setUp() {
        base = Files.createTempDirectory("gasaf").toFile()
        gamedata = File(base, "gamedata"); pubDir = File(base, "pub").apply { mkdirs() }
        tree = QuirkTree(FileTree(pubDir))
        games[id] = GameRef(id, "Safe", Platform.GBA); games[id2] = GameRef(id2, "Other", Platform.GBA)
        core = StorageCore(File(base, "storage"), gamedata, { games[it] }, { tree })
        DataEvents.listener = { core.onPrivateChanged(it) }
    }

    @After fun tearDown() { DataEvents.listener = null; base.deleteRecursively() }

    private fun store(g: String = id) = GameDataStore(gamedata, g)
    private fun pub(p: String) = File(pubDir, p)
    private fun names(dir: String) = File(pubDir, dir).list()!!.sorted()
    private fun good(fill: Int) = ByteArray(8192) { fill.toByte() }

    /** A first good copy in both places. */
    private fun baseline() { store().sav.write(good(1)); core.engine.drain(); assertArrayEquals(good(1), pub(sav).readBytes()) }

    private fun crashAt(step: String) { core.engine.faults = TreeFaults { s, _ -> if (s == step) throw TreeCrash(s) } }

    @Test fun recoveryDoesNotTouchAnInFlightReplacement() {
        baseline()
        val done = java.util.concurrent.FutureTask { SafeWrite.recover(tree) }
        val duringSwap = TreeFaults { step, path ->
            if (step == TreeFaults.COMMIT && path == sav) {
                Thread(done, "ConcurrentRecovery").start()
                assertEquals(0, done.get(5, java.util.concurrent.TimeUnit.SECONDS))
                assertTrue(pub("$sav.part").isFile)
                assertTrue(pub("$sav.bak").isFile)
            }
        }
        SafeWrite.write(tree, sav, good(2), duringSwap)
        assertArrayEquals(good(2), pub(sav).readBytes())
        assertFalse(pub("$sav.part").exists())
        assertFalse(pub("$sav.bak").exists())
    }

    @Test fun anotherWriterCannotReplaceThePendingPart() {
        baseline()
        val duringSwap = TreeFaults { step, path ->
            if (step == TreeFaults.COMMIT && path == sav) {
                val error = runCatching { SafeWrite.write(tree, sav, good(3)) }.exceptionOrNull()
                assertTrue(error is IOException)
                assertArrayEquals(good(2), pub("$sav.part").readBytes())
            }
        }
        SafeWrite.write(tree, sav, good(2), duringSwap)
        assertArrayEquals(good(2), pub(sav).readBytes())
        SafeWrite.write(tree, sav, good(4))
        assertArrayEquals(good(4), pub(sav).readBytes())
    }

    @Test fun regrantAfterInterruptedRenameKeepsTheLastVerifiedPublicHash() {
        baseline()
        crashAt(TreeFaults.COMMIT)
        store().sav.write(good(2))
        assertTrue(runCatching { core.engine.drain() }.exceptionOrNull() is TreeCrash)
        assertTrue(pub("$sav.bak").isFile)
        assertFalse(pub(sav).exists())
        restart()
        core.onTreeReady(newGrant = true)
        core.engine.drain()
        assertEquals(SyncState.SYNCED, core.engine.record(sav)!!.state)
        assertArrayEquals(good(2), pub(sav).readBytes())
        assertArrayEquals(good(2), store().sav.read())
    }

    @Test fun regrantDoesNotOverwriteAnExternalChange() {
        baseline()
        pub(sav).writeBytes(good(3))
        store().sav.write(good(2))
        core.onTreeReady(newGrant = true)
        core.engine.drain()
        assertEquals(ConflictKind.PUBLIC_CHANGED, core.engine.record(sav)!!.conflict)
        assertArrayEquals(good(3), pub(sav).readBytes())
        assertArrayEquals(good(2), store().sav.read())
    }

    private fun restart(): StorageCore {
        core.engine.faults = TreeFaults.None
        val c = StorageCore(File(base, "storage"), gamedata, { games[it] }, { tree })
        DataEvents.listener = { c.onPrivateChanged(it) }
        core = c
        return c
    }

    // ---- 二、1–9 ----

    @Test fun t1_killedWhileWritingTheTempFile() {
        baseline()
        crashAt(TreeFaults.STREAM)
        store().sav.write(good(2)); runCatching { core.engine.drain() }
        assertArrayEquals(good(1), pub(sav).readBytes())
        assertArrayEquals(good(2), store().sav.read()) // private authoritative copy untouched
        restart().onTreeReady(); core.engine.drain()
        assertEquals(listOf("game.json", "game.sav"), names(parentOf(sav)))
        assertArrayEquals(good(2), pub(sav).readBytes())
    }

    @Test fun t2_killedAfterTempWrittenBeforeReplace() {
        baseline()
        crashAt(TreeFaults.SWAP)
        store().sav.write(good(2)); runCatching { core.engine.drain() }
        assertTrue(pub("$sav.part").isFile); assertArrayEquals(good(1), pub(sav).readBytes())
        restart().onTreeReady(); core.engine.drain()
        assertArrayEquals(good(2), pub(sav).readBytes()); assertFalse(pub("$sav.part").exists())
    }

    @Test fun t3_originalMovedAsideButReplacementFails() {
        baseline()
        var fail = true
        core.engine.faults = TreeFaults { s, _ -> if (fail && s == TreeFaults.COMMIT) throw IOException("rename refused") }
        store().sav.write(good(2)); core.engine.drain()
        assertArrayEquals("old copy back under its name", good(1), pub(sav).readBytes())
        assertFalse(pub("$sav.bak").exists()); assertFalse(pub("$sav.part").exists())
        assertEquals(SyncState.FAILED, core.engine.record(sav)!!.state)
        // and when killed exactly there, the next start puts the old copy back
        crashAt(TreeFaults.COMMIT)
        store().sav.write(good(3)); runCatching { core.engine.drain() }
        assertFalse(pub(sav).exists()); assertTrue(pub("$sav.bak").isFile)
        fail = false
        restart(); SafeWrite.recover(tree)
        assertArrayEquals(good(1), pub(sav).readBytes())
        core.onTreeReady(); core.engine.drain()
        assertArrayEquals(good(3), pub(sav).readBytes())
    }

    @Test fun t4_grantRevokedDuringWrite() {
        baseline()
        core.engine.faults = TreeFaults { s, _ -> if (s == TreeFaults.STREAM) tree.inner.revoked = true }
        store().sav.write(good(2)); core.engine.drain()
        assertEquals(SyncState.NEEDS_GRANT, core.engine.record(sav)!!.state)
        assertArrayEquals(good(2), store().sav.read())
        tree.inner.revoked = false; core.engine.faults = TreeFaults.None
        core.onTreeReady(); core.engine.drain()
        assertArrayEquals(good(2), pub(sav).readBytes())
        assertEquals(listOf("game.json", "game.sav"), names(parentOf(sav)))
    }

    @Test fun t5_providerWithoutRename_usesVerifiedCopies_andRecoversCutCopy() {
        tree.noRename = true
        baseline()
        store().sav.write(good(2)); core.engine.drain()
        assertArrayEquals(good(2), pub(sav).readBytes())
        assertEquals(listOf("game.json", "game.sav"), names(parentOf(sav)))
        // killed after the copy over the real name, before it was checked: file + .part + .bak → the old copy returns
        crashAt(TreeFaults.FINAL)
        store().sav.write(good(3)); runCatching { core.engine.drain() }
        pub(sav).writeBytes(good(3).copyOf(100)) // simulate the half-written copy a crash would leave
        restart(); SafeWrite.recover(tree)
        assertArrayEquals(good(2), pub(sav).readBytes())
        core.onTreeReady(); core.engine.drain()
        assertArrayEquals(good(3), pub(sav).readBytes())
    }

    @Test fun t6_renameEndsUpUnderAnotherName() {
        baseline()
        tree.renameElsewhere = true
        store().sav.write(good(2)); core.engine.drain()
        assertEquals(SyncState.FAILED, core.engine.record(sav)!!.state)
        assertTrue("a valid copy stays reachable", pub(sav).isFile || pub("$sav.bak (1)").isFile)
        assertArrayEquals(good(2), store().sav.read())
        tree.renameElsewhere = false
        File(pubDir, parentOf(sav)).listFiles()!!.filter { it.name.contains(" (1)") }.forEach { f ->
            if (!pub(sav).exists() && f.name.startsWith("game.sav.bak")) f.renameTo(pub(sav)) else f.delete()
        }
        core.engine.retryAll(); core.engine.drain()
        assertArrayEquals(good(2), pub(sav).readBytes())
    }

    @Test fun t7_verificationFails_nothingReplaced() {
        baseline()
        tree.corruptReadOf = ".part"
        store().sav.write(good(2)); core.engine.drain()
        assertEquals(SyncState.FAILED, core.engine.record(sav)!!.state)
        assertArrayEquals(good(1), pub(sav).readBytes()); assertFalse(pub("$sav.part").exists())
        // a final file that reads back wrong after the commit is not accepted either
        tree.corruptReadOf = null
        var once = true
        core.engine.faults = TreeFaults { s, _ -> if (s == TreeFaults.FINAL && once) { once = false; tree.corruptReadOf = "game.sav" } }
        core.engine.retryAll(); core.engine.drain()
        tree.corruptReadOf = null
        assertEquals(SyncState.FAILED, core.engine.record(sav)!!.state)
        assertArrayEquals(good(1), pub(sav).readBytes())
        core.engine.faults = TreeFaults.None
        core.engine.retryAll(); core.engine.drain()
        assertEquals(SyncState.SYNCED, core.engine.record(sav)!!.state)
    }

    @Test fun t8_noSpaceDuringSync() {
        baseline()
        core.engine.faults = TreeFaults { s, _ -> if (s == TreeFaults.STREAM) throw NoSpaceException() }
        store().sav.write(good(2)); core.engine.drain()
        assertEquals("no space", core.engine.record(sav)!!.error)
        assertArrayEquals(good(1), pub(sav).readBytes()); assertFalse(pub("$sav.part").exists())
    }

    @Test fun t9_restartFinishesUnfinishedTransactions() {
        baseline()
        crashAt(TreeFaults.COMMIT)
        store().sav.write(good(2)); runCatching { core.engine.drain() }
        val c = restart()
        assertEquals(SyncState.PENDING, c.engine.record(sav)!!.state)
        c.onTreeReady(); c.engine.drain()
        assertArrayEquals(good(2), pub(sav).readBytes())
        assertEquals(SyncState.SYNCED, c.engine.record(sav)!!.state)
    }

    // ---- 三 ----

    @Test fun c1_newSaveArrivesWhileItsSyncRuns() {
        baseline()
        var injected = false
        core.engine.faults = TreeFaults { s, _ -> if (s == TreeFaults.VERIFY && !injected) { injected = true; store().sav.write(good(9)) } }
        store().sav.write(good(2)); core.engine.drain()
        assertArrayEquals(good(9), pub(sav).readBytes())
        assertEquals(SyncState.SYNCED, core.engine.record(sav)!!.state)
    }

    @Test fun c2_twoGamesSaveAtTheSameTime() {
        core.engine.start()
        val ts = listOf(id, id2).map { g -> Thread { repeat(30) { i -> store(g).sav.write(ByteArray(8192) { (i + g[0].code).toByte() }) } } }
        ts.forEach { it.start() }; ts.forEach { it.join() }
        assertTrue(core.engine.awaitIdle(30_000))
        assertArrayEquals(store(id).sav.read(), pub(sav).readBytes())
        assertArrayEquals(store(id2).sav.read(), pub("Saves/GBA/Other_dddddddddddd/game.sav").readBytes())
    }

    @Test fun c3_syncedButKilledBeforeTheJournalWasWritten() {
        baseline()
        // the public file already holds the new save, the journal still says PENDING with the old checksum
        store().sav.write(good(2))
        pub(sav).writeBytes(good(2))
        val c = restart()
        val before = pub(sav).lastModified()
        c.onTreeReady(); c.engine.drain()
        assertEquals(SyncState.SYNCED, c.engine.record(sav)!!.state)
        assertEquals("identical file is not rewritten", before, pub(sav).lastModified())
    }

    @Test fun c4_playerEditsBetweenCheckAndReplace() {
        baseline()
        core.engine.faults = TreeFaults { s, _ -> if (s == TreeFaults.SWAP) pub(sav).writeBytes(good(7)) }
        store().sav.write(good(2)); core.engine.drain()
        assertArrayEquals("the player's edit is kept", good(7), pub(sav).readBytes())
        assertEquals(SyncState.CONFLICT, core.engine.record(sav)!!.state)
        assertArrayEquals(good(2), store().sav.read())
    }

    @Test fun c5_repeatedRunsChangeNothing() {
        baseline()
        val r = core.engine.record(sav)!!
        core.engine.retryAll(); core.engine.drain(); restart().onTreeReady(); core.engine.drain()
        assertEquals(r.publicSha, core.engine.record(sav)!!.publicSha)
        assertEquals(SyncState.SYNCED, core.engine.record(sav)!!.state)
    }

    // ---- 四 ----

    @Test fun d1_externalDeleteKeepsInternal_appDeleteLeavesTombstone() {
        val s = store()
        s.slots.save(1, newStateHeader(id, "Safe", Platform.GBA, stamp), ByteArray(100), byteArrayOf(1))
        s.slots.save(2, newStateHeader(id, "Safe", Platform.GBA, stamp), ByteArray(100), byteArrayOf(1))
        core.engine.drain()
        val dir = "SaveStates/GBA/Safe_cccccccccccc"
        // deleted outside the app: internal data stays, the player decides
        pub("$dir/slot-1.gadevstate").delete()
        s.slots.save(1, newStateHeader(id, "Safe", Platform.GBA, stamp), ByteArray(101), byteArrayOf(1)); core.engine.drain()
        assertNotNullState(s.slots.info(1).state)
        assertEquals(ConflictKind.PUBLIC_MISSING, core.engine.record("$dir/slot-1.gadevstate")!!.conflict)
        // deleted in the app: public copy removed and a tombstone stops recovery from bringing back a stale copy
        val stale = pub("$dir/slot-2.gadevstate").readBytes()
        s.slots.delete(2); core.engine.drain()
        assertFalse(pub("$dir/slot-2.gadevstate").exists())
        assertTrue(core.engine.record("$dir/slot-2.gadevstate")!!.deleted)
        pub("$dir/slot-2.gadevstate").writeBytes(stale) // e.g. a file-manager "undo" or an old backup copy
        val rep = core.scanGames().map { core.restoreGame(it) }.reduce { a, b -> a + b }
        assertTrue(rep.rejected.toString(), rep.rejected.any { it.first.endsWith("slot-2.gadevstate") && it.second == "deleted in the app" })
        assertTrue(s.slots.info(2).state == null)
        assertEquals(0, core.engine.summary().synced - core.engine.records().count { it.state == SyncState.SYNCED && !it.deleted })
    }

    private fun assertNotNullState(x: Any?) = assertTrue(x != null)

    @Test fun d3_deletionRecordKeepsAStaleCopyFromComingBackAfterAReinstall() {
        val s = store()
        for (n in 1..2) s.slots.save(n, newStateHeader(id, "Safe", Platform.GBA, stamp), ByteArray(200) { n.toByte() }, byteArrayOf(1))
        core.engine.drain()
        val dir = "SaveStates/GBA/Safe_cccccccccccc"
        tree.failDelete = true                 // the provider refuses to delete the public copy
        s.slots.delete(1); core.engine.drain()
        assertTrue(pub("$dir/slot-1.gadevstate").isFile)
        assertEquals("refused deletion is retried, not reported done", SyncState.FAILED, core.engine.record("$dir/slot-1.gadevstate")!!.state)
        val rec = String(pub(DELETIONS).readBytes())
        assertTrue(rec, rec.contains("gooseyarc-deletions") && rec.contains("$dir/slot-1.gadevstate"))
        // the player puts a DIFFERENT copy into slot 2's place later: that one must come back
        s.slots.delete(2); core.engine.drain()
        pub("$dir/slot-2.gadevstate").writeBytes(GameDataStore(File(base, "x"), id).let { o -> o.slots.save(2, newStateHeader(id, "Safe", Platform.GBA, stamp), ByteArray(300) { 7 }, byteArrayOf(1)); File(base, "x/$id/states/slot-2.gadevstate").readBytes() })
        // reinstall: private data and journal are gone
        DataEvents.listener = null
        gamedata.deleteRecursively(); File(base, "storage").deleteRecursively()
        tree.failDelete = false
        val fresh = StorageCore(File(base, "storage"), gamedata, { games[it] }, { tree })
        val rep = fresh.scanGames().map { fresh.restoreGame(it) }.reduce { a, b -> a + b }
        assertTrue(rep.toString(), rep.rejected.any { it.first.endsWith("slot-1.gadevstate") && it.second == "deleted in the app" })
        assertFalse(File(gamedata, "$id/states/slot-1.gadevstate").exists())
        assertTrue("a copy the player put back is new data and comes back", File(gamedata, "$id/states/slot-2.gadevstate").isFile)
    }

    @Test fun d2_bigFilesAreStreamed() {
        val big = File(base, "big.bin").apply { outputStream().use { o -> val b = ByteArray(1 shl 20) { 5 }; repeat(48) { o.write(b) } } }
        val rt = Runtime.getRuntime(); System.gc()
        val before = rt.totalMemory() - rt.freeMemory()
        var peak = 0L
        val w = SafeWrite.writeStream(tree, "ROMs/NDS/big.nds", big.length(), { big.inputStream() }, TreeFaults { s, _ -> if (s == TreeFaults.STREAM) peak = maxOf(peak, rt.totalMemory() - rt.freeMemory()) })
        assertEquals(big.length(), w.size)
        assertTrue("48 MB copied with ${(peak - before) / 1024 / 1024} MB more heap", peak - before < 24L * 1024 * 1024)
    }
    // ---- Phase 1 follow-up 2.2: Settings/deletions.json across grant loss, regrant, reinstall and re-import ----

    private val sdir = "SaveStates/GBA/Safe_cccccccccccc"
    private fun twoSlots() { val s = store(); for (n in 1..2) s.slots.save(n, newStateHeader(id, "Safe", Platform.GBA, stamp), ByteArray(200) { n.toByte() }, byteArrayOf(1)); core.engine.drain() }
    private fun reinstall(): StorageCore {
        DataEvents.listener = null
        gamedata.deleteRecursively(); File(base, "storage").deleteRecursively()
        return restart()
    }
    private fun recover(c: StorageCore): RestoreReport { c.restoreDeletions(); return c.scanGames().map { c.restoreGame(it) }.reduce { a, b -> a + b } }

    @Test fun d4_deletedWhileFolderUnavailable_warnsUntilSynced_thenSurvivesReinstall() {
        twoSlots()
        tree.inner.revoked = true                       // grant lost / folder not reachable
        store().slots.delete(1); core.engine.drain()
        assertTrue(pub("$sdir/slot-1.gadevstate").isFile)   // old public copy still there
        assertEquals(SyncState.NEEDS_GRANT, core.engine.record(DELETIONS)!!.state)
        assertEquals("not synced: the storage page warns", 1, core.unsyncedDeletions())
        // the player grants again: the deletion and its record reach the public folder
        tree.inner.revoked = false
        core.onTreeReady(); core.engine.drain()
        assertFalse(pub("$sdir/slot-1.gadevstate").exists())
        assertEquals(0, core.unsyncedDeletions())
        val fresh = reinstall()
        val rep = recover(fresh)
        assertFalse(File(gamedata, "$id/states/slot-1.gadevstate").exists())
        assertTrue(File(gamedata, "$id/states/slot-2.gadevstate").isFile)
        assertTrue(rep.conflicts.isEmpty())
    }

    @Test fun d5_unsyncedDeletion_isNotPromisedAcrossReinstall() {
        twoSlots()
        tree.inner.revoked = true
        store().slots.delete(1); core.engine.drain()
        assertEquals(1, core.unsyncedDeletions())
        // uninstalled before the folder came back: the public record never learnt of the deletion
        tree.inner.revoked = false
        val fresh = reinstall()
        recover(fresh)
        // the app warned about exactly this; the old copy comes back as ordinary data, nothing is lost or invented
        assertTrue(File(gamedata, "$id/states/slot-1.gadevstate").isFile)
        assertEquals(0, fresh.unsyncedDeletions())
    }

    @Test fun d6_staleCopyStays_recordIsTakenBack_andANewDeletionAfterReinstallKeepsTheOldOne() {
        twoSlots()
        tree.failDelete = true                          // the old public copy cannot be removed
        store().slots.delete(1); core.engine.drain()
        assertTrue(pub("$sdir/slot-1.gadevstate").isFile)
        assertEquals(SyncState.SYNCED, core.engine.record(DELETIONS)!!.state)
        assertEquals("the record is public: safe across a reinstall", 0, core.unsyncedDeletions())
        tree.failDelete = false
        val fresh = reinstall()
        val rep = recover(fresh)
        assertTrue(rep.rejected.any { it.first.endsWith("slot-1.gadevstate") })
        assertFalse(File(gamedata, "$id/states/slot-1.gadevstate").exists())
        assertTrue(fresh.deletionPaths().contains("$sdir/slot-1.gadevstate"))  // taken back into the private record
        // a new deletion on the new install: the public record is replaced (no conflict) and keeps the old entry
        GameDataStore(gamedata, id).slots.delete(2); fresh.engine.drain()
        assertEquals(SyncState.SYNCED, fresh.engine.record(DELETIONS)!!.state)
        val text = String(pub(DELETIONS).readBytes())
        assertTrue(text, text.contains("$sdir/slot-1.gadevstate"))
        // second reinstall: slot 1 (stale copy still there) stays deleted
        val again = reinstall()
        recover(again)
        assertFalse(File(gamedata, "$id/states/slot-1.gadevstate").exists())
        assertFalse(File(gamedata, "$id/states/slot-2.gadevstate").exists())
    }

    @Test fun d7_playerReimportsTheSameData_itIsNotTreatedAsDeleted() {
        twoSlots()
        val bytes = File(gamedata, "$id/states/slot-1.gadevstate").readBytes()
        tree.failDelete = true
        store().slots.delete(1); core.engine.drain()
        assertTrue(core.deletionPaths().contains("$sdir/slot-1.gadevstate"))
        // the player brings exactly the same state back on purpose (import / restore from their own copy)
        tree.failDelete = false
        File(gamedata, "$id/states/slot-1.gadevstate").let { f -> f.parentFile.mkdirs(); xyz.goosegba.arc.core.gamedata.AtomicFiles.write(f, bytes) }
        core.onPrivateChanged(File(gamedata, "$id/states/slot-1.gadevstate")); core.engine.drain()
        assertFalse(core.deletionPaths().contains("$sdir/slot-1.gadevstate"))
        assertFalse(String(pub(DELETIONS).readBytes()).contains("slot-1.gadevstate"))
        val fresh = reinstall()
        val rep = recover(fresh)
        assertTrue(rep.rejected.toString(), rep.rejected.none { it.first.endsWith("slot-1.gadevstate") })
        assertArrayEquals(bytes, File(gamedata, "$id/states/slot-1.gadevstate").readBytes())
    }
}
