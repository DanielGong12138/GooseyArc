// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import xyz.goosegba.arc.core.model.Platform
import java.io.File
import java.nio.file.Files

/** E2-C save vault: locks enforced in the stores (owner items 15–17), stable save ids, integrity. Synthetic data only. */
class VaultTest {
    private lateinit var root: File
    private var now = 1_700_000_000_000L
    private val clock = { now++ }
    private val mock = CoreStamp("mock", "MockCore", "1.0.0", 1, isTestCore = true)

    @Before fun setUp() { root = Files.createTempDirectory("gavault").toFile() }
    @After fun tearDown() { root.deleteRecursively() }

    private fun store(id: String = "game-vault-a") = GameDataStore(root, id, FaultInjector.None, clock)
    private fun header(id: String = "game-vault-a") = newStateHeader(id, "Vault test", Platform.GBA, mock)
    private fun state(seed: Int) = ByteArray(3000) { ((it * 7 + seed) and 0xFF).toByte() }
    private fun stateItem(s: GameDataStore, slot: Int) = s.vaultItems().filterIsInstance<VaultItem.State>().single { it.slot == slot }

    @Test fun t15_lockedSlotCannotBeOverwrittenImportedOrDeletedUntilUnlocked() {
        val s = store()
        s.slots.save(3, header(), state(1), byteArrayOf(1))
        val item = stateItem(s, 3)
        s.lock(item)
        assertTrue(s.slots.isLocked(3))
        val before = File(s.dir, "states/slot-3.gadevstate").readBytes()

        try { s.slots.save(3, header(), state(2), byteArrayOf(2)); fail("overwrite of a locked save must be refused") } catch (e: VaultLockedException) { assertEquals(item.id, e.id) }
        s.slots.save(4, header(), state(4), byteArrayOf(4))
        assertTrue(s.slots.import(3, s.slots.exportBytes(4)!!) is SlotImport.Locked)
        assertFalse(s.slots.delete(3))
        assertArrayEquals(before, File(s.dir, "states/slot-3.gadevstate").readBytes())

        val events = s.vault.history().map { it.event }
        assertTrue(events.containsAll(listOf("LOCK", "OVERWRITE_REFUSED", "IMPORT_REFUSED", "DELETE_REFUSED")))

        s.unlock(stateItem(s, 3))
        assertTrue(s.slots.delete(3))
        assertTrue(s.slots.info(3).state == null)
    }

    @Test fun t16_lockedQuickSaveIsNeverAutoOverwrittenAndInGameSavStillWrites() {
        val s = store()
        s.slots.save(SlotStore.QUICK, header(), state(1), byteArrayOf(1))
        s.lock(stateItem(s, SlotStore.QUICK))
        repeat(3) { i ->
            try { s.slots.save(SlotStore.QUICK, header(), state(10 + i), byteArrayOf(2)); fail() } catch (_: VaultLockedException) {}
        }
        assertEquals(stateItem(s, SlotStore.QUICK).sha256, s.checkLocked().single().item!!.sha256)
        assertEquals(VaultCheckStatus.OK, s.checkLocked().single().status)
        // normal in-game SAV writing is never touched by the vault
        s.sav.write(ByteArray(8192) { 5 })
        s.sav.write(ByteArray(8192) { 6 })
        assertEquals(6, s.sav.read()!![0].toInt())
    }

    @Test fun t16b_lockedFallbackCopyIsNotReplacedByRotation() {
        val s = store()
        s.slots.save(2, header(), state(1), byteArrayOf(1))
        val first = stateItem(s, 2)
        s.slots.save(2, header(), state(2), byteArrayOf(2)) // first is now the fall-back copy
        s.vault.lock(first.id, first.sha256)
        val prevBefore = File(s.dir, "states/slot-2.prev").readBytes()
        s.slots.save(2, header(), state(3), byteArrayOf(3)) // the unlocked main may be replaced …
        assertArrayEquals(prevBefore, File(s.dir, "states/slot-2.prev").readBytes()) // … but not the locked fall-back
        assertTrue(VaultStore.lockedTarget(File(s.dir, "states/slot-2.prev")))
        assertFalse(VaultStore.lockedTarget(File(s.dir, "states/slot-2.gadevstate")))
    }

    @Test fun t17_lockedBackupsAreNeverRotatedOutAndDoNotUseRotationPlaces() {
        val s = store()
        s.sav.write(ByteArray(1024) { 1 })
        val r = s.backups.create(ByteArray(1024) { 1 }, BackupSource.START) as BackupResult.Created
        val lockedId = VaultStore.savId(r.backup.file.name)
        s.lock(s.vaultItems().single { it.id == lockedId })
        for (i in 2..12) s.backups.create(ByteArray(1024) { i.toByte() }, BackupSource.START)
        val list = s.backups.list()
        assertTrue(list.any { it.file.name == r.backup.file.name })
        assertEquals(BackupStore.AUTO_KEEP, list.count { !s.backups.isLocked(it) && it.source.rotates })
        assertFalse(s.backups.delete(list.single { s.backups.isLocked(it) }))
        assertTrue(VaultStore.lockedTarget(r.backup.file))
        assertTrue(VaultStore.lockedTarget(File(r.backup.file.path + ".meta")))
    }

