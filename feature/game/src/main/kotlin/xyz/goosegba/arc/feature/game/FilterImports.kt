// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import android.util.AtomicFile
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.UTFDataFormatException
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class ImportedFilter(val id: String, val name: String, val isShader: Boolean)
internal fun ImportedEffect.canCommitEnable(owner: Job?) = owner?.isActive != false && forFrame() != null

data class FilterScan(
    val imported: List<ImportedFilter>, val skipped: Int, val limited: Boolean,
    // Alternate file labels for the affected entries. Never change a stored name or
    // let an alias become a key for preview, permission, selection or removal.
    val aliases: Map<String, List<String>> = emptyMap(),
)

// Keep recent aliases first. The same data can be imported under arbitrarily
// many names, so retaining them must not bypass the library size limits.
private const val MAX_FILTER_ALIASES = 64
internal fun filterAliases(new: List<String>, saved: List<String>): List<String> =
    (new.asSequence() + saved.asSequence()).filter { name ->
        name.length in 1..80 && name.isNotBlank() && name.none {
            it == '/' || it == '\\' || it.isISOControl() || it.category == CharCategory.FORMAT || it.isSurrogate()
        }
    }.distinct().take(MAX_FILTER_ALIASES).toList()

// Different directories and packs can contain identically named but unrelated
// filters. Resolve against the whole library, so narrowing the search cannot
// change a preview or removal label. No provider path is retained.
internal fun List<ImportedFilter>.filterDisplayNames(): Map<String, String> = buildMap {
    for (group in groupBy { it.name.lowercase() }.values) {
        val ids = group.map { it.id }.distinct()
        var width = 8
        while (width < 64 && ids.distinctBy { it.take(width) }.size != ids.size) width += 4
        for (item in group) {
            put(item.id, if (ids.size == 1) item.name else "${item.id.take(width)} · ${item.name}")
        }
    }
}

internal fun List<ImportedFilter>.matchingFilters(
    query: String, aliases: Map<String, List<String>>,
): List<ImportedFilter> {
    // Filter packs often mix full-width and ASCII labels. Fold only their
    // printable ASCII equivalents for search, never the stored name or ID.
    fun String.foldWidth(): String {
        if (none { it in '！'..'～' }) return this
        return buildString(length) {
            for (c in this@foldWidth) append(if (c in '！'..'～') c - ('！' - '!') else c)
        }
    }
    val term = query.trim().foldWidth()
    if (term.isEmpty()) return this
    fun String.key() = filterNot { it.isWhitespace() || it == '-' || it == '_' }.lowercase()
    val key = term.key()
    fun matches(name: String) = if (key.isEmpty()) term in name.foldWidth() else key in name.foldWidth().key()
    return filter { item ->
        matches(item.name) || aliases[item.id].orEmpty().any(::matches) ||
            (term.length >= 4 && item.id.startsWith(term, ignoreCase = true))
    }
}

/** Never extract a path from an archive. Count decompressed bytes including
 * ignored entries, since getNextEntry itself would otherwise drain them. */
internal class FilterScanner(private val accept: (String, String, ByteArray) -> ImportedFilter?) {
    private companion object {
        const val MAX_ENTRIES = 4096
        const val MAX_BYTES = 64 * 1024 * 1024
        const val MAX_NESTED_BYTES = 4 * 1024 * 1024
        const val MAX_NESTING = 2
    }
    // Finish (and CRC-check) the parent member before opening its ZIP stream.
    // Share the bounded buffer instead of copying it at every level.
    private class EntryBytes : ByteArrayOutputStream() {
        fun stream() = ByteArrayInputStream(buf, 0, count)
    }

    private class Candidate(val id: String, val name: String, val priority: Int)
    private val files = ArrayList<Candidate>()
    private val found = linkedMapOf<String, ImportedFilter>()
    private val aliases = mutableMapOf<String, MutableSet<String>>()
    internal var checkActive: () -> Unit = {}
    private var bytes = 0
    private var entries = 0
    private var partial = false
    var skipped = 0
    var limited = false
    val result get() = FilterScan(found.values.toList(), skipped, limited || partial, aliases.mapValues { it.value.toList() })

