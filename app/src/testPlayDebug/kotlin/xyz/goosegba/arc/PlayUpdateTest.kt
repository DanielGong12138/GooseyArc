// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import com.google.android.play.core.install.model.InstallStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.UpdateStage.*

class PlayUpdateTest {
    @Test fun storeUsesOnlyPlayThenOfficialHttps() {
        for (accepted in listOf(1, 2, 0)) {
            val calls = mutableListOf<Pair<String, String?>>()
            val opened = openPlayListing { uri, pkg ->
                calls.add(uri to pkg)
                calls.size == accepted
            }
            assertEquals(accepted != 0, opened)
            assertEquals("market://details?id=com.gooseyarc.emulator" to "com.android.vending", calls.first())
            assertEquals(if (accepted == 1) 1 else 2, calls.size)
            if (accepted != 1) assertEquals(
                "https://play.google.com/store/apps/details?id=com.gooseyarc.emulator" to null, calls.last())
        }
    }

    @Test fun userTransferSurvivesProcessLossIndependentlyOfDailyDiscovery() {
        var stored = 0
        fun restart() = PendingPlayUpdate(6, stored) { stored = it }
        assertFalse(restart().shouldResume(IDLE, false))
        assertFalse(allowAutomaticCheck(true, 100L, 101L))
        assertFalse(allowAutomaticCheck(false, 0L, 101L))
        restart().remember(7)
        val recovered = restart()
        assertTrue(recovered.shouldResume(IDLE, false))
        assertFalse(recovered.shouldResume(CHECKING, false))
        assertFalse(recovered.shouldResume(WAITING, true))
        assertTrue(recovered.shouldResume(STORE, false))
        assertEquals(7, stored)
    }

    @Test fun evenDownloadedIsNotInstalledAndMustBeRecoverable() {
        var stored = 7
        val pending = PendingPlayUpdate(6, stored) { stored = it }
        for (status in listOf(InstallStatus.PENDING, InstallStatus.DOWNLOADING, InstallStatus.DOWNLOADED,
            InstallStatus.INSTALLING, InstallStatus.UNKNOWN)) {
            pending.observe(status)
            assertEquals(7, stored)
        }
        for (status in listOf(InstallStatus.CANCELED, InstallStatus.FAILED, InstallStatus.INSTALLED)) {
            pending.remember(7)
            pending.observe(status)
            assertEquals(0, stored)
            assertFalse(pending.shouldResume(IDLE, false))
        }
    }

    @Test fun newerOrMatchingInstalledBuildDiscardsMarkerWithoutAQuery() {
        for (stored in listOf(-1, 0, 5, 6)) {
            val writes = mutableListOf<Int>()
            val pending = PendingPlayUpdate(6, stored) { writes += it }
            assertFalse(pending.shouldResume(IDLE, false))
            assertEquals(if (stored == 0) emptyList() else listOf(0), writes)
        }
    }
}
