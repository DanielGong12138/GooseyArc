// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import java.io.InputStream

/**
 * Platform recognition and import rules (F-IMP-01 ~ F-IMP-04), written from FUNCTIONAL_SPEC only.
 *
 * Header checks use the public cartridge-header layout (fixed byte + header complement / checksum
 * / CRC). No logo bitmap or other third-party data is embedded or compared.
 */
object RomIdentify {

    /** Bytes of a file the identification needs (NDS header CRC covers 0x000..0x15D). */
    const val HEADER_BYTES = 0x200

    val gameExtensions = setOf("gba", "agb", "gb", "gbc", "nds")
    fun gameExtensions(fcEnabled: Boolean) = if (fcEnabled) gameExtensions + "nes" else gameExtensions
    val archiveExtensions = setOf("zip", "gz")

    data class Result(val platform: Platform, val gameCode: String?, val byHeader: Boolean)

    /**
     * @param header first [HEADER_BYTES] bytes (fewer for tiny files)
     * @param size full ROM size in bytes
     * @param ext lower-case extension of the (inner) file name, or null
     * @param trustExtension user picked the file themselves: a known extension is accepted even when
     *        the header is not recognised (F-IMP-01). Folder scans pass false (F-IMP-02).
     */
    fun identify(header: ByteArray, size: Long, ext: String?, trustExtension: Boolean, fcEnabled: Boolean = false): Result? {
        // An iNES image must never fall through to weaker checksums or trusted extensions.
        val nes = hasFcMagic(header)
        if (nes || ext == "nes") {
            return if (fcEnabled && nes && fcHeader(header)?.bytes == size) Result(Platform.FC, null, true) else null
        }
        val byHeader = when {
            isGba(header) -> Result(gbaPlatform(size), ascii(header, 0xAC, 4), true)
            isNds(header) -> Result(Platform.NDS, ascii(header, 0x0C, 4), true)
            isGb(header) -> {
                val cgb = header[0x143].toInt() and 0xFF
                Result(if (cgb == 0x80 || cgb == 0xC0) Platform.GBC else Platform.GB, null, true)
            }
            else -> null
        }
        if (byHeader != null) {
            // A header match that contradicts the extension still wins (the content decides).
            return byHeader
        }
        if (!trustExtension) return null
        return when (ext) {
            "gba", "agb" -> Result(gbaPlatform(size), null, false)
            "gb" -> Result(Platform.GB, null, false)
            "gbc" -> Result(Platform.GBC, null, false)
            "nds" -> Result(Platform.NDS, null, false)
            else -> null
        }
    }

    private fun gbaPlatform(size: Long) = if (size > Platform.GBA_STANDARD_MAX_BYTES) Platform.GBA_EXTENDED else Platform.GBA

    fun hasFcMagic(h: ByteArray) = h.size >= 4 && h[0] == 0x4e.toByte() && h[1] == 0x45.toByte() &&
        h[2] == 0x53.toByte() && h[3] == 0x1a.toByte()

    /** A provider may return different bytes on a second read. Validate, hash and load a single bounded image. */
    fun readFc(input: InputStream, reportedSize: Long, check: () -> Unit = {}): ByteArray? {
        fun fill(out: ByteArray, start: Int): Boolean {
            var pos = start
            while (pos < out.size) {
                check()
                val n = input.read(out, pos, minOf(out.size - pos, 65536))
                if (n <= 0) return false
                pos += n
            }
            return true
        }
        val h = ByteArray(16)
        if (!fill(h, 0) || !hasFcMagic(h)) return null
        val bytes = fcHeader(h)?.bytes ?: return null
        if (reportedSize >= 0 && reportedSize != bytes) return null
        val image = h.copyOf(bytes.toInt())
        return image.takeIf { fill(it, h.size) && input.read() == -1 }
    }

    data class FcHeader(val mapper: Int, val submapper: Int, val nes2: Boolean, val pal: Boolean,
                        val battery: Boolean, val trainer: Boolean, val prg: Int, val chr: Int) {
        val bytes: Long get() = 16L + (if (trainer) 512 else 0) + 16384L * prg + 8192L * chr
    }

