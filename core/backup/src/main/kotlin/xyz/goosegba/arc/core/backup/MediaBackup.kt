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

/** What a media backup holds (P6 §7.3): screenshots, recordings, or both. */
enum class MediaKind { SCREENSHOTS, RECORDINGS }

/**
 * The media backup `.gamedia`, format version 1 (docs/expansion/MEDIA_BACKUP_FORMAT.md). Separate from the full
 * personal-data backup `.gabackup`, whose format is unchanged and still never holds recordings:
 *
 *     data/Screenshots/<platform>/<name>_<id>/<file>.png     the screenshot at its public path
 *     data/Recordings/<platform>/<name>_<id>/<file>.mp4      the recording at its public path
 *     manifest.json                                          written LAST: format, version, app, time, kinds, every
 *                                                            file with size, SHA-256 and what is known about it
 *
 * The same container rules and read checks as the full backup ([ArchiveScanner]): anything else is refused.
 */
object MediaFormat {
    const val FORMAT = "gooseyarc-media"
    const val VERSION = 1
    const val EXTENSION = "gamedia"
    const val SCREENSHOT_MAX = 40L * 1024 * 1024
    const val RECORDING_MAX = 8L * 1024 * 1024 * 1024
    /** A media backup may be large: up to 256 GB in total (still checked against free space while restoring). */
    val LIMITS = ReadLimits(maxEntries = 100_000, maxTotalBytes = 256L * 1024 * 1024 * 1024)

    fun classify(path: String): MediaKind? {
        if (!PathRules.safe(path)) return null
        val seg = path.split('/')
        if (seg.size != 4) return null
        val ext = seg[3].substringAfterLast('.', "").lowercase()
        return when {
            seg[0] == "Screenshots" && BackupFormat.classify(path) == Category.SCREENSHOTS -> MediaKind.SCREENSHOTS
            seg[0] == "Recordings" && ext == "mp4" && seg[1].matches(Regex("[A-Z0-9_]{1,32}")) -> MediaKind.RECORDINGS
            else -> null
        }
    }

    fun maxBytes(k: MediaKind) = if (k == MediaKind.SCREENSHOTS) SCREENSHOT_MAX else RECORDING_MAX

    internal val rules = ArchiveRules(maxFor = { p -> classify(p)?.let { maxBytes(it) } }, scanned = { true })

    fun fileName(stamp: String, label: String = "GooseyArc-Media") = "${label}_$stamp.$EXTENSION"
}

/**
 * One file of a media backup. [meta]: what the index knew (recordings: recId, gameId, platform, name, takenAt,
 * durationMs, width, height, hasAudio; screenshots: gameId, platform, name, takenAt). Only known keys are written.
 */
data class MediaFile(val path: String, val kind: MediaKind, val size: Long, val sha256: String, val meta: Map<String, String> = emptyMap())

data class MediaManifest(val formatVersion: Int, val createdAt: Long, val app: AppInfo, val kinds: Set<MediaKind>, val files: List<MediaFile>, val notes: List<String> = emptyList()) {
    val totalBytes: Long get() = files.sumOf { it.size }
    fun count(k: MediaKind) = files.count { it.kind == k }

    fun toJson(): String = MiniJson.write(linkedMapOf(
        "format" to MediaFormat.FORMAT,
        "formatVersion" to formatVersion,
        "createdAt" to createdAt,
        "createdAtUtc" to java.time.Instant.ofEpochMilli(createdAt).toString(),
        "app" to linkedMapOf("id" to app.id, "versionName" to app.versionName, "versionCode" to app.versionCode, "channel" to app.channel),
        "kinds" to kinds.map { it.name }.sorted(),
        "files" to files.map { f -> linkedMapOf<String, Any?>("path" to f.path, "kind" to f.kind.name, "size" to f.size, "sha256" to f.sha256).apply { if (f.meta.isNotEmpty()) put("meta", f.meta.toSortedMap()) } },
        "fileCount" to files.size,
        "totalBytes" to totalBytes,
        "notes" to notes,
    ))

