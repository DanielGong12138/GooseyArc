// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import java.io.File
import java.io.IOException

/** Where a SAV backup came from (SAVE_SPEC §6.1). */
enum class BackupSource(val rotates: Boolean) {
    START(true),
    MANUAL(false),
    BEFORE_RESTORE(true),
    BEFORE_IMPORT(true),
    BEFORE_DELETE(true),
    /** Before the GBA save type is changed (F-SAV-06 "修改前先备份已有 SAV"). */
    BEFORE_TYPE_CHANGE(true),
    /**
     * D-133: before a save state is loaded into a core whose save states carry the cartridge save memory (melonDS): the
     * state replaces the in-game save, so the SAV it replaces is kept here first (history; SAVE_SPEC §6).
     */
    BEFORE_STATE_LOAD(true),
    /** Imported from an older product: not produced by this project, listed only if ever added (Q-F03). */
    LEGACY(false),
    /** Data found but its description was lost; rebuilt from the file time. */
    RECOVERED(false),
}

enum class BackupHealth {
    OK,
    /** "已损坏：校验不符，不能恢复" */
    CORRUPT,
    /** "无法确认是否完整，恢复前请先确认" — description rebuilt. */
    UNVERIFIED,
}

data class Backup(
    val id: String,
    val source: BackupSource,
    val createdAt: Long,
    val size: Long,
    val sha256: String,
    val health: BackupHealth,
    val file: File,
)

sealed interface BackupResult {
    data class Created(val backup: Backup) : BackupResult
    /** Same content already backed up; a manual request marks that copy as manual (SAVE_SPEC §6.2 ②). */
    data class SameAsExisting(val backup: Backup, val markedManual: Boolean) : BackupResult
    /** Manual backups are full (5); the user deletes one first. */
    data object ManualFull : BackupResult
    /** Nothing to back up (no SAV yet). */
    data object NothingToBackUp : BackupResult
    /** "备份失败（可能是存储空间不足），原来的存档没有改动" */
    data class Failed(val noSpace: Boolean) : BackupResult
}

sealed interface RestoreResult {
    data object Restored : RestoreResult
    /** "游戏运行中不能恢复，请回到游戏库再操作" */
    data object GameRunning : RestoreResult
    data object Corrupt : RestoreResult
    /** Backing up the current SAV failed, so nothing was changed. */
    data class ProtectFailed(val noSpace: Boolean) : RestoreResult
    data class Failed(val noSpace: Boolean) : RestoreResult
}

/**
 * Multi-generation SAV backups of one game (SAVE_SPEC §6). Files: `b-<millis>-<SOURCE>.sav` plus a
 * description `…sav.meta` (size, SHA-256, source, manual flag). Every method takes the store lock,
 * so temp-file clean-up never runs while a copy is being written.
 */
