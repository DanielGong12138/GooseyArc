// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * D-133 §八 (NDS saves): the BEFORE_STATE_LOAD backup GameSession keeps before a save state that carries the cartridge
 * save (melonDS) is loaded. It must be written atomically and verified like every backup, keep its source over a
 * re-read, rotate with the other automatic backups, survive a failed attempt, and restore the newer in-game save that
 * an older state replaced. Synthetic data only.
 */
class StateLoadBackupTest {
    private lateinit var root: File
    private var now = 1_800_000_000_000L
    private val clock = { now }

    @Before fun setUp() { root = Files.createTempDirectory("gastateload").toFile() }
    @After fun tearDown() { root.deleteRecursively() }

    private fun store(faults: FaultInjector = FaultInjector.None) = GameDataStore(root, "nds", faults, clock)
    private fun sav(count: Int) = ByteArray(8192).also { "GATS".toByteArray().copyInto(it); it[4] = count.toByte() }

    @Test fun newerSaveIsKeptBeforeAnOlderStateReplacesIt() {
        val s = store()
        s.sav.write(sav(3))
        now += 1000
        val r = s.backups.create(s.sav.read(), BackupSource.BEFORE_STATE_LOAD)
        assertTrue("$r", r is BackupResult.Created)
        // the state load replaced the cartridge save with an older one; the host writes it (atomic SAV write)
        s.sav.write(sav(1))
        val b = store().backups.list().single()
        assertEquals("source survives a re-read of the description", BackupSource.BEFORE_STATE_LOAD, b.source)
        assertEquals(BackupHealth.OK, b.health)
        assertTrue(BackupSource.BEFORE_STATE_LOAD.rotates)
        // the newer save comes back from the history
        assertTrue(s.backups.restore(b, s.sav, gameRunning = false) is RestoreResult.Restored)
        assertArrayEquals(sav(3), s.sav.read())
    }

    @Test fun failedBackupLeavesNothingBehindAndTheSaveUnchanged() {
        for (step in WriteStep.entries) {
            val faults = FaultInjector { st, target -> if (st == step && target.parentFile?.name == "backups") throw java.io.IOException("injected $st") }
            val s = store(faults)
            s.sav.write(sav(5))
            now += 1000
            val r = s.backups.create(s.sav.read(), BackupSource.BEFORE_STATE_LOAD)
            assertTrue("$step -> $r (GameSession then refuses to load the state)", r is BackupResult.Failed)
            assertArrayEquals(sav(5), s.sav.read())
            assertTrue(store().backups.list().none { it.source == BackupSource.BEFORE_STATE_LOAD })
        }
    }

    @Test fun sameSaveTwiceIsOneBackupAndRotationKeepsTheNewest() {
        val s = store()
        s.sav.write(sav(1))
        now += 1000; s.backups.create(s.sav.read(), BackupSource.BEFORE_STATE_LOAD)
        now += 1000
        assertTrue(s.backups.create(s.sav.read(), BackupSource.BEFORE_STATE_LOAD) is BackupResult.SameAsExisting)
        assertEquals(1, s.backups.list().size)
        for (k in 2..9) { now += 1000; s.backups.create(sav(k), BackupSource.BEFORE_STATE_LOAD) }
        val left = s.backups.list()
        assertEquals(BackupStore.AUTO_KEEP, left.size)
        assertEquals("newest first", 9, left.first().file.readBytes()[4].toInt())
    }
}
