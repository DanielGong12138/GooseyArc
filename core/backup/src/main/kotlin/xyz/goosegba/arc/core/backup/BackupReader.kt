// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.backup

import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/** Limits for reading a backup (X-SAVE-02 safety): defaults suit a phone; tests use smaller ones. */
data class ReadLimits(
    val maxEntries: Int = 50_000,
    val maxTotalBytes: Long = 4L * 1024 * 1024 * 1024,
    /**
     * Total decompressed / total compressed above this, once more than [ratioFloorBytes] were decompressed, is treated as
     * a compression bomb. It is checked over the whole archive, not per entry: a single empty NDS save (mostly 0xFF)
     * legitimately deflates about 1000:1, while every entry is already capped by its category (48 MB at most).
     */
    val maxRatio: Long = 200,
    val ratioFloorBytes: Long = 1024L * 1024 * 1024,
    val maxManifestBytes: Long = 32L * 1024 * 1024,
    /** Free space that must stay after staging. */
    val spaceMargin: Long = 64L * 1024 * 1024,
)

/**
 * A backup that passed every check and sits in a private staging folder. Entry names from the archive are never used
 * as file names: each entry is stored as a numbered blob, and [file] maps a checked path to its blob.
 */
class StagedBackup internal constructor(val dir: File, val manifest: Manifest, private val blobs: Map<String, File>) {
    val paths: Set<String> get() = blobs.keys
    fun file(path: String): File? = blobs[path]
    fun bytes(path: String): ByteArray? = blobs[path]?.readBytes()
    fun entry(path: String): ManifestFile? = manifest.files.firstOrNull { it.path == path }
    fun discard() { dir.deleteRecursively() }
}

sealed interface ReadResult {
    data class Ok(val staged: StagedBackup) : ReadResult
    data class Bad(val problem: BackupProblem, val detail: String) : ReadResult
}

/**
 * Reads a `.gabackup` into a controlled staging folder (X-SAVE-02; owner instruction E2-B): never unpacks straight into
 * the data folders and never runs anything from the archive. Refused: absolute paths, `..`, drive letters, back-slashes,
 * control characters, duplicate entries, paths outside the known categories (ROMs, libraries, scripts …), files over
 * their category's size, too many entries, too much data in total, suspicious compression ratios, executable content
 * (ELF, DEX, PE, Mach-O, scripts, nested archives), damaged data (CRC, truncation), a missing or foreign manifest, a
 * newer format version, and any difference between the manifest and the entries (missing, extra, size, SHA-256).
 * Content checks per file (save size rules, save-state container, game id, core) follow in the restore plan.
 */
object BackupReader {
    /** First bytes of content that must never be inside a backup, whatever its name. */
    fun executable(head: ByteArray): Boolean {
        fun at(vararg b: Int) = head.size >= b.size && b.indices.all { head[it] == b[it].toByte() }
        return at(0x7F, 'E'.code, 'L'.code, 'F'.code) ||           // ELF (native library)
            at('d'.code, 'e'.code, 'x'.code, '\n'.code) ||          // DEX
            at('M'.code, 'Z'.code) ||                               // PE
            at(0xCF, 0xFA, 0xED, 0xFE) || at(0xCE, 0xFA, 0xED, 0xFE) || at(0xCA, 0xFE, 0xBA, 0xBE) || // Mach-O / class
            at('#'.code, '!'.code) ||                               // script
            at('P'.code, 'K'.code, 3, 4)                            // nested archive (APK, JAR, ZIP)
    }

    /** Raw save images are only ever handed to the core as data; every other category is checked for executables. */
    private fun scanned(c: Category) = c !in setOf(Category.GAME_SAV, Category.SAV_BACKUPS, Category.SAVE_STATES, Category.RESUME)

    /**
     * Checks a finished backup completely (every entry against the manifest) without keeping anything: used right after a
     * backup was written, and on the copy in its final place. Nothing is written to disk.
     */
    fun verify(input: InputStream, scratch: File, limits: ReadLimits = ReadLimits()): ReadResult =
        stage(input, scratch, { null }, limits, keep = false)

    /** The full backup's rules for the shared scanner (P6 §7.3 moved the loop to [ArchiveScanner], unchanged). */
    private val rules = ArchiveRules(
        maxFor = { p -> BackupFormat.classify(p)?.let { BackupFormat.maxBytes(it) } },
        scanned = { p -> BackupFormat.classify(p)?.let { scanned(it) } ?: true },
    )

    fun stage(input: InputStream, stagingDir: File, freeBytes: () -> Long? = { stagingDir.usableSpace }, limits: ReadLimits = ReadLimits(), keep: Boolean = true): ReadResult {
        fun bad(p: BackupProblem, d: String): ReadResult { stagingDir.deleteRecursively(); return ReadResult.Bad(p, d) }
        val scan = ArchiveScanner.scan(input, stagingDir, freeBytes, limits, keep, rules)
        if (scan is ArchiveScan.Bad) return ReadResult.Bad(scan.problem, scan.detail)
        scan as ArchiveScan.Ok
        val manifestText = scan.manifestText; val n = scan.entries; val shas = scan.shas; val blobs = scan.blobs; val names = scan.names
        val text = manifestText ?: return bad(if (n == 0) BackupProblem.NOT_A_BACKUP else BackupProblem.CORRUPT, "no manifest (not a backup, or the backup was not finished)")
        val m = try { Manifest.parse(text) } catch (e: BackupException) { return bad(e.problem, e.message ?: "") }
        val listed = HashSet<String>()
        for (f in m.files) {
            if (!listed.add(f.path)) return bad(BackupProblem.DUPLICATE_ENTRY, "manifest lists ${f.path} twice")
            if (BackupFormat.classify(f.path) != f.category) return bad(BackupProblem.MISMATCH, "${f.path} is not a ${f.category} file")
            val got = shas[f.path] ?: return bad(BackupProblem.MISMATCH, "${f.path} is listed but missing")
            if (got.first != f.size || got.second != f.sha256) return bad(BackupProblem.MISMATCH, "${f.path} differs from the manifest (size or SHA-256)")
        }
        (blobs.keys + names).firstOrNull { it !in listed }?.let { return bad(BackupProblem.MISMATCH, "$it is not in the manifest") }
        return ReadResult.Ok(StagedBackup(stagingDir, m, blobs))
    }

    /** Reads only the manifest of a finished backup file (list of backups); null when it is not a usable backup. */
    fun peek(file: File): Manifest? = ZipPeek.peekFile(file)
}
