// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.backup

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import xyz.goosegba.arc.core.gamedata.BackupSource
import xyz.goosegba.arc.core.gamedata.CoreStamp
import xyz.goosegba.arc.core.gamedata.DataEvents
import xyz.goosegba.arc.core.gamedata.GameDataStore
import xyz.goosegba.arc.core.gamedata.newStateHeader
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.storage.FileTree
import xyz.goosegba.arc.core.storage.GameRef
import xyz.goosegba.arc.core.storage.StorageCore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** E2-B on the JVM (owner test list 7–14, locks at the restore level): the restore plan and its transaction. */
class RestoreTest : BackupFixture() {
    private fun engine(locked: (String, File) -> Boolean = { _, _ -> false }): Pair<RestoreEngine, StorageTargets> {
        val t = StorageTargets(core, { current }, locked)
        return RestoreEngine(listOf(FilePart(t, setOf(Category.GAME_SAV, Category.SAVE_STATES, Category.SAV_BACKUPS, Category.RESUME, Category.CHEATS, Category.SETTINGS, Category.VAULT, Category.COVERS, Category.BACKGROUNDS)))) to t
    }

    // ---- 7. full restore after an uninstall ----

    @Test fun t07_fullRestore_bringsEverythingBack_identically() = runSync {
        seed()
        val before = snapshot()
        val (f, _) = backup()
        uninstall()
        val s = staged(f)
        val (e, t) = engine()
        val plan = e.plan(s, RestoreOptions(Category.selectable.toSet(), mode = RestoreMode.OVERWRITE), { false }, t)
        assertEquals(0, plan.count(Action.REJECTED)); assertEquals(0, plan.count(Action.CONFLICT))
        assertEquals("both games' ROMs are missing on the new device", 2, plan.missingRoms.size)
        val out = e.apply(s, plan, File(base, "tx"), { null })
        assertTrue(out.toString(), out is RestoreEngine.Outcome.Done)
        assertEquals(before, snapshot())
        assertNotNull(store(idA).slots.info(2).state)
        assertEquals(1, store(idA).backups.list().size)
    }

    // ---- 8. selective restore ----

    @Test fun t08_selectiveRestore_onlyChosenCategoryAndGame() = runSync {
        seed()
        val (f, _) = backup()
        uninstall()
        val s = staged(f)
        val (e, t) = engine()
        val plan = e.plan(s, RestoreOptions(setOf(Category.SAVE_STATES), games = setOf(idA), mode = RestoreMode.MERGE), { true }, t)
        e.apply(s, plan, File(base, "tx"), { null })
        assertNotNull(store(idA).slots.info(1).state)
        assertFalse(store(idA).sav.exists())
        assertFalse(store(idB).sav.exists())
        assertTrue(store(idA).backups.list().isEmpty())
    }

    // ---- 9 / 11. merge keeps local differences, overwrite replaces them after the pre-restore backup ----

    @Test fun t09_t11_mergeKeepsLocal_overwriteReplaces_withPreRestoreBackup() = runSync {
        seed()
        val (f, _) = backup()
        store(idA).sav.write(sav(7))              // changed here after the backup
        store(idA).slots.delete(2)                // missing here
        val s = staged(f)
        val (e, t) = engine()
        val merge = e.plan(s, RestoreOptions(Category.selectable.toSet(), mode = RestoreMode.MERGE), { true }, t)
        assertEquals(Action.CONFLICT, merge.items.single { it.path.endsWith("game.sav") && it.contentId == idA }.action)
        assertEquals(Action.ADD, merge.items.single { it.path.endsWith("slot-2.gadevstate") }.action)
        assertEquals(Action.SAME, merge.items.single { it.path.endsWith("slot-1.gadevstate") }.action)
        e.apply(s, merge, File(base, "tx"), { null })
        assertArrayEquals("merge keeps the local SAV", sav(7), store(idA).sav.read())
        assertNotNull(store(idA).slots.info(2).state)
        var pre = 0
        val over = e.plan(s, RestoreOptions(Category.selectable.toSet(), mode = RestoreMode.OVERWRITE), { true }, t)
        assertEquals(Action.OVERWRITE, over.items.single { it.path.endsWith("game.sav") && it.contentId == idA }.action)
        val out = e.apply(s, over, File(base, "tx"), { pre++; File(base, "pre.gabackup") })
        assertEquals(1, pre)
        assertEquals(File(base, "pre.gabackup"), (out as RestoreEngine.Outcome.Done).preRestoreBackup)
        assertArrayEquals(sav(1), store(idA).sav.read())
    }

