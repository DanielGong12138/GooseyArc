// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.storage

import xyz.goosegba.arc.core.gamedata.NoSpaceException
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** Test hook: fails a public write at a chosen step ("crash" = stop without clean-up). */
fun interface TreeFaults {
    fun before(step: String, path: String)

    companion object {
        val None = TreeFaults { _, _ -> }
        const val WRITE = "write"
        /** After every block copied into the `.part` file. */
        const val STREAM = "stream"
        const val VERIFY = "verify"
        const val SWAP = "swap"
        const val COMMIT = "commit"
        /** After the commit, before the final file is read back and checked. */
        const val FINAL = "final"
    }
}

/** Thrown by [TreeFaults] to stop a write half-way, exactly like a killed process. */
class TreeCrash(step: String) : RuntimeException("simulated crash before $step")

/** The provider cannot rename documents (SafeWrite then replaces by verified copies). */
class RenameUnsupportedException(message: String) : IOException(message)

/** The public file changed between the caller's check and the replacement (player / another app): not replaced. */
class PublicChangedException(path: String) : IOException("public file changed during sync: $path")

/**
 * Crash-safe replacement of one public file (UNIFIED_STORAGE §4 "写入"). Nothing about SAF is assumed to be atomic:
 *
 * 1. write `<name>.part` (streamed, hashed while written) and read it back: length and SHA-256 must match;
 * 2. [expect] (optional) re-checks right before the old file is touched that it is still the file the caller
 *    compared against — a player edit in between stops the write with [PublicChangedException];
 * 3. the old file is moved aside to `<name>.bak` (a provider that cannot rename gets a verified copy instead);
 * 4. `.part` becomes the real name (rename, or a verified copy), and the real file is read back and checked again;
 * 5. only then `.bak` is removed. Any failure in 3–4 puts the old copy back.
 *
 * A crash leaves the old file, or `.bak` (+ maybe `.part`), never an unverified file without its `.bak`; [recover]
 * puts things back on the next start. `.part` files are never shown as finished media. Paths are resolved again for
 * every call, so a document URI that changed through a rename is never reused.
 */
object SafeWrite {
    // A folder refresh runs on the event thread while the sync worker can still be
    // committing a file. A live .part or .bak is not an interrupted transaction.
    private val active = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Free space kept besides the file itself (F-SAV-07 low-space rule). */
    const val SPACE_MARGIN = 1L * 1024 * 1024

    data class Written(val sha: String, val size: Long)

    fun write(tree: PublicTree, path: String, bytes: ByteArray, faults: TreeFaults = TreeFaults.None, expect: ((Written?) -> Boolean)? = null): Written =
        writeStream(tree, path, bytes.size.toLong(), { bytes.inputStream() }, faults, expect)

    /**
     * Streams [open] into [path] (big files such as ROMs never sit in memory). [size] is the expected length
     * (checked against what was read), or -1 when unknown. Returns the SHA-256 and length of what was written.
     */
    fun writeStream(
        tree: PublicTree, path: String, size: Long, open: () -> InputStream,
        faults: TreeFaults = TreeFaults.None, expect: ((Written?) -> Boolean)? = null,
    ): Written {
        if (!active.add(path)) throw IOException("public write already in progress: $path")
        try {
            return replace(tree, path, size, open, faults, expect)
        } finally {
            active.remove(path)
        }
    }

