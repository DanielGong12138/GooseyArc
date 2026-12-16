// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import java.io.ByteArrayInputStream
import java.io.SequenceInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FcRomTest {
    private fun header(prg: Int = 1, chr: Int = 0, flags: Int = 0) = ByteArray(16).apply {
        "NES\u001a".toByteArray().copyInto(this)
        this[4] = prg.toByte()
        this[5] = chr.toByte()
        this[6] = flags.toByte()
    }

    @Test fun nromLayoutsRequireAnExactSizeAndExplicitOptIn() {
        assertFalse("nes" in RomIdentify.gameExtensions(false))
        assertTrue("nes" in RomIdentify.gameExtensions(true))
        assertEquals("Homebrew", ImportRules.titleOf("Homebrew.NES.gz"))
        for (prg in 1..2) for (chr in 0..1) for (flags in 0..3) {
            val h = header(prg, chr, flags).apply { this[8] = (flags % 2).toByte() }
            val size = 16L + 16384 * prg + 8192 * chr
            assertNull(RomIdentify.identify(h, size, "nes", true))
            assertNull(RomIdentify.identify(h, size, "gba", true))
            assertEquals(RomIdentify.Result(Platform.FC, null, true), RomIdentify.identify(h, size, "nes", false, true))
            assertEquals(Platform.FC, RomIdentify.identify(h, size, null, false, true)?.platform)
            for (delta in listOf(-1, 1, 512)) assertNull(RomIdentify.identify(h, size + delta, "nes", true, true))
        }
        assertEquals(786960L, ImportRules.maxBytes(Platform.FC))
    }

    @Test fun bankedBoardsRequireMatchingChipSizesAndAnAvailableCore() {
        val sizes = listOf(1, 2, 4, 8, 16, 32)
        for (mapper in 1..4) for (prg in sizes) for (chr in listOf(0) + sizes) {
            val supported = when (mapper) {
                1 -> prg in 2..16 && chr <= 16
                2 -> prg in 2..16 && chr == 0
                3 -> prg <= 2 && chr in 1..4
                else -> prg >= 2
            }
            val size = 16L + prg * 16384 + chr * 8192
            for (flags in 0..3) {
                val h = header(prg, chr, (mapper shl 4) or flags)
                assertNull(RomIdentify.identify(h, size, "nes", true))
                assertEquals("m=$mapper PRG=$prg CHR=$chr flags=$flags", if (supported) Platform.FC else null,
                    RomIdentify.identify(h, size, "nes", false, true)?.platform)
                assertNull(RomIdentify.identify(h, size - 1, "nes", true, true))
            }
        }
        for ((prg, chr, flags) in listOf(Triple(3, 2, 0x10), Triple(4, 3, 0x40), Triple(4, 1, 0x44),
            Triple(4, 1, 0x38), Triple(4, 1, 0x50), Triple(4, 1, 0xf0), Triple(128, 1, 0x40))) {
            val size = 16L + prg * 16384 + chr * 8192
            assertNull(RomIdentify.identify(header(prg, chr, flags), size, "nes", true, true))
        }
    }

    @Test fun noExtensionFallbackForUnsupportedBoardsOrMalformedHeaders() {
        for ((at, value) in listOf(0 to 0, 3 to 0, 4 to 0, 4 to 3, 5 to 2, 6 to 4, 6 to 8, 6 to 16,
            7 to 1, 7 to 8, 7 to 16, 8 to 2, 9 to 2, 10 to 1, 15 to 1)) {
            val h = header().apply { this[at] = value.toByte() }
            assertNull("iNES byte $at", RomIdentify.identify(h, 16400, "nes", true, true))
            if (at >= 4) assertNull(RomIdentify.identify(h, 16400, "gb", true, true))
        }
        for (n in 0..15) assertNull(RomIdentify.identify(header().copyOf(n), 16400, "nes", true, true))
    }

    @Test fun extendedBoardsHaveBoundedBanksAndExactTrainerLength() {
        for (mapper in listOf(7, 11, 66, 71, 94, 180)) for (nes2 in listOf(false, true)) {
            val prg = if (mapper == 7 || mapper == 71) 16 else 8
            val chr = when (mapper) { 11 -> 16; 66 -> 4; else -> 0 }
            val bytes = 16L + 512 + prg * 16384 + chr * 8192
            val h = header(prg, chr, (mapper shl 4) or 4).apply {
                this[7] = ((mapper and 240) or if (nes2) 8 else 0).toByte()
                if (nes2) {
                    this[10] = 7
                    if (chr == 0) this[11] = 7
                    this[12] = 1
                } else this[9] = 1
            }
            val parsed = requireNotNull(RomIdentify.fcHeader(h))
            assertEquals(mapper, parsed.mapper)
            assertTrue(parsed.trainer && parsed.pal && parsed.nes2 == nes2)
            assertEquals(bytes, parsed.bytes)
            assertNull(RomIdentify.identify(h, bytes - 512, "nes", true, true))
            assertNull(RomIdentify.fcHeader(h.clone().apply { this[4] = (prg * 2).toByte() }))
            assertNull(RomIdentify.fcHeader(h.clone().apply { this[5] = maxOf(chr * 2, 1).toByte() }))
        }
    }

    @Test fun nes2ExponentSubmapperAndNonvolatileMemoryAreChecked() {
        val h = header(16 * 4, 13 * 4, 0x4a).apply {
            this[7] = 8; this[9] = -1; this[10] = 0x70; this[12] = 2; this[15] = 1
        }
        val rom = requireNotNull(RomIdentify.fcHeader(h))
        assertEquals(16L + 65536 + 8192, rom.bytes)
        assertTrue(rom.battery && rom.nes2 && !rom.pal)
        for ((at, value) in listOf(4 to 65, 4 to 255, 5 to 48, 8 to 16, 10 to 7, 11 to 7, 12 to 3, 14 to 1, 15 to 2))
            assertNull("NES2 byte $at", RomIdentify.fcHeader(h.clone().apply { this[at] = value.toByte() }))
        for (mapper in listOf(2, 3, 7)) for (sub in 0..3) {
            val c = header(2, if (mapper == 3) 1 else 0, mapper shl 4).apply {
                this[7] = 8; this[8] = (sub shl 4).toByte()
                if (mapper != 3) this[11] = 7
            }
            assertEquals(sub.takeIf { it < 3 }, RomIdentify.fcHeader(c)?.submapper)
        }
    }

    @Test fun fixedMmc1RequiresUnbanked32KiBPrgAndAnExplicitNes2Header() {
        for (chr in listOf(1, 2, 4, 8, 16)) for (exponent in listOf(false, true)) {
            val h = header(if (exponent) 60 else 2, chr, 0x10).apply {
                this[7] = 8
                this[8] = 0x50
                if (exponent) this[9] = 15
            }
            val image = h.copyOf(16 + 32768 + chr * 8192)
            val fc = requireNotNull(RomIdentify.fcHeader(h))
            assertEquals(1, fc.mapper)
            assertEquals(5, fc.submapper)
            assertFalse(fc.battery)
            assertEquals(Platform.FC, RomIdentify.identify(h, image.size.toLong(), "nes", false, true)?.platform)
            assertArrayEquals(image, RomIdentify.readFc(image.inputStream(), -1))
            assertNull(RomIdentify.readFc(image.inputStream(0, image.size - 1), -1))
            for ((at, value) in listOf(4 to (if (exponent) 64 else 4), 7 to 0, 8 to 0x60, 10 to 7))
                assertNull("1.5 byte $at", RomIdentify.fcHeader(h.clone().apply { this[at] = value.toByte() }))
            assertNull(RomIdentify.fcHeader(h.clone().apply { this[5] = 0; this[11] = 7 }))
            assertNull(RomIdentify.fcHeader(h.clone().apply { this[6] = 0x12; this[10] = 0x70 }))
            assertEquals(0, RomIdentify.fcHeader(h.clone().apply { this[8] = 0 })?.submapper)
        }
    }

    @Test fun colorDreamsSubmappersMatchBothNes2SizeEncodings() {
        val bytes = 16L + 2 * 131072
        for (sub in 0..3) for (exponent in listOf(false, true)) {
            val h = header(8, 16, 0xb0).apply {
                this[7] = 8
                this[8] = (sub shl 4).toByte()
                if (exponent) {
                    this[4] = 68
                    this[5] = 68
                    this[9] = -1
                }
            }
            val fc = RomIdentify.fcHeader(h)
            assertEquals(sub.takeIf { it < 3 }, fc?.submapper)
            if (fc == null) continue
            assertEquals(11, fc.mapper)
            assertEquals(bytes, fc.bytes)
            assertFalse(fc.battery)
            assertEquals(Platform.FC, RomIdentify.identify(h, bytes, "nes", false, true)?.platform)
            assertNull(RomIdentify.identify(h, bytes - 1, "nes", true, true))
            assertNull(RomIdentify.identify(h, bytes + 1, "nes", true, true))
            assertNull(RomIdentify.identify(h, bytes, "nes", true, false))
        }
    }

    @Test fun camericaSingleScreenBoardHasThreePrgBankBitsAndNoRamAt6000() {
        val h = header(8, 0, 0x71).apply {
            this[7] = 0x48
            this[8] = 0x10
            this[11] = 7
        }
        val rom = requireNotNull(RomIdentify.fcHeader(h))
        assertEquals(71, rom.mapper)
        assertEquals(1, rom.submapper)
        assertEquals(Platform.FC, RomIdentify.identify(h, 131088L, "nes", false, true)?.platform)
        for ((at, value) in listOf(4 to 16, 5 to 1, 8 to 0x20, 10 to 7, 11 to 0))
            assertNull("71.1 byte $at", RomIdentify.fcHeader(h.clone().apply { this[at] = value.toByte() }))
        assertNull(RomIdentify.fcHeader(h.clone().apply { this[6] = 0x73; this[10] = 0x70 }))
        assertEquals(0, RomIdentify.fcHeader(h.clone().apply { this[4] = 16; this[8] = 0 })?.submapper)
    }

    @Test fun romCheckHasNoInventedChecksumOrSizeWarning() {
        val image = header(2, 1, 3).copyOf(40976)
        val report = RomCheck.check("homebrew.nes", image.inputStream())
        assertEquals(Platform.FC, report.header.platform)
        assertNull(report.header.headerCheckOk)
        assertNull(report.globalCheckOk)
        assertFalse(report.unusualSize)
    }

    @Test fun onePassImportChecksTheDeclaredBodyAndEndOfStream() {
        val image = header(32, 32, 0x46).copyOf(Platform.FC_MAX_BYTES.toInt())
        image[image.lastIndex] = 42
        val split = RomIdentify.HEADER_BYTES
        val body = object : ByteArrayInputStream(image, split, image.size - split) {
            override fun read(out: ByteArray, off: Int, len: Int) = super.read(out, off, minOf(len, 37))
        }
        val stream = SequenceInputStream(image.inputStream(0, split), body)
        assertArrayEquals(image, RomIdentify.readFc(stream, -1))
        assertNull(RomIdentify.readFc(image.inputStream(), image.size - 1L))
        assertNull(RomIdentify.readFc(image.inputStream(0, image.size - 1), -1))
        assertNull(RomIdentify.readFc((image + 0.toByte()).inputStream(), -1))
        val invalid = object : ByteArrayInputStream(header(255, 255, 0x42)) {
            override fun read(out: ByteArray, off: Int, len: Int): Int {
                check(available() > 0) { "rejected board must not consume any payload" }
                return super.read(out, off, len)
            }
        }
        assertNull(RomIdentify.readFc(invalid, -1))
        val stalled = object : ByteArrayInputStream(image) {
            override fun read(out: ByteArray, off: Int, len: Int) = 0
        }
        assertNull(RomIdentify.readFc(stalled, -1))
    }
}
