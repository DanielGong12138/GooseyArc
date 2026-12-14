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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.database.GameDao
import xyz.goosegba.arc.core.database.GameEntity
import xyz.goosegba.arc.core.database.GamePrefsEntity
import xyz.goosegba.arc.core.database.ScanFolderEntity
import xyz.goosegba.arc.core.model.ImportRejection
import xyz.goosegba.arc.core.model.ImportRules
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.RomIdentify
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** Result of one import run (F-IMP-07). */
data class ImportReport(
    val total: Int,
    val added: List<Added>,
    val already: List<String>,
    val failed: List<Failed>,
    /** F-IMP-06: GBA files whose bytes past 64 MiB hold real data (only the first 64 MiB are used). */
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
 * - Identity = SHA-256 of the ROM content (GBA: first 64 MiB), so a renamed file is the same game and
 *   a game removed earlier gets its favourite / cover / saves back on re-import (F-IMP-05, F-LIB-13).
 * - Folder scans accept only files whose cartridge header is recognised (F-IMP-02).
 * - Safety (UI batch 3 follow-up): archive entries are never written under their own names (no path
 *   traversal); extraction stops at [MAX_EXTRACT_BYTES] and archives with more than [MAX_ZIP_ENTRIES]
 *   entries are refused (zip bombs); free space is checked before and during copies; damaged archives
 *   get their own message; every file goes to a temporary name first and is renamed only when
 *   complete, and a failed database write removes the copy again; cancelling stops between buffers and
 *   leaves no temporary or half-written files.
 */
class RomImporter(private val context: Context, private val dao: GameDao) {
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
        // Leftovers of an import interrupted by a crash or a killed process.
        cleanTmp()
        romDir.listFiles { f -> f.name.endsWith(PART) }?.forEach { it.delete() }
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
        } finally {
            cleanTmp()
        }
        return snapshot()
    }

    /** Per-file context: cancellation + flags set while importing. */
    private class Ctx(val job: Job?, val respectRemoved: Boolean) {
        var tailData = false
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
                else -> importPlain(s, name, ext, trustExtension, ctx)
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
        }
    }

    /** The system's ZipPathValidator message ("Invalid zip entry path: …"), or ours. */
    private fun isUnsafePathRefusal(e: ZipException): Boolean =
        e.message?.let { it.contains("entry path", ignoreCase = true) || it.contains("path traversal", ignoreCase = true) } == true

    private suspend fun importPlain(s: Source, name: String, ext: String?, trustExtension: Boolean, ctx: Ctx): One {
        val header = resolver.openInputStream(s.uri)?.use { readUpTo(it, RomIdentify.HEADER_BYTES) } ?: return One.Failed(ImportRejection.READ_FAILED)
        val size = if (s.size >= 0) s.size else querySize(s.uri).takeIf { it >= 0 } ?: countBytes(s.uri, ctx)
        if (size < ImportRules.MIN_BYTES) return One.Failed(ImportRejection.TOO_SMALL)
        val id = RomIdentify.identify(header, size, ext, trustExtension) ?: return One.Failed(ImportRejection.INVALID)
        if (size > ImportRules.maxBytes(id.platform)) return One.Failed(ImportRejection.TOO_LARGE)
        val hash = resolver.openInputStream(s.uri)?.use { sha256(it, id.platform, ctx) } ?: return One.Failed(ImportRejection.READ_FAILED)
        precheckLibrary(hash, ctx)?.let { return it }

        // In place when a long-lived grant exists or can be taken; otherwise copy (F-IMP-01).
        val inPlace = s.fromTree || takeGrant(s.uri)
        val (source, owned) = if (inPlace) s.uri.toString() to false else {
            publicCopy?.invoke(id.platform, name, size) { resolver.openInputStream(s.uri) ?: throw IOException("cannot read") }
                ?.let { return insert(hash, name, id.platform, id.gameCode, size, it, owned = false) }
            if (romDir.usableSpace < size + SPACE_MARGIN) return One.Failed(ImportRejection.NO_SPACE)
            val dst = File(romDir, "$hash.${ext ?: extFor(id.platform)}")
            resolver.openInputStream(s.uri)?.use { copyAtomically(it, dst, size + 1, ctx) } ?: return One.Failed(ImportRejection.READ_FAILED)
            dst.absolutePath to true
        }
        return insert(hash, name, id.platform, id.gameCode, size, source, owned)
    }

    private suspend fun importZip(uri: Uri, name: String, trustExtension: Boolean, ctx: Ctx): One {
        // A fresh name per archive: ZipFile caches central directories by path + time stamp.
        val zipTmp = File(tmpDir, "in-${System.nanoTime()}.zip")
        resolver.openInputStream(uri)?.use { copyLimited(it, zipTmp, MAX_EXTRACT_BYTES, ctx) } ?: return One.Failed(ImportRejection.READ_FAILED)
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
            if (entries.isEmpty()) return One.Failed(ImportRejection.ZIP_NO_GAME)
            // A file with a game extension first; otherwise the largest file (F-IMP-03).
            val entry = entries.firstOrNull { ImportRules.extension(ImportRules.entryFileName(it.name)) in RomIdentify.gameExtensions }
                ?: entries.maxBy { it.size }
            // Declared size is only a hint (it can lie); the copy below enforces the real limit.
            if (entry.size > MAX_EXTRACT_BYTES) return One.Failed(ImportRejection.ARCHIVE_TOO_LARGE)
            val innerName = ImportRules.entryFileName(entry.name)
            val innerExt = ImportRules.extension(innerName)
            val out = File(tmpDir, "inner-${System.nanoTime()}.bin") // never the entry's own path (no traversal)
            try {
                z.getInputStream(entry).use { copyLimited(it, out, MAX_EXTRACT_BYTES, ctx) }
            } catch (e: TooLarge) {
                return One.Failed(ImportRejection.ARCHIVE_TOO_LARGE)
            }
            return importExtracted(out, innerName, innerExt, name, trustExtension, ctx)
        }
    }

    private suspend fun importGz(uri: Uri, name: String, trustExtension: Boolean, ctx: Ctx): One {
        val out = File(tmpDir, "inner-${System.nanoTime()}.bin")
        try {
            resolver.openInputStream(uri)?.use { GZIPInputStream(it).use { gz -> copyLimited(gz, out, MAX_EXTRACT_BYTES, ctx) } } ?: return One.Failed(ImportRejection.READ_FAILED)
        } catch (e: TooLarge) {
            return One.Failed(ImportRejection.ARCHIVE_TOO_LARGE)
        }
        val innerName = name.dropLast(3)
        return importExtracted(out, innerName, ImportRules.extension(innerName), name, trustExtension, ctx)
    }

    /** Archives are always copied into app storage (the ROM has to exist uncompressed). */
    private suspend fun importExtracted(file: File, innerName: String, innerExt: String?, outerName: String, trustExtension: Boolean, ctx: Ctx): One {
        val size = file.length()
        // An archive whose only content is not a game file reports "no game inside" (F-IMP-04).
        val gameNamed = innerExt in RomIdentify.gameExtensions
        if (size < ImportRules.MIN_BYTES) return One.Failed(if (gameNamed) ImportRejection.TOO_SMALL else ImportRejection.ZIP_NO_GAME)
        val header = file.inputStream().use { readUpTo(it, RomIdentify.HEADER_BYTES) }
        val id = RomIdentify.identify(header, size, innerExt, trustExtension)
            ?: return One.Failed(if (gameNamed) ImportRejection.INVALID else ImportRejection.ZIP_NO_GAME)
        if (size > ImportRules.maxBytes(id.platform)) return One.Failed(ImportRejection.TOO_LARGE)
        val hash = file.inputStream().use { sha256(it, id.platform, ctx) }
        precheckLibrary(hash, ctx)?.let { return it }
        val title = ImportRules.titleOf(if (gameNamed) innerName else outerName)
        val publicName = if (gameNamed) innerName else "$title.${extFor(id.platform)}"
        publicCopy?.invoke(id.platform, publicName, size) { file.inputStream() }
            ?.let { file.delete(); return insert(hash, title, id.platform, id.gameCode, size, it, owned = false, fileName = outerName) }
        if (romDir.usableSpace < size + SPACE_MARGIN) return One.Failed(ImportRejection.NO_SPACE)
        val dst = File(romDir, "$hash.${innerExt?.takeIf { it in RomIdentify.gameExtensions } ?: extFor(id.platform)}")
        if (!file.renameTo(dst)) {
            file.inputStream().use { copyAtomically(it, dst, size + 1, ctx) }
            file.delete()
        }
        return insert(hash, title, id.platform, id.gameCode, size, dst.absolutePath, owned = true, fileName = outerName)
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
            // Keep database and files consistent: no library row → no orphaned copy.
            if (owned) File(source).delete()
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
                        if (ext in RomIdentify.gameExtensions || ext in RomIdentify.archiveExtensions) {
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
        while (true) { ctx.check(); val r = s.read(buf); if (r < 0) break; n += r }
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
        while (off < n) { val r = s.read(buf, off, n - off); if (r < 0) break; off += r }
        return buf.copyOf(off)
    }

    /**
     * Streaming SHA-256 of the content; GBA only the first 64 MiB (F-IMP-06). For GBA the rest is still
     * read to find out whether it is only 0x00 / 0xFF padding ([Ctx.tailData]).
     */
    private fun sha256(s: InputStream, platform: Platform, ctx: Ctx): String {
        val md = MessageDigest.getInstance("SHA-256")
        val gba = platform == Platform.GBA || platform == Platform.GBA_EXTENDED
        val limit = if (gba) Platform.GBA_EXTENDED_MAX_BYTES else Long.MAX_VALUE
        val buf = ByteArray(BUF)
        var total = 0L
        while (total < limit) {
            ctx.check()
            val r = s.read(buf, 0, minOf(buf.size.toLong(), limit - total).toInt())
            if (r < 0) break
            md.update(buf, 0, r)
            total += r
        }
        if (gba && total >= limit) {
            while (true) {
                ctx.check()
                val r = s.read(buf)
                if (r < 0) break
                if (!ImportRules.isPadding(buf, r)) { ctx.tailData = true; break }
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Copies at most [limit] bytes; checks cancellation per buffer and free space every 8 MiB. */
    private fun copyLimited(s: InputStream, dst: File, limit: Long, ctx: Ctx) {
        dst.parentFile?.mkdirs()
        var ok = false
        try {
            FileOutputStream(dst).use { out ->
                val buf = ByteArray(BUF)
                var total = 0L
                var sinceCheck = 0L
                while (true) {
                    ctx.check()
                    val r = s.read(buf)
                    if (r < 0) break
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
            ok = true
        } finally {
            if (!ok) dst.delete()
        }
    }

    /** Writes to "<name>.part" and renames when complete: a final name never holds half a file. */
    private fun copyAtomically(s: InputStream, dst: File, limit: Long, ctx: Ctx) {
        val part = File(dst.parentFile, dst.name + PART)
        copyLimited(s, part, limit, ctx)
        if (!part.renameTo(dst)) { part.delete(); throw IOException("rename failed") }
    }

    private fun isNoSpace(e: IOException) = e.message?.contains("ENOSPC") == true || e.message?.contains("No space", ignoreCase = true) == true

    private fun extFor(p: Platform) = when (p) {
        Platform.GB -> "gb"
        Platform.GBC -> "gbc"
        Platform.NDS -> "nds"
        else -> "gba"
    }

    private fun cleanTmp() { tmpDir.listFiles()?.forEach { it.delete() } }

    companion object {
        private const val SPACE_MARGIN = 16L shl 20
        private const val SPACE_CHECK_EVERY = 8L shl 20
        private const val MAX_GRANTS = 400
        private const val BUF = 1 shl 16
        private const val PART = ".part"
        /** Largest uncompressed content taken from an archive: the NDS limit (1 GiB). */
        const val MAX_EXTRACT_BYTES: Long = Platform.NDS_MAX_BYTES
        const val MAX_ZIP_ENTRIES = 10_000
    }
}