    companion object {
        val META_KEYS = setOf("recId", "gameId", "platform", "name", "takenAt", "durationMs", "width", "height", "hasAudio")

        fun parse(text: String): MediaManifest {
            val o = try { MiniJson.parse(text) } catch (e: MiniJson.ParseException) { throw BackupException(BackupProblem.CORRUPT, "manifest: ${e.message}") } as? Map<*, *>
                ?: throw BackupException(BackupProblem.CORRUPT, "manifest is not an object")
            if (o.str("format") != MediaFormat.FORMAT) throw BackupException(BackupProblem.NOT_A_BACKUP, "format ${o.str("format")}")
            val v = o.long("formatVersion")?.toInt() ?: throw BackupException(BackupProblem.CORRUPT, "no formatVersion")
            if (v > MediaFormat.VERSION || v < 1) throw BackupException(BackupProblem.UNSUPPORTED_VERSION, "format version $v")
            val a = o["app"] as? Map<*, *> ?: emptyMap<String, Any?>()
            val kinds = o.list("kinds").orEmpty().mapNotNull { c -> MediaKind.entries.firstOrNull { it.name == c } }.toSet()
            val files = o.list("files").orEmpty().map { x ->
                val f = x as? Map<*, *> ?: throw BackupException(BackupProblem.CORRUPT, "bad file entry")
                val path = f.str("path") ?: throw BackupException(BackupProblem.CORRUPT, "file without path")
                val kind = MediaKind.entries.firstOrNull { it.name == f.str("kind") } ?: throw BackupException(BackupProblem.CORRUPT, "unknown kind for $path")
                val sha = f.str("sha256")?.takeIf { it.matches(Regex("[0-9a-f]{64}")) } ?: throw BackupException(BackupProblem.CORRUPT, "bad checksum for $path")
                val meta = (f["meta"] as? Map<*, *>)?.entries?.filter { it.key in META_KEYS && it.value != null }?.associate { it.key as String to it.value.toString().take(256) }.orEmpty()
                MediaFile(path, kind, f.long("size") ?: -1, sha, meta)
            }
            return MediaManifest(v, o.long("createdAt") ?: 0, AppInfo(a.str("id") ?: "", a.str("versionName") ?: "", a.long("versionCode") ?: 0, a.str("channel") ?: ""), kinds, files, o.list("notes").orEmpty().mapNotNull { it as? String })
        }
    }
}

/**
 * Writes a `.gamedia` straight to [out] (P6 §7.3, streamed: no file is held in memory and no private copy of the whole
 * backup is made). Recordings and screenshots are already compressed: entries are stored with Deflate level 1. Every
 * file is hashed while written; the manifest comes last, so an interrupted backup is never taken for a valid one.
 */
class MediaWriter(out: OutputStream, private val app: AppInfo, private val now: Long, private val faults: (String) -> Unit = {}) : AutoCloseable {
    private val zip = ZipOutputStream(BufferedOutputStream(out, 256 * 1024))
    private val files = ArrayList<MediaFile>()
    private val names = HashSet<String>()
    private val notes = ArrayList<String>()
    var bytesWritten = 0L
        private set

    init { zip.setLevel(1) }

