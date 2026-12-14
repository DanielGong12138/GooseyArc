// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.storage

import xyz.goosegba.arc.core.gamedata.AtomicFiles
import xyz.goosegba.arc.core.gamedata.isNoSpace
import java.io.File
import java.io.IOException
import java.io.InputStream

/** The five states the player sees (UNIFIED_STORAGE §12.4). Writing the private copy is never "SYNCED" by itself. */
enum class SyncState { SYNCED, PENDING, FAILED, NEEDS_GRANT, CONFLICT }

/** Why a path is in [SyncState.CONFLICT]. */
enum class ConflictKind { PUBLIC_CHANGED, PUBLIC_MISSING, PUBLIC_EXISTS }

/**
 * Sync journal entry for one public path. [version] grows by one with every private write (monotonic);
 * [publicSha] is what GooseyArc last wrote (or found identical) in the public folder, so a different public
 * file means the player changed it.
 */
data class SyncRecord(
    val path: String,
    val version: Long,
    val state: SyncState,
    val privateSha: String? = null,
    val publicSha: String? = null,
    val size: Long = 0,
    val syncedAt: Long = 0,
    val error: String? = null,
    val conflict: ConflictKind? = null,
    /**
     * Tombstone: the app deleted the private file on purpose (slot / backup / background deleted by the player) and
     * removed its unchanged public copy. Recovery never brings such a path back from a stale public copy.
     */
    val deleted: Boolean = false,
)

/**
 * Where the private copy of a public path comes from. [open] returns null when the private copy no longer
 * exists. [validate] checks a public file before it may be imported (null = fine, else the problem);
 * [importer] writes it into private storage with the store's own atomic write.
 */
class SyncSource(
    val open: () -> InputStream?,
    val size: () -> Long = { -1 },
    val validate: ((ByteArray) -> String?)? = null,
    val importer: ((ByteArray) -> Unit)? = null,
    val maxImportBytes: Long = 64L * 1024 * 1024,
)

fun interface SyncResolver {
    /** Source for [path], or null when the path is not (any longer) managed. */
    fun source(path: String): SyncSource?
}

data class SyncSummary(val synced: Int, val pending: Int, val failed: Int, val needsGrant: Int, val conflicts: Int) {
    val unsynced get() = pending + failed + needsGrant + conflicts
}

/** The player's choice for a conflict (UNIFIED_STORAGE §12.4). */
enum class Resolution { USE_INTERNAL, IMPORT_PUBLIC, KEEP_BOTH }

/**
 * Ordered sync from the authoritative private copies to the public folder (UNIFIED_STORAGE §12.3):
 *
 * - every private write calls [submit]; the path gets the next version and the journal (private, atomic) records
 *   it as PENDING before anything else happens, so a killed process resumes it on the next start;
 * - one worker handles one path at a time, in order; a task whose version is no longer the newest is dropped,
 *   so an older task can never overwrite a newer save;
 * - a public file that differs from what GooseyArc last wrote (changed, replaced or deleted by the player) is
 *   never overwritten: the path becomes CONFLICT and both versions stay until the player chooses;
 * - failures stay FAILED and are retried; a missing grant is NEEDS_GRANT. Private data is never touched by sync.
 */
