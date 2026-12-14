// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** D-133 round 2: NDS `.sav` import rules ([SavRules.importNdsBytes]). Synthetic images only. */
class SavImportNdsTest {
    private val k8 = 8 * 1024
    private val k64 = 64 * 1024

    private fun image(n: Int) = ByteArray(n) { (it * 31 + 7).toByte() }

    /** A 122-byte trailer of the DeSmuME layout: free-form text, size fields, then the 16-byte end mark. */
    private fun desmumeTrailer(size: Int): ByteArray {
        val t = ByteArray(SavRules.DESMUME_FOOTER_BYTES) { '.'.code.toByte() }
        val mark = "|-DESMUME SAVE-|".toByteArray(Charsets.US_ASCII)
        java.nio.ByteBuffer.wrap(t, t.size - 16 - 24, 24).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply { putInt(size); putInt(size); putInt(1); putInt(2); putInt(size); putInt(0) }
        mark.copyInto(t, t.size - 16)
        return t
    }

    private fun ok(r: SavImport) = r as SavImport.Ok
    private fun rejected(r: SavImport) = (r as SavImport.Rejected).reason

    @Test fun exactSizeIsTakenAsItIs() {
        val img = image(k8)
        val r = ok(SavRules.importNdsBytes(img, k8))
        assertArrayEquals(img, r.data)
        assertEquals(null, r.note)
    }

    @Test fun desmumeTrailerIsRemoved() {
        val img = image(k64)
        val r = ok(SavRules.importNdsBytes(img + desmumeTrailer(k64), k64))
        assertArrayEquals(img, r.data)
        assertEquals(SavImport.Note.FOOTER_REMOVED, r.note)
        // cartridge size not known yet: the image without its trailer
        assertArrayEquals(img, ok(SavRules.importNdsBytes(img + desmumeTrailer(k64), null)).data)
    }

    @Test fun desmumeTrailerAndSmallerImageIsPadded() {
        val img = image(512)
        val r = ok(SavRules.importNdsBytes(img + desmumeTrailer(512), k8))
        assertEquals(k8, r.data.size)
        assertArrayEquals(img, r.data.copyOf(512))
        assertEquals(true, r.data.copyOfRange(512, k8).all { it == 0xFF.toByte() })
        assertEquals(SavImport.Note.FOOTER_REMOVED, r.note)
    }

    @Test fun smallerPowerOfTwoIsPaddedWithErasedBytes() {
        val img = image(k8)
        val r = ok(SavRules.importNdsBytes(img, k64))
        assertEquals(k64, r.data.size)
        assertArrayEquals(img, r.data.copyOf(k8))
        assertEquals(true, r.data.copyOfRange(k8, k64).all { it == 0xFF.toByte() })
        assertEquals(SavImport.Note.PADDED, r.note)
    }

    @Test fun largerIsOnlyTrimmedWhenThePartCutIsBlank() {
        val blankTail = image(k8) + ByteArray(k64 - k8) { 0xFF.toByte() }
        val r = ok(SavRules.importNdsBytes(blankTail, k8))
        assertArrayEquals(image(k8), r.data)
        assertEquals(SavImport.Note.TRIMMED_BLANK, r.note)
        // one meaningful byte past the cartridge size: refused, never cut
        val data = blankTail.copyOf().also { it[k64 - 1] = 0x12 }
        val rej = SavRules.importNdsBytes(data, k8) as SavImport.Rejected
        assertEquals(SavImport.Reason.SIZE_MISMATCH, rej.reason)
        assertEquals(k64.toLong(), rej.fileBytes)
        assertEquals(k8.toLong(), rej.gameBytes)
    }

    @Test fun unknownTrailersAndOddSizesAreAmbiguous() {
        // an unknown 64-byte trailer (the GBA RTC rule does not apply to NDS)
        assertEquals(SavImport.Reason.AMBIGUOUS, rejected(SavRules.importNdsBytes(image(k8) + ByteArray(64), k8)))
        // a header in front (e.g. another emulator's container)
        assertEquals(SavImport.Reason.AMBIGUOUS, rejected(SavRules.importNdsBytes(ByteArray(0x40) + image(k8), k8)))
        // the DeSmuME mark, but what stays is no power of two
        assertEquals(SavImport.Reason.AMBIGUOUS, rejected(SavRules.importNdsBytes(image(5000) + desmumeTrailer(5000), k8)))
        // smaller than the smallest chip
        assertEquals(SavImport.Reason.AMBIGUOUS, rejected(SavRules.importNdsBytes(image(256), k8)))
        // the same odd size also when the cartridge size is not known yet
        assertEquals(SavImport.Reason.AMBIGUOUS, rejected(SavRules.importNdsBytes(image(k8 + 122), null)))
    }

    @Test fun emptyAndOversizedFiles() {
        assertEquals(SavImport.Reason.EMPTY, rejected(SavRules.importNdsBytes(ByteArray(0), k8)))
        assertEquals(SavImport.Reason.NOT_A_SAVE, rejected(SavRules.importNdsBytes(ByteArray(4 * 1024 * 1024), k8)))
    }

    @Test fun sizeUnknownTakesAPowerOfTwoAsItIs() {
        val img = image(512 * 1024)
        val r = ok(SavRules.importNdsBytes(img, null))
        assertArrayEquals(img, r.data)
        assertEquals(null, r.note)
    }
}
