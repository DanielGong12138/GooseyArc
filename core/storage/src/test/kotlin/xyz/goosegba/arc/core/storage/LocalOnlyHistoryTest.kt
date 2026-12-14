// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.storage

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import xyz.goosegba.arc.core.gamedata.DataEvents
import xyz.goosegba.arc.core.gamedata.GameDataStore
import xyz.goosegba.arc.core.gamedata.sha256
import xyz.goosegba.arc.core.model.Platform
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * F-1 (owner 2026-12-08): sync records of a development demo card left by an install from before D-110. Once the card is
 * known as local-only, none of its records may write, delete, import, raise a conflict or count as unsynced — whatever
 * state the record was in and whatever happens next (new grant, restart, repeated sync, a mark arriving while a task is
 * queued). Its public files keep their exact bytes. Ordinary games keep every rule (sync, conflicts, deletions, D-104).
 * Only existing engine API is used, so the same tests run against the code before the fix (evidence: E4-F/f1).
 */
class LocalOnlyHistoryTest {
    private lateinit var base: File
    private lateinit var gamedata: File
    private lateinit var pub: File
    private lateinit var tree: FileTree
    private var treeOn = true
    private val games = HashMap<String, GameRef>()
    private lateinit var core: StorageCore
    /** Library lookup like StorageHub.gameRef: a row flagged isDemo is marked local-only on lookup and gives null. */
    private val demoRows = HashSet<String>()

    private val idA = "a".repeat(12) + "1".repeat(52)
    private val idD = "d".repeat(12) + "4".repeat(52)
    /** The real demo ids are not hexadecimal ("demo-0" … "demo-7"). */
    private val idDemo3 = "demo-3"

    @Before fun setUp() {
        base = Files.createTempDirectory("gaf1").toFile()
        gamedata = File(base, "gamedata"); pub = File(base, "Download/GooseyArc/_Dev/_Test/f1").apply { mkdirs() }
        tree = FileTree(pub)
        games[idA] = GameRef(idA, "Pocket Quest", Platform.GBA)
        games[idD] = GameRef(idD, "Demo Card", Platform.GBA)
        games[idDemo3] = GameRef(idDemo3, "像素花园", Platform.GBC)
        core = newCore()
        DataEvents.listener = { core.onPrivateChanged(it) }
    }

    private fun newCore(): StorageCore {
        lateinit var c: StorageCore
        c = StorageCore(File(base, "storage"), gamedata, { cid ->
            if (cid in demoRows) { c.localOnly.mark(cid, "demo"); null } else games[cid]
        }, { if (treeOn) tree else null })
        return c
    }

    private fun restart() { core = newCore(); DataEvents.listener = { core.onPrivateChanged(it) } }

    @After fun tearDown() { DataEvents.listener = null; base.deleteRecursively() }

    private fun store(id: String) = GameDataStore(gamedata, id)
    private fun pubFile(p: String) = File(pub, p)
    private fun savPath(id: String) = StoragePaths.file(Kind.SAVES, games[id]!!.copy(folder = core.folders.folderFor(id) { StoragePaths.gameFolder(games[id]!!) }), "game.sav")
    private fun pubSha(p: String): String? = pubFile(p).takeIf { it.isFile }?.let { sha256(it.readBytes()) }

    /** Everything a new grant, a start and "立即同步" do, [times] times. */
    private fun grantAndSync(times: Int = 1) {
        treeOn = true
        repeat(times) {
            core.onTreeReady()
            core.engine.rebuildMissingAfterNewGrant()
            core.engine.retryAll()
            core.engine.settleOrphanConflicts()
            core.engine.drain()
        }
    }

    /** A demo card synced by an old install: its save is in the public folder and the record is SYNCED. */
    private fun oldSyncedDemo(id: String = idD): String {
        store(id).sav.write(ByteArray(8192) { 7 }); core.engine.drain()
        val p = savPath(id)
        assertEquals(SyncState.SYNCED, core.engine.record(p)!!.state)
        assertTrue(pubFile(p).isFile)
        return p
    }

    /** The demo card becomes known as local-only (D-110 install: seeding / library lookup marks it). */
    private fun markDemo(id: String = idD) { core.localOnly.mark(id, "demo") }

    private fun archived(path: String): Boolean =
        base.walkTopDown().filter { it.isFile && it.name.startsWith("sync-journal-local-only") }.any { it.readText().contains(path) }

    /** The common end state: public bytes as before, no active record, nothing counted, nothing to decide, kept for audit. */
    private fun assertUntouchedAndRetired(path: String, sha: String?) {
        assertEquals("public copy: same existence and SHA-256", sha, pubSha(path))
        val s = core.engine.summary()
        assertEquals("nothing of the demo card counted as unsynced", 0, s.unsynced)
        assertTrue("no conflict to decide", core.engine.conflicts().none { it.path == path })
        assertNull("the record is no longer managed", core.engine.record(path))
        assertTrue("the old record is kept for audit", archived(path))
    }

    // ---- 1–4: the state the old record was in ----

