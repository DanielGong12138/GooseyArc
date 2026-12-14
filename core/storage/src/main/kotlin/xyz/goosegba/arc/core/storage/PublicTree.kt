// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.storage

import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** One entry of a public folder listing. */
data class TreeEntry(val name: String, val isDir: Boolean, val size: Long, val lastModified: Long)

/** The public folder is gone or no longer granted (moved, renamed, deleted, permission revoked). */
class TreeUnavailableException(message: String) : IOException(message)

/** A file in the public folder is larger than the reader allows (X-STORE-13). */
class TooLargeException(message: String) : IOException(message)

/**
 * The player's GooseyArc folder (or the channel sub-folder `_Dev`, `_Dev/_Test/<run>`), seen through paths
 * relative to it ("Saves/GBA/Name_0123456789ab/game.sav"). On the device this is a SAF tree the player granted;
 * in JVM tests a plain directory. Writes here are NOT atomic (SAF cannot promise that): [SafeWrite] builds
 * the crash-safe replacement on top, and save data is always written atomically to private storage first.
 *
 * Every call may throw [TreeUnavailableException] when the folder disappeared or the grant was revoked.
 */
interface PublicTree {
    /** True when the root folder can be reached right now. */
    fun available(): Boolean

    /** Children of [dir] ("" = root), or null when [dir] does not exist. */
    fun list(dir: String): List<TreeEntry>?

    fun exists(path: String): Boolean

    fun size(path: String): Long?

    /** Opens [path] for reading, null when it does not exist. */
    fun openRead(path: String): InputStream?

    /** Creates or truncates [path] (parent folders are created). The stream is synced when closed. */
    fun openWrite(path: String): OutputStream

    /** Contents of [path], null when it does not exist. Refuses files larger than [max] bytes. */
    fun read(path: String, max: Long): ByteArray? {
        size(path)?.let { if (it > max) throw TooLargeException("${nameOf(path)} is larger than $max bytes") }
        val s = openRead(path) ?: return null
        return s.use { readLimited(it, max) }
    }

    /** Creates or truncates [path] and writes [bytes]. */
    fun write(path: String, bytes: ByteArray) { openWrite(path).use { it.write(bytes) } }

    /** Renames [path] inside its folder. [newName] must not exist yet. */
    fun rename(path: String, newName: String)

    /** Deletes a file or an empty-or-not folder. Returns false when nothing was there. */
    fun delete(path: String): Boolean

    fun mkdirs(dir: String)

    /** Free space on the volume, or null when unknown. */
    fun freeBytes(): Long?
}

/** Reads at most [max] bytes; more than that is refused. */
fun readLimited(s: InputStream, max: Long): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = s.read(buf)
        if (n < 0) break
        total += n
        if (total > max) throw TooLargeException("larger than $max bytes")
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** Joins path parts with '/', ignoring empty ones. */
fun joinPath(vararg parts: String): String = parts.filter { it.isNotEmpty() }.joinToString("/")

fun parentOf(path: String): String = path.substringBeforeLast('/', "")
fun nameOf(path: String): String = path.substringAfterLast('/')

/** [PublicTree] over a local directory: JVM tests, and the shape every device implementation must match. */
class FileTree(val root: File, private val free: () -> Long? = { root.usableSpace }) : PublicTree {
    /** Test hook: simulates a revoked grant / deleted folder. */
    @Volatile var revoked = false

    private fun f(path: String): File {
        require(!path.split('/').any { it == ".." }) { "path escapes the tree: $path" }
        return if (path.isEmpty()) root else File(root, path)
    }

    private fun check() {
        if (revoked || !root.isDirectory) throw TreeUnavailableException("public folder unavailable: $root")
    }

    override fun available() = !revoked && root.isDirectory

    override fun list(dir: String): List<TreeEntry>? {
        check()
        val d = f(dir)
        if (!d.isDirectory) return null
        return d.listFiles()?.map { TreeEntry(it.name, it.isDirectory, if (it.isFile) it.length() else 0, it.lastModified()) }.orEmpty()
    }

    override fun exists(path: String): Boolean { check(); return f(path).exists() }

    override fun size(path: String): Long? { check(); return f(path).takeIf { it.isFile }?.length() }

    override fun openRead(path: String): InputStream? {
        check()
        val file = f(path)
        return if (file.isFile) file.inputStream() else null
    }

    override fun openWrite(path: String): OutputStream {
        check()
        val file = f(path)
        file.parentFile?.mkdirs()
        val out = FileOutputStream(file)
        return object : FilterOutputStream(out) {
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            override fun close() { out.flush(); out.fd.sync(); out.close() }
        }
    }

    override fun rename(path: String, newName: String) {
        check()
        val from = f(path)
        val to = File(from.parentFile, newName)
        if (to.exists()) throw IOException("target exists: $newName")
        if (!from.renameTo(to)) throw IOException("rename failed: $path -> $newName")
    }

    override fun delete(path: String): Boolean { check(); val x = f(path); return x.exists() && x.deleteRecursively() }

    override fun mkdirs(dir: String) { check(); f(dir).mkdirs() }

    override fun freeBytes(): Long? = free()
}
