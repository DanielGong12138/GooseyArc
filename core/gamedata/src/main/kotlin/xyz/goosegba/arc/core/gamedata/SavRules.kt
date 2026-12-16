// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import xyz.goosegba.arc.core.model.Platform

/** GBA backup chip types the user can force (F-SAV-06). Sizes in bytes. */
enum class GbaSaveType(val bytes: Int?) {
    AUTO(null),
    SRAM_32K(32 * 1024),
    FLASH_64K(64 * 1024),
    FLASH_128K(128 * 1024),
    EEPROM_8K(8 * 1024),
    EEPROM_512(512),
    SRAM_64K(64 * 1024),
    ;

    companion object {
        fun parse(s: String?): GbaSaveType = entries.firstOrNull { it.name == s } ?: AUTO
    }
}

/** What the ROM says about its backup chip (public library ID strings), or nothing. */
enum class GbaDetected(val type: GbaSaveType?) {
    SRAM(GbaSaveType.SRAM_32K),
    FLASH_64K(GbaSaveType.FLASH_64K),
    FLASH_128K(GbaSaveType.FLASH_128K),
    /** EEPROM: 512 B or 8 KB cannot be told from the ROM; decided by the data (SAVE_SPEC §3.1). */
    EEPROM(null),
    NONE(null),
}

sealed interface SavImport {
    /** Data to store (already padded / trimmed to the game's size). */
    data class Ok(val data: ByteArray, val note: Note? = null) : SavImport
    data class Rejected(val reason: Reason, val fileBytes: Long = 0, val gameBytes: Long = 0) : SavImport

    enum class Note { RTC_REMOVED, PADDED, TRIMMED_BLANK, /** NDS: a DeSmuME save footer was removed (D-133). */ FOOTER_REMOVED }
    enum class Reason {
        /** Much larger than any battery save (> 2 MiB) — not a save. */
        NOT_A_SAVE,
        /** "存档大小为 X KB，与本游戏（Y KB）不匹配": larger and the extra part is not blank. */
        SIZE_MISMATCH,
        EMPTY,
        /**
         * NDS (D-133): the size is no power of two and no known trailer explains it, so which bytes are the chip image
         * cannot be told. Nothing is imported (never a guess that could cut meaningful data).
         */
        AMBIGUOUS,
    }
}

/** SAVE_SPEC §3: export sizes and import compatibility. Pure functions, no I/O. */
object SavRules {
    /** Anything above this is not a battery save (largest supported chip is 512 KiB on extended carts; NDS up to 1 MiB). */
    const val MAX_SAV_BYTES = 2L * 1024 * 1024

    const val FC_BATTERY_BYTES = 8 * 1024

    /** The supported FC boards expose a fixed raw battery image, with no RTC or footer. */
    fun importFcBytes(file: ByteArray, cartSize: Int?): SavImport = when {
        file.isEmpty() -> SavImport.Rejected(SavImport.Reason.EMPTY)
        cartSize != FC_BATTERY_BYTES || file.size != cartSize ->
            SavImport.Rejected(SavImport.Reason.SIZE_MISMATCH, file.size.toLong(), (cartSize ?: 0).toLong())
        else -> SavImport.Ok(file)
    }

    /** Library ID strings that GBA SDK backup libraries embed in ROMs (public, used by every emulator). */
    fun detectGba(rom: ByteArray): GbaDetected {
        fun has(s: String) = indexOf(rom, s.toByteArray(Charsets.US_ASCII)) >= 0
        return when {
            has("FLASH1M_V") -> GbaDetected.FLASH_128K
            has("FLASH512_V") || has("FLASH_V") -> GbaDetected.FLASH_64K
            has("SRAM_F_V") || has("SRAM_V") -> GbaDetected.SRAM
            has("EEPROM_V") -> GbaDetected.EEPROM
            else -> GbaDetected.NONE
        }
    }

    private fun blank(b: Byte) = b == 0x00.toByte() || b == 0xFF.toByte()
    private fun allBlank(data: ByteArray, from: Int) = (from until data.size).all { blank(data[it]) }

    /**
     * Export size (SAVE_SPEC §3.1): the size the core reported if any; otherwise inferred per platform.
     * Trimming only ever removes blank bytes — if any byte to be cut is not 0x00 / 0xFF, the whole
     * buffer is exported.
     */
    fun exportBytes(data: ByteArray, platform: Platform, coreReportedSize: Int?, gbaType: GbaSaveType, gbaDetected: GbaDetected): ByteArray {
        val wanted: Int? = coreReportedSize ?: when (platform.filterGroup) {
            Platform.GB, Platform.GBC -> {
                var end = data.size
                while (end > 0 && data[end - 1] == 0xFF.toByte()) end--
                var p = 2 * 1024
                while (p < end) p *= 2
                p
            }
            Platform.GBA -> {
                val t = if (gbaType != GbaSaveType.AUTO) gbaType else gbaDetected.type
                when {
                    t != null -> t.bytes
                    gbaDetected == GbaDetected.EEPROM -> if (allBlank(data, 512.coerceAtMost(data.size))) 512 else 8 * 1024
                    else -> null
                }
            }
            else -> null
        }
        if (wanted == null || wanted >= data.size) return data
        return if (allBlank(data, wanted)) data.copyOf(wanted) else data
    }