    /** Match the native board table before allocating. All supported chip sizes are powers of two.
     * NES 2.0 exponent encoding is in bytes. A multiplier other than one cannot fit those boards. */
    fun fcHeader(h: ByteArray): FcHeader? {
        if (h.size < 16 || !hasFcMagic(h)) return null
        fun u(i: Int) = h[i].toInt() and 255
        val flags = u(6)
        val mapper = (flags ushr 4) or (u(7) and 0xf0)
        val nes2 = (u(7) and 15) == 8
        val sub = if (nes2) u(8) ushr 4 else 0
        val trainer = flags and 4 != 0
        val battery = flags and 2 != 0
        if (mapper != 4 && flags and 8 != 0) return null
        fun banks(count: Int, high: Int, shift: Int): Int {
            if (!nes2 || high == 0) return count
            val exp = count ushr 2
            if (high != 15 || count and 3 != 0 || exp !in shift..(shift + 5)) return -1
            return 1 shl (exp - shift)
        }
        val prg = banks(u(4), u(9) and 15, 14)
        val chr = banks(u(5), u(9) ushr 4, 13)
        if (prg.countOneBits() != 1 || chr.countOneBits() > 1) return null
        if (nes2) {
            val bf9097 = mapper == 71 && sub == 1 && prg <= 8 && u(10) == 0
            val fixedMmc1 = mapper == 1 && sub == 5 && prg == 2 && chr > 0 && u(10) == 0
            val discrete = sub in 1..2 && mapper in setOf(2, 3, 7, 11)
            if (u(8) and 15 != 0 || (sub != 0 && !bf9097 && !fixedMmc1 && !discrete)) return null
            if (battery && u(10) != 0x70 || !battery && u(10) != 7 && (trainer || u(10) != 0)) return null
            if (u(11) != (if (chr == 0) 7 else 0) || u(12) > 2 || u(13) != 0 || u(14) != 0 || u(15) > 1) return null
        } else if (u(7) and 15 != 0 || u(8) > 1 || u(9) > 1 || (10..15).any { u(it) != 0 }) return null
        val supported = when (mapper) {
            0 -> prg <= 2 && chr <= 1
            1 -> prg in 2..16 && chr <= 16
            2 -> prg in 2..16 && chr == 0
            3 -> prg <= 2 && chr in 1..4
            4 -> prg in 2..32 && chr <= 32
            7, 71 -> prg in 2..16 && chr == 0
            11 -> prg in 2..8 && chr in 1..16
            66 -> prg in 2..8 && chr in 1..4
            94, 180 -> prg in 2..8 && chr == 0
            else -> false
        }
        if (!supported) return null
        return FcHeader(mapper, sub, nes2, u(if (nes2) 12 else 9) == 1, battery, trainer, prg, chr)
    }

    /** GBA: fixed value 0x96 at 0xB2 and the header complement at 0xBD over 0xA0..0xBC. */
    fun isGba(h: ByteArray): Boolean {
        if (h.size < 0xC0) return false
        if (h[0xB2].toInt() and 0xFF != 0x96) return false
        var chk = 0
        for (i in 0xA0..0xBC) chk -= h[i].toInt() and 0xFF
        chk = (chk - 0x19) and 0xFF
        return chk == (h[0xBD].toInt() and 0xFF)
    }

    /** GB / GBC: header checksum at 0x14D over 0x134..0x14C. */
    fun isGb(h: ByteArray): Boolean {
        if (h.size < 0x150) return false
        var x = 0
        for (i in 0x134..0x14C) x = x - (h[i].toInt() and 0xFF) - 1
        return (x and 0xFF) == (h[0x14D].toInt() and 0xFF)
    }

    /** NDS: CRC-16 (poly 0xA001, init 0xFFFF) of 0x000..0x15D stored little-endian at 0x15E. */
    fun isNds(h: ByteArray): Boolean {
        if (h.size < 0x160) return false
        val stored = (h[0x15E].toInt() and 0xFF) or ((h[0x15F].toInt() and 0xFF) shl 8)
        return crc16(h, 0, 0x15E) == stored && h.copyOfRange(0, 0x15E).any { it.toInt() != 0 }
    }

    fun crc16(data: ByteArray, from: Int, len: Int): Int {
        var crc = 0xFFFF
        for (i in from until from + len) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1 }
        }
        return crc and 0xFFFF
    }

    private fun ascii(h: ByteArray, at: Int, n: Int): String? {
        if (h.size < at + n) return null
        val s = String(h, at, n, Charsets.US_ASCII)
        return s.takeIf { t -> t.all { it in 'A'..'Z' || it in '0'..'9' } }
    }
}

/** Why a file was not imported (F-IMP-04). Each maps to one sentence in the UI. */
enum class ImportRejection {
    ARCHIVE_UNSUPPORTED, SAVE_FILE, PATCH_FILE, STATE_FILE, NOT_A_GAME, TOO_SMALL,
    ZIP_NAME_UNREADABLE, ZIP_NO_GAME, INVALID, LIBRARY_FULL, NO_SPACE, NO_MEMORY, READ_FAILED,
    /** Larger than the platform allows (NDS over 1 GiB, GB / GBC over 8 MiB). */
    TOO_LARGE,
    /** The archive is damaged or truncated. */
    CORRUPT_ARCHIVE,
    /** The archive expands beyond the extraction limit (zip-bomb protection). */
    ARCHIVE_TOO_LARGE,
    /** An entry name tries to leave the extraction directory (`..`, absolute path); refused before or by the system's ZipPathValidator. */
    UNSAFE_ARCHIVE_PATH,
    /** The archive could not be read safely and the exact cause is unknown (also: too many entries). */
    ARCHIVE_UNREADABLE,
}

