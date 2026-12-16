// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.database.GameDao
import xyz.goosegba.arc.core.database.GameEntity
import xyz.goosegba.arc.core.database.GamePrefsEntity
import xyz.goosegba.arc.core.database.ScanFolderEntity
import xyz.goosegba.arc.core.model.ImportRejection
import xyz.goosegba.arc.core.model.ImportRules
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.RomDigest
import xyz.goosegba.arc.core.model.RomIdentify
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** Result of one import run (F-IMP-07). */
data class ImportReport(
    val total: Int,
    val added: List<Added>,
    val already: List<String>,
    val failed: List<Failed>,
    /** GBA files with data in the third 32 MiB window. */
    val tailData: List<String> = emptyList(),
    /** Folder rescans: games the user removed on purpose and that were therefore not re-added. */
    val skippedRemoved: Int = 0,
    val cancelled: Boolean = false,
) {
    data class Added(val id: String, val title: String, val platform: Platform)
    data class Failed(val name: String, val reason: ImportRejection)
}

/**
 * Game import (F-IMP-01 ~ F-IMP-07), written from FUNCTIONAL_SPEC §3 only.
 *
 * - Files the user picked are read **in place** when a long-lived read grant can be taken; otherwise
 *   (chat-app temporary files, archives, too many grants) a copy is made in the app's private
 *   storage and only that copy is ever deleted again. The user's own files are never modified or deleted.
 * - Identity = SHA-256 of the entire ROM content, so a renamed file is the same game and
 *   a game removed earlier gets its favourite / cover / saves back on re-import (F-IMP-05, F-LIB-13).
 * - Folder scans accept only files whose cartridge header is recognised (F-IMP-02).
 * - Safety (UI batch 3 follow-up): archive entries are never written under their own names (no path
 *   traversal); extraction stops at [MAX_EXTRACT_BYTES] and archives with more than [MAX_ZIP_ENTRIES]
 *   entries are refused (zip bombs); free space is checked before and during copies; damaged archives
 *   get their own message; every file goes to a temporary name first and is renamed only when
 *   complete, and a failed database write removes the copy again; cancelling stops between buffers and
 *   leaves no temporary or half-written files.
 */
class RomImporter(private val context: Context, private val dao: GameDao, private val fcEnabled: Boolean = false) {
    private val gameExtensions = RomIdentify.gameExtensions(fcEnabled)
    private val resolver: ContentResolver = context.contentResolver
    private val romDir = File(context.filesDir, "roms").apply { mkdirs() }

    /**
     * E0-S (X-STORE-08): when the GooseyArc folder is granted, a game that has to be copied goes to
     * `ROMs/<平台>/` and is read in place from there (never deleted with the library entry); without a grant, or
     * when that copy fails, the private copy is made as before. Returns the document URI, or null.
     */
    var publicCopy: (suspend (platform: Platform, name: String, size: Long, open: () -> java.io.InputStream) -> String?)? = null
    private val tmpDir = File(context.cacheDir, "import").apply { mkdirs() }

    init {
        // Sweep only importer-owned leftovers, once before the first import in this process.
        // Constructing another importer while a scan is running must not remove its files.
        synchronized(swept) {
            if (swept.add(tmpDir)) {
                tmpDir.listFiles()?.filter { it.isFile && archiveTemp.matches(it.name) }?.forEach { it.delete() }
                romDir.listFiles()?.filter { it.isFile && copyTemp.matches(it.name) }?.forEach { it.delete() }
            }
        }
    }

    /** Single or multiple files from the system picker. A user-chosen file always comes back, even if it was removed before. */
    suspend fun importFiles(
        uris: List<Uri>, onProgress: (Int, Int) -> Unit = { _, _ -> }, sink: ReportSink? = null,
        /** true only for automatic imports (and tests): games the user removed are skipped. */
        respectRemoved: Boolean = false,
    ): ImportReport = run(uris.map { Source(it, null, fromTree = false) }, trustExtension = true, respectRemoved, onProgress, sink)