    /** Streams one file; [size] is checked when known (a file that changed while being copied fails the backup). */
    fun add(path: String, size: Long, meta: Map<String, String>, progress: (Long) -> Unit = {}, open: () -> InputStream?): Boolean {
        val kind = requireNotNull(MediaFormat.classify(path)) { "path $path is not a media file" }
        require(names.add(path)) { "duplicate path $path" }
        val input = open() ?: run { names.remove(path); notes += "skipped (cannot be read): $path"; return false }
        faults(path)
        zip.putNextEntry(ZipEntry(BackupFormat.DATA + path).apply { time = now })
        val md = MessageDigest.getInstance("SHA-256")
        var total = 0L
        input.use { s ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = s.read(buf); if (n < 0) break
                md.update(buf, 0, n); zip.write(buf, 0, n); total += n
                if (total > MediaFormat.maxBytes(kind)) throw IOException("$path is larger than a $kind file may be")
                progress(bytesWritten + total)
                faults("$path@$total")
            }
        }
        zip.closeEntry()
        if (size >= 0 && total != size) throw IOException("$path changed while it was being backed up")
        bytesWritten += total
        files += MediaFile(path, kind, total, md.digest().joinToString("") { "%02x".format(it) }, meta.filterKeys { it in MediaManifest.META_KEYS })
        return true
    }

    fun note(text: String) { notes += text }

    fun finish(kinds: Set<MediaKind>): MediaManifest {
        val m = MediaManifest(MediaFormat.VERSION, now, app, kinds, files.toList(), notes.toList())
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

sealed interface MediaRead {
    data class Ok(val manifest: MediaManifest) : MediaRead
    data class Bad(val problem: BackupProblem, val detail: String) : MediaRead
}

/**
 * Checks a `.gamedia` completely with the backup's rules ([ArchiveScanner]) and its manifest against every entry (missing,
 * extra, duplicate, size, SHA-256, a path of the wrong kind), without keeping anything. Restoring then streams the
 * archive a second time and checks each file again while writing it (MediaRestore), so a large backup never needs a
 * private copy.
 */
object MediaReader {
    /** Passes everything through and keeps the last 64 KB + 22 bytes (where a ZIP's end record must be). */
    private class Tail(input: InputStream) : java.io.FilterInputStream(input) {
        private val keep = 65_557
        private val ring = ByteArray(keep); private var n = 0L
        private fun add(b: ByteArray, off: Int, len: Int) { for (i in off until off + len) { ring[(n % keep).toInt()] = b[i]; n++ } }
        override fun read(): Int { val c = super.read(); if (c >= 0) { ring[(n % keep).toInt()] = c.toByte(); n++ }; return c }
        override fun read(b: ByteArray, off: Int, len: Int): Int { val r = super.read(b, off, len); if (r > 0) add(b, off, r); return r }
        override fun skip(k: Long): Long { var s = 0L; val buf = ByteArray(8192); while (s < k) { val r = read(buf, 0, minOf(buf.size.toLong(), k - s).toInt()); if (r < 0) break; s += r }; return s }
        override fun close() {}
        fun drain() { val buf = ByteArray(64 * 1024); while (read(buf, 0, buf.size) >= 0) Unit }
        fun endsWithEocd(): Boolean {
            val len = minOf(n, keep.toLong()).toInt()
            val last = ByteArray(len) { i -> ring[((n - len + i) % keep).toInt()] }
            // EOCD: PK 05 06, fixed 22 bytes + comment; the comment length must reach exactly to the end
            for (i in len - 22 downTo 0) {
                if (last[i] == 0x50.toByte() && last[i + 1] == 0x4B.toByte() && last[i + 2] == 5.toByte() && last[i + 3] == 6.toByte()) {
                    val comment = (last[i + 20].toInt() and 0xFF) or ((last[i + 21].toInt() and 0xFF) shl 8)
                    return i + 22 + comment == len
                }
            }
            return false
        }
    }

    fun verify(input: InputStream, scratch: File, limits: ReadLimits = MediaFormat.LIMITS): MediaRead {
        val tail = Tail(input)
        val scan = ArchiveScanner.scan(tail, scratch, { null }, limits, keep = false, MediaFormat.rules)
        scratch.deleteRecursively()
        if (scan is ArchiveScan.Bad) return MediaRead.Bad(scan.problem, scan.detail)
        scan as ArchiveScan.Ok
        // reading entries one after another never reaches the ZIP's own directory at the end: a copy cut short there
        // (p6mb1 m05) would pass. The end record must be there and close the file.
        try { tail.drain() } catch (e: IOException) { return MediaRead.Bad(BackupProblem.IO, e.message ?: "read error") }
        if (!tail.endsWithEocd()) return MediaRead.Bad(BackupProblem.CORRUPT, "archive cut short (no end of central directory)")
        val text = scan.manifestText ?: return MediaRead.Bad(if (scan.entries == 0) BackupProblem.NOT_A_BACKUP else BackupProblem.CORRUPT, "no manifest (not a media backup, or it was not finished)")
        val m = try { MediaManifest.parse(text) } catch (e: BackupException) { return MediaRead.Bad(e.problem, e.message ?: "") }
        val listed = HashSet<String>()
        for (f in m.files) {
            if (!listed.add(f.path)) return MediaRead.Bad(BackupProblem.DUPLICATE_ENTRY, "manifest lists ${f.path} twice")
            if (MediaFormat.classify(f.path) != f.kind) return MediaRead.Bad(BackupProblem.MISMATCH, "${f.path} is not a ${f.kind} file")
            val got = scan.shas[f.path] ?: return MediaRead.Bad(BackupProblem.MISMATCH, "${f.path} is listed but missing")
            if (got.first != f.size || got.second != f.sha256) return MediaRead.Bad(BackupProblem.MISMATCH, "${f.path} differs from the manifest (size or SHA-256)")
        }
        scan.names.firstOrNull { it !in listed }?.let { return MediaRead.Bad(BackupProblem.MISMATCH, "$it is not in the manifest") }
        return MediaRead.Ok(m)
    }

    /**
     * Second pass for restoring: hands every data entry listed in [m] to [each] as a stream (entry names are only
     * compared with the checked manifest, never used directly). [each] must check the bytes it reads against the manifest.
     */
    fun entries(input: InputStream, m: MediaManifest, each: (MediaFile, InputStream) -> Unit) {
        val byPath = m.files.associateBy { it.path }
        val zip = java.util.zip.ZipInputStream(input.buffered(256 * 1024))
        while (true) {
            val e = zip.nextEntry ?: break
            if (e.isDirectory || !e.name.startsWith(BackupFormat.DATA)) continue
            val f = byPath[e.name.removePrefix(BackupFormat.DATA)] ?: throw BackupException(BackupProblem.MISMATCH, "${e.name} is not in the manifest")
            each(f, object : java.io.FilterInputStream(zip) { override fun close() {} })
        }
    }
}
