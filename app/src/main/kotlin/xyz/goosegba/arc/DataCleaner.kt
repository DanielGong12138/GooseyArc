// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.data.NotesHub
import xyz.goosegba.arc.core.data.ScreenshotsHub
import xyz.goosegba.arc.core.data.backup.BackupHub
import xyz.goosegba.arc.core.data.backup.BackupPlace
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.gamedata.DataEvents
import xyz.goosegba.arc.core.gamedata.GameDataStore
import xyz.goosegba.arc.feature.saves.SaveWriteGate
import java.io.File

/** What "安全删除" (E2-G) can remove, each on its own; [ALL] is "删除全部数据". */
enum class CleanKind { CACHE, SCREENSHOTS, RECORDINGS, NOTES, OLD_SAVES, FULL_BACKUPS, ROM_COPIES, SETTINGS, ALL }

/** Scope shown before anything is deleted, and the result after. [bytes] < 0: not known in advance. */
data class CleanReport(
    val kind: CleanKind,
    val items: Int,
    val bytes: Long,
    val keptLocked: Int = 0,
    val failed: Int = 0,
    /** Deletions whose record has not reached the public folder yet (an uninstall now could bring the data back). */
    val unsyncedDeletions: Int = 0,
    val busy: Boolean = false,
)

/**
 * Secure delete (E2-G). Rules: only the app's own data; never a ROM or picture the player keeps elsewhere, never other
 * apps' files, never a recursive delete of Download or of the GooseyArc folder. Public copies go only through the sync
 * engine (deleted when unchanged, the deletion recorded so neither a sync nor a recovery brings them back) or as exact
 * files the app itself wrote (screenshots, full backups in GooseyArc/Backups). Locked saves are kept: unlock first.
 * Runs under [BackupHub.dataLock], never at the same time as a backup, restore or integrity check.
 */
object DataCleaner {
    const val OLD_SAVE_DAYS = 30
    private lateinit var c: AppContainer
    private lateinit var app: Context

    fun init(context: Context, container: AppContainer) { app = context.applicationContext; c = container }

    private fun size(f: File): Long = if (!f.exists()) 0 else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    private fun count(f: File): Int = if (!f.exists()) 0 else f.walkTopDown().count { it.isFile }
    private fun games(): List<GameDataStore> = StorageHub.gamedataRoot.listFiles().orEmpty().filter { it.isDirectory }.map { GameDataStore(StorageHub.gamedataRoot, it.name) }
    private fun oldBefore(now: Long) = now - OLD_SAVE_DAYS * 24L * 3600 * 1000
    // Restore previews are live session data. RestoreHub owns disposal and startup cleanup.
    private val tempDirs get() = listOf(app.cacheDir, File(app.filesDir, "backup-work"))
    private val romDir get() = File(app.filesDir, "roms")

    /** What [kind] would remove right now (nothing is changed). */
    suspend fun preview(kind: CleanKind, now: Long = System.currentTimeMillis()): CleanReport = withContext(Dispatchers.IO) {
        when (kind) {
            CleanKind.CACHE -> CleanReport(kind, tempDirs.sumOf { d -> d.listFiles().orEmpty().sumOf { count(it) } }, tempDirs.sumOf { size(it) })
            CleanKind.SCREENSHOTS -> CleanReport(kind, ScreenshotsHub.list().size, -1)
            CleanKind.RECORDINGS -> CleanReport(kind, 0, 0)
            CleanKind.NOTES -> CleanReport(kind, NotesHub.search("").size, -1)
            CleanKind.OLD_SAVES -> games().map { it.deleteOld(oldBefore(now), dryRun = true) }.let { l -> CleanReport(kind, l.sumOf { it.files }, l.sumOf { it.bytes }, l.sumOf { it.keptLocked }) }
            CleanKind.FULL_BACKUPS -> BackupHub.list().filter { it.place != BackupPlace.PICKED }.let { l ->
                val locked = l.count { BackupHub.isLocked(it) }
                CleanReport(kind, l.size - locked, l.filter { !BackupHub.isLocked(it) }.sumOf { it.size }, locked)
            }
            CleanKind.ROM_COPIES -> CleanReport(kind, count(romDir), size(romDir))
            CleanKind.SETTINGS -> CleanReport(kind, 0, -1)
            CleanKind.ALL -> {
                val locked = games().sumOf { g -> g.vault.lockedIds().size } + BackupHub.vault.lockedIds().size
                CleanReport(kind, count(app.filesDir) + tempDirs.sumOf { count(it) }, size(app.filesDir) + tempDirs.sumOf { size(it) }, locked)
            }
        }
    }

