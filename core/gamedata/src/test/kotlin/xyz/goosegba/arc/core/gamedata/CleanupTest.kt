// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import xyz.goosegba.arc.core.model.Platform
import java.io.File
import java.nio.file.Files

/** E2-G cleanup in the game data stores (owner items 23, 24): locked saves always stay. Synthetic data only. */
class CleanupTest {
    private lateinit var root: File
    private var now = 1_700_000_000_000L
    private val clock = { now }
    private val mock = CoreStamp("mock", "MockCore", "1.0.0", 1, isTestCore = true)
    private val day = 24L * 3600 * 1000

    @Before fun setUp() { root = Files.createTempDirectory("gaclean").toFile() }
    @After fun tearDown() { root.deleteRecursively() }

    private fun store() = GameDataStore(root, "game-clean-a", FaultInjector.None, clock)
    private fun header() = newStateHeader("game-clean-a", "Clean test", Platform.GBA, mock)
    private fun state(seed: Int) = ByteArray(3000) { ((it * 5 + seed) and 0xFF).toByte() }
    private fun sav(seed: Int) = ByteArray(8192) { seed.toByte() }

    @Test fun t23_deleteOld_keepsRecentLockedAndTheNewestSavBackup() {
        val s = store()
        s.sav.write(sav(1))
        s.slots.save(1, header(), state(1), byteArrayOf(1))
        s.slots.save(2, header(), state(2), byteArrayOf(2))
        s.backups.create(sav(2), BackupSource.MANUAL)
        now += 1000
        s.backups.create(sav(3), BackupSource.MANUAL)
        s.lock(s.vaultItems().filterIsInstance<VaultItem.State>().single { it.slot == 2 })
        now += 40 * day
        s.slots.save(3, header(), state(3), byteArrayOf(3)) // recent
        val r = s.deleteOld(now - 30 * day)
        assertEquals(2, r.files) // slot 1 and the older SAV backup
        assertEquals(1, r.keptLocked) // slot 2
        assertTrue(r.bytes > 0)
        assertNull(s.slots.info(1).state)
        assertNotNull(s.slots.info(2).state)
        assertNotNull(s.slots.info(3).state)
        assertEquals(1, s.backups.list().size) // the newest is always kept
        assertTrue(s.sav.exists())
    }

    @Test fun t24_deleteAllData_keepsOnlyLockedSaves_andTheirHistory() {
        val s = store()
        s.sav.write(sav(1))
        s.slots.save(1, header(), state(1), byteArrayOf(1))
        s.slots.save(2, header(), state(2), byteArrayOf(2))
        s.backups.create(sav(2), BackupSource.MANUAL)
        File(s.dir, "cheats").writeText("cheat")
        val keep = s.vaultItems().filterIsInstance<VaultItem.State>().single { it.slot == 2 }
        val drop = s.vaultItems().filterIsInstance<VaultItem.State>().single { it.slot == 1 }
        s.vault.setInfo(drop.id, "将被删除", listOf("a"), "备注", important = true)
        s.lock(keep)
        s.vault.record("UNLOCK", drop.id, "")
        val r = s.deleteAllData()
        assertEquals(1, r.keptLocked)
        assertTrue(r.files > 0)
        assertFalse(s.sav.exists())
        assertNull(s.slots.info(1).state)
        assertNotNull(s.slots.info(2).state)
        assertTrue(s.backups.list().isEmpty())
        assertFalse(File(s.dir, "cheats").exists())
        assertEquals(setOf(keep.id), s.vault.all().keys)
        assertTrue(s.vault.historyLines().none { it.contains(drop.id) })
        assertTrue(s.vault.historyLines().any { it.contains(keep.id) })

        // unlocked: the next delete removes everything, folder included
        s.unlock(s.vaultItems().filterIsInstance<VaultItem.State>().single())
        s.deleteAllData()
        assertFalse(s.dir.exists())
    }
}