    /** E0-S recovery: games in the granted GooseyArc `ROMs/` folder, read in place (no second copy). */
    suspend fun importInPlace(uris: List<Uri>, sink: ReportSink? = null): ImportReport =
        run(uris.map { Source(it, null, fromTree = true) }, trustExtension = false, respectRemoved = false, { _, _ -> }, sink)

    /** "扫描文件夹" chosen by the user: remember the folder, then import every recognised game inside (≤ 5 levels). */
    suspend fun scanFolder(tree: Uri, remember: Boolean = true, onProgress: (Int, Int) -> Unit = { _, _ -> }, sink: ReportSink? = null): ImportReport {
        if (remember) {
            runCatching { resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            dao.addScanFolder(ScanFolderEntity(tree.toString(), System.currentTimeMillis()))
        }
        val files = withContext(Dispatchers.IO) { listTree(tree) }
        // An explicit scan by the user is a manual re-import; only the automatic rescan respects removals.
        return run(files, trustExtension = false, respectRemoved = !remember, onProgress, sink)
    }

    /**
     * Background rescan of remembered folders on app start; returns the number of new games.
     * Games the user removed on purpose are not brought back (they return only through a manual import).
     */
    suspend fun rescanRemembered(): Int {
        val granted = resolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri.toString() }.toSet()
        var added = 0
        for (f in dao.scanFolders()) {
            if (f.uri !in granted) continue // grant revoked → skip this folder (F-IMP-02)
            added += runCatching { scanFolder(Uri.parse(f.uri), remember = false).added.size }.getOrDefault(0)
        }
        return added
    }

    /** Receives the partial report while an import runs, so a cancelled import can still say what was added. */
    class ReportSink {
        @Volatile var partial: ImportReport? = null
    }

    private data class Source(val uri: Uri, val name: String?, val fromTree: Boolean, val size: Long = -1)

    private suspend fun run(
        sources: List<Source>, trustExtension: Boolean, respectRemoved: Boolean,
        onProgress: (Int, Int) -> Unit, sink: ReportSink?,
    ): ImportReport {
        val added = mutableListOf<ImportReport.Added>()
        val already = mutableListOf<String>()
        val failed = mutableListOf<ImportReport.Failed>()
        val tail = mutableListOf<String>()
        var skipped = 0
        val job = currentCoroutineContext()[Job]
        fun snapshot(cancelled: Boolean = false) = ImportReport(sources.size, added.toList(), already.toList(), failed.toList(), tail.toList(), skipped, cancelled)
        try {
            sources.forEachIndexed { i, s ->
                if (job?.isActive == false) throw CancellationException()
                onProgress(i + 1, sources.size)
                val name = s.name ?: displayName(s.uri) ?: s.uri.lastPathSegment ?: "?"
                val ctx = Ctx(job, respectRemoved)
                when (val r = withContext(Dispatchers.IO) { importOne(s, name, trustExtension, ctx) }) {
                    is One.Added -> { added += ImportReport.Added(r.id, r.title, r.platform); if (ctx.tailData) tail += name }
                    is One.Already -> already += r.title
                    is One.SkippedRemoved -> skipped++
                    is One.Failed -> if (!s.fromTree || r.reason == ImportRejection.LIBRARY_FULL || r.reason == ImportRejection.NO_SPACE) {
                        // Folder scans skip unrecognised files silently ("避免收进杂物").
                        failed += ImportReport.Failed(name, r.reason)
                    }
                }
                sink?.partial = snapshot()
            }
        } catch (e: CancellationException) {
            sink?.partial = snapshot(cancelled = true)
            throw e
        }
        return snapshot()
    }

