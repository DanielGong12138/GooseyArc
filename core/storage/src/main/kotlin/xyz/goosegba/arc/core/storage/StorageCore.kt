// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.storage

import xyz.goosegba.arc.core.gamedata.AtomicFiles
import xyz.goosegba.arc.core.gamedata.StateContainer
import xyz.goosegba.arc.core.gamedata.sha256
import xyz.goosegba.arc.core.model.Platform
import java.io.File

/** A game found in the public folder (recovery): its id from game.json, and every folder that holds its data. */
data class FoundGame(val ref: GameRef, val dirs: List<Pair<Kind, String>>)

data class RestoreReport(
    val restored: List<String> = emptyList(),
    val identical: List<String> = emptyList(),
    val conflicts: List<String> = emptyList(),
    val rejected: List<Pair<String, String>> = emptyList(),
) {
    operator fun plus(o: RestoreReport) = RestoreReport(restored + o.restored, identical + o.identical, conflicts + o.conflicts, rejected + o.rejected)
}

/** Public record of deletions made in the app (owner supplement 3.2). */
const val DELETIONS = "Settings/deletions.json"

data class MigrationReport(val files: Int, val synced: Int, val conflicts: Int, val failed: Int, val noSpace: Boolean, val log: String)

/**
 * The unified storage without Android: mappings, sync engine, migration and recovery. The Android side
 * (core:data StorageHub) supplies the public tree (SAF), the game lookup (library database) and the exporters.
 *
 * Private state lives in [privateRoot]: sync journal, mirror copies of generated files, folder registry,
 * conflict backups, migration logs.
 */
