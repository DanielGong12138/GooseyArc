// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data.backup

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.backup.HealthItem
import xyz.goosegba.arc.core.backup.HealthKind
import xyz.goosegba.arc.core.backup.HealthReason
import xyz.goosegba.arc.core.backup.HealthStatus
import xyz.goosegba.arc.core.backup.IntegrityChecker
import xyz.goosegba.arc.core.backup.ReadResult
import xyz.goosegba.arc.core.backup.Space
import xyz.goosegba.arc.core.backup.SpaceReport
import xyz.goosegba.arc.core.data.storage.StorageHub
import java.io.File

/**
 * Space statistics and integrity check (E2-E). Both only read: nothing is repaired, moved or deleted. They run under
 * [BackupHub.dataLock], so a backup, restore or cleanup never changes the data in the middle of a count.
 */
object HealthHub {
    /** Private app folders counted by name (see [Space.privateGroup]). */
    fun privateRoots(ctx: Context): Map<String, File> {
        val data = ctx.filesDir.parentFile
        return buildMap {
            put("files", ctx.filesDir)
            put("cache", ctx.cacheDir)
            put("code_cache", ctx.codeCacheDir)
            put("no_backup", ctx.noBackupFilesDir)
            if (data != null) {
                put("databases", File(data, "databases"))
                put("shared_prefs", File(data, "shared_prefs"))
            }
        }.filterValues { it.isDirectory }
    }

    suspend fun space(ctx: Context): SpaceReport = withContext(Dispatchers.IO) {
        BackupHub.dataLock.withLock {
            Space.measure(privateRoots(ctx), StorageHub.tree()?.takeIf { it.available() }, ctx.filesDir.usableSpace)
        }
    }

    /**
     * Checks every game's saves, backups, vault data and public recovery copies; with [fullBackups] also every full
     * backup completely (slow: each is read in full).
     */
    suspend fun integrity(fullBackups: Boolean): List<HealthItem> = withContext(Dispatchers.IO) {
        BackupHub.dataLock.withLock {
            StorageHub.flush(10_000) // pending copies first, so "public copy differs" is never just a queued write
            val tree = StorageHub.tree()?.takeIf { it.available() }
            val out = IntegrityChecker(StorageHub.gamedataRoot, StorageHub.core, tree, BackupHub::currentCore).checkAll().toMutableList()
            if (fullBackups) for (b in BackupHub.list()) {
                out += when (val r = BackupHub.check(b)) {
                    is ReadResult.Ok -> HealthItem(null, HealthKind.FULL_BACKUP, b.name, HealthStatus.OK, HealthReason.OK)
                    is ReadResult.Bad -> HealthItem(null, HealthKind.FULL_BACKUP, b.name, HealthStatus.ERROR, HealthReason.BAD_BACKUP, r.problem.name)
                }
            }
            out.sortedWith(IntegrityChecker.order)
        }
    }
}
