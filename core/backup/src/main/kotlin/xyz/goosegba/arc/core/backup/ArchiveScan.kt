// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.backup

import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/**
 * What one kind of archive accepts (the full backup `.gabackup`, the media backup `.gamedia`). The safety checks are the
 * same for every kind (P6 §7.3: the media backup's restore reuses the backup's rules); only these differ.
 */
internal class ArchiveRules(
    /** Largest file at a data path (relative to `data/`), or null when such a file may not be in this kind of archive. */
    val maxFor: (String) -> Long?,
    /** Whether a data path's content is checked for executables. */
    val scanned: (String) -> Boolean,
)

internal sealed interface ArchiveScan {
    class Ok(val manifestText: String?, val entries: Int, val blobs: LinkedHashMap<String, File>, val names: Set<String>, val shas: Map<String, Pair<Long, String>>) : ArchiveScan
    class Bad(val problem: BackupProblem, val detail: String) : ArchiveScan
}

/**
 * One pass over a ZIP with the backup safety rules (X-SAVE-02; formerly inside [BackupReader.stage], unchanged): refused
 * are absolute paths, `..`, drive letters, back-slashes, control characters, duplicate entries, top-level names other than
 * `data/…` and the manifest, paths the [ArchiveRules] do not accept, files over their size, too many entries, too much
 * data in total, suspicious compression ratios, executable content, damaged data, and a full disk while staging.
 * [keep] = entries are written to numbered blobs in [stagingDir] (entry names never become file names); otherwise only
 * hashed. The manifest is returned as text; checking it against the entries is the caller's part.
 */
internal object ArchiveScanner {
    private object NullOut : java.io.OutputStream() {
        override fun write(b: Int) {}
        override fun write(b: ByteArray, off: Int, len: Int) {}
        override fun close() {}
    }

    private class Counting(input: InputStream) : FilterInputStream(input) {
        var count = 0L
        override fun read(): Int { val r = super.read(); if (r >= 0) count++; return r }
        override fun read(b: ByteArray, off: Int, len: Int): Int { val n = super.read(b, off, len); if (n > 0) count += n; return n }
        override fun skip(n: Long): Long { val s = super.skip(n); count += s; return s }
    }

    fun scan(input: InputStream, stagingDir: File, freeBytes: () -> Long?, limits: ReadLimits, keep: Boolean, rules: ArchiveRules): ArchiveScan {
        stagingDir.deleteRecursively()
        val blobsDir = File(stagingDir, "blobs").apply { if (keep) mkdirs() }
        val blobs = LinkedHashMap<String, File>()
        val shas = HashMap<String, Pair<Long, String>>()
        val names = HashSet<String>() // paths seen when nothing is kept
        var manifestText: String? = null
        var total = 0L
        var n = 0
        fun bad(p: BackupProblem, d: String): ArchiveScan { stagingDir.deleteRecursively(); return ArchiveScan.Bad(p, d) }
        try {
            val counting = Counting(input.buffered(256 * 1024))
            val zip = ZipInputStream(counting)
            val buf = ByteArray(256 * 1024)
            while (true) {
                val e = zip.nextEntry ?: break
                val name = e.name
                if (++n > limits.maxEntries) return bad(BackupProblem.TOO_MANY_FILES, "more than ${limits.maxEntries} entries")
                if (e.isDirectory) {
                    if (!PathRules.safe(name.trimEnd('/'))) return bad(BackupProblem.UNSAFE_PATH, name)
                    continue
                }
                val isManifest = name == BackupFormat.MANIFEST
                val path = if (isManifest) name else {
                    if (!name.startsWith(BackupFormat.DATA)) return bad(if (PathRules.safe(name)) BackupProblem.NOT_ALLOWED_FILE else BackupProblem.UNSAFE_PATH, name)
                    name.removePrefix(BackupFormat.DATA)
                }
                if (!isManifest && !PathRules.safe(path)) return bad(BackupProblem.UNSAFE_PATH, name)
                if (path in blobs || path in names || (isManifest && manifestText != null)) return bad(BackupProblem.DUPLICATE_ENTRY, name)
                val max = if (isManifest) limits.maxManifestBytes else (rules.maxFor(path) ?: return bad(BackupProblem.NOT_ALLOWED_FILE, name))
                val md = MessageDigest.getInstance("SHA-256")
                val blob = File(blobsDir, n.toString())
                var size = 0L
                var head: ByteArray? = null
                var nextSpaceCheck = 0L // at the start of every entry, then every 4 MB
                val mem = if (isManifest) java.io.ByteArrayOutputStream() else null
                (mem ?: if (keep) blob.outputStream() else NullOut).use { out ->
                    while (true) {
                        val r = zip.read(buf); if (r < 0) break
                        if (head == null) head = buf.copyOf(minOf(r, 16))
                        size += r; total += r
                        if (size > max) return bad(BackupProblem.TOO_LARGE, "$name is larger than $max bytes")
                        if (total > limits.maxTotalBytes) return bad(BackupProblem.TOO_LARGE, "more than ${limits.maxTotalBytes} bytes in total")
                        val raw = maxOf(1L, counting.count)
                        if (total > limits.ratioFloorBytes && total / raw > limits.maxRatio) return bad(BackupProblem.SUSPICIOUS_COMPRESSION, "archive expands ${total / raw}x (at $name)")
                        if (size >= nextSpaceCheck) {
                            freeBytes()?.let { if (it < limits.spaceMargin) return bad(BackupProblem.NO_SPACE, "$it bytes free") }
                            nextSpaceCheck = size + 4L * 1024 * 1024
                        }
                        md.update(buf, 0, r); out.write(buf, 0, r)
                    }
                }
                if (!isManifest && rules.scanned(path) && head != null && BackupReader.executable(head!!)) return bad(BackupProblem.NOT_ALLOWED_FILE, "$name is executable content")
                if (isManifest) manifestText = mem!!.toByteArray().toString(Charsets.UTF_8)
                else { if (keep) blobs[path] = blob else names += path; shas[path] = size to md.digest().joinToString("") { "%02x".format(it) } }
            }
        } catch (e: ZipException) {
            // Android 14+ (ZipPathValidator) refuses entry names with ".." or a leading "/" while reading: that is a
            // path-traversal attempt, not damage
            if (e.message?.contains("Invalid zip entry path", ignoreCase = true) == true) return bad(BackupProblem.UNSAFE_PATH, e.message ?: "")
            return bad(BackupProblem.CORRUPT, e.message ?: "damaged archive")
        } catch (e: java.io.EOFException) {
            return bad(BackupProblem.CORRUPT, "archive cut short")
        } catch (e: IOException) {
            return bad(if (xyz.goosegba.arc.core.gamedata.isNoSpace(e)) BackupProblem.NO_SPACE else BackupProblem.IO, e.message ?: e.javaClass.simpleName)
        } catch (e: IllegalArgumentException) {
            return bad(BackupProblem.CORRUPT, e.message ?: "damaged archive") // e.g. malformed entry names
        }
        return ArchiveScan.Ok(manifestText, n, blobs, names, shas)
    }
}
