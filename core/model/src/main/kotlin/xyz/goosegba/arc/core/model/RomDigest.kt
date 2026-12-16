// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Only older GBA imports used a prefix as their stable library and save key. */
class RomDigest private constructor(
    val full: String,
    val legacy: String?,
    val exact64: Boolean,
    val tailData: Boolean,
) {
    /** An exact 64 MiB image can itself be the prefix of an existing older cartridge. */
    fun storageId(owner: String?): String = when {
        legacy != null && owner == full -> legacy
        exact64 && owner != null && owner != full ->
            MessageDigest.getInstance("SHA-256").digest("gba64:$full".toByteArray()).hex()
        else -> full
    }

    companion object {
        const val PREFIX = 2 * Platform.GBA_STANDARD_MAX_BYTES

        private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

        /** The core owns this buffer. Neither keep a reference nor move its position.
         * Only large extended images need the legacy prefix and padding rules. */
        fun read(image: ByteBuffer, platform: Platform): RomDigest {
            val bytes = image.remaining().toLong()
            if (bytes !in 1L..ImportRules.maxBytes(platform)) throw IOException("invalid ROM size")
            val data = image.duplicate()
            val extended = platform == Platform.GBA_EXTENDED
            if (!extended || bytes <= PREFIX) {
                val hash = MessageDigest.getInstance("SHA-256")
                hash.update(data)
                return RomDigest(hash.digest().hex(), null, extended && bytes == PREFIX, false)
            }
            return read(object : InputStream() {
                override fun read(): Int = if (data.hasRemaining()) data.get().toInt() and 255 else -1
                override fun read(buf: ByteArray, off: Int, len: Int): Int {
                    if (len == 0) return 0
                    if (!data.hasRemaining()) return -1
                    val n = minOf(len, data.remaining())
                    data.get(buf, off, n)
                    return n
                }
            }, platform, bytes)
        }

        /** Bound the read even if a content provider misreports length. No second digest for DS or standard images. */
        fun read(input: InputStream, platform: Platform, size: Long, check: () -> Unit = {}): RomDigest {
            if (size !in 1L..ImportRules.maxBytes(platform)) throw IOException("invalid ROM size")
            val extended = platform == Platform.GBA_EXTENDED
            val hash = MessageDigest.getInstance("SHA-256")
            val prefix = if (extended && size > PREFIX) MessageDigest.getInstance("SHA-256") else null
            val buf = ByteArray(64 * 1024)
            var total = 0L
            var tail = false
            while (total < size) {
                check()
                val inPrefix = prefix != null && total < PREFIX
                val end = if (inPrefix) PREFIX else size
                val n = input.read(buf, 0, minOf(buf.size.toLong(), end - total).toInt())
                if (n <= 0) throw IOException("short ROM stream")
                hash.update(buf, 0, n)
                if (inPrefix) prefix?.update(buf, 0, n)
                else if (prefix != null && !tail && !ImportRules.isPadding(buf, n)) tail = true
                total += n
            }
            if (input.read() != -1) throw IOException("ROM grew while importing")
            return RomDigest(hash.digest().hex(), prefix?.digest()?.hex(), extended && size == PREFIX, tail)
        }
    }
}