object ImportRules {
    /** True for archive entry names that would leave the extraction directory (D-047). */
    fun isUnsafeEntryPath(name: String): Boolean {
        val n = name.replace('\\', '/')
        if (n.startsWith("/") || Regex("^[A-Za-z]:").containsMatchIn(n)) return true
        return n.split('/').any { it == ".." }
    }

    /** Smallest real cartridge image we accept (a GB ROM is at least 32 KiB; a header alone is 0x150 bytes). */
    const val MIN_BYTES = 0x150L
    const val MAX_LIBRARY = 1000
    const val MAX_SCAN_DEPTH = 5

    private val archives = setOf("7z", "rar", "tar", "xz", "bz2", "zst", "lzh", "cab")
    private val saves = setOf("sav", "srm", "dsv", "eep", "fla", "sa1")
    private val patches = setOf("ips", "ups", "bps", "xdelta", "ppf")
    // Save-state files; the new project's own extension is still open (Q-F03), the legacy one is not used (MIGRATION_LOG #6).
    private val states = setOf("ss0", "ss1", "ss2", "ss3", "state", "st0", "mst")
    private val notGames = setOf(
        "png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "heif", "svg",
        "mp4", "mkv", "avi", "mov", "webm", "3gp", "mp3", "flac", "wav", "ogg", "m4a", "aac",
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "rtf", "html", "htm", "json", "xml",
        "apk", "apks", "xapk", "aab", "exe", "msi", "dmg", "deb",
    )

    fun extension(name: String): String? =
        name.substringAfterLast('.', "").lowercase().takeIf { it.isNotEmpty() && it.length <= 8 && it != name.lowercase() }

    /** Rejects by name/size before reading content. */
    fun precheck(name: String, size: Long): ImportRejection? {
        val ext = extension(name)
        return when {
            ext in archives -> ImportRejection.ARCHIVE_UNSUPPORTED
            ext in saves -> ImportRejection.SAVE_FILE
            ext in patches -> ImportRejection.PATCH_FILE
            ext in states -> ImportRejection.STATE_FILE
            ext in notGames -> ImportRejection.NOT_A_GAME
            // archives are measured after extraction
            ext !in RomIdentify.archiveExtensions && size in 0 until MIN_BYTES -> ImportRejection.TOO_SMALL
            else -> null
        }
    }

    /** Reject unmappable files rather than importing a truncated prefix. */
    fun maxBytes(p: Platform, header: ByteArray? = null): Long = when (p) {
        Platform.FC -> Platform.FC_MAX_BYTES
        Platform.GB, Platform.GBC -> 8L shl 20
        // mGBA selects its 26-bit Matrix mapper for M-series images larger than 32 MiB.
        Platform.GBA, Platform.GBA_EXTENDED ->
            if (header?.getOrNull(0xAC) == 'M'.code.toByte()) 64L shl 20 else Platform.GBA_EXTENDED_MAX_BYTES
        else -> Platform.NDS_MAX_BYTES
    }

    /**
     * The bare file name of an archive entry: directories, "..", drive letters and leading dots are
     * dropped. Entries are never extracted under this name; it is only used for display and the
     * extension (path-traversal safety).
     */
    fun entryFileName(entry: String): String {
        val base = entry.replace('\\', '/').substringAfterLast('/').substringAfterLast(':')
        return base.trimStart('.').trim().ifEmpty { "game" }
    }

    /** Default title = file name without extension (F-LIB-12). */
    fun titleOf(name: String): String {
        val base = name.substringAfterLast('/')
        var t = base
        for (i in 0 until 2) { // "game.gba.gz" → "game"
            val e = extension(t) ?: break
            if (e == "nes" || e in RomIdentify.gameExtensions || e in RomIdentify.archiveExtensions) t = t.dropLast(e.length + 1) else break
        }
        return t.trim().ifEmpty { base }
    }

    /** Distinguish filler bytes from data without changing the file identity. */
    fun isPadding(tail: ByteArray, len: Int): Boolean {
        for (i in 0 until len) {
            val b = tail[i].toInt()
            if (b != 0 && b != -1) return false
        }
        return true
    }
}