    /** Deletes what [kind] covers (after the player confirmed: twice for [CleanKind.ALL]). */
    suspend fun run(kind: CleanKind, now: Long = System.currentTimeMillis()): CleanReport = withContext(Dispatchers.IO) {
        SaveWriteGate.awaitAll()
        if (!BackupHub.dataLock.tryLock()) return@withContext CleanReport(kind, 0, 0, busy = true)
        try {
            val r = when (kind) {
                CleanKind.ALL -> all(now)
                else -> one(kind, now)
            }
            StorageHub.flush(20_000) // let the public deletions and their record go out before saying "done"
            r.copy(unsyncedDeletions = StorageHub.unsyncedDeletions())
        } finally { BackupHub.dataLock.unlock() }
    }

    private suspend fun one(kind: CleanKind, now: Long): CleanReport = when (kind) {
        CleanKind.CACHE -> {
            var n = 0; var b = 0L
            for (d in tempDirs) d.listFiles().orEmpty().forEach { f -> val s = size(f); val k = count(f); if (f.deleteRecursively()) { n += k; b += s } }
            CleanReport(kind, n, b)
        }
        CleanKind.SCREENSHOTS -> {
            var ok = 0; var bad = 0
            for (s in ScreenshotsHub.list()) if (ScreenshotsHub.delete(s)) ok++ else bad++
            CleanReport(kind, ok, -1, failed = bad)
        }
        CleanKind.RECORDINGS -> CleanReport(kind, 0, 0)
        CleanKind.NOTES -> {
            val all = NotesHub.search("")
            for (n in all) NotesHub.delete(n.id)
            CleanReport(kind, all.size, -1)
        }
        CleanKind.OLD_SAVES -> games().map { it.deleteOld(oldBefore(now)) }.let { l -> CleanReport(kind, l.sumOf { it.files }, l.sumOf { it.bytes }, l.sumOf { it.keptLocked }) }
        CleanKind.FULL_BACKUPS -> {
            var ok = 0; var b = 0L; var locked = 0; var bad = 0
            for (i in BackupHub.list().filter { it.place != BackupPlace.PICKED }) {
                if (BackupHub.isLocked(i)) { locked++; continue }
                if (BackupHub.delete(i)) { ok++; b += i.size } else bad++
            }
            CleanReport(kind, ok, b, locked, bad)
        }
        CleanKind.ROM_COPIES -> {
            // only copies the app made in its own folder; the library entries stay and ask for the file again
            val n = count(romDir); val b = size(romDir)
            romDir.listFiles().orEmpty().forEach { it.deleteRecursively() }
            CleanReport(kind, n - count(romDir), b - size(romDir))
        }
        CleanKind.SETTINGS -> {
            c.settings.clearAll(); c.layouts.clearAll()
            CleanReport(kind, 1, -1)
        }
        CleanKind.ALL -> error("not here")
    }

    private suspend fun all(now: Long): CleanReport {
        val before = size(app.filesDir) + tempDirs.sumOf { size(it) }
        var items = 0; var locked = 0; var failed = 0
        // 1. game data: saves, states, SAV backups, cheats, game settings, vault (locked saves stay)
        for (g in games()) g.deleteAllData().let { items += it.files; locked += it.keptLocked }
        // 2. files the app wrote in the public folder by name, and full backups (locked ones stay)
        for (k in listOf(CleanKind.SCREENSHOTS, CleanKind.FULL_BACKUPS)) one(k, now).let { items += it.items; locked += it.keptLocked; failed += it.failed }
        if (BackupHub.vault.lockedIds().isEmpty()) BackupHub.vault.dir.deleteRecursively()
        // 3. pictures and covers inside the app (public copies follow through the sync engine)
        for (d in listOf(File(app.filesDir, "covers"), File(app.filesDir, "backgrounds"), File(app.filesDir, "toolbox") /* E6-E */, File(app.filesDir, "studio") /* Phase 6 STUDIO */)) { items += count(d); d.deleteRecursively(); DataEvents.changed(d) }
        // 4. library, notes, albums, play history, remembered folders; settings and layouts
        c.database.clearAllTables()
        c.settings.clearAll(); c.layouts.clearAll()
        one(CleanKind.ROM_COPIES, now).let { items += it.items }
        delay(1_500) // the debounced exports of the now empty library / settings run first …
        StorageHub.unexportGenerated() // … then every generated public file is withdrawn (the deletion record stays)
        one(CleanKind.CACHE, now)
        val after = size(app.filesDir) + tempDirs.sumOf { size(it) }
        return CleanReport(CleanKind.ALL, items, before - after, locked, failed)
    }
}
