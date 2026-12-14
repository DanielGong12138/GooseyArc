// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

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
    val archiveExtensions = setOf("zip", "gz")

    data class Result(val platform: Platform, val gameCode: String?, val byHeader: Boolean)

    /**
     * @param header first [HEADER_BYTES] bytes (fewer for tiny files)
     * @param size full ROM size in bytes
     * @param ext lower-case extension of the (inner) file name, or null
     * @param trustExtension user picked the file themselves: a known extension is accepted even when
     *        the header is not recognised (F-IMP-01). Folder scans pass false (F-IMP-02).
     */
    fun identify(header: ByteArray, size: Long, ext: String?, trustExtension: Boolean): Result? {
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

    /** Largest accepted image per platform. GBA files above 64 MiB are accepted; only the first 64 MiB are used (F-IMP-06). */
    fun maxBytes(p: Platform): Long = when (p) {
        Platform.GB, Platform.GBC -> 8L shl 20
        Platform.NDS -> Platform.NDS_MAX_BYTES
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
            if (e in RomIdentify.gameExtensions || e in RomIdentify.archiveExtensions) t = t.dropLast(e.length + 1) else break
        }
        return t.trim().ifEmpty { base }
    }

    /** F-IMP-06: bytes past 64 MiB that are only 0x00 / 0xFF padding can be ignored. */
    fun isPadding(tail: ByteArray, len: Int): Boolean {
        for (i in 0 until len) {
            val b = tail[i].toInt()
            if (b != 0 && b != -1) return false
        }
        return true
    }
}
