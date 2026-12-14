// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.backup

/**
 * In-app reminders (E2-F). Shown only inside the app, worked out only when a page asks: no background work, no
 * system notification, no network, nothing uploaded. Each reminder can be put off for [SNOOZE_MS]; all of them can be
 * turned off in the settings.
 */
enum class ReminderKind {
    /** There are saves, but no full backup for [Reminders.BACKUP_AGE_MS] (or never). */
    NO_RECENT_BACKUP,
    /** Important or locked saves whose recovery copy in the public folder is not up to date. */
    IMPORTANT_NOT_SYNCED,
    /** The public folder was granted once, but the grant is gone. */
    GRANT_LOST,
    /** Little free space inside the app or in the public folder. */
    LOW_SPACE,
    /** Copying to the public folder keeps failing (failed copies or conflicts). */
    SYNC_FAILING,
    /** Deletions not yet recorded in the public folder: an uninstall now could bring the deleted data back. */
    DELETIONS_NOT_SYNCED,
}

data class Reminder(val kind: ReminderKind, val count: Int = 0, val bytes: Long = 0, val since: Long? = null)

/** What the reminders are worked out from (all read by the caller, cheap to collect). */
data class ReminderFacts(
    val now: Long,
    /** Number of games with any save data (SAV, save state, SAV backup). */
    val gamesWithSaves: Int,
    /** Time of the newest full backup the app knows of, null for none. */
    val lastFullBackup: Long?,
    /** Important or locked vault items. */
    val importantItems: Int,
    val grantLost: Boolean,
    val granted: Boolean,
    val pendingCopies: Int,
    val failedCopies: Int,
    val conflicts: Int,
    val unsyncedDeletions: Int,
    val privateFree: Long?,
    val publicFree: Long?,
)

object Reminders {
    const val DAY_MS = 24L * 3600 * 1000
    const val BACKUP_AGE_MS = 14 * DAY_MS
    const val SNOOZE_MS = 7 * DAY_MS
    const val LOW_SPACE_BYTES = 200L * 1024 * 1024

    /** Reminders due now, most urgent first; [snoozedUntil] per kind (time), [enabled] the settings switch. */
    fun due(f: ReminderFacts, snoozedUntil: Map<ReminderKind, Long> = emptyMap(), enabled: Boolean = true): List<Reminder> {
        if (!enabled) return emptyList()
        val out = ArrayList<Reminder>()
        if (f.grantLost) out += Reminder(ReminderKind.GRANT_LOST)
        val low = listOfNotNull(f.privateFree, f.publicFree).minOrNull()
        if (low != null && low < LOW_SPACE_BYTES) out += Reminder(ReminderKind.LOW_SPACE, bytes = low)
        if (f.granted && f.failedCopies + f.conflicts > 0) out += Reminder(ReminderKind.SYNC_FAILING, count = f.failedCopies + f.conflicts)
        if (f.unsyncedDeletions > 0) out += Reminder(ReminderKind.DELETIONS_NOT_SYNCED, count = f.unsyncedDeletions)
        if (f.importantItems > 0 && (!f.granted || f.pendingCopies + f.failedCopies + f.conflicts > 0)) out += Reminder(ReminderKind.IMPORTANT_NOT_SYNCED, count = f.importantItems)
        if (f.gamesWithSaves > 0 && (f.lastFullBackup == null || f.now - f.lastFullBackup > BACKUP_AGE_MS)) out += Reminder(ReminderKind.NO_RECENT_BACKUP, count = f.gamesWithSaves, since = f.lastFullBackup)
        return out.filter { r -> (snoozedUntil[r.kind] ?: 0L) <= f.now }
    }
}