    // ---- 10. repeated restore ----

    @Test fun t10_repeatedRestore_changesNothingTheSecondTime() = runSync {
        seed()
        val (f, _) = backup()
        uninstall()
        val s = staged(f)
        val (e, t) = engine()
        e.apply(s, e.plan(s, RestoreOptions(Category.selectable.toSet()), { true }, t), File(base, "tx"), { null })
        val after = snapshot()
        val again = e.plan(s, RestoreOptions(Category.selectable.toSet()), { true }, t)
        assertTrue(again.items.all { it.action == Action.SAME })
        var pre = 0
        assertEquals(RestoreEngine.Outcome.Done(0, null), e.apply(s, again, File(base, "tx"), { pre++; null }))
        assertEquals("no pre-restore backup when nothing changes", 0, pre)
        assertEquals(after, snapshot())
    }

    // ---- 12. failure and crash during restore: rollback ----

    @Test fun t12_failureMidRestore_rollsBackEverything() = runSync {
        seed()
        val (f, _) = backup()
        store(idA).sav.write(sav(5)); store(idA).slots.delete(1)
        val before = snapshot()
        val s = staged(f)
        val (e, t) = engine()
        val plan = e.plan(s, RestoreOptions(Category.selectable.toSet(), mode = RestoreMode.OVERWRITE), { true }, t)
        var n = 0
        val out = e.apply(s, plan, File(base, "tx"), { null }, faults = { if (++n == plan.writes.size) throw IOException("disk full") })
        assertTrue(out.toString(), out is RestoreEngine.Outcome.RolledBack && out.rollbackProblems.isEmpty())
        assertEquals(before, snapshot())
    }

    private class Killed : Error("process killed")

    @Test fun t12b_processKilledMidRestore_isRolledBackAtTheNextStart() = runSync {
        seed()
        val (f, _) = backup()
        store(idA).sav.write(sav(5)); store(idA).slots.delete(1); store(idB).sav.delete()
        val before = snapshot()
        val s = staged(f)
        val (e, t) = engine()
        val plan = e.plan(s, RestoreOptions(Category.selectable.toSet(), mode = RestoreMode.OVERWRITE), { true }, t)
        var n = 0
        val r = runCatching { e.apply(s, plan, File(base, "tx"), { null }, faults = { if (++n == 3) throw Killed() }) }
        assertTrue(r.exceptionOrNull() is Killed)
        assertEquals("APPLYING", RestoreTx.open(File(base, "tx"))!!.state)
        // next start
        val problems = engine().first.recoverInterrupted(File(base, "tx"))
        assertEquals(emptyList<String>(), problems)
        assertEquals(before, snapshot())
        assertEquals(null, engine().first.recoverInterrupted(File(base, "tx")))
    }

    // ---- 13. game file missing ----

    @Test fun t13_romMissing_savesNotesAndPrefsAreKept_andListed() = runSync {
        seed()
        val (f, _) = backup()
        uninstall()
        val s = staged(f)
        val (e, t) = engine()
        val plan = e.plan(s, RestoreOptions(Category.selectable.toSet()), { false }, t)
        assertEquals(setOf(idA, idB), plan.missingRoms.map { it.contentId }.toSet())
        e.apply(s, plan, File(base, "tx"), { null })
        assertArrayEquals(sav(1), store(idA).sav.read())
        assertEquals("Pocket Quest", core.knownGame(idA)?.title)
    }

    // ---- E2-H (found on the device): a game of a real core backed up while another core is current ----

    @Test fun t13b_gameOfARealCore_backedUpWhileMockCoreIsCurrent_comesBackOnAFreshDevice() = runSync {
        games[idA] = GameRef(idA, "Pocket Quest", Platform.GBA, "mgba", false) // its files lie without core-<id>/
        core = newCore()
        seed()
        val (f, _) = backup() // current core: MockCore
        val entry = staged(f).manifest.games.single { it.contentId == idA }
        assertEquals("the game's own core is recorded", "mgba", entry.coreId)
        assertFalse(entry.testCore)
        assertEquals("version only of the game's own core", null, entry.coreVersion)
        uninstall()
        val s = staged(f)
        val (e, t) = engine()
        val plan = e.plan(s, RestoreOptions(Category.selectable.toSet(), mode = RestoreMode.MERGE), { false }, t)
        assertEquals(plan.items.filter { it.action == Action.REJECTED }.toString(), 0, plan.count(Action.REJECTED))
        assertTrue(e.apply(s, plan, File(base, "tx"), { null }) is RestoreEngine.Outcome.Done)
        assertArrayEquals(sav(1), store(idA).sav.read())
        assertNotNull(store(idA).slots.info(2).state)
    }

