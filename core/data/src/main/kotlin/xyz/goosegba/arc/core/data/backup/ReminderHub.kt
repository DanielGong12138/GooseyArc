// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data.backup

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.backup.Reminder
import xyz.goosegba.arc.core.backup.ReminderFacts
import xyz.goosegba.arc.core.backup.ReminderKind
import xyz.goosegba.arc.core.backup.Reminders
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.data.storage.StorageStatus
import xyz.goosegba.arc.core.gamedata.VaultStore
import java.io.File

/**
 * In-app reminders (E2-F): worked out only when the app is open and a page asks ([refresh]); no background job, no
 * system notification, no network permission, nothing leaves the device. The switch and the snoozes are local settings.
 */
object ReminderHub {
    private const val PREFS = "gooseyarc_reminders"
    private const val K_ENABLED = "enabled"
    private lateinit var app: Context
    private val _due = MutableStateFlow<List<Reminder>>(emptyList())
    val due: StateFlow<List<Reminder>> = _due.asStateFlow()

    fun init(context: Context) { app = context.applicationContext }
    private val prefs get() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @set:Synchronized
    var enabled: Boolean
        get() = prefs.getBoolean(K_ENABLED, true)
        set(v) { prefs.edit().putBoolean(K_ENABLED, v).apply(); if (!v) _due.value = emptyList() }

    fun snoozedUntil(): Map<ReminderKind, Long> = ReminderKind.entries.associateWith { prefs.getLong("snooze." + it.name, 0L) }.filterValues { it > 0 }

    /** Puts [kind] off for [Reminders.SNOOZE_MS]. */
    @Synchronized
    fun snooze(kind: ReminderKind, now: Long = System.currentTimeMillis()) {
        prefs.edit().putLong("snooze." + kind.name, now + Reminders.SNOOZE_MS).apply()
        _due.value = _due.value.filter { it.kind != kind }
    }

    /** Games with any save data; important or locked vault items (game saves and full backups). */
    private fun saveFacts(): Pair<Int, Int> {
        var games = 0; var important = 0
        for (g in StorageHub.gamedataRoot.listFiles().orEmpty().filter { it.isDirectory }) {
            val has = listOf("sav", "states", "backups").any { d -> File(g, d).listFiles().orEmpty().any { it.isFile && !it.name.startsWith(".") && it.length() > 0 } }
            if (has) games++
            important += runCatching { VaultStore(File(g, "vault")).all().values.count { it.locked || it.important } }.getOrDefault(0)
        }
        important += runCatching { BackupHub.vault.all().values.count { it.locked || it.important } }.getOrDefault(0)
        return games to important
    }

    suspend fun facts(now: Long = System.currentTimeMillis()): ReminderFacts = withContext(Dispatchers.IO) {
        val status = StorageHub.refreshStatus()
        val sum = StorageHub.summary.value
        val (games, important) = saveFacts()
        val tree = StorageHub.tree()?.takeIf { status == StorageStatus.GRANTED }
        ReminderFacts(
            now = now, gamesWithSaves = games, lastFullBackup = BackupHub.lastBackupAt(), importantItems = important,
            grantLost = status == StorageStatus.GRANT_LOST, granted = status == StorageStatus.GRANTED,
            pendingCopies = sum.pending, failedCopies = sum.failed, conflicts = sum.conflicts,
            unsyncedDeletions = StorageHub.unsyncedDeletions(),
            privateFree = app.filesDir.usableSpace, publicFree = tree?.let { runCatching { it.freeBytes() }.getOrNull() },
        )
    }

    suspend fun refresh(now: Long = System.currentTimeMillis()): List<Reminder> {
        if (!enabled) return emptyList()
        val snapshot = facts(now)
        // Disk work can suspend while the user disables or snoozes reminders. Publish
        // under the same lock as those edits, using the preferences at publication time.
        return synchronized(this) {
            Reminders.due(snapshot, snoozedUntil(), enabled).also { _due.value = it }
        }
    }
}