class SyncEngine(
    private val journalFile: File,
    private val tree: () -> PublicTree?,
    private val resolver: SyncResolver,
    /** Private folder for the copy that loses its place when a conflict is resolved. */
    private val backupDir: File = File(journalFile.parentFile, "conflict-backups"),
    private val clock: () -> Long = System::currentTimeMillis,
    var faults: TreeFaults = TreeFaults.None,
) {
    private val lock = Object()
    private val records = LinkedHashMap<String, SyncRecord>()
    private val queue = LinkedHashSet<String>()
    @Volatile var onChange: () -> Unit = {}
    private var worker: Thread? = null
    @Volatile private var busy = false

    /**
     * F-1 (D-111): paths that are no longer GooseyArc's to manage — files of local-only content (development demo cards
     * whose data an install from before D-110 had synced). Their records are taken out of the journal into
     * [retiredFile] (audit only) and nothing is ever written, deleted, imported or counted for them again. "No public
     * mapping any more" is not a deletion by the player. Set by the owner of the mappings; false by default.
     */
    @Volatile var retired: (String) -> Boolean = { false }
    private val retiredFile = File(journalFile.parentFile, "sync-journal-local-only.txt")

    init { load() }

    /**
     * Moves every record whose path is [retired] out of management (journal → [retiredFile], with its last state) and
     * drops it from the queue. The public file and the private data are not touched. Returns how many were moved.
     */
    fun retireMatching(): Int {
        val n = synchronized(lock) {
            val gone = records.values.filter { runCatching { retired(it.path) }.getOrDefault(false) }
            if (gone.isEmpty()) return@synchronized 0
            val sb = StringBuilder(if (retiredFile.isFile) retiredFile.readText(Charsets.UTF_8) else "gooseyarc-sync-local-only\t1\n")
            val now = clock()
            for (r in gone) {
                sb.append(listOf(r.path, r.version.toString(), r.state.name, r.privateSha ?: "", r.publicSha ?: "", r.size.toString(),
                    r.syncedAt.toString(), r.error ?: "", r.conflict?.name ?: "", if (r.deleted) "1" else "0", now.toString()).joinToString("\t") { esc(it) }).append('\n')
                records.remove(r.path); queue.remove(r.path)
            }
            AtomicFiles.write(retiredFile, sb.toString().toByteArray(Charsets.UTF_8))
            persist()
            lock.notifyAll()
            gone.size
        }
        if (n > 0) onChange()
        return n
    }

    private fun isRetired(path: String): Boolean = runCatching { retired(path) }.getOrDefault(false)

    // ---- journal -------------------------------------------------------------------------------------------

    private fun load() {
        if (!journalFile.isFile) return
        runCatching {
            journalFile.readLines(Charsets.UTF_8).drop(1).forEach { line ->
                val f = line.split('\t').map(::unesc)
                if (f.size < 9) return@forEach
                val r = SyncRecord(
                    f[0], f[1].toLong(), SyncState.valueOf(f[2]), f[3].ifEmpty { null }, f[4].ifEmpty { null },
                    f[5].toLong(), f[6].toLong(), f[7].ifEmpty { null }, f[8].ifEmpty { null }?.let { ConflictKind.valueOf(it) },
                    f.getOrNull(9) == "1",
                )
                records[r.path] = r
            }
        }
    }

    private fun persist() {
        val sb = StringBuilder("gooseyarc-sync\t1\n")
        for (r in records.values) {
            sb.append(listOf(r.path, r.version.toString(), r.state.name, r.privateSha ?: "", r.publicSha ?: "", r.size.toString(),
                r.syncedAt.toString(), r.error ?: "", r.conflict?.name ?: "", if (r.deleted) "1" else "0").joinToString("\t") { esc(it) }).append('\n')
        }
        AtomicFiles.write(journalFile, sb.toString().toByteArray(Charsets.UTF_8))
    }

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")
    private fun unesc(s: String): String {
        val b = StringBuilder(); var i = 0
        while (i < s.length) {
            if (s[i] == '\\' && i + 1 < s.length) { b.append(when (s[i + 1]) { 't' -> '\t'; 'n' -> '\n'; else -> s[i + 1] }); i += 2 } else { b.append(s[i]); i++ }
        }
        return b.toString()
    }

    private fun put(r: SyncRecord) { records[r.path] = r; persist() }

    // ---- public API ----------------------------------------------------------------------------------------

    fun record(path: String): SyncRecord? = synchronized(lock) { records[path] }
    fun records(): List<SyncRecord> = synchronized(lock) { records.values.toList() }

    fun summary(): SyncSummary = synchronized(lock) {
        val c = records.values.filter { !it.deleted && !isRetired(it.path) }.groupingBy { it.state }.eachCount()
        SyncSummary(c[SyncState.SYNCED] ?: 0, c[SyncState.PENDING] ?: 0, c[SyncState.FAILED] ?: 0, c[SyncState.NEEDS_GRANT] ?: 0, c[SyncState.CONFLICT] ?: 0)
    }

    /**
     * A private copy changed (or was deleted): gives [path] its next version and queues it. A path in conflict
     * keeps the conflict (the newer private version is what "use internal" will write). Returns the version.
     */
    fun submit(path: String): Long {
        if (isRetired(path)) { retireMatching(); return 0 }
        // the public copy was already gone (PUBLIC_MISSING) and now the private copy is deleted too: nothing is left
        // to decide, so the path is processed as a deletion (which settles it, or finds a file the player put back)
        val old0 = record(path)
        if (old0?.state == SyncState.CONFLICT && old0.conflict == ConflictKind.PUBLIC_EXISTS && privateGone(path)) {
            settleOrphanConflicts()
            return synchronized(lock) { records[path]?.version } ?: (old0.version + 1)
        }
        val bothGone = old0?.let { it.state == SyncState.CONFLICT && it.conflict == ConflictKind.PUBLIC_MISSING } == true && privateGone(path)
        val v = synchronized(lock) {
            val old = records[path]
            val v = (old?.version ?: 0) + 1
            val st = if (old?.state == SyncState.CONFLICT && !(bothGone && old.conflict == ConflictKind.PUBLIC_MISSING)) SyncState.CONFLICT else SyncState.PENDING
            put((old ?: SyncRecord(path, 0, st)).copy(version = v, state = st, error = null, deleted = false))
            if (st == SyncState.PENDING) { queue.add(path); lock.notifyAll() }
            v
        }
        onChange()
        return v
    }

    /**
     * Before accepting a different folder, discard the old folder's evidence of ownership.
     * Even identical bytes at the new location are not proof that we may delete or replace them.
     * No tree access here. The new grant will retry against the new folder.
     */
    fun prepareDifferentRoot() = synchronized(lock) {
        val old = records.toMap()
        records.entries.removeAll { it.value.deleted }
        records.replaceAll { _, r ->
            r.copy(version = r.version + 1, publicSha = null, syncedAt = 0,
                state = SyncState.NEEDS_GRANT, conflict = null, error = null)
        }
        try {
            persist()
        } catch (e: IOException) {
            records.clear()
            records.putAll(old)
            throw e
        }
    }

    /** Queues everything not yet synced (start of the app, a new grant, "立即同步"): PENDING, FAILED, NEEDS_GRANT. */
    fun retryAll(): Int {
        retireMatching()
        settleOrphanConflicts()
        val n = synchronized(lock) {
            val again = records.values.filter { it.state == SyncState.PENDING || it.state == SyncState.FAILED || it.state == SyncState.NEEDS_GRANT }
            again.forEach { records[it.path] = it.copy(state = SyncState.PENDING, error = null); queue.add(it.path) }
            if (again.isNotEmpty()) persist()
            lock.notifyAll()
            again.size
        }
        onChange()
        return n
    }

    /**
     * The player chose and allowed a folder again (e.g. after the whole folder was deleted or moved): files that are no
     * longer in it are written afresh. Conflicts (a file the player removed on purpose earlier) and deletions made in the
     * app stay as they are; nothing that exists is overwritten. Returns how many paths were queued.
     */
    fun rebuildMissingAfterNewGrant(): Int {
        retireMatching()
        val t = tree() ?: return 0
        val n = synchronized(lock) {
            val again = records.values.filter { !it.deleted && it.state != SyncState.CONFLICT && it.publicSha != null && runCatching {
                !t.exists(it.path) && !t.exists(it.path + StoragePaths.BAK) && !t.exists(it.path + StoragePaths.PART)
            }.getOrDefault(false) }
            again.forEach { records[it.path] = it.copy(publicSha = null, state = SyncState.PENDING, error = null); queue.add(it.path) }
            if (again.isNotEmpty()) persist()
            lock.notifyAll()
            again.size
        }
        onChange()
        return n
    }

    /** Starts the background worker (once). */
    fun start() = synchronized(lock) {
        if (worker != null) return@synchronized
        worker = Thread({
            while (true) {
                val path = synchronized(lock) {
                    while (queue.isEmpty()) { busy = false; lock.notifyAll(); lock.wait() }
                    busy = true
                    queue.first().also { queue.remove(it) }
                }
                runCatching { process(path) }
            }
        }, "GaStorageSync").apply { isDaemon = true; start() }
    }

    /** Waits until the queue is empty and the worker idle (exit of a game, closing the app, tests). */
    fun awaitIdle(timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        synchronized(lock) {
            while (queue.isNotEmpty() || busy) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) return false
                lock.wait(left)
            }
        }
        return true
    }

    /** Runs the queue on the calling thread (no worker; JVM tests). */
    fun drain(): Int {
        var n = 0
        while (true) {
            val path = synchronized(lock) { queue.firstOrNull()?.also { queue.remove(it) } } ?: return n
            process(path); n++
        }
    }

    // ---- one task --------------------------------------------------------------------------------------------

    private fun update(path: String, version: Long, f: (SyncRecord) -> SyncRecord?): Boolean {
        val r = synchronized(lock) {
            val cur = records[path] ?: return false
            if (cur.version != version) return false // a newer write arrived: this task is stale
            val n = f(cur)
            if (n == null) records.remove(path) else records[path] = n
            persist(); true
        }
        onChange()
        return r
    }

    private fun process(path: String) {
        val rec = synchronized(lock) { records[path] } ?: return
        if (rec.state != SyncState.PENDING) return
        if (isRetired(path)) { retireMatching(); return }
        val version = rec.version
        val t = tree()
        if (t == null || !t.available()) { update(path, version) { it.copy(state = SyncState.NEEDS_GRANT) }; return }
        val src = resolver.source(path)
        // looking the game up may itself mark it local-only (a demo row of an install from before D-110): no source then
        // means "not ours any more", never "deleted by the player"
        if (src == null && isRetired(path)) { retireMatching(); return }
        try {
            val open = src?.open
            val stream = open?.invoke()
            if (stream == null) { stream?.close(); deletePublic(t, rec); return }
            stream.close()
            val current = SafeWrite.hashOf(t, path)
            if (current != null) {
                val mine = hashPrivate(src)
                if (mine != null && current.sha == mine.sha) {
                    update(path, version) { it.copy(state = SyncState.SYNCED, privateSha = mine.sha, publicSha = mine.sha, size = mine.size, syncedAt = clock(), conflict = null) }
                    return
                }
                val kind = if (rec.publicSha == null) ConflictKind.PUBLIC_EXISTS else if (current.sha != rec.publicSha) ConflictKind.PUBLIC_CHANGED else null
                if (kind != null) { update(path, version) { it.copy(state = SyncState.CONFLICT, conflict = kind) }; return }
            } else if (rec.publicSha != null) {
                update(path, version) { it.copy(state = SyncState.CONFLICT, conflict = ConflictKind.PUBLIC_MISSING) }
                return
            }
            if (synchronized(lock) { records[path]?.version } != version) return
            // expect: the public file must still be what was compared above (the player may change it meanwhile)
            val checked = current?.sha
            val w = SafeWrite.writeStream(t, path, src.size(), { open() ?: throw IOException("private copy vanished") }, faults, expect = { it?.sha == checked })
            wrote(path, version, w.sha, w.size)
        } catch (e: TreeCrash) {
            throw e
        } catch (e: PublicChangedException) {
            update(path, version) { it.copy(state = SyncState.CONFLICT, conflict = ConflictKind.PUBLIC_CHANGED) }
        } catch (e: TreeUnavailableException) {
            update(path, version) { it.copy(state = SyncState.NEEDS_GRANT, error = e.message) }
        } catch (e: SecurityException) {
            update(path, version) { it.copy(state = SyncState.NEEDS_GRANT, error = e.message) }
        } catch (e: Exception) {
            update(path, version) { it.copy(state = SyncState.FAILED, error = if (isNoSpace(e)) "no space" else (e.message ?: e.javaClass.simpleName)) }
        }
    }

    /**
     * Records what this task put into the public folder. When a newer private write arrived meanwhile, the path
     * stays PENDING for that newer task, but the public checksum is still updated: otherwise the next task would
     * take GooseyArc's own write for a change by the player.
     */
    private fun wrote(path: String, version: Long, sha: String?, size: Long) {
        synchronized(lock) {
            val cur = records[path] ?: return
            records[path] = if (cur.version == version) {
                if (sha == null) cur.copy(state = SyncState.SYNCED, privateSha = null, publicSha = null, size = 0, syncedAt = clock(), error = null, conflict = null, deleted = true)
                else cur.copy(state = SyncState.SYNCED, privateSha = sha, publicSha = sha, size = size, syncedAt = clock(), error = null, conflict = null, deleted = false)
            } else cur.copy(publicSha = sha)
            persist()
        }
        onChange()
    }

    private fun hashPrivate(src: SyncSource): SafeWrite.Written? {
        val s = src.open() ?: return null
        val md = java.security.MessageDigest.getInstance("SHA-256")
        var total = 0L
        s.use { input -> val buf = ByteArray(256 * 1024); while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n); total += n } }
        return SafeWrite.Written(SafeWrite.hex(md.digest()), total)
    }

    /** The private copy is gone: the public copy goes too, but only if it is still exactly what GooseyArc wrote. */
    private fun deletePublic(t: PublicTree, rec: SyncRecord) {
        if (isRetired(rec.path)) { retireMatching(); return }
        val current = SafeWrite.hashOf(t, rec.path)
        when {
            current == null -> update(rec.path, rec.version) { null }
            rec.publicSha != null && current.sha == rec.publicSha -> {
                // only a confirmed deletion counts; a provider that refused leaves the path FAILED for a retry
                if (!t.delete(rec.path) && t.exists(rec.path)) throw java.io.IOException("public copy could not be deleted: ${rec.path}")
                wrote(rec.path, rec.version, null, 0)
            }
            else -> update(rec.path, rec.version) { it.copy(state = SyncState.CONFLICT, conflict = if (rec.publicSha == null) ConflictKind.PUBLIC_EXISTS else ConflictKind.PUBLIC_CHANGED) }
        }
    }

    // ---- conflicts -------------------------------------------------------------------------------------------

    private fun privateGone(path: String): Boolean =
        runCatching { resolver.source(path)?.open?.invoke()?.also { it.close() } == null }.getOrDefault(false)

    /**
     * Settles conflicts that no longer have anything to decide because the private copy is gone (deleted in the app,
     * the game removed): PUBLIC_MISSING (nothing on either side) and PUBLIC_EXISTS (the public file was never
     * GooseyArc's) are dropped, and so is PUBLIC_CHANGED of a path that belongs to no known game any more. The public
     * file is never touched here. A PUBLIC_CHANGED conflict of a known game stays: the player can still import that file.
     * Returns the number of records dropped.
     */
    fun settleOrphanConflicts(): Int {
        retireMatching()
        val candidates = synchronized(lock) { records.values.filter { it.state == SyncState.CONFLICT && !isRetired(it.path) }.toList() }
        val drop = candidates.filter { r ->
            privateGone(r.path) && (r.conflict == ConflictKind.PUBLIC_MISSING || r.conflict == ConflictKind.PUBLIC_EXISTS || resolver.source(r.path) == null)
        }
        if (drop.isEmpty()) return 0
        synchronized(lock) {
            for (r in drop) if (records[r.path]?.let { it.state == SyncState.CONFLICT && it.version == r.version } == true) records.remove(r.path)
            persist()
        }
        onChange()
        return drop.size
    }

    data class ConflictInfo(val path: String, val kind: ConflictKind?, val internalSize: Long?, val publicSize: Long?, val publicModified: Long?)

    fun conflicts(): List<ConflictInfo> {
        val t = tree()
        return records().filter { it.state == SyncState.CONFLICT && !isRetired(it.path) }.map { r ->
            val src = resolver.source(r.path)
            val internal = src?.let { s -> s.size().takeIf { it >= 0 } ?: hashPrivate(s)?.size }
            val e = runCatching { t?.list(parentOf(r.path))?.firstOrNull { it.name == nameOf(r.path) } }.getOrNull()
            ConflictInfo(r.path, r.conflict, internal, e?.size, e?.lastModified)
        }
    }

    /**
     * Applies the player's choice. Every choice keeps a copy of the side that loses its place:
     * USE_INTERNAL copies the public file into the private conflict backups, then writes the internal copy;
     * IMPORT_PUBLIC checks the public file, copies the private one into the conflict backups, then
     * [SyncSource.importer] replaces it; KEEP_BOTH renames the public file to `<name>.public-<time>` in its folder
     * and writes the internal copy under the real name. Returns null on success, else the problem.
     */
    fun resolve(path: String, choice: Resolution, stamp: String): String? {
        if (isRetired(path)) return "local only"
        val t = tree() ?: return "needs grant"
        val src = resolver.source(path) ?: return "unknown file"
        val rec = record(path) ?: return "unknown file"
        return try {
            when (choice) {
                Resolution.USE_INTERNAL, Resolution.KEEP_BOTH -> {
                    if (t.exists(path)) {
                        if (choice == Resolution.KEEP_BOTH) t.rename(path, "${nameOf(path)}.public-$stamp")
                        else t.openRead(path)?.use { keep(stamp, "public", path, it) }
                    }
                    if (src.open()?.also { it.close() } == null) { update(path, rec.version) { null }; return null }
                    val w = SafeWrite.writeStream(t, path, src.size(), { src.open() ?: throw IOException("private copy vanished") }, faults)
                    update(path, rec.version) { it.copy(state = SyncState.SYNCED, privateSha = w.sha, publicSha = w.sha, size = w.size, syncedAt = clock(), conflict = null, error = null) }
                    null
                }
                Resolution.IMPORT_PUBLIC -> {
                    val bytes = t.read(path, src.maxImportBytes) ?: return "public file missing"
                    src.validate?.invoke(bytes)?.let { return it }
                    val imp = src.importer ?: return "cannot import this file"
                    src.open()?.use { keep(stamp, "internal", path, it) }
                    imp(bytes)
                    val sha = xyz.goosegba.arc.core.gamedata.sha256(bytes)
                    synchronized(lock) { records[path]?.let { put(it.copy(state = SyncState.SYNCED, privateSha = sha, publicSha = sha, size = bytes.size.toLong(), syncedAt = clock(), conflict = null, error = null)) } }
                    onChange()
                    null
                }
            }
        } catch (e: TooLargeException) {
            "too large"
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
    }

    private fun keep(stamp: String, side: String, path: String, input: InputStream) {
        val f = File(backupDir, "$stamp/$side/$path")
        f.parentFile.mkdirs()
        AtomicFiles.write(f, input.readBytes())
    }

    /** Marks [path] as synced with [sha] without writing (recovery found identical files on both sides). */
    fun markSynced(path: String, sha: String, size: Long) {
        synchronized(lock) {
            val old = records[path]
            put(SyncRecord(path, old?.version ?: 0, SyncState.SYNCED, sha, sha, size, clock()))
        }
        onChange()
    }

    /** Records an unresolved difference found by migration / recovery (both copies stay). */
    fun markConflict(path: String, kind: ConflictKind) {
        synchronized(lock) {
            val old = records[path]
            put((old ?: SyncRecord(path, 0, SyncState.CONFLICT)).copy(state = SyncState.CONFLICT, conflict = kind))
        }
        onChange()
    }
}
