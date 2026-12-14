// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.backup

import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes one `.gabackup` (X-SAVE-01) as a stream: every file is hashed while it is written, the manifest comes last.
 * The writer never holds a large file in memory: [addStream] copies in 256 KB blocks. Save data that may be replaced
 * while the backup runs is added with [addStable], which reads the committed file, then checks that its version stamp
 * (length + modification time) did not change during the read, and reads again if it did.
 *
 * A writer that is not [finish]ed leaves a ZIP without a manifest (and usually without a central directory): the
 * reader refuses it, so an interrupted backup can never be taken for a valid one.
 */
class BackupWriter(out: OutputStream, private val app: AppInfo, private val now: Long, private val faults: (String) -> Unit = {}) : AutoCloseable {
    private val zip = ZipOutputStream(BufferedOutputStream(out, 256 * 1024))
    private val files = ArrayList<ManifestFile>()
    private val names = HashSet<String>()
    private val notes = ArrayList<String>()
    var bytesWritten = 0L
        private set

    init { zip.setLevel(6) }

    private fun entry(path: String, category: Category) {
        require(BackupFormat.classify(path) == category) { "path $path is not a $category file" }
        require(names.add(path)) { "duplicate path $path" }
        zip.putNextEntry(ZipEntry(BackupFormat.DATA + path).apply { time = now })
    }

    /** Adds bytes already read and checked (small generated files, committed saves). */
    fun addBytes(path: String, category: Category, contentId: String?, bytes: ByteArray, extra: Map<String, String> = emptyMap()) {
        faults(path)
        entry(path, category)
        zip.write(bytes)
        zip.closeEntry()
        bytesWritten += bytes.size
        files += ManifestFile(path, category, bytes.size.toLong(), xyz.goosegba.arc.core.gamedata.sha256(bytes), contentId, extra)
    }

    /**
     * Adds a committed file whose writer may replace it at any moment (SAV, save states, SAV backups). Retries while the
     * version stamp changes during the read; gives up after [tries] and reports the file as skipped. Returns false then.
     */
    fun addStable(path: String, category: Category, contentId: String?, file: File, read: (File) -> ByteArray? = { f -> if (f.isFile) f.readBytes() else null }, tries: Int = 4, extra: (ByteArray) -> Map<String, String> = { emptyMap() }): Boolean {
        repeat(tries) {
            val before = stamp(file) ?: return false
            // a file being replaced at this moment may not open (another process holds it on some systems): retry
            val bytes = try { read(file) } catch (e: IOException) { if (file.exists()) { Thread.sleep(50); return@repeat } else return false } ?: return false
            if (stamp(file) == before && bytes.size.toLong() == before.first) {
                addBytes(path, category, contentId, bytes, extra(bytes))
                return true
            }
            Thread.sleep(50)
        }
        notes += "skipped (kept changing while being read): $path"
        return false
    }

    private fun stamp(f: File): Pair<Long, Long>? = if (f.isFile) f.length() to f.lastModified() else null

    /** Streams a large file (screenshot, background image) without loading it; [size] is checked when known. */
    fun addStream(path: String, category: Category, contentId: String?, size: Long, open: () -> InputStream?): Boolean {
        val input = open() ?: return false
        faults(path)
        entry(path, category)
        val md = MessageDigest.getInstance("SHA-256")
        var total = 0L
        input.use { s ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = s.read(buf); if (n < 0) break
                md.update(buf, 0, n); zip.write(buf, 0, n); total += n
                if (total > BackupFormat.maxBytes(category)) throw IOException("$path is larger than a $category file may be")
            }
        }
        zip.closeEntry()
        if (size >= 0 && total != size) throw IOException("$path changed while it was being backed up")
        bytesWritten += total
        files += ManifestFile(path, category, total, md.digest().joinToString("") { "%02x".format(it) }, contentId)
        return true
    }

    fun note(text: String) { notes += text }

    /** True when a file below [prefix] was added already. */
    fun hasAny(prefix: String) = names.any { it.startsWith(prefix) }

    /** Writes the manifest and closes the archive. */
    fun finish(categories: Set<Category>, games: List<GameEntry>): Manifest {
        val m = Manifest(BackupFormat.VERSION, now, app, categories, games.filter { g -> files.any { it.contentId == g.contentId } }, files.toList(), notes.toList())
        faults(BackupFormat.MANIFEST)
        zip.putNextEntry(ZipEntry(BackupFormat.MANIFEST).apply { time = now })
        zip.write(m.toJson().toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        zip.finish()
        zip.flush()
        return m
    }

    override fun close() { runCatching { zip.close() } }
}