    @Test fun t13c_layoutComesFromTheFiles_repairsOlderManifests() {
        val folder = "Pocket Quest_aaaaaaaaaaaa"
        fun mf(path: String, c: Category) = ManifestFile(path, c, 1, "0".repeat(64), idA)
        val plain = listOf(mf("Saves/GBA/$folder/game.sav", Category.GAME_SAV), mf("SaveStates/GBA/$folder/slot-1.gadevstate", Category.SAVE_STATES))
        val dev = listOf(mf("Saves/GBA/$folder/core-mock/game.sav", Category.GAME_SAV))
        val wrong = GameEntry(idA, "Pocket Quest", "GBA", folder, "mock", "1", true) // as written before E2-H
        assertFalse(RestoreEngine.layoutOf(wrong, plain).testCore)
        val fixed = RestoreEngine.layoutOf(GameEntry(idA, "Pocket Quest", "GBA", folder, "mgba", null, false), dev)
        assertTrue(fixed.testCore); assertEquals("mock", fixed.coreId)
        assertEquals(wrong, RestoreEngine.layoutOf(wrong, dev))
        assertEquals("no save files: entry unchanged", wrong, RestoreEngine.layoutOf(wrong, listOf(mf("Notes/GBA/$folder/notes.json", Category.NOTES))))
    }

    @Test fun t13d_saveOfAnUnknownGame_neverPlacedThroughAnotherMapping() {
        uninstall()
        val (_, t) = engine()
        assertNull(t.privateFile("Saves/GBA/Nobody_cccccccccccc/game.sav"))
        assertNull(t.privateFile("SaveStates/GBA/Nobody_cccccccccccc/slot-1.gadevstate"))
        assertEquals("unknown file", t.check("Saves/GBA/Nobody_cccccccccccc/game.sav", File(base, "x"), sav(1)))
    }

    // ---- 14. save states of another core / version ----

    @Test fun t14_incompatibleCoreStates_neverReplaceData_andAreKeptOnlyInEmptyPlaces() = runSync {
        seed()
        val (f, _) = backup()
        store(idA).slots.delete(2)
        val mine = File(gamedata, "$idA/states/slot-1.gadevstate").readBytes()
        store(idA).slots.save(1, newStateHeader(idA, "Pocket Quest", Platform.GBA, mock), ByteArray(3000) { 8 }, byteArrayOf(8))
        val local1 = File(gamedata, "$idA/states/slot-1.gadevstate").readBytes()
        assertFalse(mine.contentEquals(local1))
        current = CoreStamp("mock", "MockCore", "2", 1, true) // the core here is a newer version
        val s = staged(f)
        val (e, t) = engine()
        val plan = e.plan(s, RestoreOptions(Category.selectable.toSet(), mode = RestoreMode.OVERWRITE), { true }, t)
        val i1 = plan.items.single { it.path.endsWith("slot-1.gadevstate") }
        val i2 = plan.items.single { it.path.endsWith("slot-2.gadevstate") }
        assertEquals(Action.INCOMPATIBLE, i1.action); assertFalse(i1.writes)
        assertEquals(Action.INCOMPATIBLE, i2.action); assertTrue(i2.writes)
        assertTrue(i1.reason!!.contains("version 1"))
        e.apply(s, plan, File(base, "tx"), { null })
        assertArrayEquals("the local state is never replaced by one this core cannot load", local1, File(gamedata, "$idA/states/slot-1.gadevstate").readBytes())
        assertTrue("kept in the empty place", File(gamedata, "$idA/states/slot-2.gadevstate").isFile)
    }