    @Test fun f01_oldRecordSynced_grantAndSync_untouched() {
        val p = oldSyncedDemo(); val sha = pubSha(p)
        markDemo()
        store(idD).sav.write(ByteArray(8192) { 9 })
        grantAndSync()
        assertUntouchedAndRetired(p, sha)
    }

    @Test fun f02_oldRecordPending_grantAndSync_untouched() {
        val p = oldSyncedDemo(); val sha = pubSha(p)
        store(idD).sav.write(ByteArray(8192) { 9 })          // queued by the old install, not yet written
        assertEquals(SyncState.PENDING, core.engine.record(p)!!.state)
        markDemo()
        grantAndSync()
        assertUntouchedAndRetired(p, sha)
    }

    @Test fun f03_oldRecordNeedsGrant_newGrant_untouched() {
        val p = oldSyncedDemo(); val sha = pubSha(p)
        treeOn = false
        store(idD).sav.write(ByteArray(8192) { 9 }); core.engine.drain()
        assertEquals(SyncState.NEEDS_GRANT, core.engine.record(p)!!.state)
        markDemo()
        grantAndSync()
        assertUntouchedAndRetired(p, sha)
    }

    @Test fun f04a_oldRecordFailed_retry_untouched() {
        val p = oldSyncedDemo(); val sha = pubSha(p)
        var fail = true
        core.engine.faults = TreeFaults { step, _ -> if (fail && step == TreeFaults.VERIFY) throw IOException("I/O error") }
        store(idD).sav.write(ByteArray(8192) { 9 }); core.engine.drain()
        assertEquals(SyncState.FAILED, core.engine.record(p)!!.state)
        fail = false
        markDemo()
        grantAndSync()
        assertUntouchedAndRetired(p, sha)
    }

    @Test fun f04b_oldRecordConflict_noDecisionNoImport_untouched() {
        val p = oldSyncedDemo()
        pubFile(p).writeBytes(ByteArray(8192) { 5 })            // changed outside the app
        store(idD).sav.write(ByteArray(8192) { 9 }); core.engine.drain()
        assertEquals(SyncState.CONFLICT, core.engine.record(p)!!.state)
        val sha = pubSha(p)
        markDemo()
        grantAndSync()
        assertUntouchedAndRetired(p, sha)
        assertNotNull("no choice can be applied to it", core.engine.resolve(p, Resolution.USE_INTERNAL, "t"))
        assertNotNull(core.engine.resolve(p, Resolution.IMPORT_PUBLIC, "t"))
        assertEquals(sha, pubSha(p))
        assertArrayEquals("private copy untouched", ByteArray(8192) { 9 }, store(idD).sav.read())
    }

    // ---- 5–6: new grant, restart ----

    @Test fun f06_restartThenAutoSync_untouched() {
        val p = oldSyncedDemo(); val sha = pubSha(p)
        treeOn = false
        store(idD).sav.write(ByteArray(8192) { 9 }); core.engine.drain()
        markDemo()
        restart()                                                // next start of the app
        grantAndSync()
        assertUntouchedAndRetired(p, sha)
        restart(); grantAndSync()
        assertUntouchedAndRetired(p, sha)
    }

    // ---- 7–8: the public file was changed by the player; the private file is gone ----

    @Test fun f07_publicChangedByPlayer_keptAsThePlayerLeftIt() {
        val p = oldSyncedDemo()
        treeOn = false
        store(idD).sav.write(ByteArray(8192) { 9 }); core.engine.drain()
        pubFile(p).writeBytes(ByteArray(8192) { 3 })            // the player edited the public save
        val sha = pubSha(p)
        markDemo()
        grantAndSync()
        assertUntouchedAndRetired(p, sha)
    }

    @Test fun f08_privateGone_publicNotDeleted() {
        val p = oldSyncedDemo(); val sha = pubSha(p)
        treeOn = false
        store(idD).sav.write(ByteArray(8192) { 9 }); core.engine.drain()
        markDemo()
        File(gamedata, idD).deleteRecursively()                 // demo data removed ("删除全部数据" / removing the demo)
        DataEvents.changed(File(gamedata, idD))
        grantAndSync()
        assertUntouchedAndRetired(p, sha)
        assertFalse(File(gamedata, idD).exists())
    }

    // ---- 9–10: repeated runs; a mark arriving while tasks are queued ----

    @Test fun f09_repeatedSyncAndMigration_noEffect() {
        val p = oldSyncedDemo(); val sha = pubSha(p)
        treeOn = false
        store(idD).sav.write(ByteArray(8192) { 9 }); core.engine.drain()
        markDemo()
        grantAndSync(times = 3)
        core.migrate(listOf(idA, idD), emptyList(), "f09", drainHere = true)
        grantAndSync(times = 2)
        assertUntouchedAndRetired(p, sha)
    }

