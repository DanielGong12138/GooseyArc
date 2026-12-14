// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data.storage

import android.content.ContentResolver
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import xyz.goosegba.arc.core.storage.PublicTree
import xyz.goosegba.arc.core.storage.RenameUnsupportedException
import xyz.goosegba.arc.core.storage.TreeEntry
import xyz.goosegba.arc.core.storage.TreeUnavailableException
import xyz.goosegba.arc.core.storage.joinPath
import xyz.goosegba.arc.core.storage.nameOf
import xyz.goosegba.arc.core.storage.parentOf
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * The player's granted GooseyArc folder through the Storage Access Framework (UNIFIED_STORAGE §3). Only the
 * system's own external-storage provider is accepted (document ids are "primary:Download/GooseyArc/…"), so a path
 * maps straight to a document id below the granted tree: no listing walk per call, and nothing outside the
 * grant can be addressed. [rootDocId] is the channel root (GooseyArc, GooseyArc/_Dev, …) inside the tree.
 */
class SafTree(private val resolver: ContentResolver, val treeUri: Uri, val rootDocId: String) : PublicTree {
    private fun docId(path: String): String {
        require(path.split('/').none { it == ".." || it == "." }) { "path escapes the tree: $path" }
        return if (path.isEmpty()) rootDocId else "$rootDocId/$path"
    }

    private fun uri(path: String): Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId(path))

    /** Public document URI of [path] (for opening a file or the folder in the system's file manager). */
    fun documentUri(path: String): Uri = uri(path)

    private inline fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: SecurityException) {
        throw TreeUnavailableException("grant lost: ${e.message}")
    } catch (e: IllegalArgumentException) {
        throw TreeUnavailableException("folder unavailable: ${e.message}")
    }

    private data class Meta(val mime: String?, val size: Long, val modified: Long)

    private fun meta(path: String): Meta? = guard {
        try {
            resolver.query(uri(path), arrayOf(Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
                if (!c.moveToFirst()) null else Meta(c.getString(0), if (c.isNull(1)) 0 else c.getLong(1), if (c.isNull(2)) 0 else c.getLong(2))
            }
        } catch (e: FileNotFoundException) {
            null
        } catch (e: IllegalStateException) {
            null
        } catch (e: UnsupportedOperationException) {
            null
        } catch (e: IllegalArgumentException) {
            // ExternalStorageProvider reports a missing document as "Missing file for …"
            if (path.isEmpty()) throw TreeUnavailableException("root missing") else null
        }
    }

    override fun available(): Boolean = runCatching { meta("")?.mime == Document.MIME_TYPE_DIR }.getOrDefault(false)

    private fun root() { if (!available()) throw TreeUnavailableException("public folder unavailable") }

    override fun list(dir: String): List<TreeEntry>? = guard {
        root()
        val m = meta(dir) ?: return null
        if (m.mime != Document.MIME_TYPE_DIR) return null
        val out = ArrayList<TreeEntry>()
        resolver.query(
            DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId(dir)),
            arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED), null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                out += TreeEntry(name, c.getString(1) == Document.MIME_TYPE_DIR, if (c.isNull(2)) 0 else c.getLong(2), if (c.isNull(3)) 0 else c.getLong(3))
            }
        }
        out
    }

    override fun exists(path: String): Boolean { root(); return meta(path) != null }

    override fun size(path: String): Long? { root(); return meta(path)?.takeIf { it.mime != Document.MIME_TYPE_DIR }?.size }

    override fun openRead(path: String): InputStream? = guard {
        root()
        val m = meta(path) ?: return null
        if (m.mime == Document.MIME_TYPE_DIR) return null
        try { resolver.openInputStream(uri(path)) } catch (e: FileNotFoundException) { null }
    }

    override fun openWrite(path: String): OutputStream = guard {
        root()
        val target = if (meta(path) != null) uri(path) else {
            val parent = parentOf(path)
            mkdirs(parent)
            val created = DocumentsContract.createDocument(resolver, uri(parent), MIME, nameOf(path)) ?: throw IOException("cannot create $path")
            // The provider renames on a name clash ("x (1)"); a different id means the file appeared meanwhile.
            if (DocumentsContract.getDocumentId(created) != docId(path)) {
                runCatching { DocumentsContract.deleteDocument(resolver, created) }
                throw IOException("name clash while creating $path")
            }
            created
        }
        resolver.openOutputStream(target, "wt") ?: throw IOException("cannot open $path")
    }

    override fun rename(path: String, newName: String) = guard {
        root()
        val dest = joinPath(parentOf(path), newName)
        if (meta(dest) != null) throw IOException("target exists: $newName")
        // renameDocument may return a NEW document URI; paths are resolved again on every call, nothing old is reused.
        val renamed = try {
            DocumentsContract.renameDocument(resolver, uri(path), newName)
        } catch (e: UnsupportedOperationException) {
            throw RenameUnsupportedException("provider cannot rename: ${e.message}")
        } ?: throw IOException("rename failed: $path")
        if (DocumentsContract.getDocumentId(renamed) != docId(dest)) throw IOException("provider renamed $path to ${DocumentsContract.getDocumentId(renamed)}")
    }

    override fun delete(path: String): Boolean = guard {
        root()
        if (path.isEmpty()) throw IOException("refusing to delete the root")
        if (meta(path) == null) return false
        DocumentsContract.deleteDocument(resolver, uri(path))
    }

    override fun mkdirs(dir: String): Unit = guard {
        if (dir.isEmpty()) { root(); return }
        val m = meta(dir)
        if (m != null) { if (m.mime != Document.MIME_TYPE_DIR) throw IOException("not a folder: $dir"); return }
        mkdirs(parentOf(dir))
        val created = DocumentsContract.createDocument(resolver, uri(parentOf(dir)), Document.MIME_TYPE_DIR, nameOf(dir))
            ?: throw IOException("cannot create folder $dir")
        if (DocumentsContract.getDocumentId(created) != docId(dir)) {
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            throw IOException("name clash while creating folder $dir")
        }
    }

    override fun freeBytes(): Long? = runCatching {
        @Suppress("DEPRECATION") StatFs(Environment.getExternalStorageDirectory().path).availableBytes
    }.getOrNull()

    companion object {
        const val AUTHORITY = "com.android.externalstorage.documents"
        /** Generic type: the provider never appends an extension to the given name for it. */
        const val MIME = "application/octet-stream"
    }
}
