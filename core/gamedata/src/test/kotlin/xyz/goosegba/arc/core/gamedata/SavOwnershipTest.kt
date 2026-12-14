// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class SavOwnershipTest {
    @get:Rule val root = TemporaryFolder()

    private fun open(id: String, faults: FaultInjector = FaultInjector.None) = GameDataStore(root.root, id, faults)
    private val first = ByteArray(512) { it.toByte() }
    private val next = ByteArray(8192) { it.inv().toByte() }

    @Test fun importBeforeFirstStartSurvivesReopen() {
        for (core in listOf("mgba", "melonds")) {
            val bytes = if (core == "melonds") first else next
            assertTrue(open(core).importSav(bytes, core))
            val s = open(core)
            s.prepareSavForCore(core)
            assertEquals(core, s.prefs[PrefsStore.SAV_CORE])
            assertArrayEquals(bytes, s.sav.read())
            assertFalse(s.sav.file.resolveSibling("game.sav.mockcore-test").exists())
        }
    }

    @Test fun mockAndUnknownStayIsolatedIncludingNameCollisions() {
        for (owner in listOf(null, "mock", "other")) {
            val s = open(owner ?: "missing")
            if (owner != null) s.prefs.set(PrefsStore.SAV_CORE, owner)
            s.sav.write(first)
            s.sav.rememberReportedSize(first.size)
            val old = s.sav.file.resolveSibling("game.sav.mockcore-test")
            old.writeBytes(byteArrayOf(7))
            assertNull(s.importSavSize("melonds", nds = true))
            assertNull(s.importSavSize("mgba", nds = false))
            assertTrue(s.importSav(next, "melonds"))
            assertArrayEquals(first, old.resolveSibling(old.name + "-2").readBytes())
            assertArrayEquals(byteArrayOf(7), old.readBytes())
            assertTrue(s.backups.list().isEmpty())
            assertNull(s.sav.reportedSize())
            assertArrayEquals(next, s.sav.read())
        }
    }

    @Test fun importBackupRestoresUnderTheSameOwner() {
        val s = open("restore")
        assertTrue(s.importSav(first, "melonds"))
        s.sav.rememberReportedSize(first.size)
        assertEquals(first.size, s.importSavSize("melonds", nds = true))
        assertTrue(s.importSav(next, "melonds"))
        val backup = s.backups.list().single()
        assertEquals(BackupSource.BEFORE_IMPORT, backup.source)
        assertEquals(RestoreResult.Restored, s.backups.restore(backup, s.sav, gameRunning = false))
        val reopened = open("restore")
        reopened.prepareSavForCore("melonds")
        assertArrayEquals(first, reopened.sav.read())
    }

    @Test fun failedMoveOrOwnerWriteCannotAdoptOldBytes() {
        for (name in listOf("game.sav", "prefs")) {
            val old = open(name)
            old.sav.write(first)
            old.prefs.set(PrefsStore.SAV_CORE, "mock")
            val s = open(name) { step, file ->
                if (step == WriteStep.RENAME && file.name == name) throw NoSpaceException()
            }
            assertTrue(runCatching { s.importSav(next, "mgba") }.exceptionOrNull() is IOException)
            assertEquals("mock", old.prefs[PrefsStore.SAV_CORE])
            assertArrayEquals(first, old.sav.read())
            old.prepareSavForCore("mgba")
            assertNull(old.sav.read())
            assertArrayEquals(first, old.sav.file.resolveSibling("game.sav.mockcore-test").readBytes())
        }
    }

    @Test fun interruptedOwnerCommitKeepsQuarantineAndRetryIsSafe() {
        val s = open("interrupted") { step, file ->
            if (step == WriteStep.RENAME && file.name == "prefs") throw SimulatedCrash(step)
        }
        s.sav.write(first)
        assertTrue(runCatching { s.importSav(next, "melonds") }.exceptionOrNull() is SimulatedCrash)
        val retry = open("interrupted")
        assertNull(retry.prefs[PrefsStore.SAV_CORE])
        assertNull(retry.sav.read())
        assertTrue(retry.importSav(next, "melonds"))
        assertArrayEquals(first, retry.sav.file.resolveSibling("game.sav.mockcore-test").readBytes())
        assertArrayEquals(next, retry.sav.read())
    }

    @Test fun failedBackupOrReplacementKeepsRealSave() {
        for (dir in listOf("sav", "backups")) {
            assertTrue(open(dir).importSav(first, "mgba"))
            val s = open(dir) { step, file ->
                if (step == WriteStep.RENAME && file.parentFile.name == dir) throw NoSpaceException()
            }
            assertFalse(runCatching { s.importSav(next, "mgba") }.getOrDefault(false))
            assertArrayEquals(first, s.sav.read())
            assertEquals("mgba", s.prefs[PrefsStore.SAV_CORE])
        }
    }
}