    @Test fun clearSavesKeepsLockedItemsAndSaysHowMany() {
        val s = store()
        s.sav.write(ByteArray(1024) { 3 })
        s.slots.save(1, header(), state(1), byteArrayOf(1))
        s.slots.save(2, header(), state(2), byteArrayOf(2))
        val b = s.backups.create(ByteArray(1024) { 3 }, BackupSource.MANUAL) as BackupResult.Created
        s.backups.create(ByteArray(1024) { 4 }, BackupSource.MANUAL)
        s.lock(stateItem(s, 2))
        s.lock(s.vaultItems().single { it.id == VaultStore.savId(b.backup.file.name) })
        assertEquals(2, s.clearSaves())
        assertFalse(s.sav.exists())
        assertTrue(s.slots.info(1).state == null)
        assertNotNull(s.slots.info(2).state)
        assertEquals(listOf(b.backup.file.name), s.backups.list().map { it.file.name })
        assertEquals(2, s.vault.lockedIds().size)
        // without locks everything goes, as before
        s.unlock(stateItem(s, 2)); s.unlock(s.vaultItems().single { it is VaultItem.SavBackup })
        assertEquals(0, s.clearSaves())
        assertFalse(File(s.dir, "states").exists())
    }

    @Test fun saveIdIsStableAcrossReorderAndNewForEveryOverwrite() {
        val s = store()
        s.slots.save(1, header(), state(1), byteArrayOf(1))
        val id1 = stateItem(s, 1).id
        assertTrue(id1.startsWith("s-"))
        s.vault.setInfo(id1, "Before the boss", listOf("boss", "chapter 3"), "full health", important = true)
        assertTrue(s.slots.setOrder(listOf(9, 8, 7, 6, 5, 4, 3, 2, 1, 0)))
        assertEquals(id1, stateItem(s, 1).id)
        assertEquals("Before the boss", s.vault.entry(id1)!!.name)
        s.slots.save(1, header(), state(2), byteArrayOf(2))
        val id2 = stateItem(s, 1).id
        assertNotEquals(id1, id2)
        assertEquals(null, s.vault.entry(id1)) // the replaced save's info went with it
        assertTrue(s.vault.history().any { it.event == "OVERWRITTEN" && it.id == id1 })
    }

    @Test fun importOfTheSameSaveIntoAnotherSlotIsACopyWithItsOwnId() {
        val s = store()
        s.slots.save(1, header(), state(1), byteArrayOf(1))
        val id = stateItem(s, 1).id
        s.vault.setInfo(id, "Original", listOf("tag"), null, important = false)
        s.lock(stateItem(s, 1))
        assertTrue(s.slots.import(5, s.slots.exportBytes(1)!!) is SlotImport.Ok)
        val copy = stateItem(s, 5)
        assertNotEquals(id, copy.id)
        assertEquals("Original", copy.entry?.name)
        assertFalse(copy.locked) // a copy never inherits the lock
        // re-importing into the same slot keeps the id: restoring twice creates no duplicates
        val again = s.slots.import(5, s.slots.exportBytes(5)!!)
        assertTrue(again is SlotImport.Ok)
        assertEquals(copy.id, stateItem(s, 5).id)
    }

    @Test fun legacyStatesWithoutIdGetAStableDerivedId() {
        val s = store()
        val legacy = StateContainer.encode(StateFile(header().copy(slot = 6), state(6), byteArrayOf(1)))
        File(s.dir, "states").mkdirs()
        File(s.dir, "states/slot-6.gadevstate").writeBytes(legacy)
        val id = stateItem(s, 6).id
        assertTrue(id.startsWith("h-"))
        assertEquals(id, stateItem(s, 6).id)
        s.lock(stateItem(s, 6))
        assertTrue(s.slots.isLocked(6))
    }

    @Test fun integrityCheckFindsChangedDamagedAndMissingLockedItems() {
        val s = store()
        s.slots.save(1, header(), state(1), byteArrayOf(1))
        s.slots.save(2, header(), state(2), byteArrayOf(2))
        s.lock(stateItem(s, 1)); s.lock(stateItem(s, 2))
        assertTrue(s.checkLocked().all { it.status == VaultCheckStatus.OK })
        // a damaged main file: the fall-back copy (another save) is shown, so the locked one counts as damaged / changed
        File(s.dir, "states/slot-1.gadevstate").writeBytes(ByteArray(100))
        File(s.dir, "states/slot-2.gadevstate").delete()
        val r = s.checkLocked().associate { it.entry.id to it.status }
        assertTrue(r.values.none { it == VaultCheckStatus.OK })
        assertTrue(VaultCheckStatus.MISSING in r.values)
    }

