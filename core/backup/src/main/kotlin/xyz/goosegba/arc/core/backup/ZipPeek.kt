// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.backup

import java.io.File
import java.io.RandomAccessFile
import java.util.zip.Inflater

/** Positional reads of a file (a local file, or a document opened through a file descriptor). */
interface RandomRead {
    val size: Long
    /** Reads up to [len] bytes at [pos]; returns the count, -1 at the end. */
    fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int
}

/**
 * Reads only `manifest.json` of a backup through the ZIP central directory (the list of backups must not read every
 * backup in full). Nothing else of the archive is touched; a ZIP64 archive or anything unusual gives null, and the list
 * then shows the file as "需要检查" until it is opened and checked in full.
 */
object ZipPeek {
    private const val EOCD = 0x06054b50
    private const val CEN = 0x02014b50
    private const val LOC = 0x04034b50

    private fun RandomRead.fully(pos: Long, len: Int): ByteArray? {
        if (len < 0 || pos < 0 || pos + len > size) return null
        val b = ByteArray(len)
        var done = 0
        while (done < len) { val n = read(pos + done, b, done, len - done); if (n <= 0) return null; done += n }
        return b
    }

    private fun u16(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, i: Int) = (u16(b, i).toLong()) or (u16(b, i + 2).toLong() shl 16)

    fun manifestBytes(r: RandomRead, maxBytes: Long = ReadLimits().maxManifestBytes): ByteArray? {
        val tailLen = minOf(r.size, 22L + 65535).toInt()
        if (tailLen < 22) return null
        val tail = r.fully(r.size - tailLen, tailLen) ?: return null
        var e = -1
        for (i in tailLen - 22 downTo 0) if (u32(tail, i) == EOCD.toLong()) { e = i; break }
        if (e < 0) return null
        val count = u16(tail, e + 10)
        val cdSize = u32(tail, e + 12)
        val cdOff = u32(tail, e + 16)
        if (count == 0xFFFF || cdSize == 0xFFFFFFFFL || cdOff == 0xFFFFFFFFL) return null // ZIP64: not peeked
        if (cdSize > 64L * 1024 * 1024 || cdOff + cdSize > r.size) return null
        val cd = r.fully(cdOff, cdSize.toInt()) ?: return null
        var p = 0
        repeat(count) {
            if (p + 46 > cd.size || u32(cd, p) != CEN.toLong()) return null
            val method = u16(cd, p + 10)
            val csize = u32(cd, p + 20)
            val usize = u32(cd, p + 24)
            val nlen = u16(cd, p + 28); val xlen = u16(cd, p + 30); val clen = u16(cd, p + 32)
            val loc = u32(cd, p + 42)
            if (p + 46 + nlen > cd.size) return null
            val name = String(cd, p + 46, nlen, Charsets.UTF_8)
            if (name == BackupFormat.MANIFEST) {
                if (usize > maxBytes || csize > maxBytes) return null
                val lh = r.fully(loc, 30) ?: return null
                if (u32(lh, 0) != LOC.toLong()) return null
                val start = loc + 30 + u16(lh, 26) + u16(lh, 28)
                val raw = r.fully(start, csize.toInt()) ?: return null
                return when (method) {
                    0 -> raw.takeIf { it.size.toLong() == usize }
                    8 -> {
                        val inf = Inflater(true)
                        try {
                            inf.setInput(raw)
                            val out = ByteArray(usize.toInt())
                            var n = 0
                            while (n < out.size && !inf.finished()) { val k = inf.inflate(out, n, out.size - n); if (k == 0 && (inf.needsInput() || inf.needsDictionary())) break; n += k }
                            out.takeIf { n == out.size }
                        } finally { inf.end() }
                    }
                    else -> null
                }
            }
            p += 46 + nlen + xlen + clen
        }
        return null
    }

    fun manifest(r: RandomRead): Manifest? = runCatching { manifestBytes(r)?.let { Manifest.parse(it.toString(Charsets.UTF_8)) } }.getOrNull()

    fun peekFile(file: File): Manifest? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            manifest(object : RandomRead {
                override val size = raf.length()
                override fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int { raf.seek(pos); return raf.read(buf, off, len) }
            })
        }
    }.getOrNull()
}