    @Test fun f10a_markArrivesWhileTaskQueued() {
        val p = oldSyncedDemo(); val sha = pubSha(p)
        treeOn = false
        store(idD).sav.write(ByteArray(8192) { 9 }); core.engine.drain()
        treeOn = true
        core.engine.retryAll()                                   // queued by the new grant …
        markDemo()                                               // … then the card is marked, before the task runs
        core.engine.drain()
        grantAndSync()
        assertUntouchedAndRetired(p, sha)
    }

    @Test fun f10b_markedOnlyDuringLookup_realDemoId() {
        // An install from before D-110 starts with no marks: the demo card is marked only when the queued task looks it
        // up (library row isDemo), i.e. in the middle of handling its record. Real demo ids are "demo-N".
        val p = oldSyncedDemo(idDemo3); val sha = pubSha(p)
        treeOn = false
        store(idDemo3).sav.write(ByteArray(8192) { 9 }); core.engine.drain()
        assertEquals(SyncState.NEEDS_GRANT, core.engine.record(p)!!.state)
        demoRows += idDemo3                                      // the D-110 build: the row is a demo row, not yet marked
        restart()
        assertFalse(core.localOnly.contains(idDemo3))
        grantAndSync()
        assertTrue(core.localOnly.contains(idDemo3))
        assertUntouchedAndRetired(p, sha)
    }

    // ---- 11–12: ordinary games keep every rule ----

    @Test fun f11_ordinaryGame_syncConflictDeletionUnchanged() {
        oldSyncedDemo(); markDemo()
        // sync after a missing grant
        treeOn = false
        store(idA).sav.write(ByteArray(8192) { 1 }); core.engine.drain()
        val pa = savPath(idA)
        assertEquals(SyncState.NEEDS_GRANT, core.engine.record(pa)!!.state)
        grantAndSync()
        assertEquals(SyncState.SYNCED, core.engine.record(pa)!!.state)
        assertArrayEquals(ByteArray(8192) { 1 }, pubFile(pa).readBytes())
        // a public copy changed by the player is never overwritten: conflict
        pubFile(pa).writeBytes(ByteArray(8192) { 2 })
        store(idA).sav.write(ByteArray(8192) { 4 }); core.engine.drain()
        assertEquals(SyncState.CONFLICT, core.engine.record(pa)!!.state)
        assertEquals(1, core.engine.summary().conflicts)
        assertNull(core.engine.resolve(pa, Resolution.USE_INTERNAL, "t"))
        assertArrayEquals(ByteArray(8192) { 4 }, pubFile(pa).readBytes())
        // a deletion in the app still removes the unchanged public copy (D-098 rules unchanged)
        val slot = store(idA).slots
        slot.save(1, xyz.goosegba.arc.core.gamedata.newStateHeader(idA, "Pocket Quest", Platform.GBA, xyz.goosegba.arc.core.gamedata.CoreStamp("mock", "MockCore", "1", 1, true)), ByteArray(3000) { 1 }, byteArrayOf(1))
        core.engine.drain()
        val sp = core.engine.records().first { it.path.contains("aaaaaaaaaaaa") && it.path.endsWith("slot-1.gadevstate") }.path
        assertTrue(pubFile(sp).isFile)
        slot.delete(1); core.engine.drain()
        assertFalse("deleted in the app: unchanged public copy removed", pubFile(sp).isFile)
    }

    @Test fun f12_d104_realRiskStillSeen_demoNever() {
        // D-104 asks: does the continue point have a public copy that is not in step (GameSession.continuePointSyncRisk)?
        fun risk(id: String): Boolean {
            val path = core.mappings.publicPath(GameDataStore(gamedata, id).resume.file) ?: return false
            val r = core.engine.record(path) ?: return false
            return r.state != SyncState.SYNCED && r.publicSha != null
        }
        val hdrA = xyz.goosegba.arc.core.gamedata.newStateHeader(idA, "Pocket Quest", Platform.GBA, xyz.goosegba.arc.core.gamedata.CoreStamp("mock", "MockCore", "1", 1, true))
        val hdrD = xyz.goosegba.arc.core.gamedata.newStateHeader(idD, "Demo Card", Platform.GBA, xyz.goosegba.arc.core.gamedata.CoreStamp("mock", "MockCore", "1", 1, true))
        store(idA).resume.write(xyz.goosegba.arc.core.gamedata.StateFile(hdrA, ByteArray(3000) { 1 }, byteArrayOf(1)))
        store(idD).resume.write(xyz.goosegba.arc.core.gamedata.StateFile(hdrD, ByteArray(3000) { 1 }, byteArrayOf(1)))
        core.engine.drain()
        treeOn = false
        store(idA).resume.write(xyz.goosegba.arc.core.gamedata.StateFile(hdrA, ByteArray(3000) { 2 }, byteArrayOf(2)))
        store(idD).resume.write(xyz.goosegba.arc.core.gamedata.StateFile(hdrD, ByteArray(3000) { 2 }, byteArrayOf(2)))
        core.engine.drain()
        markDemo()
        assertTrue("an ordinary game: the risk is still reported", risk(idA))
        assertFalse("the demo card: never a risk", risk(idD))
        grantAndSync()
        assertFalse(risk(idA)); assertFalse(risk(idD))
    }
}