    // ASSERTION-CHANGE (D-132-B): 旧标准 不兼容只测同核心不同版本（t14: mock v1 -> mock v2） / 原因 独立复核：另一核心 id
    // （备份里 MockCore 的即时存档，本机当前 mGBA）在恢复路径上没有用例。按 StorageTargets.incompatible（Targets.kt:47-55）的现有行为写。
    @Test fun t14c_statesOfAnotherCore_mockBackupOnMgba_neverReplaceData_reasonNamesTheCore() = runSync {
        seed()
        val (f, _) = backup() // the states in it are MockCore 1 states (seed())
        store(idA).slots.delete(2)
        store(idA).slots.save(1, newStateHeader(idA, "Pocket Quest", Platform.GBA, mock), ByteArray(3000) { 8 }, byteArrayOf(8))
        val local1 = File(gamedata, "$idA/states/slot-1.gadevstate").readBytes()
        current = CoreStamp("mgba", "mGBA", "0.10.5", 1, false) // the core here is now another core, not a newer MockCore
        val s = staged(f)
        val (e, t) = engine()
        val plan = e.plan(s, RestoreOptions(Category.selectable.toSet(), mode = RestoreMode.OVERWRITE), { true }, t)
        val i1 = plan.items.single { it.path.endsWith("slot-1.gadevstate") }
        val i2 = plan.items.single { it.path.endsWith("slot-2.gadevstate") }
        assertEquals("another core's state over a local one", Action.INCOMPATIBLE, i1.action); assertFalse(i1.writes)
        assertEquals("another core's state into an empty place", Action.INCOMPATIBLE, i2.action); assertTrue(i2.writes)
        assertTrue("the reason names the other core (${i1.reason})", i1.reason!!.contains("MockCore") && i1.reason!!.contains("mGBA"))
        assertFalse("not reported as a mere version change (${i1.reason})", i1.reason!!.startsWith("made by core version"))
        e.apply(s, plan, File(base, "tx"), { null })
        assertArrayEquals("the local state is never replaced by another core's state", local1, File(gamedata, "$idA/states/slot-1.gadevstate").readBytes())
        assertTrue("kept in the empty place", File(gamedata, "$idA/states/slot-2.gadevstate").isFile)
    }

    // ---- locked saves (owner list 15/16 at the restore level) ----

    @Test fun lockedTarget_isNeverReplacedByARestore() = runSync {
        seed()
        val (f, _) = backup()
        store(idA).slots.save(1, newStateHeader(idA, "Pocket Quest", Platform.GBA, mock), ByteArray(3000) { 4 }, byteArrayOf(4))
        val local = File(gamedata, "$idA/states/slot-1.gadevstate").readBytes()
        val s = staged(f)
        val (e, t) = engine(locked = { p, _ -> p.endsWith("slot-1.gadevstate") })
        val plan = e.plan(s, RestoreOptions(Category.selectable.toSet(), mode = RestoreMode.OVERWRITE), { true }, t)
        assertEquals(Action.LOCKED, plan.items.single { it.path.endsWith("slot-1.gadevstate") }.action)
        e.apply(s, plan, File(base, "tx"), { null })
        assertArrayEquals(local, File(gamedata, "$idA/states/slot-1.gadevstate").readBytes())
    }

    // ---- records of generated files (notes, albums, settings …): per record, with undo ----

    /** A notes-like store: records "id → text", backed up as {"notes":[{"id":..,"text":..}]} at Notes/x/notes.json. */
    private class FakeNotes : RecordSource {
        val data = LinkedHashMap<String, String>()
        var afterCalls = 0
        override val id = "fake-notes"
        override fun handles(path: String, category: Category) = category == Category.NOTES
        override suspend fun records(path: String, bytes: ByteArray): List<BackupRecord>? {
            val o = runCatching { MiniJson.parse(bytes.toString(Charsets.UTF_8)) as Map<*, *> }.getOrNull() ?: return null
            return (o["notes"] as? List<*>)?.map { n -> n as Map<*, *>; BackupRecord(n["id"] as String, canonical(mapOf("text" to n["text"]))) }
        }
        override suspend fun local(key: String) = data[key]?.let { canonical(mapOf("text" to it)) }
        override suspend fun put(key: String, payload: String) { data[key] = (MiniJson.parse(payload) as Map<*, *>)["text"] as String }
        override suspend fun delete(key: String) { data.remove(key) }
        override suspend fun afterApply(keys: Set<String>) { afterCalls++ }
    }