    /** Per-file context: cancellation + flags set while importing. */
    private class Ctx(val job: Job?, val respectRemoved: Boolean) {
        var tailData = false
        private val scratch = mutableListOf<File>()
        fun temp(dir: File, prefix: String, suffix: String): File {
            if (!dir.isDirectory) dir.mkdirs()
            return File.createTempFile(prefix, suffix, dir).also { scratch.add(it) }
        }
        fun release() { scratch.forEach { it.delete() } }
        fun check() { if (job?.isActive == false) throw CancellationException() }
    }

    private sealed interface One {
        data class Added(val id: String, val title: String, val platform: Platform) : One
        data class Already(val title: String) : One
        data object SkippedRemoved : One
        data class Failed(val reason: ImportRejection) : One
    }

    private class TooLarge : IOException("too large")
    private class NoSpace : IOException("no space")

    private suspend fun importOne(s: Source, name: String, trustExtension: Boolean, ctx: Ctx): One {
        val size = if (s.size >= 0) s.size else querySize(s.uri)
        ImportRules.precheck(name, size)?.let { return One.Failed(it) }
        val ext = ImportRules.extension(name)
        return try {
            when (ext) {
                "zip" -> importZip(s.uri, name, trustExtension, ctx)
                "gz" -> importGz(s.uri, name, trustExtension, ctx)
                else -> importPlain(s.copy(size = size), name, ext, trustExtension, ctx)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            One.Failed(ImportRejection.NO_MEMORY)
        } catch (e: TooLarge) {
            One.Failed(ImportRejection.TOO_LARGE)
        } catch (e: NoSpace) {
            One.Failed(ImportRejection.NO_SPACE)
        } catch (e: ZipException) {
            // Android 14+ refuses traversal entry names itself (ZipPathValidator, kept switched on): name that cause.
            One.Failed(if (isUnsafePathRefusal(e)) ImportRejection.UNSAFE_ARCHIVE_PATH else ImportRejection.CORRUPT_ARCHIVE)
        } catch (e: EOFException) {
            One.Failed(if (ext == "zip" || ext == "gz") ImportRejection.CORRUPT_ARCHIVE else ImportRejection.READ_FAILED)
        } catch (e: IOException) {
            when {
                isNoSpace(e) -> One.Failed(ImportRejection.NO_SPACE)
                ext == "zip" || ext == "gz" -> One.Failed(ImportRejection.ARCHIVE_UNREADABLE)
                else -> One.Failed(ImportRejection.READ_FAILED)
            }
        } catch (e: SecurityException) {
            One.Failed(if (ext == "zip" || ext == "gz") ImportRejection.ARCHIVE_UNREADABLE else ImportRejection.READ_FAILED)
        } catch (e: RuntimeException) {
            if (ext == "zip" || ext == "gz") One.Failed(ImportRejection.ARCHIVE_UNREADABLE) else throw e
        } finally {
            // Also runs for duplicates, intentionally removed games, corrupt archives and cancellation.
            ctx.release()
        }
    }

    /** The system's ZipPathValidator message ("Invalid zip entry path: …"), or ours. */
    private fun isUnsafePathRefusal(e: ZipException): Boolean =
        e.message?.let { it.contains("entry path", ignoreCase = true) || it.contains("path traversal", ignoreCase = true) } == true

    private suspend fun importPlain(s: Source, name: String, ext: String?, trustExtension: Boolean, ctx: Ctx): One {
        var fc: ByteArray? = null
        val header = resolver.openInputStream(s.uri)?.use { input ->
            val h = readUpTo(input, RomIdentify.HEADER_BYTES)
            if (ext == "nes" || RomIdentify.hasFcMagic(h)) {
                if (!fcEnabled) return One.Failed(ImportRejection.INVALID)
                fc = RomIdentify.readFc(SequenceInputStream(h.inputStream(), input), s.size, ctx::check)
                    ?: return One.Failed(ImportRejection.INVALID)
            }
            h
        } ?: return One.Failed(ImportRejection.READ_FAILED)
        val size = fc?.size?.toLong() ?: s.size.takeIf { it >= 0 } ?: countBytes(s.uri, ctx)
        if (size < ImportRules.MIN_BYTES) return One.Failed(ImportRejection.TOO_SMALL)
        val id = RomIdentify.identify(header, size, ext, trustExtension, fcEnabled) ?: return One.Failed(ImportRejection.INVALID)
        if (size > ImportRules.maxBytes(id.platform, header)) return One.Failed(ImportRejection.TOO_LARGE)
        fun open() = fc?.inputStream() ?: resolver.openInputStream(s.uri) ?: throw IOException("cannot read")
        val digest = open().use { input ->
            // A document can change between header detection and hashing, even at the same length.
            if (!readUpTo(input, header.size).contentEquals(header)) throw IOException("ROM header changed")
            RomDigest.read(SequenceInputStream(header.inputStream(), input), id.platform, size, ctx::check)
        }
        return commit(digest, ctx) { hash ->
            // In place when a long-lived grant exists or can be taken; otherwise copy (F-IMP-01).
            if (s.fromTree || takeGrant(s.uri)) {
                return@commit insert(hash, name, id.platform, id.gameCode, size, s.uri.toString(), owned = false)
            }
            // FC is already a frozen image. A reopened document must still match the full hash,
            // not the library key (which may be the historical 64 MiB prefix).
            fun copySource(): InputStream = if (fc != null) open() else CheckedCopy(open(), size, digest.full, ctx)
            publicCopy?.invoke(id.platform, name, size, ::copySource)
                ?.let { return@commit insert(hash, name, id.platform, id.gameCode, size, it, owned = false) }
            val dst = privateTarget(hash, ext, id.platform)
            copySource().use { copyAtomically(it, dst, size, ctx) }
            insert(hash, name, id.platform, id.gameCode, size, dst.absolutePath, owned = true)
        }
    }

    /** Fail before either writer can publish its temporary file. No extra pass over the ROM. */
    private class CheckedCopy(input: InputStream, private var remaining: Long, private val expected: String, private val ctx: Ctx) :
        DigestInputStream(input, MessageDigest.getInstance("SHA-256")) {
        override fun read(): Int = super.read().also { verify(if (it < 0) -1 else 1) }
        override fun read(bytes: ByteArray, off: Int, len: Int): Int =
            super.read(bytes, off, len).also { if (len > 0) verify(it) }

        private fun verify(n: Int) {
            ctx.check()
            if (n < 0 && remaining == 0L) return
            if (n <= 0) throw IOException("short ROM copy")
            remaining -= n
            if (remaining < 0) throw TooLarge()
            if (remaining == 0L && messageDigest.digest().joinToString("") { "%02x".format(it) } != expected)
                throw IOException("ROM changed during copy")
        }
    }

    private suspend fun importZip(uri: Uri, name: String, trustExtension: Boolean, ctx: Ctx): One {
        // A fresh name per archive: ZipFile caches central directories by path + time stamp.
        val zipTmp = ctx.temp(tmpDir, "in-", ".zip")
        resolver.openInputStream(uri)?.use { copyLimited(it, zipTmp, MAX_ZIP_BYTES, ctx) } ?: return One.Failed(ImportRejection.READ_FAILED)
        val zf = openZip(zipTmp) ?: return One.Failed(ImportRejection.ZIP_NAME_UNREADABLE)
        zf.use { z ->
            val all = z.entries()
            val entries = ArrayList<java.util.zip.ZipEntry>()
            while (all.hasMoreElements()) {
                val e = all.nextElement()
                // Any entry trying to leave the extraction directory refuses the whole archive (D-047), on every Android version.
                if (ImportRules.isUnsafeEntryPath(e.name)) return One.Failed(ImportRejection.UNSAFE_ARCHIVE_PATH)
                if (!e.isDirectory) entries += e
                if (entries.size > MAX_ZIP_ENTRIES) return One.Failed(ImportRejection.ARCHIVE_UNREADABLE)
            }
            // Prefer a game extension, then the largest eligible file (F-IMP-03/04).
            var candidate: java.util.zip.ZipEntry? = null
            for (e in entries) {
                val fileName = ImportRules.entryFileName(e.name)
                // A save or patch can also pass the one-byte GB checksum by chance.
                // Check the name only. Keep the size check on the extracted bytes.
                if (ImportRules.precheck(fileName, -1L) != null) continue
                // macOS metadata can precede its ROM and share its extension. Require
                // AppleDouble magic (RFC 1740) so a genuine ._name.gba remains usable.
                if (e.name.substringAfterLast('/').substringAfterLast('\\').startsWith("._")) {
                    ctx.check()
                    val magic = z.getInputStream(e).use { readUpTo(it, 4) }
                    if (magic.contentEquals(byteArrayOf(0, 5, 0x16, 7))) continue
                }
                if (ImportRules.extension(fileName) in gameExtensions) {
                    candidate = e
                    break
                }
                if (candidate == null || e.size > candidate.size) candidate = e
            }
            val entry = candidate ?: return One.Failed(ImportRejection.ZIP_NO_GAME)
            val innerName = ImportRules.entryFileName(entry.name)
            val innerExt = ImportRules.extension(innerName)
            // Declared size is only a hint (it can lie); the copy below enforces the real limit.
            val limit = if (innerExt == "nes") Platform.FC_MAX_BYTES else MAX_EXTRACT_BYTES
            if (entry.size > limit) return One.Failed(ImportRejection.ARCHIVE_TOO_LARGE)
            val out = ctx.temp(tmpDir, "inner-", ".bin") // never the entry's own path (no traversal)
            try {
                val crc = java.util.zip.CRC32()
                java.util.zip.CheckedInputStream(z.getInputStream(entry), crc).use { copyLimited(it, out, limit, ctx) }
                if ((entry.size >= 0 && out.length() != entry.size) || (entry.crc >= 0 && crc.value != entry.crc)) {
                    return One.Failed(ImportRejection.ARCHIVE_UNREADABLE)
                }
            } catch (e: TooLarge) {
                return One.Failed(ImportRejection.ARCHIVE_TOO_LARGE)
            }
            return importExtracted(out, innerName, innerExt, name, trustExtension, ctx)
        }
    }

    private suspend fun importGz(uri: Uri, name: String, trustExtension: Boolean, ctx: Ctx): One {
        val innerName = name.dropLast(3)
        ImportRules.precheck(innerName, -1L)?.let { return One.Failed(it) }
        val innerExt = ImportRules.extension(innerName)
        val limit = if (innerExt == "nes") Platform.FC_MAX_BYTES else MAX_EXTRACT_BYTES
        val out = ctx.temp(tmpDir, "inner-", ".bin")
        try {
            resolver.openInputStream(uri)?.use { GZIPInputStream(it).use { gz -> copyLimited(gz, out, limit, ctx) } } ?: return One.Failed(ImportRejection.READ_FAILED)
        } catch (e: TooLarge) {
            return One.Failed(ImportRejection.ARCHIVE_TOO_LARGE)
        }
        return importExtracted(out, innerName, innerExt, name, trustExtension, ctx)
    }

    /** Archives are always copied into app storage (the ROM has to exist uncompressed). */
    private suspend fun importExtracted(file: File, innerName: String, innerExt: String?, outerName: String, trustExtension: Boolean, ctx: Ctx): One {
        val size = file.length()
        // An archive whose only content is not a game file reports "no game inside" (F-IMP-04).
        val gameNamed = innerExt in gameExtensions
        if (size < ImportRules.MIN_BYTES) return One.Failed(if (gameNamed) ImportRejection.TOO_SMALL else ImportRejection.ZIP_NO_GAME)
        val header = file.inputStream().use { readUpTo(it, RomIdentify.HEADER_BYTES) }
        val id = RomIdentify.identify(header, size, innerExt, trustExtension, fcEnabled)
            ?: return One.Failed(if (gameNamed) ImportRejection.INVALID else ImportRejection.ZIP_NO_GAME)
        if (size > ImportRules.maxBytes(id.platform, header)) return One.Failed(ImportRejection.TOO_LARGE)
        val digest = file.inputStream().use { RomDigest.read(it, id.platform, size, ctx::check) }
        return commit(digest, ctx) { hash ->
            val title = ImportRules.titleOf(if (gameNamed) innerName else outerName)
            val publicName = if (gameNamed) innerName else "$title.${extFor(id.platform)}"
            publicCopy?.invoke(id.platform, publicName, size) { file.inputStream() }
                ?.let { return@commit insert(hash, title, id.platform, id.gameCode, size, it, owned = false, fileName = outerName) }
            // The complete image is already on disk. Only a failed move needs another ROM's worth of space.
            if (romDir.usableSpace < SPACE_MARGIN) throw NoSpace()
            val dst = privateTarget(hash, innerExt, id.platform)
            if (!file.renameTo(dst)) file.inputStream().use { copyAtomically(it, dst, size, ctx) }
            insert(hash, title, id.platform, id.gameCode, size, dst.absolutePath, owned = true, fileName = outerName)
        }
    }

    // Extraction and hashing may overlap. Serialize the duplicate check through file and database publication.
    private suspend inline fun commit(digest: RomDigest, ctx: Ctx, add: (String) -> One): One =
        commitMutex.withLock {
            ctx.check()
            val hash = storageId(digest, ctx)
            precheckLibrary(hash, ctx) ?: add(hash)
        }

    private fun privateTarget(hash: String, extension: String?, platform: Platform): File {
        val ext = extension?.takeIf { it in gameExtensions } ?: extFor(platform)
        var target = File(romDir, "$hash.$ext")
        // A prior file may be orphaned or still referenced outside this database. Never replace it.
        while (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            target = File(romDir, "$hash.${UUID.randomUUID()}.$ext")
        }
        return target
    }

    /** Already in the library / removed on purpose (automatic rescans only) / library full. */
    private suspend fun precheckLibrary(hash: String, ctx: Ctx): One? {
        dao.game(hash)?.let { return One.Already(it.title) }
        if (ctx.respectRemoved && dao.prefs(hash)?.removedByUser == true) return One.SkippedRemoved
        if (dao.count() >= ImportRules.MAX_LIBRARY) return One.Failed(ImportRejection.LIBRARY_FULL)
        return null
    }

    private suspend fun insert(hash: String, name: String, platform: Platform, code: String?, size: Long, source: String, owned: Boolean, fileName: String = name): One {
        val title = ImportRules.titleOf(name)
        try {
            dao.upsertGame(
                GameEntity(
                    id = hash, title = title, fileName = fileName, platform = platform.name, gameCode = code, sizeBytes = size,
                    sourceUri = source, importedAt = System.currentTimeMillis(), lastPlayedAt = null, isDemo = false, ownedCopy = owned,
                ),
            )
            // A manual re-import lifts an earlier "removed by the user" mark.
            dao.prefs(hash)?.takeIf { it.removedByUser }?.let { dao.upsertPrefs(it.copy(removedByUser = false)) }
        } catch (e: Exception) {
            // Cancellation or a preferences failure can happen after the game row was committed.
            if (owned && withContext(NonCancellable) { runCatching { dao.game(hash) == null }.getOrDefault(false) }) {
                File(source).delete()
            }
            if (e is CancellationException) throw e
            return One.Failed(ImportRejection.READ_FAILED)
        }
        return One.Added(hash, title, platform)
    }

    /** Deletes only a copy the app made itself; the user's own files are never touched (F-LIB-13). */
    fun deleteOwnedCopy(e: GameEntity) {
        if (!e.ownedCopy) return
        val f = e.sourceUri?.let(::File) ?: return
        if (f.canonicalPath.startsWith(romDir.canonicalPath + File.separator)) f.delete()
    }

    /** Marks content ids as removed by the user so automatic rescans do not bring them back. */
    suspend fun markRemoved(ids: Collection<String>) {
        for (id in ids) {
            val p = dao.prefs(id) ?: GamePrefsEntity(id)
            dao.upsertPrefs(p.copy(removedByUser = true))
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun takeGrant(uri: Uri): Boolean {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return false
        // Android keeps a limited number of persisted grants and silently drops the oldest; above this
        // margin we copy instead so earlier in-place games keep working.
        if (resolver.persistedUriPermissions.size >= MAX_GRANTS) return false
        return try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        } catch (e: SecurityException) {
            false
        }
    }

    private fun listTree(tree: Uri): List<Source> {
        val out = mutableListOf<Source>()
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        fun walk(docId: String, depth: Int) {
            if (depth > ImportRules.MAX_SCAN_DEPTH) return
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            resolver.query(
                children,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE),
                null, null, null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val name = c.getString(1) ?: continue
                    if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                        walk(id, depth + 1)
                    } else {
                        val ext = ImportRules.extension(name)
                        if (ext in gameExtensions || ext in RomIdentify.archiveExtensions) {
                            out += Source(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, fromTree = true, size = if (c.isNull(3)) -1 else c.getLong(3))
                        }
                    }
                }
            }
        }
        walk(rootId, 0)
        return out
    }

    private fun displayName(uri: Uri): String? =
        if (uri.scheme == ContentResolver.SCHEME_FILE) uri.lastPathSegment
        else runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()

    private fun querySize(uri: Uri): Long =
        if (uri.scheme == ContentResolver.SCHEME_FILE) uri.path?.let { File(it).length() } ?: -1
        else runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L }
        }.getOrNull() ?: -1L

    private fun countBytes(uri: Uri, ctx: Ctx): Long = resolver.openInputStream(uri)?.use { s ->
        val buf = ByteArray(BUF)
        var n = 0L
        while (n <= MAX_EXTRACT_BYTES) {
            ctx.check()
            val r = s.read(buf)
            if (r < 0) break
            if (r == 0) throw IOException("stalled ROM stream")
            n += r
        }
        n
    } ?: -1

    /**
     * Opens with UTF-8 names, then GBK (F-IMP-03). Returns null when neither charset can decode the
     * names; throws [ZipException] when the archive itself is damaged.
     */
    private fun openZip(f: File): ZipFile? {
        var damaged: ZipException? = null
        for (cs in listOf(Charsets.UTF_8, Charset.forName("GBK"))) {
            var z: ZipFile? = null
            try {
                z = ZipFile(f, cs)
                val e = z.entries()
                var n = 0
                var replaced = false
                while (e.hasMoreElements() && n++ <= MAX_ZIP_ENTRIES) { // force name decoding
                    if ('�' in e.nextElement().name) replaced = true
                }
                // Older Android versions throw on names that are not valid UTF-8; newer ones (seen on
                // Android 16) substitute U+FFFD instead, so treat that as "not UTF-8" and try GBK.
                if (replaced && cs == Charsets.UTF_8) { z.close(); continue }
                return z
            } catch (e: ZipException) {
                z?.close() // an unclosed attempt would keep a cached directory for this path alive
                damaged = e
            } catch (e: IllegalArgumentException) {
                z?.close()
            }
        }
        damaged?.let { if (it.message?.contains("name", ignoreCase = true) != true) throw it }
        return null
    }

    private fun readUpTo(s: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = s.read(buf, off, n - off)
            if (r < 0) break
            if (r == 0) throw IOException("stalled ROM header")
            off += r
        }
        return buf.copyOf(off)
    }

    private suspend fun storageId(digest: RomDigest, ctx: Ctx): String {
        ctx.tailData = digest.tailData
        val key = digest.legacy ?: if (digest.exact64) digest.full else return digest.full
        if (digest.legacy != null && (dao.game(digest.full) != null || dao.prefs(digest.full) != null)) return digest.full
        val old = dao.game(key)
        if (old != null) GbaSaveIds.remember(context, old, removing = false, check = ctx::check)
        val owner = GbaSaveIds.owner(context, key)
        // An unavailable larger source must never lend its old save directory to its exact prefix.
        if (digest.exact64 && owner == null &&
            (old != null && old.sizeBytes > RomDigest.PREFIX || old == null && dao.prefs(key) != null)
        ) return digest.storageId("")
        return digest.storageId(owner)
    }

    suspend fun rememberBeforeRemoval(entries: List<GameEntity>) = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext()[Job]
        for (entry in entries) GbaSaveIds.remember(context, entry, removing = true) {
            if (job?.isActive == false) throw CancellationException()
        }
    }

    /** Copies at most [limit] bytes; checks cancellation per buffer and free space every 8 MiB. */
    private fun copyLimited(s: InputStream, dst: File, limit: Long, ctx: Ctx) {
        FileOutputStream(dst).use { out ->
            val buf = ByteArray(BUF)
            var total = 0L
            var sinceCheck = 0L
            while (true) {
                ctx.check()
                val r = s.read(buf)
                if (r < 0) break
                if (r == 0) throw IOException("stalled archive stream")
                total += r
                if (total > limit) throw TooLarge()
                sinceCheck += r
                if (sinceCheck >= SPACE_CHECK_EVERY) {
                    sinceCheck = 0
                    if (dst.parentFile!!.usableSpace < SPACE_MARGIN) throw NoSpace()
                }
                out.write(buf, 0, r)
            }
        }
    }

    /** Only an actual copy requires additional space for the entire ROM. */
    private fun copyAtomically(s: InputStream, dst: File, limit: Long, ctx: Ctx) {
        if (romDir.usableSpace < limit + SPACE_MARGIN) throw NoSpace()
        val part = ctx.temp(romDir, "copy-", ".part")
        copyLimited(s, part, limit, ctx)
        if (part.length() != limit) throw IOException("short ROM copy")
        if (!part.renameTo(dst)) throw IOException("rename failed")
    }

    private fun isNoSpace(e: IOException) = e.message?.contains("ENOSPC") == true || e.message?.contains("No space", ignoreCase = true) == true

    private fun extFor(p: Platform) = when (p) {
        Platform.FC -> "nes"
        Platform.GB -> "gb"
        Platform.GBC -> "gbc"
        Platform.NDS -> "nds"
        else -> "gba"
    }

    companion object {
        private val commitMutex = Mutex()
        private val swept = mutableSetOf<File>()
        private val archiveTemp = Regex("""in--?\d+\.zip|inner--?\d+\.bin""")
        private val copyTemp = Regex("""copy--?\d+\.part|[0-9a-f]{64}\.[a-z0-9]{1,8}\.part""")
        private const val SPACE_MARGIN = 16L shl 20
        private const val SPACE_CHECK_EVERY = 8L shl 20
        private const val MAX_GRANTS = 400
        private const val BUF = 1 shl 16
        /** Largest uncompressed content taken from an archive: the NDS limit (1 GiB). */
        const val MAX_EXTRACT_BYTES: Long = Platform.NDS_MAX_BYTES
        // A STORED maximum-size ROM also needs its ZIP headers and central directory.
        private const val MAX_ZIP_BYTES = MAX_EXTRACT_BYTES + (16L shl 20)
        const val MAX_ZIP_ENTRIES = 10_000
    }
}
