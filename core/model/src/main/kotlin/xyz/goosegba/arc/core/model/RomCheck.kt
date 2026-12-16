// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.CRC32

/**
 * E6-D (X-TOOL-07): ROM check of a file the player picks. One streaming pass (fixed 1 MiB buffer, memory does not
 * grow with the file): size, SHA-256 and CRC32 of the whole file, and the header fields the platforms define.
 * It never claims a file is genuine or unmodified: there is no built-in reference database (E6_PLAN §5); it only says
 * whether the file's own header checks agree with its contents.
 */
object RomCheck {
    data class Header(
        val platform: Platform?, val title: String?, val gameCode: String?, val maker: String?, val version: Int?,
        /** The header's own checksum (GBA complement, GB header checksum, NDS header CRC-16). */
        val headerCheckOk: Boolean?,
    )

    data class Report(
        val name: String, val size: Long, val sha256: String, val crc32: String, val header: Header,
        /** GB / GBC only: the global checksum over the whole file (null = not defined for the platform). */
        val globalCheckOk: Boolean?,
        /** Size is not a power of two or a multiple of 1 MiB (often a trimmed or padded dump; not an error by itself). */
        val unusualSize: Boolean,
    )

    class Cancelled : RuntimeException()

    fun header(h: ByteArray, size: Long): Header {
        val id = RomIdentify.identify(h, size, null, trustExtension = false, fcEnabled = true)
        return when {
            id?.platform == Platform.FC -> Header(Platform.FC, null, null, null, null, null)
            RomIdentify.isGba(h) -> Header(id?.platform, text(h, 0xA0, 12), text(h, 0xAC, 4), text(h, 0xB0, 2), u8(h, 0xBC), true)
            RomIdentify.isNds(h) -> Header(Platform.NDS, text(h, 0x00, 12), text(h, 0x0C, 4), text(h, 0x10, 2), u8(h, 0x1E), true)
            RomIdentify.isGb(h) -> Header(id?.platform, text(h, 0x134, if (id?.platform == Platform.GBC) 11 else 16), null,
                text(h, 0x144, 2)?.takeIf { u8(h, 0x14B) == 0x33 } ?: u8(h, 0x14B)?.let { "%02X".format(it) }, u8(h, 0x14C), true)
            else -> Header(null, null, null, null, null, if (h.size >= 0x160) false else null)
        }
    }

    /**
     * Reads [input] to the end. [progress] gets the bytes read so far (at most every 4 MiB); [cancelled] is asked before
     * every read (D-133 RC-01: at most one buffer after a cancel, not up to 4 MiB) and stops the check with [Cancelled].
     */
    fun check(name: String, input: InputStream, progress: (Long) -> Unit = {}, cancelled: () -> Boolean = { false }): Report {
        val sha = MessageDigest.getInstance("SHA-256"); val crc = CRC32()
        val buf = ByteArray(1 shl 20)
        val head = ByteArray(RomIdentify.HEADER_BYTES); var headLen = 0
        var size = 0L; var nextReport = 0L
        var gbSum = 0L; var gbStored = -1
        while (true) {
            if (cancelled()) throw Cancelled()
            val n = input.read(buf)
            if (n < 0) break
            if (n == 0) continue
            sha.update(buf, 0, n); crc.update(buf, 0, n)
            if (headLen < head.size) { val k = minOf(n, head.size - headLen); System.arraycopy(buf, 0, head, headLen, k); headLen += k }
            // the GB global checksum is only summed while the header may still be a GB one (no per-byte cost for GBA / NDS)
            val gbMaybe = headLen < 0x150 || RomIdentify.isGb(head)
            if (gbMaybe) for (i in 0 until n) {
                val at = size + i
                val b = buf[i].toInt() and 0xFF
                if (at == 0x14EL) gbStored = b shl 8 else if (at == 0x14FL) gbStored = gbStored or b else gbSum += b
            }
            size += n
            if (size >= nextReport) { progress(size); nextReport = size + (4L shl 20) }
        }
        progress(size)
        val h = header(head.copyOf(headLen), size)
        val gb = h.platform == Platform.GB || h.platform == Platform.GBC
        return Report(
            name, size, sha.digest().joinToString("") { "%02x".format(it) }, "%08x".format(crc.value), h,
            if (gb && gbStored >= 0) (gbSum and 0xFFFF).toInt() == gbStored else null,
            h.platform != Platform.FC && (size <= 0 || !(size and (size - 1) == 0L || size % (1L shl 20) == 0L)),
        )
    }

    /**
     * D-133 RC-01 / RC-02: one check run of the ROM check page. [open] opens the player's file read only (the file is
     * never written). [cancel] may be called from any thread (cancel button, leaving the page): it marks the run and
     * closes the stream, which also ends a read blocked in a slow document provider. [execute] always closes the stream
     * it opened and tells the three endings apart: a report, a cancel (also an I/O error caused by the cancel's close),
     * or a real failure (reported, with its error).
     */
    class Run(private val open: () -> InputStream) {
        sealed interface Outcome {
            data class Done(val report: Report) : Outcome
            data object Cancelled : Outcome
            data class Failed(val error: Exception) : Outcome
        }

        @Volatile var cancelled = false
            private set
        /** True once the stream this run opened is closed again (or none was opened). */
        @Volatile var closed = false
            private set
        @Volatile private var stream: InputStream? = null

        fun cancel() {
            cancelled = true
            stream?.let { runCatching { it.close() } }
        }

        fun execute(name: String, progress: (Long) -> Unit = {}): Outcome {
            if (cancelled) { closed = true; return Outcome.Cancelled }
            val s = try { open() } catch (e: Exception) { closed = true; return if (cancelled) Outcome.Cancelled else Outcome.Failed(e) }
            stream = s
            try {
                // a cancel that came between open() and the line above found no stream to close
                if (cancelled) return Outcome.Cancelled
                return Outcome.Done(check(name, s, progress, cancelled = { cancelled }))
            } catch (_: RomCheck.Cancelled) {
                return Outcome.Cancelled
            } catch (e: Exception) {
                return if (cancelled) Outcome.Cancelled else Outcome.Failed(e)
            } finally {
                runCatching { s.close() }
                stream = null; closed = true
            }
        }
    }

    /** Plain-text report for "导出报告" (Reports/ folder, owner B-3). [labels] are the page's own words. */
    fun text(r: Report, labels: Map<String, String>, time: String): String = buildString {
        fun line(k: String, v: Any?) { append(labels[k] ?: k).append(": ").append(v ?: "—").append('\n') }
        append("GooseyArc ROM check · ").append(time).append('\n')
        line("name", r.name); line("size", r.size); line("platform", r.header.platform?.name)
        line("title", r.header.title); line("gameCode", r.header.gameCode); line("maker", r.header.maker); line("version", r.header.version)
        line("headerCheck", r.header.headerCheckOk); line("globalCheck", r.globalCheckOk)
        line("sha256", r.sha256); line("crc32", r.crc32)
        append(labels["note"] ?: "").append('\n')
    }

    private fun u8(h: ByteArray, at: Int): Int? = if (h.size > at) h[at].toInt() and 0xFF else null
    private fun text(h: ByteArray, at: Int, n: Int): String? {
        if (h.size < at + n) return null
        val s = String(h, at, n, Charsets.US_ASCII).trimEnd('\u0000', ' ')
        return s.takeIf { it.isNotEmpty() && it.all { c -> c.code in 0x20..0x7E } }
    }
}
