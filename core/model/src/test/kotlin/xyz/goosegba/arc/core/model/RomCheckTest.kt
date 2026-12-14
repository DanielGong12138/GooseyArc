// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

/** E6-D: ROM check on made-up files (no commercial data): hashes, header fields, checks, streaming, cancel. */
class RomCheckTest {
    private fun gba(size: Int): ByteArray {
        val b = ByteArray(size)
        "GOOSE TEST  ".toByteArray().copyInto(b, 0xA0); "GTST".toByteArray().copyInto(b, 0xAC); "01".toByteArray().copyInto(b, 0xB0)
        b[0xB2] = 0x96.toByte(); b[0xBC] = 2
        var chk = 0; for (i in 0xA0..0xBC) chk -= b[i].toInt() and 0xFF
        b[0xBD] = ((chk - 0x19) and 0xFF).toByte()
        return b
    }
    private fun gb(size: Int, breakGlobal: Boolean = false): ByteArray {
        val b = ByteArray(size) { (it * 7).toByte() }
        for (i in 0x134 until 0x150) b[i] = 0
        "GOOSEGB".toByteArray().copyInto(b, 0x134); b[0x14B] = 0x01; b[0x14C] = 1
        var x = 0; for (i in 0x134..0x14C) x = x - (b[i].toInt() and 0xFF) - 1
        b[0x14D] = (x and 0xFF).toByte()
        var s = 0L; for (i in b.indices) if (i != 0x14E && i != 0x14F) s += b[i].toInt() and 0xFF
        val g = (s and 0xFFFF).toInt() + if (breakGlobal) 1 else 0
        b[0x14E] = (g shr 8).toByte(); b[0x14F] = g.toByte()
        return b
    }

    @Test fun knownVectors() {
        val e = RomCheck.check("empty", ByteArrayInputStream(ByteArray(0)))
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", e.sha256)
        assertEquals("cbf43926", RomCheck.check("x", ByteArrayInputStream("123456789".toByteArray())).crc32)
    }

    @Test fun gba_headerFields() {
        val r = RomCheck.check("t.gba", ByteArrayInputStream(gba(1 shl 20)))
        assertEquals(Platform.GBA, r.header.platform); assertEquals("GOOSE TEST", r.header.title)
        assertEquals("GTST", r.header.gameCode); assertEquals("01", r.header.maker); assertEquals(2, r.header.version)
        assertEquals(true, r.header.headerCheckOk); assertNull(r.globalCheckOk); assertFalse(r.unusualSize)
    }

    @Test fun gb_globalChecksum() {
        val ok = RomCheck.check("t.gb", ByteArrayInputStream(gb(32768)))
        assertEquals(Platform.GB, ok.header.platform); assertEquals("GOOSEGB", ok.header.title); assertEquals(true, ok.globalCheckOk)
        assertEquals(false, RomCheck.check("t.gb", ByteArrayInputStream(gb(32768, breakGlobal = true))).globalCheckOk)
    }

    @Test fun unknownFile_noClaims_andUnusualSize() {
        val r = RomCheck.check("x.bin", ByteArrayInputStream(ByteArray(1000) { 1 }))
        assertNull(r.header.platform); assertEquals(false, r.header.headerCheckOk); assertTrue(r.unusualSize)
    }

    /** 64 MiB in small reads: same result as one block, progress reported, and cancel stops it. */
    @Test fun streaming_progress_cancel() {
        val data = gba(64 shl 20)
        class Trickle(val d: ByteArray) : InputStream() {
            var pos = 0
            override fun read() = if (pos < d.size) d[pos++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int { if (pos >= d.size) return -1; val n = minOf(len, 777_777, d.size - pos); System.arraycopy(d, pos, b, off, n); pos += n; return n }
        }
        val seen = ArrayList<Long>()
        val a = RomCheck.check("big", Trickle(data), progress = { seen += it })
        assertEquals(RomCheck.check("big", ByteArrayInputStream(data)).sha256, a.sha256)
        assertEquals(64L shl 20, a.size); assertTrue(seen.size >= 16); assertEquals(64L shl 20, seen.last())
        var asked = 0
        val thrown = runCatching { RomCheck.check("big", Trickle(data), cancelled = { ++asked >= 3 }) }.exceptionOrNull()
        assertTrue(thrown is RomCheck.Cancelled)
    }

    @Test fun reportText_hasEveryField() {
        val r = RomCheck.check("t.gba", ByteArrayInputStream(gba(1 shl 20)))
        val txt = RomCheck.text(r, mapOf("note" to "NOTE"), "2026-12-09 22:00")
        for (k in listOf("t.gba", "GBA", "GOOSE TEST", "GTST", r.sha256, r.crc32, "NOTE")) assertTrue(k, txt.contains(k))
    }
}