class BackupStore(
    private val dir: File,
    private val faults: FaultInjector = FaultInjector.None,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Save vault (E2-C): locked backups are never rotated out or deleted. */
    private val vault: VaultStore? = null,
) {
    companion object {
        const val AUTO_KEEP = 5
        const val MANUAL_MAX = 5
        private val NAME = Regex("""b-(\d+)-([A-Z_]+)\.sav""")
    }

    private val lock = Any()

    private fun meta(f: File) = File(f.parentFile, f.name + ".meta")

    /** Lists backups newest first, re-checking size and checksum of each (SAVE_SPEC §6.2 ⑤). */
    fun list(): List<Backup> = synchronized(lock) { listLocked() }

    private fun listLocked(): List<Backup> {
        val files = dir.listFiles { f -> f.isFile && NAME.matches(f.name) } ?: return emptyList()
        return files.map { f -> describe(f) }.sortedByDescending { it.createdAt }
    }

    private fun describe(f: File): Backup {
        val m = NAME.matchEntire(f.name)!!
        val fileTime = m.groupValues[1].toLong()
        val metaFile = meta(f)
        val data = f.readBytes()
        val actual = sha256(data)
        if (!metaFile.exists()) {
            // Description lost: rebuild from the file name, never claim it is verified.
            return Backup(f.name, BackupSource.RECOVERED, fileTime, data.size.toLong(), actual, BackupHealth.UNVERIFIED, f)
        }
        val kv = KeyValue.decode(metaFile.readBytes())
        val source = if (kv["manual"] == "true") BackupSource.MANUAL else runCatching { BackupSource.valueOf(kv["source"] ?: m.groupValues[2]) }.getOrDefault(BackupSource.RECOVERED)
        val ok = kv["sha256"] == actual && kv["size"]?.toLongOrNull() == data.size.toLong()
        return Backup(f.name, source, kv["createdAt"]?.toLongOrNull() ?: fileTime, data.size.toLong(), actual, if (ok) BackupHealth.OK else BackupHealth.CORRUPT, f)
    }

    /** Backs up [sav] (the current SAV bytes) from [source]. */
    fun create(sav: ByteArray?, source: BackupSource): BackupResult = synchronized(lock) {
        if (sav == null || sav.isEmpty()) return BackupResult.NothingToBackUp
        dir.mkdirs()
        AtomicFiles.cleanTemps(dir) // start of an operation: leftovers from a killed process only
        val existing = listLocked()
        val hash = sha256(sav)
        existing.firstOrNull { it.health == BackupHealth.OK && it.sha256 == hash }?.let { same ->
            if (source == BackupSource.MANUAL && same.source != BackupSource.MANUAL) {
                if (existing.count { it.source == BackupSource.MANUAL } >= MANUAL_MAX) return BackupResult.ManualFull
                return try {
                    writeMeta(same.file, same.size, hash, same.source.takeIf { it != BackupSource.RECOVERED } ?: BackupSource.MANUAL, same.createdAt, manual = true)
                    BackupResult.SameAsExisting(describe(same.file), markedManual = true)
                } catch (e: IOException) {
                    BackupResult.Failed(isNoSpace(e))
                }
            }
            return BackupResult.SameAsExisting(same, markedManual = false)
        }
        if (source == BackupSource.MANUAL && existing.count { it.source == BackupSource.MANUAL } >= MANUAL_MAX) return BackupResult.ManualFull

        var now = clock()
        while (File(dir, "b-$now-${source.name}.sav").exists()) now++
        val target = File(dir, "b-$now-${source.name}.sav")
        // Copy → sync → read back → description → atomic rename (SAVE_SPEC §6.2 ③).
        val tmp = AtomicFiles.tempFor(target)
        try {
            AtomicFiles.writeSynced(tmp, sav, faults, target)
            faults.before(WriteStep.VERIFY, target)
            if (!tmp.readBytes().contentEquals(sav)) throw IOException("backup verification failed")
            writeMeta(target, sav.size.toLong(), hash, source, now, manual = source == BackupSource.MANUAL)
            faults.before(WriteStep.RENAME, target)
            AtomicFiles.move(tmp, target)
        } catch (e: SimulatedCrash) {
            throw e
        } catch (e: IOException) {
            tmp.delete(); meta(target).delete()
            return BackupResult.Failed(isNoSpace(e))
        }
        // Only now, with the new copy safely on disk, drop what exceeds the rotation pool (incl. damaged ones).
        prune()
        BackupResult.Created(describe(target))
    }

    private fun writeMeta(f: File, size: Long, hash: String, source: BackupSource, createdAt: Long, manual: Boolean) {
        AtomicFiles.write(
            meta(f),
            KeyValue.encode(mapOf("size" to size.toString(), "sha256" to hash, "source" to source.name, "createdAt" to createdAt.toString(), "manual" to manual.toString())),
            faults,
        )
    }

    private fun prune() {
        // Locked backups stay outside the rotation pool: never removed, and they do not use up its places.
        val rotating = listLocked().filter { it.source.rotates && !isLocked(it) }
        val keep = rotating.filter { it.health == BackupHealth.OK }.take(AUTO_KEEP).map { it.id }.toSet()
        for (b in rotating) if (b.id !in keep) delete(b)
    }

    fun isLocked(b: Backup): Boolean = vault?.isLocked(VaultStore.savId(b.file.name)) == true

    /** Deletes [b]; false (nothing deleted) when it is locked in the vault. */
    fun delete(b: Backup): Boolean = synchronized(lock) {
        if (isLocked(b)) { vault?.record("DELETE_REFUSED", VaultStore.savId(b.file.name), "backup"); return false }
        meta(b.file).delete()
        b.file.delete()
        DataEvents.changed(b.file); DataEvents.changed(meta(b.file))
        vault?.forget(VaultStore.savId(b.file.name))
        if (b.source == BackupSource.MANUAL) vault?.record("DELETED", VaultStore.savId(b.file.name), "backup")
        true
    }

    /** Deletes every backup that is not locked; returns how many locked ones were kept. */
    fun deleteAll(): Int = synchronized(lock) {
        val all = listLocked()
        if (all.none { isLocked(it) }) { dir.deleteRecursively(); DataEvents.changed(dir); return 0 }
        var kept = 0
        for (b in all) if (!delete(b)) kept++
        AtomicFiles.cleanTemps(dir)
        kept
    }

    /**
     * Restores [b] into [sav] (SAVE_SPEC §6.2 ⑥⑦): refused while the game runs; the backup is first
     * copied to a temp file and checked, then the current SAV is backed up ("恢复前"); only when both
     * succeed is the SAV atomically replaced. Any failure leaves everything as it was.
     */
    fun restore(b: Backup, sav: SavStore, gameRunning: Boolean): RestoreResult = synchronized(lock) {
        if (gameRunning) return RestoreResult.GameRunning
        val fresh = describe(b.file)
        if (fresh.health == BackupHealth.CORRUPT) return RestoreResult.Corrupt
        val data = b.file.readBytes()
        val staged = AtomicFiles.tempFor(sav.file)
        try {
            sav.file.parentFile.mkdirs()
            AtomicFiles.writeSynced(staged, data, faults, sav.file)
            faults.before(WriteStep.VERIFY, sav.file)
            if (!staged.readBytes().contentEquals(data)) throw IOException("restore staging failed")
        } catch (e: SimulatedCrash) {
            throw e
        } catch (e: IOException) {
            staged.delete(); return RestoreResult.Failed(isNoSpace(e))
        }
        val current = sav.read()
        if (current != null && !current.contentEquals(data)) {
            // Release the lock-protected create path inline: we already hold the lock.
            val protect = createUnlocked(current, BackupSource.BEFORE_RESTORE)
            if (protect is BackupResult.Failed) { staged.delete(); return RestoreResult.ProtectFailed(protect.noSpace) }
        }
        return try {
            faults.before(WriteStep.RENAME, sav.file)
            AtomicFiles.move(staged, sav.file)
            sav.forgetReportedSize()
            RestoreResult.Restored
        } catch (e: SimulatedCrash) {
            throw e
        } catch (e: IOException) {
            staged.delete(); RestoreResult.Failed(isNoSpace(e))
        }
    }

    private fun createUnlocked(data: ByteArray, source: BackupSource): BackupResult = create(data, source)
}
