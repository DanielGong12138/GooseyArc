// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * D-123 §7: the separate skin-asset backup ("全部自制皮肤备份"). It extends the ".gaskin" pack instead of the full data
 * backup (whose format stays as it is): the same zip of `scheme.txt` + PNG stickers + `sha256.txt`, plus a marker
 * entry [MARK] and the whole sticker library (also stickers no layer uses). The scheme (layers, their key / body
 * target, material and its parameters) is optional: a library with no saved skin is still a valid backup.
 *
 * Larger than a single pack, so it is read as a stream: each image is checked (name, size, PNG, side) and handed to
 * `stage` one at a time (at most [MAX_FILE] in memory), hashes are compared at the end, and only a backup that passes
 * every check may be committed by the caller. A pack reader never accepts a library (the marker is an unknown name to
 * it) and this reader never accepts a pack (no marker), so neither can be restored by the wrong button.
 */
object SkinLibrary {
    const val MARK = "library.txt"
    const val MARK_TEXT = "gooseyarc-skin-library\t1\n"
    const val MAX_STICKERS = 400
    const val MAX_FILE = SkinPack.MAX_FILE
    const val MAX_TOTAL = 256L * 1024 * 1024
    const val MAX_RATIO = SkinPack.MAX_RATIO

    data class Result(val scheme: SkinScheme?, val names: List<String>)

    private fun sha(b: ByteArray) = SkinPack.sha256(b)

    /** Writes [names] (read one at a time through [bytes]) and the optional [scheme]. Its layer files must be included. */
    fun write(scheme: SkinScheme?, names: List<String>, bytes: (String) -> ByteArray?, out: OutputStream): Int {
        val list = names.distinct().sorted()
        require(list.size <= MAX_STICKERS) { "too_many_stickers" }
        require(list.all { SkinScheme.FILE.matches(it) }) { "bad_name" }
        if (scheme != null) require(scheme.layers.all { it.file in list }) { "missing image" }
        var total = 0L
        ZipOutputStream(out).use { z ->
            val sums = StringBuilder()
            fun put(n: String, b: ByteArray) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry(); sums.append(n).append('\t').append(sha(b)).append('\n') }
            put(MARK, MARK_TEXT.toByteArray())
            if (scheme != null) put(SkinPack.SCHEME, scheme.toText().toByteArray())
            for (n in list) {
                val b = bytes(n) ?: error("missing $n")
                require(SkinPack.pngSize(b) != null) { "not png: $n" }
                total += b.size; require(total <= MAX_TOTAL) { "too_large_total" }
                put(n, b)
            }
            z.putNextEntry(ZipEntry(SkinPack.SUMS)); z.write(sums.toString().toByteArray()); z.closeEntry()
        }
        return list.size
    }

    /**
     * Reads a backup of [compressedSize] bytes. Images go to [stage] as they pass the per-file checks; the caller keeps
     * them aside and commits only when this returns (any [SkinPack.Rejected] means: discard everything staged).
     */
    fun read(input: InputStream, compressedSize: Long, stage: (String, ByteArray) -> Unit): Result {
        if (compressedSize <= 0 || compressedSize > MAX_TOTAL) throw SkinPack.Rejected("pack_size")
        val hashes = LinkedHashMap<String, String>()
        var mark: ByteArray? = null; var schemeText: ByteArray? = null; var sums: ByteArray? = null
        var total = 0L
        try {
            ZipInputStream(input).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val n = e.name
                    if (e.isDirectory || n.contains('/') || n.contains('\\') || n.contains("..") || n.startsWith(".")) throw SkinPack.Rejected("bad_path")
                    val special = n == MARK || n == SkinPack.SCHEME || n == SkinPack.SUMS
                    if (!special && !SkinScheme.FILE.matches(n)) throw SkinPack.Rejected("bad_name")
                    if (n in hashes || (n == MARK && mark != null) || (n == SkinPack.SCHEME && schemeText != null) || (n == SkinPack.SUMS && sums != null)) throw SkinPack.Rejected("duplicate")
                    if (!special && hashes.size >= MAX_STICKERS) throw SkinPack.Rejected("too_many_files")
                    val b = readLimited(z, minOf(if (special) SkinScheme.MAX_TEXT.toLong() * 8 else MAX_FILE, MAX_TOTAL - total))
                    total += b.size
                    if (e.compressedSize > 0 && b.size / e.compressedSize.toDouble() > MAX_RATIO) throw SkinPack.Rejected("ratio")
                    when (n) {
                        MARK -> mark = b
                        SkinPack.SCHEME -> schemeText = b
                        SkinPack.SUMS -> sums = b
                        else -> {
                            val (w, h) = SkinPack.pngSize(b) ?: throw SkinPack.Rejected("not_png")
                            if (w < 1 || h < 1 || w > SkinPack.MAX_SIDE || h > SkinPack.MAX_SIDE) throw SkinPack.Rejected("image_size")
                            hashes[n] = sha(b)
                            stage(n, b)
                        }
                    }
                }
            }
        } catch (x: SkinPack.Rejected) { throw x } catch (x: Exception) { throw SkinPack.Rejected("corrupt") }
        if (total.toDouble() / compressedSize > MAX_RATIO) throw SkinPack.Rejected("ratio")
        val m = mark ?: throw SkinPack.Rejected("not_library")
        if (m.toString(Charsets.UTF_8) != MARK_TEXT) throw SkinPack.Rejected("library_version")
        val declared = (sums ?: throw SkinPack.Rejected("no_sums")).toString(Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }
            .associate { l -> l.split('\t').let { if (it.size != 2) throw SkinPack.Rejected("bad_sums"); it[0] to it[1] } }
        val expected = HashMap(hashes); expected[MARK] = sha(m); schemeText?.let { expected[SkinPack.SCHEME] = sha(it) }
        if (declared.keys != expected.keys) throw SkinPack.Rejected("bad_sums")
        for ((n, h) in expected) if (declared[n] != h) throw SkinPack.Rejected("hash")
        val scheme = schemeText?.let { t -> try { SkinScheme.parse(t.toString(Charsets.UTF_8)) } catch (x: SkinScheme.Invalid) { throw SkinPack.Rejected("scheme_" + x.reason) } }
        if (scheme != null && !scheme.layers.all { it.file in hashes }) throw SkinPack.Rejected("missing_file")
        return Result(scheme, hashes.keys.toList())
    }

    private fun readLimited(i: InputStream, limit: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(16 * 1024)
        while (true) {
            val r = i.read(buf); if (r < 0) break
            out.write(buf, 0, r)
            if (out.size() > limit) throw SkinPack.Rejected(if (limit < MAX_FILE) "too_large_total" else "too_large_file")
        }
        return out.toByteArray()
    }

}