    // Collect the whole bounded tree before opening archives. A large unrelated
    // ZIP in the root must not hide loose data or an APK in a subdirectory.
    private fun priority(name: String): Int {
        val lower = name.lowercase()
        return when {
            lower.substringAfterLast('.', "") in FilterFormat.extensions -> 0
            lower.endsWith(".apk") || ".apk." in lower -> 1
            lower.endsWith(".zip") || lower.substringBeforeLast('.').endsWith(".zip") &&
                lower.substringAfterLast('.').toIntOrNull() != null -> 2
            else -> -1
        }
    }

    fun addFile(id: String, name: String, mime: String? = null) {
        // A document provider can omit the extension from its display name.
        // MIME only selects a candidate. readDocument still checks the archive bytes.
        val byName = priority(name)
        val rank = if (byName >= 0) byName else when (mime?.lowercase()) {
            "application/vnd.android.package-archive" -> 1
            "application/zip", "application/x-zip-compressed" -> 2
            else -> -1
        }
        if (rank >= 0) files.add(Candidate(id, name, rank))
    }

    fun visitFiles(open: (String, String, Boolean) -> Unit) {
        files.sortBy { it.priority }
        for ((i, file) in files.withIndex()) {
            checkActive()
            if (found.size >= 128) limited = true
            if (limited) break
            open(file.id, file.name, i < files.lastIndex)
        }
    }

    fun next(): Boolean {
        checkActive()
        if (++entries > MAX_ENTRIES || found.size >= 128) limited = true
        return !limited
    }

    private fun read(
        name: String, input: InputStream, stopAt: Int = MAX_BYTES, stopEntries: Int = MAX_ENTRIES, depth: Int = -1,
    ) {
        val ext = name.substringAfterLast('.', "").lowercase()
        val nested = depth >= 0 && priority(name) > 0
        val limit = when {
            nested -> if (depth < MAX_NESTING) MAX_NESTED_BYTES else 0
            ext == "shader" -> FilterFormat.SHADER_LIMIT
            else -> FilterFormat.DATA_LIMIT
        }
        val out = if (nested || ext in FilterFormat.extensions) EntryBytes() else null
        val buf = ByteArray(16384)
        var size = 0
        while (true) {
            checkActive()
            val n = input.read(buf)
            if (n < 0) break
            size += n
            bytes += n
            if (n == 0 || bytes > MAX_BYTES) { limited = true; return }
            if (bytes > stopAt) { partial = true; return }
            // Closing a loose document is safe at the first excess byte. Draining it can
            // exhaust the whole folder budget before we even get to a valid archive.
            if (depth < 0 && size > limit) { skipped++; return }
            if (size <= limit) out?.write(buf, 0, n)
        }
        if (out == null) return
        if (nested && size > limit) {
            partial = true
            return
        }
        if (size > limit || name.length > 512 ||
            name.startsWith('/') || '\\' in name || ".." in name.split('/')) {
            skipped++
            return
        }
        if (nested) {
            val member = out.stream()
            if (isZip(member)) {
                try {
                    readArchive(member, stopAt, stopEntries, depth + 1)
                } catch (_: IOException) { skipped++ }
                catch (_: IllegalArgumentException) { skipped++ }
                catch (_: SecurityException) { skipped++ }
            }
            return
        }
        val label = name.substringAfterLast('/').substringBeforeLast('.')
            .filterNot { it.isISOControl() || it.category == CharCategory.FORMAT || it.isSurrogate() }
            .trim().take(80).ifBlank { ext }
        checkActive()
        val item = accept(label, ext, out.toByteArray())
        if (item == null) { skipped++; return }
        val stored = found.getOrPut(item.id) { item }
        if (stored.name != label && stored.isShader == (ext == "shader")) {
            aliases.getOrPut(item.id) { linkedSetOf() }.add(label)
        }
    }

    private fun isZip(input: InputStream): Boolean {
        input.mark(4)
        val archive = input.read() == 80 && input.read() == 75 && input.read() == 3 && input.read() == 4
        input.reset()
        return archive
    }

