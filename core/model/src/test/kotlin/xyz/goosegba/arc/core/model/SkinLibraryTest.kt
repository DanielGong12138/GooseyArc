// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** D-123 §7: skin-asset backup — round trip, staged reading, and the same strict checks as a ".gaskin" pack. */
class SkinLibraryTest {
    private fun png(w: Int, h: Int, extra: Int = 32, seed: Int = 7): ByteArray {
        val b = ByteArray(33 + extra)
        val sig = intArrayOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A); for (i in sig.indices) b[i] = sig[i].toByte()
        b[11] = 13; "IHDR".forEachIndexed { i, c -> b[12 + i] = c.code.toByte() }
        fun put(o: Int, v: Int) { b[o] = (v ushr 24).toByte(); b[o + 1] = (v ushr 16).toByte(); b[o + 2] = (v ushr 8).toByte(); b[o + 3] = v.toByte() }
        put(16, w); put(20, h)
        for (i in 33 until b.size) b[i] = (i * seed).toByte()
        return b
    }
    private val scheme = SkinScheme("备份", SkinMaterial.CRYSTAL, mapOf("gloss" to 0.4f),
        listOf(StickerLayer("a1", "star.png", "A", 0.5f, 0.5f, 0.8f, 15f, 0.9f), StickerLayer("b1", "cat.png", StickerLayer.BODY, 0.2f, 0.7f, 1.5f, -30f, 1f)))
    // the library also holds a sticker no layer uses
    private val files = mapOf("star.png" to png(64, 64), "cat.png" to png(512, 300, seed = 3), "unused.png" to png(10, 10, seed = 5))

    private fun backup(s: SkinScheme? = scheme, f: Map<String, ByteArray> = files) =
        ByteArrayOutputStream().also { SkinLibrary.write(s, f.keys.toList(), { f[it] }, it) }.toByteArray()
    private fun read(b: ByteArray, staged: MutableMap<String, ByteArray> = HashMap()) =
        SkinLibrary.read(ByteArrayInputStream(b), b.size.toLong()) { n, bytes -> staged[n] = bytes }
    private fun rejected(b: ByteArray, reason: String) {
        try { read(b); fail("accepted, expected $reason") } catch (x: SkinPack.Rejected) { assertEquals(reason, x.reason) }
    }
    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { o ->
        ZipOutputStream(o).use { z -> for ((n, b) in entries) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }.toByteArray()
    private fun sums(vararg entries: Pair<String, ByteArray>) = entries.joinToString("") { "${it.first}\t${SkinPack.sha256(it.second)}\n" }.toByteArray()
    private val mark = SkinLibrary.MARK to SkinLibrary.MARK_TEXT.toByteArray()

    @Test fun roundTrip_allStickers_schemeWithMaterialAndTargets() {
        val staged = HashMap<String, ByteArray>()
        val r = read(backup(), staged)
        assertEquals(scheme, r.scheme)
        assertEquals(files.keys.sorted(), r.names.sorted())
        for ((n, b) in files) assertArrayEquals(n, b, staged[n])
    }

    @Test fun roundTrip_withoutScheme() {
        val r = read(backup(s = null))
        assertNull(r.scheme)
        assertEquals(3, r.names.size)
    }

    @Test fun packAndLibraryAreNotInterchangeable() {
        val pack = ByteArrayOutputStream().also { SkinPack.write(scheme, files, it) }.toByteArray()
        rejected(pack, "not_library")
        try { SkinPack.read(ByteArrayInputStream(backup()), backup().size.toLong()); fail("pack reader accepted a library") }
        catch (x: SkinPack.Rejected) { assertEquals("bad_name", x.reason) }
    }

    @Test fun rejects_tampering_paths_and_missing_layers() {
        val a = files.getValue("star.png"); val bad = png(64, 64, seed = 9)
        rejected(zip(mark, "star.png" to bad, SkinPack.SUMS to sums(mark, "star.png" to a)), "hash")
        rejected(zip(mark, "../star.png" to a), "bad_path")
        rejected(zip(mark, "Star.PNG" to a), "bad_name")
        rejected(zip(mark, "star.png" to a, SkinPack.SUMS to sums(mark)), "bad_sums")
        rejected(zip(SkinLibrary.MARK to "gooseyarc-skin-library\t2\n".toByteArray(), SkinPack.SUMS to sums(SkinLibrary.MARK to "gooseyarc-skin-library\t2\n".toByteArray())), "library_version")
        val text = scheme.toText().toByteArray()
        rejected(zip(mark, SkinPack.SCHEME to text, "star.png" to a, SkinPack.SUMS to sums(mark, SkinPack.SCHEME to text, "star.png" to a)), "missing_file")
        rejected(zip(mark, "x.png" to "not a png".toByteArray()), "not_png")
        rejected(zip(mark, "big.png" to png(4096, 16)), "image_size")
    }

    @Test fun rejects_bombs_and_limits() {
        val zeros = ByteArray(SkinLibrary.MAX_FILE.toInt() + 1)
        rejected(zip(mark, "z.png" to zeros), "too_large_file")
        val many = (0..SkinLibrary.MAX_STICKERS).associate { "s$it.png" to png(8, 8, extra = 4) }
        rejected(zip(mark, *many.toList().toTypedArray()), "too_many_files")
        try { SkinLibrary.write(null, many.keys.toList(), { many[it] }, ByteArrayOutputStream()); fail("wrote over the limit") } catch (_: IllegalArgumentException) {}
    }

    @Test fun nothingStagedCountsUntilTheEnd_rejectionAfterStaging() {
        // images are staged as they pass, so a late failure (hash) must be detected after staging: the caller discards
        val a = files.getValue("star.png")
        val staged = HashMap<String, ByteArray>()
        try { read(zip(mark, "star.png" to a, SkinPack.SUMS to sums(mark, "star.png" to png(1, 1))), staged); fail() } catch (x: SkinPack.Rejected) { assertEquals("hash", x.reason) }
        assertEquals(setOf("star.png"), staged.keys)
    }
}