    /**
     * Import (SAVE_SPEC §3.2) into a game whose save buffer is [gameSize] bytes: drop an RTC record
     * some emulators append to Flash images, pad smaller files with 0xFF, accept larger files only if
     * the extra part is blank.
     */
    fun importBytes(file: ByteArray, gameSize: Int): SavImport {
        if (file.isEmpty()) return SavImport.Rejected(SavImport.Reason.EMPTY)
        if (file.size > MAX_SAV_BYTES) return SavImport.Rejected(SavImport.Reason.NOT_A_SAVE, file.size.toLong(), gameSize.toLong())
        var data = file
        var note: SavImport.Note? = null
        // RTC tail: a power-of-two image followed by a short (≤ 64 byte) record.
        val pow2 = Integer.highestOneBit(data.size)
        if (pow2 >= 512 && data.size != pow2 && data.size - pow2 <= 64) { data = data.copyOf(pow2); note = SavImport.Note.RTC_REMOVED }
        return when {
            data.size == gameSize -> SavImport.Ok(data, note)
            data.size < gameSize -> SavImport.Ok(data + ByteArray(gameSize - data.size) { 0xFF.toByte() }, note ?: SavImport.Note.PADDED)
            allBlank(data, gameSize) -> SavImport.Ok(data.copyOf(gameSize), note ?: SavImport.Note.TRIMMED_BLANK)
            else -> SavImport.Rejected(SavImport.Reason.SIZE_MISMATCH, file.size.toLong(), gameSize.toLong())
        }
    }

    /** Trailer DeSmuME appends to a raw NDS save image (`.dsv`): 122 bytes, ending in this 16-byte mark. */
    const val DESMUME_FOOTER_BYTES = 122
    private val DESMUME_MARK = "|-DESMUME SAVE-|".toByteArray(Charsets.US_ASCII)
    /** Smallest NDS backup chip (4 Kbit EEPROM). */
    const val NDS_MIN_SAV = 512

    private fun isPow2(n: Int) = n > 0 && n and (n - 1) == 0

    /**
     * NDS import (D-133 round 2) into a cartridge whose backup memory is [cartSize] bytes (null: not known yet, the
     * game has not run on this device). Rules, in order:
     * 1. empty → [SavImport.Reason.EMPTY]; above [MAX_SAV_BYTES] → [SavImport.Reason.NOT_A_SAVE];
     * 2. a DeSmuME trailer (122 bytes ending in its mark) is removed when what stays is a power of two ≥ 512 B
     *    ([SavImport.Note.FOOTER_REMOVED]); with the mark but another size → [SavImport.Reason.AMBIGUOUS];
     * 3. any other size that is no power of two ≥ 512 B → [SavImport.Reason.AMBIGUOUS] (unknown header or trailer:
     *    the chip image cannot be located, so nothing is cut);
     * 4. size unknown → the image as it is; equal → as it is; smaller → padded with 0xFF (the erased state of NDS
     *    EEPROM / FLASH) to the cartridge size ([SavImport.Note.PADDED]); larger → only if every byte past the
     *    cartridge size is 0x00 / 0xFF ([SavImport.Note.TRIMMED_BLANK]), else [SavImport.Reason.SIZE_MISMATCH].
     * The caller backs up the current SAV before writing (BackupSource.BEFORE_IMPORT).
     */
    fun importNdsBytes(file: ByteArray, cartSize: Int?): SavImport {
        if (file.isEmpty()) return SavImport.Rejected(SavImport.Reason.EMPTY)
        if (file.size > MAX_SAV_BYTES) return SavImport.Rejected(SavImport.Reason.NOT_A_SAVE, file.size.toLong(), (cartSize ?: 0).toLong())
        var data = file
        var note: SavImport.Note? = null
        val marked = file.size >= DESMUME_MARK.size &&
            file.copyOfRange(file.size - DESMUME_MARK.size, file.size).contentEquals(DESMUME_MARK)
        if (marked) {
            val body = file.size - DESMUME_FOOTER_BYTES
            if (body < NDS_MIN_SAV || !isPow2(body)) return SavImport.Rejected(SavImport.Reason.AMBIGUOUS, file.size.toLong(), (cartSize ?: 0).toLong())
            data = file.copyOf(body); note = SavImport.Note.FOOTER_REMOVED
        }
        if (data.size < NDS_MIN_SAV || !isPow2(data.size)) return SavImport.Rejected(SavImport.Reason.AMBIGUOUS, file.size.toLong(), (cartSize ?: 0).toLong())
        return when {
            cartSize == null || cartSize <= 0 || data.size == cartSize -> SavImport.Ok(data, note)
            data.size < cartSize -> SavImport.Ok(data + ByteArray(cartSize - data.size) { 0xFF.toByte() }, note ?: SavImport.Note.PADDED)
            allBlank(data, cartSize) -> SavImport.Ok(data.copyOf(cartSize), note ?: SavImport.Note.TRIMMED_BLANK)
            else -> SavImport.Rejected(SavImport.Reason.SIZE_MISMATCH, file.size.toLong(), cartSize.toLong())
        }
    }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}