    fun readDocument(name: String, raw: InputStream, more: Boolean = false) {
        val input = BufferedInputStream(raw)
        if (!isZip(input)) {
            if (name.substringAfterLast('.', "").lowercase() in FilterFormat.extensions) read(name, input)
            else skipped++
            return
        }
        // Leave room for subsequent containers. Never call nextEntry after
        // hitting the byte budget: it would drain the unfinished entry.
        val stopBytes = if (more) (MAX_BYTES + bytes) / 2 else MAX_BYTES
        val stopEntries = if (more) (MAX_ENTRIES + entries) / 2 else MAX_ENTRIES
        readArchive(input, stopBytes, stopEntries, 0)
    }

    private fun readArchive(input: InputStream, stopBytes: Int, stopEntries: Int, depth: Int) {
        // Nested members and their expanded data share the document's remaining
        // budgets, including ignored content. No path is ever extracted to disk.
        ZipInputStream(input).use { zip ->
            var opened = false
            while (!limited) {
                val entry = zip.nextEntry
                if (entry == null) {
                    // A PK local header without even one complete entry is truncated.
                    if (!opened) skipped++
                    break
                }
                opened = true
                if (stopEntries < MAX_ENTRIES && entries >= stopEntries) { partial = true; break }
                if (!next()) break
                read(entry.name, zip, stopBytes, stopEntries, depth)
                if (bytes > stopBytes) break
            }
        }
    }
}

/** A content hash is the only identifier stored in per-layout settings.
 * The private copy retains original shader comments and any licence text.
 * No document grants, source paths, ZIPs or APK executable contents are retained. */
