// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

class RomDigestTest {
    @Test fun borrowedNativeRegionUsesItsExactBoundsAndDoesNotRetainTheBuffer() {
        val source = ByteArray(32777) { (it * 31).toByte() }
        val buffer = ByteBuffer.allocateDirect(source.size + 25)
        buffer.position(13)
        buffer.put(source)
        buffer.limit(buffer.position())
        buffer.position(13)
        val expected = RomDigest.read(source.inputStream(), Platform.GB, source.size.toLong())
        val observed = RomDigest.read(buffer.asReadOnlyBuffer(), Platform.GB)
        assertEquals(expected.full, observed.full)
        assertEquals(13, buffer.position())
        buffer.put(buffer.limit() - 1, 5)
        assertNotEquals(observed.full, RomDigest.read(buffer, Platform.GB).full)
        assertEquals(13, buffer.position())
    }

    // Fixed zero prefix, then one arbitrary byte. Unaligned reads cross the old hash boundary.
    private fun image(tail: Int? = null, platform: Platform = Platform.GBA_EXTENDED): RomDigest {
        val length = RomDigest.PREFIX + if (tail == null) 0 else 1
        val source = object : InputStream() {
            var pos = 0L
            override fun read(): Int = if (pos < length) error("unexpected extra read") else -1
            override fun read(buf: ByteArray, off: Int, len: Int): Int {
                if (pos == length) return -1
                val n = minOf(len.toLong(), 65317L, length - pos).toInt()
                buf.fill(0, off, off + n)
                pos += n
                if (pos == length && tail != null) buf[off + n - 1] = tail.toByte()
                return n
            }
        }
        return RomDigest.read(source, platform, length)
    }

    @Test fun verifiedLegacyOwnerDoesNotShareSavesWithTailVariantsOrItsPrefix() {
        val exact = image()
        val old = image(0x44)
        val changed = image(0x45)
        assertEquals(exact.full, old.legacy)
        assertEquals(old.legacy, changed.legacy)
        assertNotEquals(old.full, changed.full)
        assertTrue(old.tailData)
        assertEquals(old.full, old.storageId(null))
        assertEquals(old.full, old.storageId(""))
        assertEquals(exact.full, old.storageId(old.full))
        assertEquals(changed.full, changed.storageId(old.full))
        assertEquals(exact.full, exact.storageId(null))
        assertEquals(exact.full, exact.storageId(exact.full))
        assertNotEquals(exact.full, exact.storageId(old.full))
        assertEquals(exact.storageId(old.full), exact.storageId(""))
    }

    @Test fun paddingStaysInTheDigestAndLargerDsGamesKeepTheirOldIdentity() {
        val gba = image(0xFF)
        val ds = image(0xFF, Platform.NDS)
        assertFalse(gba.tailData)
        assertNotEquals(gba.legacy, gba.full)
        assertNull(ds.legacy)
        assertEquals(gba.full, ds.full)
        assertEquals(ds.full, ds.storageId(gba.full))
    }

    @Test fun providerCannotSubstituteShorterOrLongerContent() {
        val bytes = ByteArray(1024)
        for (claimed in listOf(1023L, 1025L, Platform.GBA_EXTENDED_MAX_BYTES + 1)) {
            val error = runCatching { RomDigest.read(bytes.inputStream(), Platform.GBA_EXTENDED, claimed) }.exceptionOrNull()
            assertTrue(error is IOException)
        }
    }
}
