// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** E2-F in-app reminders (owner item 22). Pure rules: no clock, no device, no network. */
class ReminderTest {
    private val now = 1_800_000_000_000L
    private val fine = ReminderFacts(
        now = now, gamesWithSaves = 2, lastFullBackup = now - Reminders.DAY_MS, importantItems = 1, grantLost = false, granted = true,
        pendingCopies = 0, failedCopies = 0, conflicts = 0, unsyncedDeletions = 0, privateFree = 5L shl 30, publicFree = 5L shl 30,
    )
    private fun kinds(f: ReminderFacts, snooze: Map<ReminderKind, Long> = emptyMap(), on: Boolean = true) = Reminders.due(f, snooze, on).map { it.kind }

    @Test fun t22_nothingDue_whenAllIsWell() = assertEquals(emptyList<ReminderKind>(), kinds(fine))

    @Test fun t22_noRecentBackup() {
        assertEquals(listOf(ReminderKind.NO_RECENT_BACKUP), kinds(fine.copy(lastFullBackup = null)))
        assertEquals(listOf(ReminderKind.NO_RECENT_BACKUP), kinds(fine.copy(lastFullBackup = now - Reminders.BACKUP_AGE_MS - 1)))
        assertEquals(emptyList<ReminderKind>(), kinds(fine.copy(lastFullBackup = now - Reminders.BACKUP_AGE_MS)))
        // nothing to back up: no reminder
        assertEquals(emptyList<ReminderKind>(), kinds(fine.copy(lastFullBackup = null, gamesWithSaves = 0)))
    }

    @Test fun t22_importantNotSynced() {
        assertEquals(listOf(ReminderKind.IMPORTANT_NOT_SYNCED), kinds(fine.copy(pendingCopies = 3)))
        assertTrue(ReminderKind.IMPORTANT_NOT_SYNCED in kinds(fine.copy(granted = false)))
        assertEquals(emptyList<ReminderKind>(), kinds(fine.copy(pendingCopies = 3, importantItems = 0)))
    }

    @Test fun t22_grantLost_lowSpace_syncFailing_deletions() {
        assertEquals(ReminderKind.GRANT_LOST, kinds(fine.copy(grantLost = true, granted = false)).first())
        val low = Reminders.due(fine.copy(publicFree = 10L shl 20)).single()
        assertEquals(ReminderKind.LOW_SPACE, low.kind); assertEquals(10L shl 20, low.bytes)
        assertEquals(listOf(ReminderKind.LOW_SPACE), kinds(fine.copy(privateFree = 1, publicFree = null)))
        assertEquals(listOf(ReminderKind.SYNC_FAILING, ReminderKind.IMPORTANT_NOT_SYNCED), kinds(fine.copy(failedCopies = 1)))
        assertEquals(2, Reminders.due(fine.copy(conflicts = 1, failedCopies = 1, importantItems = 0)).single().count)
        assertEquals(listOf(ReminderKind.DELETIONS_NOT_SYNCED), kinds(fine.copy(unsyncedDeletions = 4)))
    }

    @Test fun t22_snoozeAndSwitch() {
        val f = fine.copy(lastFullBackup = null, grantLost = true, granted = false)
        assertEquals(listOf(ReminderKind.GRANT_LOST, ReminderKind.IMPORTANT_NOT_SYNCED), kinds(f, mapOf(ReminderKind.NO_RECENT_BACKUP to now + 1)))
        assertTrue(ReminderKind.NO_RECENT_BACKUP in kinds(f, mapOf(ReminderKind.NO_RECENT_BACKUP to now))) // snooze over
        assertEquals(emptyList<ReminderKind>(), kinds(f, on = false))
    }
}