    private fun replace(
        tree: PublicTree, path: String, size: Long, open: () -> InputStream,
        faults: TreeFaults, expect: ((Written?) -> Boolean)?,
    ): Written {
        val name = nameOf(path)
        val part = path + StoragePaths.PART
        val bak = path + StoragePaths.BAK
        if (size >= 0) tree.freeBytes()?.let { if (it < size + SPACE_MARGIN) throw NoSpaceException("public folder: $it bytes free") }
        try {
            faults.before(TreeFaults.WRITE, path)
            if (tree.exists(part)) tree.delete(part)
            val md = MessageDigest.getInstance("SHA-256")
            var total = 0L
            open().use { input ->
                tree.openWrite(part).use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        md.update(buf, 0, n); out.write(buf, 0, n); total += n
                        faults.before(TreeFaults.STREAM, path)
                    }
                }
            }
            if (size >= 0 && total != size) throw IOException("source changed while copying: $path")
            val sha = hex(md.digest())
            faults.before(TreeFaults.VERIFY, path)
            val back = hashOf(tree, part) ?: throw IOException("written file vanished: $part")
            if (back.size != total || back.sha != sha) throw IOException("verification failed: $path")
            faults.before(TreeFaults.SWAP, path)
            if (expect != null && !expect(hashOf(tree, path))) throw PublicChangedException(path)
            val had = tree.exists(path)
            var renameWorks = true
            if (had) {
                if (tree.exists(bak)) tree.delete(bak)
                try {
                    tree.rename(path, nameOf(bak))
                } catch (e: RenameUnsupportedException) {
                    renameWorks = false
                    copy(tree, path, bak) // the old file stays in place; a verified copy of it is the fall-back
                }
            }
            try {
                faults.before(TreeFaults.COMMIT, path)
                if (renameWorks) {
                    try {
                        tree.rename(part, name)
                    } catch (e: RenameUnsupportedException) {
                        renameWorks = false
                        copy(tree, part, path)
                    }
                } else {
                    copy(tree, part, path)
                }
                faults.before(TreeFaults.FINAL, path)
                val fin = hashOf(tree, path)
                if (fin == null || fin.sha != sha || fin.size != total) throw IOException("final file differs after commit: $path")
            } catch (e: TreeCrash) {
                throw e
            } catch (e: Throwable) {
                if (had) runCatching { restoreBak(tree, path, bak) }
                throw e
            }
            if (!renameWorks) runCatching { tree.delete(part) }
            if (had) tree.delete(bak)
            return Written(sha, total)
        } catch (e: TreeCrash) {
            throw e
        } catch (e: Throwable) {
            runCatching { tree.delete(part) }
            throw e
        }
    }

    /** Copies [from] to [to] inside the tree and checks the copy. */
    private fun copy(tree: PublicTree, from: String, to: String) {
        val src = hashOf(tree, from) ?: throw IOException("missing: $from")
        (tree.openRead(from) ?: throw IOException("missing: $from")).use { input -> tree.openWrite(to).use { input.copyTo(it, 256 * 1024) } }
        val c = hashOf(tree, to)
        if (c == null || c.sha != src.sha) throw IOException("copy verification failed: $to")
    }

    /** Puts the kept old copy back under the real name (rename when possible, else a checked copy). */
    private fun restoreBak(tree: PublicTree, path: String, bak: String) {
        if (!tree.exists(bak)) return
        try {
            if (tree.exists(path)) tree.delete(path)
            tree.rename(bak, nameOf(path))
        } catch (e: RenameUnsupportedException) {
            copy(tree, bak, path)
            tree.delete(bak)
        }
    }

    /** SHA-256 and length of a public file, streamed; null when it does not exist. */
    fun hashOf(tree: PublicTree, path: String): Written? {
        val s = tree.openRead(path) ?: return null
        val md = MessageDigest.getInstance("SHA-256")
        var total = 0L
        s.use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n); total += n }
        }
        return Written(hex(md.digest()), total)
    }

    fun hex(d: ByteArray) = d.joinToString("") { "%02x".format(it) }

    /**
     * Repairs what an interrupted [writeStream] left in [dir] (recursively), on the next start:
     * - `.bak` without a file under the real name → the old copy goes back;
     * - file + `.part` + `.bak` → a copy-based commit was cut off and the file may be partial → the old copy goes back;
     * - file + `.bak`, no `.part` → the new file was committed and verified → `.bak` is removed;
     * - leftover `.part` files are removed. Returns the number of repairs.
     */
    fun recover(tree: PublicTree, dir: String = ""): Int {
        val entries = tree.list(dir) ?: return 0
        var n = 0
        val targets = mutableSetOf<String>()
        for (e in entries) {
            if (e.isDir) n += recover(tree, joinPath(dir, e.name))
            else if (StoragePaths.isTemp(e.name)) {
                val name = e.name.substringBeforeLast('.')
                if (name.isNotEmpty() && name != "." && name != "..") targets.add(joinPath(dir, name))
            }
        }
        for (path in targets) {
            if (!active.add(path)) continue
            try {
                // The listing can predate the end of a write. Recheck under the path reservation.
                val bak = path + StoragePaths.BAK
                val part = path + StoragePaths.PART
                val hasPart = tree.exists(part)
                if (tree.exists(bak)) {
                    if (hasPart || !tree.exists(path)) restoreBak(tree, path, bak) else tree.delete(bak)
                    n++
                }
                if (hasPart) { tree.delete(part); n++ }
            } finally {
                active.remove(path)
            }
        }
        return n
    }
}