    private fun notesBackup(vararg notes: Pair<String, String>): StagedBackup {
        val body = MiniJson.write(mapOf("format" to "gooseyarc-notes", "gameId" to idA, "notes" to notes.map { mapOf("id" to it.first, "text" to it.second) })).toByteArray()
        val path = "Notes/GBA/Pocket Quest_aaaaaaaaaaaa/notes.json"
        val f = File(base, "notes-${System.nanoTime()}.gabackup")
        f.outputStream().use { o -> BackupWriter(o, app, 1L).use { w -> w.addBytes(path, Category.NOTES, idA, body); w.finish(setOf(Category.NOTES), emptyList()) } }
        return staged(f)
    }

    @Test fun records_addSameConflictOverwrite_repeatAddsNothing_andRollbackUndoes() = runSync {
        val src = FakeNotes().apply { data["n1"] = "mine"; data["n2"] = "same" }
        val e = RestoreEngine(listOf(RecordPart(src)))
        val s = notesBackup("n1" to "theirs", "n2" to "same", "n3" to "new")
        val merge = e.plan(s, RestoreOptions(setOf(Category.NOTES)), { true }, null)
        assertEquals(listOf(Action.CONFLICT, Action.SAME, Action.ADD), merge.items.map { it.action })
        e.apply(s, merge, File(base, "tx"), { null })
        assertEquals(mapOf("n1" to "mine", "n2" to "same", "n3" to "new"), src.data)
        assertEquals("exported once per restore, not per record", 1, src.afterCalls)
        // the same backup again: nothing to do, nothing doubled
        val again = e.plan(s, RestoreOptions(setOf(Category.NOTES)), { true }, null)
        assertEquals(listOf(Action.CONFLICT, Action.SAME, Action.SAME), again.items.map { it.action })
        assertEquals(RestoreEngine.Outcome.Done(0, null), e.apply(s, again, File(base, "tx"), { null }))
        assertEquals(3, src.data.size)
        // overwrite: replaces n1; a failure on the last write puts n1 back
        val over = e.plan(s, RestoreOptions(setOf(Category.NOTES), mode = RestoreMode.OVERWRITE), { true }, null)
        assertEquals(Action.OVERWRITE, over.items.first().action)
        val s4 = notesBackup("n1" to "theirs", "n4" to "fourth")
        val p4 = e.plan(s4, RestoreOptions(setOf(Category.NOTES), mode = RestoreMode.OVERWRITE), { true }, null)
        var k = 0
        val out = e.apply(s4, p4, File(base, "tx"), { null }, faults = { if (++k == 2) throw IOException("disk full") })
        assertTrue(out.toString(), out is RestoreEngine.Outcome.RolledBack)
        assertEquals(mapOf("n1" to "mine", "n2" to "same", "n3" to "new"), src.data)
        // killed after the first change: the next start undoes it
        k = 0
        val r = runCatching { e.apply(s4, e.plan(s4, RestoreOptions(setOf(Category.NOTES), mode = RestoreMode.OVERWRITE), { true }, null), File(base, "tx"), { null }, faults = { if (++k == 2) throw Killed() }) }
        assertTrue(r.exceptionOrNull() is Killed)
        assertEquals("theirs", src.data["n1"])
        assertEquals(emptyList<String>(), RestoreEngine(listOf(RecordPart(src))).recoverInterrupted(File(base, "tx")))
        assertEquals(mapOf("n1" to "mine", "n2" to "same", "n3" to "new"), src.data)
        // the overwrite itself
        e.apply(s4, e.plan(s4, RestoreOptions(setOf(Category.NOTES), mode = RestoreMode.OVERWRITE), { true }, null), File(base, "tx"), { null })
        assertEquals("theirs", src.data["n1"]); assertEquals("fourth", src.data["n4"])
    }

    @Test fun records_invalidFile_isRejectedWhole() = runSync {
        val src = FakeNotes()
        val path = "Notes/GBA/Pocket Quest_aaaaaaaaaaaa/notes.json"
        val f = File(base, "bad-notes.gabackup")
        f.outputStream().use { o -> BackupWriter(o, app, 1L).use { w -> w.addBytes(path, Category.NOTES, idA, "{\"notes\":5}".toByteArray()); w.finish(setOf(Category.NOTES), emptyList()) } }
        val plan = RestoreEngine(listOf(RecordPart(src))).plan(staged(f), RestoreOptions(setOf(Category.NOTES)), { true }, null)
        assertEquals(Action.REJECTED, plan.items.single().action)
    }
}