class StorageCore(
    val privateRoot: File,
    gamedataRoot: File,
    games: (String) -> GameRef?,
    val tree: () -> PublicTree?,
    extra: List<Mapping> = emptyList(),
    mirrorImporters: (String) -> ((ByteArray) -> String?)? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Games known only from recovery (their ROM is not in the library yet). */
    private val recovered = java.util.concurrent.ConcurrentHashMap<String, GameRef>()
    val folders = FolderRegistry(File(privateRoot, "folders.txt"))
    /** D-110: development demo cards stay private (no public path, no recovery or adoption, not in the full backup). */
    val localOnly = LocalOnlyIds(File(privateRoot, "local-only.txt"))
    val mirror = MirrorMapping(File(privateRoot, "mirror"), mirrorImporters)
    val gameMap = GameDataMapping(gamedataRoot, { cid -> if (localOnly.contains(cid)) null else (games(cid) ?: recovered[cid]).takeUnless { localOnly.contains(cid) } }, mirror, folders)
    // The mirror answers for any path, so it comes last: covers, backgrounds and ROMs have their own mappings.
    val mappings = Mappings(listOf<Mapping>(gameMap) + extra + mirror)
    val engine = SyncEngine(File(privateRoot, "sync-journal.txt"), tree, mappings, File(privateRoot, "conflict-backups"), clock)

    init {
        // F-1 (D-111): records of local-only content (demo cards synced by an install from before D-110) are taken out of
        // management — kept for audit in sync-journal-local-only.txt, never written, deleted, imported or counted again.
        engine.retired = { path -> !localOnly.isEmpty() && gameMap.contentIdOfPath(path)?.let { localOnly.contains(it) } == true }
        engine.retireMatching()
    }

    // ---- deletions made in the app (owner supplement 3.2) ----------------------------------------------------
    /**
     * path → SHA-256 of the public copy that was current when the player deleted the private file in the app. Kept
     * privately and published as `Settings/deletions.json` (schema 1, minimal: path, checksum, time) so that a stale public
     * copy is not brought back by a recovery after a reinstall. A public file with OTHER content (restored or changed by
     * the player afterwards) is never blocked by it. Entries whose public file is gone are dropped.
     */
    private val deletionsFile = File(privateRoot, "deletions.txt")
    private val deletions: MutableMap<String, String> = (if (deletionsFile.isFile) runCatching { xyz.goosegba.arc.core.gamedata.KeyValue.decode(deletionsFile.readBytes()) }.getOrNull() else null).orEmpty().toMutableMap()

    private fun noteDeletion(path: String) {
        val sha = engine.record(path)?.publicSha ?: return
        val stamp = clock()
        synchronized(deletions) {
            deletions[path] = "$sha|$stamp"
            AtomicFiles.write(deletionsFile, xyz.goosegba.arc.core.gamedata.KeyValue.encode(deletions))
        }
        exportDeletions()
    }

    private fun exportDeletions() {
        val entries = synchronized(deletions) { deletions.toMap() }
        val body = entries.entries.sortedBy { it.key }.joinToString(",") { (p, v) ->
            "{\"path\":" + Json.quote(p) + ",\"sha256\":\"" + v.substringBefore('|') + "\",\"deletedAt\":" + v.substringAfter('|', "0") + "}"
        }
        export(DELETIONS, "{\"format\":\"gooseyarc-deletions\",\"schema\":1,\"entries\":[$body]}".toByteArray(Charsets.UTF_8))
    }

    /** Drops entries whose public file no longer exists (the deletion reached the public folder). */
    private fun pruneDeletions(t: PublicTree) {
        val gone = synchronized(deletions) { deletions.keys.filter { p -> runCatching { !t.exists(p) }.getOrDefault(false) } }
        if (gone.isEmpty()) return
        synchronized(deletions) { gone.forEach { deletions.remove(it) }; AtomicFiles.write(deletionsFile, xyz.goosegba.arc.core.gamedata.KeyValue.encode(deletions)) }
        exportDeletions()
    }

    /** Public deletion record (recovery after a reinstall): path → checksum of the deleted copy. */
    fun publicDeletions(): Map<String, String> = publicDeletionEntries().mapValues { it.value.substringBefore('|') }

    /** path → "sha|deletedAt" as published, or empty when there is no valid record. */
    private fun publicDeletionEntries(): Map<String, String> {
        val t = tree() ?: return emptyMap()
        val text = runCatching { t.read(DELETIONS, PublicChecks.TEXT_MAX) }.getOrNull()?.toString(Charsets.UTF_8) ?: return emptyMap()
        if (Json.field(text, "format") != "gooseyarc-deletions") return emptyMap()
        val out = HashMap<String, String>()
        Regex("\\{\"path\":(\"(?:[^\"\\\\]|\\\\.)*\"),\"sha256\":\"([0-9a-f]{64})\"(?:,\"deletedAt\":(\\d+))?").findAll(text).forEach { m ->
            Json.field("{\"p\":" + m.groupValues[1] + "}", "p")?.let { out[it] = m.groupValues[2] + "|" + m.groupValues[3].ifEmpty { "0" } }
        }
        return out
    }

    /**
     * Phase 1 follow-up 2.2: after a reinstall the private record is empty, so the published one is taken back in
     * (start, new grant, recovery). An entry is taken only while no private file exists for its path and this install
     * has not written the path since — data the player wrote again is never marked deleted. The public file is adopted
     * first, so writing the merged record afterwards replaces it instead of becoming a conflict. Returns how many
     * entries were taken in.
     */
    fun restoreDeletions(): Int {
        val t = tree() ?: return 0
        val bytes = runCatching { t.read(DELETIONS, PublicChecks.TEXT_MAX) }.getOrNull() ?: return 0
        val pub = publicDeletionEntries()
        if (pub.isEmpty()) return 0
        val added = synchronized(deletions) {
            // only entries that still guard a public copy (the others would be pruned right away)
            val take = pub.filter { (p, _) ->
                p !in deletions && mappings.privateFile(p)?.exists() != true && engine.record(p).let { it == null || it.deleted } &&
                    runCatching { t.exists(p) }.getOrDefault(false)
            }
            deletions.putAll(take)
            if (take.isNotEmpty()) AtomicFiles.write(deletionsFile, xyz.goosegba.arc.core.gamedata.KeyValue.encode(deletions))
            take.size
        }
        if (engine.record(DELETIONS) == null) adoptPublicText(DELETIONS, bytes)
        // rewritten only when this install holds entries the public record lacks (nothing changes on a plain reinstall)
        if (synchronized(deletions) { !pub.keys.containsAll(deletions.keys) }) exportDeletions()
        return added
    }

    /** The player wrote [path] again (a new save, a re-imported file): an older deletion record no longer applies. */
    private fun forgetDeletion(path: String) {
        val had = synchronized(deletions) {
            if (deletions.remove(path) == null) false
            else { AtomicFiles.write(deletionsFile, xyz.goosegba.arc.core.gamedata.KeyValue.encode(deletions)); true }
        }
        if (had) exportDeletions()
    }

    /**
     * Deletions that would not survive an uninstall yet: the public copy is still there and the deletion record has not
     * reached the public folder. The storage page warns about them; nothing is promised for these across a reinstall.
     */
    fun unsyncedDeletions(): Int {
        val rec = engine.record(DELETIONS)
        if (rec != null && rec.state == SyncState.SYNCED) return 0
        return synchronized(deletions) { deletions.keys.toList() }.count { engine.record(it)?.deleted != true }
    }

    /** One entry of the private deletion record ("sha|deletedAt"), or null (restore of a backup's deletion record). */
    fun deletionEntry(path: String): String? = synchronized(deletions) { deletions[path] }

    /**
     * Takes a deletion entry from a backup (E2-B). Refused while a private file exists for [path]: data on this device
     * is never marked deleted by an older record. Returns false when refused.
     */
    fun putDeletionEntry(path: String, value: String): Boolean {
        if (path.startsWith("/") || path.split('/').any { it.isEmpty() || it == ".." } || !value.matches(Regex("[0-9a-f]{64}[|][0-9]+"))) return false
        if (mappings.privateFile(path)?.exists() == true) return false
        synchronized(deletions) { deletions[path] = value; AtomicFiles.write(deletionsFile, xyz.goosegba.arc.core.gamedata.KeyValue.encode(deletions)) }
        exportDeletions()
        return true
    }

    /** Removes one entry (undo of a restore). */
    fun removeDeletionEntry(path: String) = forgetDeletion(path)

    /** Entries in the private deletion record (tests, the data page). */
    fun deletionPaths(): Set<String> = synchronized(deletions) { deletions.keys.toSet() }

    private fun deletedHere(path: String, sha: String, public: Map<String, String>): Boolean =
        engine.record(path)?.deleted == true || public[path] == sha

    /**
     * A private file was committed or removed (DataEvents). Queues its public copy, and the game's game.json the
     * first time. A removed directory ("清除存档") queues every synced file below it (each is deleted publicly only if
     * the player did not change it).
     */
    fun onPrivateChanged(f: File) {
        val p = mappings.publicPath(f)
        if (p == null) {
            if (f.isFile) return
            val me = f.absoluteFile.normalize().path
            for (r in engine.records()) {
                if (r.deleted) continue
                val priv = mappings.privateFile(r.path)?.absoluteFile?.normalize()?.path ?: continue
                if (priv == me || priv.startsWith(me + File.separator)) { if (!File(priv).exists()) noteDeletion(r.path); engine.submit(r.path) }
            }
            return
        }
        if (!f.exists()) { noteDeletion(p); engine.submit(p); return }
        forgetDeletion(p)
        gameMap.contentIdOf(f)?.let { cid -> gameMap.gameInfoFor(p, cid)?.let { (gp, bytes) -> export(gp, bytes) } }
        engine.submit(p)
    }

    /** Generated public file (README, JSON exports): private mirror first, then queued. */
    fun export(path: String, bytes: ByteArray) {
        if (mirror.put(path, bytes) || engine.record(path) == null) engine.submit(path)
    }

    /**
     * Withdraws every generated public file (E2-G "删除全部数据": library, notes, albums, play history, settings,
     * controllers, layouts, game identity files) except the deletion record itself: the private mirror copy goes, the
     * deletion is recorded and the engine removes the public copy only if the player did not change it. Returns how many.
     */
    fun unexportGenerated(): Int {
        val paths = engine.records().filter { !it.deleted && it.path != DELETIONS && mirror.fileFor(it.path).isFile }.map { it.path }
        for (p in paths) { mirror.remove(p); noteDeletion(p); engine.submit(p) }
        return paths.size
    }

    /**
     * E3-J: withdraws the generated files directly in [folder] (for example `Layouts`) whose names are not in [keep] — a
     * layout reset to its default no longer has a file, so the old one must not come back on a reinstall. Same rule as
     * [unexportGenerated]: the private mirror copy goes, the deletion is recorded, the public copy is removed only if the
     * player did not change it. Returns the paths withdrawn.
     */
    fun unexportMissing(folder: String, keep: Set<String>): List<String> {
        val prefix = "$folder/"
        val paths = engine.records().filter {
            !it.deleted && it.path.startsWith(prefix) && '/' !in it.path.removePrefix(prefix) && it.path !in keep && mirror.fileFor(it.path).isFile
        }.map { it.path }
        for (p in paths) { mirror.remove(p); noteDeletion(p); engine.submit(p) }
        return paths
    }

    /** New grant / start: repairs interrupted public writes, (re)writes README, queues everything unsynced. */
    fun onTreeReady(newGrant: Boolean = false): Int {
        val t = tree() ?: return 0
        val repair = runCatching { SafeWrite.recover(t) }
        // Recover the last verified copy before deciding that a missing path is a new file.
        if (newGrant && repair.isSuccess) engine.rebuildMissingAfterNewGrant()
        val repaired = repair.getOrDefault(0)
        // README is GooseyArc's own note: written when missing, never replaced (the player may have edited it).
        runCatching { if (!t.exists(StoragePaths.README)) SafeWrite.write(t, StoragePaths.README, StoragePaths.README_TEXT.toByteArray(Charsets.UTF_8)) }
        runCatching { restoreDeletions() }
        runCatching { pruneDeletions(t) }
        engine.retryAll()
        return repaired
    }

    // ---- migration (UNIFIED_STORAGE §6, X-STORE-10) ----------------------------------------------------------

    /**
     * Copies existing private data to the public folder: enumerate → space check → queue (copy, SHA-256, read-back
     * verification and conflict rules are the engine's) → wait → report. Never deletes a source. Interrupted runs
     * resume from the journal; running it again finds identical files and changes nothing.
     */
    fun migrate(contentIds: Collection<String>, otherFiles: Collection<File>, stamp: String, timeoutMs: Long = 120_000, drainHere: Boolean = false): MigrationReport {
        val items = contentIds.flatMap { gameMap.allFor(it) } + otherFiles.filter { it.isFile }.mapNotNull { f -> mappings.publicPath(f)?.let { f to it } }
        val need = items.sumOf { it.first.length() }
        val t = tree()
        val log = StringBuilder("GooseyArc migration $stamp\n")
        if (t == null || !t.available()) return MigrationReport(items.size, 0, 0, items.size, false, log.append("public folder not granted\n").toString())
        val free = t.freeBytes()
        if (free != null && free < need + SafeWrite.SPACE_MARGIN) {
            return MigrationReport(items.size, 0, 0, 0, true, log.append("not enough space: need $need, free $free\n").toString())
        }
        for ((f, _) in items) onPrivateChanged(f)
        if (drainHere) engine.drain() else engine.awaitIdle(timeoutMs)
        var synced = 0; var conflicts = 0; var failed = 0
        for ((f, p) in items) {
            val r = engine.record(p)
            when (r?.state) {
                SyncState.SYNCED -> synced++
                SyncState.CONFLICT -> conflicts++
                else -> failed++
            }
            log.append("${r?.state ?: "?"}\t${f.length()}\t${r?.publicSha ?: ""}\t$p\n")
        }
        log.append("files ${items.size}, synced $synced, conflicts $conflicts, not synced $failed\n")
        val text = log.toString()
        AtomicFiles.write(File(privateRoot, "logs/migration-$stamp.txt"), text.toByteArray(Charsets.UTF_8))
        export(joinPath(Kind.EXPORTS.folder, "migration-$stamp.txt"), text.toByteArray(Charsets.UTF_8))
        if (drainHere) engine.drain()
        return MigrationReport(items.size, synced, conflicts, failed, false, text)
    }

    // ---- recovery (UNIFIED_STORAGE §7, X-STORE-09) ----------------------------------------------------------

    private val gameKinds = listOf(Kind.SAVES, Kind.SAVE_STATES, Kind.SAVE_BACKUPS, Kind.CHEATS)

    /** Every game with data in the public folder, identified by its game.json (folders without one are skipped). */
    fun scanGames(): List<FoundGame> {
        val t = tree() ?: return emptyList()
        val found = LinkedHashMap<String, Pair<GameRef, MutableList<Pair<Kind, String>>>>()
        fun visit(kind: Kind, dir: String) {
            val info = runCatching { t.read(joinPath(dir, StoragePaths.GAME_INFO), 16 * 1024) }.getOrNull()?.toString(Charsets.UTF_8) ?: return
            val cid = Json.field(info, "contentId")?.takeIf { it.matches(Regex("[0-9a-fA-F]{16,128}")) } ?: return
            val platform = Json.field(info, "platform")?.let { runCatching { Platform.valueOf(it) }.getOrNull() } ?: return
            val core = Json.field(info, "core")
            val folder = if (nameOf(dir).startsWith("core-")) nameOf(parentOf(dir)) else nameOf(dir)
            val ref = GameRef(cid, Json.field(info, "title") ?: folder, platform, core ?: "", core != null, folder)
            found.getOrPut(cid) { ref to mutableListOf() }.second += kind to dir
        }
        for (kind in gameKinds + Kind.SETTINGS) {
            val base = if (kind == Kind.SETTINGS) joinPath(kind.folder, "Games") else kind.folder
            for (plat in runCatching { t.list(base) }.getOrNull().orEmpty().filter { it.isDir }) {
                for (g in t.list(joinPath(base, plat.name)).orEmpty().filter { it.isDir }) {
                    val dir = joinPath(base, plat.name, g.name)
                    visit(kind, dir)
                    for (c in t.list(dir).orEmpty().filter { it.isDir && it.name.startsWith("core-") }) visit(kind, joinPath(dir, c.name))
                }
            }
        }
        return found.values.map { (ref, dirs) -> FoundGame(ref, dirs) }
    }

    /**
     * Brings one game's public files back into private storage: each file is checked first (size, format, same
     * game), written atomically only where no private file exists, and compared where one does. A private file is
     * never overwritten and no empty save is created; differences become conflicts for the player to decide.
     * Running it twice changes nothing the second time.
     */
    fun restoreGame(fg: FoundGame): RestoreReport {
        val t = tree() ?: return RestoreReport()
        val cid = fg.ref.contentId
        if (localOnly.contains(cid)) return RestoreReport()
        folders.adopt(cid, fg.ref.folder ?: StoragePaths.gameFolder(fg.ref))
        recovered.putIfAbsent(cid, fg.ref)
        var rep = RestoreReport()
        val deletedPublic = publicDeletions()
        for ((kind, dir) in fg.dirs) {
            for (e in t.list(dir).orEmpty().filter { !it.isDir }) {
                val path = joinPath(dir, e.name)
                if (e.name == StoragePaths.GAME_INFO) {
                    mirror.put(path, t.read(path, 16 * 1024) ?: continue)
                    engine.record(path) ?: (t.read(path, 16 * 1024)?.let { engine.markSynced(path, sha256(it), it.size.toLong()) })
                    continue
                }
                val rel = gameMap.privateRel(kind, e.name, kind == Kind.SETTINGS) ?: continue
                if (engine.record(path)?.deleted == true) { rep += RestoreReport(rejected = listOf(path to "deleted in the app")); continue }
                val target = File(File(gameMap.gamedataRoot, cid), rel)
                val max = if (e.name.endsWith(StateContainer.EXTENSION)) StateContainer.MAX_BYTES else 4L * 1024 * 1024
                val bytes = try { t.read(path, max) } catch (x: TooLargeException) { rep += RestoreReport(rejected = listOf(path to "too large")); continue } ?: continue
                gameMap.checkFor(target, cid)(bytes)?.let { rep += RestoreReport(rejected = listOf(path to it)); continue }
                val sha = sha256(bytes)
                if (!target.isFile && deletedHere(path, sha, deletedPublic)) { rep += RestoreReport(rejected = listOf(path to "deleted in the app")); continue }
                if (!target.isFile) {
                    AtomicFiles.write(target, bytes)
                    engine.markSynced(path, sha, bytes.size.toLong())
                    rep += RestoreReport(restored = listOf(path))
                } else if (sha256(target.readBytes()) == sha) {
                    engine.markSynced(path, sha, bytes.size.toLong())
                    rep += RestoreReport(identical = listOf(path))
                } else {
                    engine.markConflict(path, ConflictKind.PUBLIC_CHANGED)
                    rep += RestoreReport(conflicts = listOf(path))
                }
            }
        }
        return rep
    }

    /**
     * Restores files of a one-to-one public folder ([DirMapping]: covers, background images) into private storage
     * the same way: checked, only where missing, compared otherwise.
     */
    fun restoreDir(m: DirMapping, privateNameOf: (String) -> String?): RestoreReport {
        val t = tree() ?: return RestoreReport()
        var rep = RestoreReport()
        for (e in runCatching { t.list(m.publicDir) }.getOrNull().orEmpty().filter { !it.isDir && !StoragePaths.isTemp(it.name) }) {
            val path = joinPath(m.publicDir, e.name)
            val name = privateNameOf(e.name) ?: continue
            val src = m.source(path) ?: continue
            if (engine.record(path)?.deleted == true) { rep += RestoreReport(rejected = listOf(path to "deleted in the app")); continue }
            val target = File(m.privateDir, name)
            val bytes = try { t.read(path, src.maxImportBytes) } catch (x: TooLargeException) { rep += RestoreReport(rejected = listOf(path to "too large")); continue } ?: continue
            src.validate?.invoke(bytes)?.let { rep += RestoreReport(rejected = listOf(path to it)); continue }
            val sha = sha256(bytes)
            if (!target.isFile && publicDeletions()[path] == sha) { rep += RestoreReport(rejected = listOf(path to "deleted in the app")); continue }
            when {
                !target.isFile -> { AtomicFiles.write(target, bytes); engine.markSynced(path, sha, bytes.size.toLong()); rep += RestoreReport(restored = listOf(path)) }
                sha256(target.readBytes()) == sha -> { engine.markSynced(path, sha, bytes.size.toLong()); rep += RestoreReport(identical = listOf(path)) }
                else -> { engine.markConflict(path, ConflictKind.PUBLIC_CHANGED); rep += RestoreReport(conflicts = listOf(path)) }
            }
        }
        return rep
    }

    /**
     * E2-B: a game known from a backup (its ROM may not be in the library): its folder name and facts become known to
     * the path rules, exactly as recovery does for games found in the public folder.
     */
    fun adoptGame(ref: GameRef) {
        if (localOnly.contains(ref.contentId)) return
        folders.adopt(ref.contentId, ref.folder ?: StoragePaths.gameFolder(ref))
        recovered.putIfAbsent(ref.contentId, ref)
    }

    /** Game facts for [contentId] from the library or an adopted / recovered game. */
    fun knownGame(contentId: String): GameRef? = gameMap.publicPathRef(contentId)

    /** Reads a generated public file (layout / settings / library JSON) for recovery: text check, size limit. */
    fun readPublicText(path: String): String? {
        val t = tree() ?: return null
        val b = runCatching { t.read(path, PublicChecks.TEXT_MAX) }.getOrNull() ?: return null
        if (PublicChecks.text(b) != null) return null
        return b.toString(Charsets.UTF_8)
    }

    /** After a generated file was applied from the public folder: mirror it and mark both sides equal. */
    fun adoptPublicText(path: String, bytes: ByteArray) {
        mirror.put(path, bytes)
        engine.markSynced(path, sha256(bytes), bytes.size.toLong())
    }
}