    @Test fun metaFileKeepsTextSafeAndRefusesBadIds() {
        val v = VaultStore(File(root, "v"))
        v.setInfo("s-abc", "名字\n第二行", listOf("a,b", " c ", "c"), "备注\t内容", important = true)
        val e = v.entry("s-abc")!!
        assertEquals(listOf("a b", "c"), e.tags)
        assertEquals("备注 内容", e.note)
        assertTrue(e.important)
        try { v.lock("../x", "0".repeat(64)); fail() } catch (_: IllegalArgumentException) {}
        v.forget("s-abc")
        assertEquals(null, v.entry("s-abc"))
        v.lock("s-abc", "1".repeat(64)); v.forget("s-abc")
        assertTrue(v.isLocked("s-abc")) // a locked entry is never forgotten
    }

    // ---- E2-D: timeline ----

    @Test fun t19_timelineMergesEverythingNewestFirst_goneSavesNeverLoadable() {
        val s = store()
        s.sav.write(ByteArray(1024) { 1 })
        s.backups.create(ByteArray(1024) { 1 }, BackupSource.START)          // automatic
        s.backups.create(ByteArray(1024) { 2 }, BackupSource.MANUAL)         // manual
        s.slots.save(SlotStore.QUICK, header(), state(0), byteArrayOf(0))     // quick save
        s.slots.save(1, header(), state(1), byteArrayOf(1))
        val first = stateItem(s, 1).id
        s.slots.save(1, header(), state(2), byteArrayOf(2))                  // overwrites `first`
        s.slots.save(2, header(), state(3), byteArrayOf(3))
        val deleted = stateItem(s, 2).id
        assertTrue(s.slots.delete(2))
        s.resume.write(StateFile(header(), state(9), byteArrayOf(9)))
        s.vault.record("RESTORED", "backup:GooseyArc-Backup_20261203_120000.gabackup", "4")

        val tl = s.timeline()
        val kinds = tl.map { it.kind }
        assertTrue(kinds.containsAll(listOf(TimelineKind.AUTO_BACKUP, TimelineKind.MANUAL_BACKUP, TimelineKind.QUICK_SAVE, TimelineKind.SAVE_STATE,
            TimelineKind.CONTINUE_POINT, TimelineKind.OVERWRITTEN, TimelineKind.DELETED, TimelineKind.RESTORE)))
        assertEquals(tl.sortedByDescending { it.at }.map { it.at }, tl.map { it.at })
        val gone = tl.filter { it.id == first || it.id == deleted }
        assertEquals(setOf(TimelineKind.OVERWRITTEN, TimelineKind.DELETED), gone.map { it.kind }.toSet())
        assertTrue(gone.none { it.loadable } && gone.all { it.item == null })
        assertEquals(1, tl.count { it.kind == TimelineKind.SAVE_STATE }) // slot 1 now, once
        assertTrue(tl.filter { it.kind.loadable }.all { it.loadable })
    }

    @Test fun t19b_damagedSavesAreListedButNotLoadable() {
        val s = store()
        s.backups.create(ByteArray(1024) { 3 }, BackupSource.MANUAL)
        val b = s.backups.list().single()
        b.file.writeBytes(ByteArray(1024) { 4 }) // checksum no longer matches
        val e = s.timeline().single { it.kind == TimelineKind.MANUAL_BACKUP }
        assertTrue(e.damaged)
        assertFalse(e.loadable)
    }

    @Test fun t18_infoFollowsTheSaveIdNotTheSlot() {
        val s = store()
        s.slots.save(1, header(), state(1), byteArrayOf(1))
        val id = stateItem(s, 1).id
        s.vault.setInfo(id, "最终首领战前", listOf("首领", "第三章"), "满血，带了药", important = true)
        // export from slot 1, delete it, import into slot 7: the same save, the same info
        val bytes = s.slots.exportBytes(1)!!
        assertTrue(s.slots.delete(1))
        assertEquals(null, s.vault.entry(id)) // deleting forgets the info of an unlocked save …
        s.vault.setInfo(id, "最终首领战前", listOf("首领", "第三章"), "满血，带了药", important = true) // … a restore of the meta brings it back
        assertTrue(s.slots.import(7, bytes) is SlotImport.Ok)
        val moved = stateItem(s, 7)
        assertEquals(id, moved.id)
        assertEquals("最终首领战前", moved.entry?.name)
        assertEquals(listOf("首领", "第三章"), moved.entry?.tags)
        assertTrue(moved.entry!!.important)
    }
}