object FilterImports {
    private const val MAX_COUNT = 128
    private val loaded = ImportedEffect.Loaded()
    private val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)
    internal val revision: kotlinx.coroutines.flow.StateFlow<Long> get() = changes
    // Refresh disambiguated names without restarting a running shader on unrelated imports.
    private val libraryChanges = kotlinx.coroutines.flow.MutableStateFlow(0L)
    internal val libraryRevision: kotlinx.coroutines.flow.StateFlow<Long> get() = libraryChanges
    private val safe = Regex("[a-f0-9]{64}")
    private fun root(context: Context) = File(context.noBackupFilesDir, "display-filters")
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
    private fun files(dir: File) = dir.listFiles().orEmpty().filter { it.name.matches(safe) && it.isFile }
    // Only a malformed or incomplete envelope can be replaced on reimport.
    // Propagate storage errors and format-parser failures without changing the file.
    internal fun readRecord(id: String, input: DataInputStream, data: Boolean): Pair<ImportedFilter, ImportedEffect?>? {
        try {
            val ext = input.readUTF()
            val name = input.readUTF()
            if (ext !in FilterFormat.extensions || name.length !in 1..80) return null
            val item = ImportedFilter(id, name, ext == "shader")
            if (!data) return item to null
            val count = input.readInt()
            if (count !in 1..FilterFormat.DATA_LIMIT) return null
            val bytes = ByteArray(count)
            input.readFully(bytes)
            if (input.read() != -1 || digest(bytes) != id) return null
            return item to FilterFormat.parse(id, ext, bytes)
        } catch (_: EOFException) { return null }
        catch (_: UTFDataFormatException) { return null }
    }

    private fun record(file: File, data: Boolean) = DataInputStream(AtomicFile(file).openRead().buffered())
        .use { readRecord(file.name, it, data) }
    private fun read(file: File, data: Boolean) = record(file, data) ?: throw IOException("Damaged filter")

    @Synchronized
    private fun store(dir: File, label: String, ext: String, data: ByteArray): ImportedFilter? {
        val id = digest(data)
        val file = File(dir, id)
        val repair = file.isFile
        val shader = ext == "shader"
        if (repair) record(file, true)?.let { return it.first.takeIf { item -> item.isShader == shader } }
        val saved = files(dir).filterNot { it == file }
        if (saved.size >= MAX_COUNT || saved.sumOf { it.length() } + data.size > 32 * 1024 * 1024) return null
        FilterFormat.parse(id, ext, data)
        val previous = if (repair) record(file, false)?.first else null
        val item = previous?.takeIf { it.isShader == shader } ?: ImportedFilter(id, label, shader)
        val marker = consent(dir, id)
        if (marker.exists()) {
            AtomicFile(marker).delete()
            if (marker.exists()) return null
        }
        if (repair) loaded.revoke(id)
        writeAtomic(file) {
            writeUTF(ext)
            writeUTF(item.name)
            writeInt(data.size)
            write(data)
        }
        if (repair) changes.value++
        return item
    }

    private fun writeAtomic(file: File, write: DataOutputStream.() -> Unit) {
        val target = AtomicFile(file)
        val stream = target.startWrite()
        try {
            DataOutputStream(stream).apply(write).flush()
            target.finishWrite(stream)
        } catch (e: Exception) {
            target.failWrite(stream)
            throw e
        }
    }

    // Optional metadata lives beside the unmodified payload, never in an allow-* marker.
    private fun namesFile(dir: File, id: String) = File(dir, "names-$id")
    private fun readNames(file: File): List<String> {
        if (file.length() !in 1L..16_384L) return emptyList()
        return try {
            DataInputStream(AtomicFile(file).openRead().buffered()).use { input ->
                val count = input.readUnsignedByte()
                if (count > MAX_FILTER_ALIASES) return emptyList()
                filterAliases(List(count) { input.readUTF() }, emptyList())
            }
        } catch (_: IOException) { emptyList() }
    }

    @Synchronized
    internal fun storedAliases(context: Context, items: List<ImportedFilter>): Map<String, List<String>> {
        val dir = root(context)
        return buildMap {
            for (item in items) if (safe.matches(item.id)) {
                val names = readNames(namesFile(dir, item.id))
                if (names.isNotEmpty()) put(item.id, names)
            }
        }
    }

    @Synchronized
    private fun rememberAliases(dir: File, scan: FilterScan): FilterScan {
        if (scan.imported.isNotEmpty()) libraryChanges.value++
        if (scan.aliases.isEmpty()) return scan
        var limited = scan.limited
        val merged = scan.aliases.mapValues { (id, added) ->
            val file = namesFile(dir, id)
            val saved = readNames(file)
            val names = filterAliases(added, saved)
            if (names != saved && File(dir, id).isFile) {
                try {
                    writeAtomic(file) {
                        writeByte(names.size)
                        names.forEach(::writeUTF)
                    }
                } catch (_: IOException) { limited = true }
            }
            if (added.size > names.size) limited = true
            names
        }
        return scan.copy(aliases = merged, limited = limited)
    }

    @Synchronized
    fun list(context: Context): List<ImportedFilter> = files(root(context)).mapNotNull {
        try { read(it, false).first } catch (_: Exception) { null }
    }.sortedBy { it.name.lowercase() }

    private fun consent(dir: File, id: String) = File(dir, "allow-" + id)

    @Synchronized
    fun load(context: Context, id: String): ImportedEffect? {
        if (!safe.matches(id)) return null
        val dir = root(context)
        return try {
            read(File(dir, id), true).second?.takeIf { it.shader == null || consent(dir, id).isFile }
                ?.also(loaded::track)
        } catch (_: Exception) { null }
    }

    /** Check both the digest and stored type. A one-frame preview never creates an allow-* marker. */
    @Synchronized
    internal fun forPreview(context: Context, item: ImportedFilter, allowShader: Boolean): ImportedEffect? {
        if (!safe.matches(item.id) || item.isShader && !allowShader) return null
        val (stored, effect) = read(File(root(context), item.id), true)
        return effect?.takeIf { stored == item && (allowShader || it.shader == null) }
    }

    fun enable(context: Context, item: ImportedFilter, owner: Job? = null): Boolean {
        if (!safe.matches(item.id) || owner?.isActive == false) return false
        val dir = root(context)
        val file = File(dir, item.id)
        return try {
            val effect = synchronized(this) {
                val (stored, candidate) = read(file, true)
                if (item != stored || candidate == null) return false
                // Removal or repair must invalidate a pending check too, even
                // if the exact same content is reimported before GL returns.
                candidate.also(loaded::track)
            }
            val pass = effect.shader
            if (pass != null && !ImportedGl().use { it.check(pass) }) return false
            synchronized(this) {
                if (!effect.canCommitEnable(owner)) return false
                val permission = consent(dir, item.id)
                if (!file.isFile || pass != null && !permission.isFile && !permission.createNewFile()) return false
                changes.value++
                true
            }
        } catch (_: Exception) { false }
    }

    @Synchronized
    fun remove(context: Context, item: ImportedFilter): Boolean {
        if (!safe.matches(item.id)) return false
        val dir = root(context)
        val allow = consent(dir, item.id)
        if (allow.exists() && !allow.delete()) return false
        val file = File(dir, item.id)
        AtomicFile(file).delete()
        val removed = !file.exists()
        val names = namesFile(dir, item.id)
        if (removed && names.exists()) AtomicFile(names).delete()
        // A shader has lost its permission even if removal of the data failed.
        if (removed || item.isShader) loaded.revoke(item.id)
        if (removed) libraryChanges.value++
        changes.value++
        return removed
    }

    suspend fun scan(context: Context, uri: Uri): FilterScan {
        val resolver = context.contentResolver
        return scanDocuments(root(context), uri,
            { u, cols -> resolver.query(u, cols, null, null, null) }, resolver::openInputStream)
    }

    internal suspend fun scanDocuments(
        dir: File, uri: Uri, query: (Uri, Array<String>) -> android.database.Cursor?,
        readOnly: (Uri) -> InputStream?,
    ): FilterScan {
        require(uri.scheme == "content")
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("Storage unavailable")
        val scanner = FilterScanner { label, ext, data ->
            try { store(dir, label, ext, data) } catch (_: Exception) { null }
        }
        val job = currentCoroutineContext()
        scanner.checkActive = { job.ensureActive() }
        fun open(file: Uri, name: String, more: Boolean = false) {
            job.ensureActive()
            try {
                val input = readOnly(file) ?: throw IOException()
                input.use { scanner.readDocument(name, it, more) }
            } catch (_: IOException) { scanner.skipped++ }
            catch (_: IllegalArgumentException) { scanner.skipped++ }
            catch (_: SecurityException) { scanner.skipped++ }
        }
        if (!DocumentsContract.isTreeUri(uri)) {
            val name = query(uri, arrayOf(OpenableColumns.DISPLAY_NAME))
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
            open(uri, name ?: uri.lastPathSegment.orEmpty().substringAfterLast('/'))
        } else {
            val queue = ArrayDeque<Pair<String, Int>>()
            val seen = hashSetOf<String>()
            queue.addLast(DocumentsContract.getTreeDocumentId(uri) to 0)
            val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
            var documents = 0
            while (documents <= 4096 && queue.isNotEmpty()) {
                job.ensureActive()
                val (parent, depth) = queue.removeFirst()
                if (!seen.add(parent)) continue
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, parent)
                // A listed folder can disappear before this breadth-first scan reaches it.
                // Skip just that provider entry, as we already do for unavailable files.
                val cursor = try {
                    query(children, columns)
                } catch (_: SecurityException) { null }
                catch (_: IOException) { null }
                catch (_: IllegalArgumentException) { null }
                if (cursor == null) { scanner.skipped++; continue }
                cursor.use {
                    while (it.moveToNext()) {
                        job.ensureActive()
                        if (++documents > 4096) break
                        val id = it.getString(0) ?: continue
                        val mime = it.getString(2)
                        if (mime == Document.MIME_TYPE_DIR) {
                            if (depth < 12) queue.addLast(id to (depth + 1)) else scanner.skipped++
                        } else {
                            val name = it.getString(1) ?: id.substringAfterLast('/')
                            scanner.addFile(id, name, mime)
                        }
                    }
                }
            }
            scanner.visitFiles { id, name, more ->
                open(DocumentsContract.buildDocumentUriUsingTree(uri, id), name, more)
            }
            if (documents > 4096) scanner.limited = true
        }
        return rememberAliases(dir, scanner.result)
    }
}
