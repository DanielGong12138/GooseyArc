// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** X-STUDIO-06: strict scheme text and ".gaskin" import checks (paths, sizes, bombs, hashes, unknown content). */
class SkinSchemeTest {
    private fun png(w: Int, h: Int, extra: Int = 32): ByteArray {
        val b = ByteArray(33 + extra)
        val sig = intArrayOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A); for (i in sig.indices) b[i] = sig[i].toByte()
        b[11] = 13; "IHDR".forEachIndexed { i, c -> b[12 + i] = c.code.toByte() }
        fun put(o: Int, v: Int) { b[o] = (v ushr 24).toByte(); b[o + 1] = (v ushr 16).toByte(); b[o + 2] = (v ushr 8).toByte(); b[o + 3] = v.toByte() }
        put(16, w); put(20, h)
        for (i in 33 until b.size) b[i] = (i * 7).toByte()
        return b
    }
    private val scheme = SkinScheme("我的\t皮肤", SkinMaterial.HOLO, mapOf("gloss" to 0.7f, "hue" to 210f),
        listOf(StickerLayer("a1", "star.png", "A", 0.5f, 0.5f, 0.8f, 15f, 0.9f, keepLabel = false), StickerLayer("b1", "cat.png", StickerLayer.BODY, 0.2f, 0.7f, 1.5f, -30f, 1f, hidden = true, locked = true)))
    private val files = mapOf("star.png" to png(64, 64), "cat.png" to png(512, 300))

    private fun pack(s: SkinScheme = scheme, f: Map<String, ByteArray> = files) = ByteArrayOutputStream().also { SkinPack.write(s, f, it) }.toByteArray()
    private fun read(b: ByteArray) = SkinPack.read(ByteArrayInputStream(b), b.size.toLong())
    private fun rejected(b: ByteArray, reason: String) {
        try { read(b); fail("accepted, expected $reason") } catch (x: SkinPack.Rejected) { assertEquals(reason, x.reason) }
    }
    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { o ->
        ZipOutputStream(o).use { z -> for ((n, b) in entries) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }.toByteArray()
    private fun sums(vararg entries: Pair<String, ByteArray>) = entries.joinToString("") { "${it.first}\t${SkinPack.sha256(it.second)}\n" }.toByteArray()

    @Test fun text_roundTrip_and_strict() {
        assertEquals(scheme, SkinScheme.parse(scheme.toText()))
        for ((bad, why) in listOf("" to "empty", "HELLO\n" to "not_a_skin", "GASKIN 3\n" to "newer_version", "GASKIN 1\nscript\tx\n" to "unknown_field",
            "GASKIN 1\nmaterial\tshader\n" to "unknown_material", "GASKIN 1\nparam\tgloss\tNaN\n" to "bad_number",
            "GASKIN 1\nlayer\ta\t../x.png\tbody\t0\t0\t1\t0\t1\t---\n" to "bad_layer",
            "GASKIN 1\nlayer\ta\tx.png\tbody\t0\t0\t99\t0\t1\t---\n" to "bad_number")) {
            try { SkinScheme.parse(bad); fail(bad) } catch (x: SkinScheme.Invalid) { assertEquals(bad, why, x.reason) }
        }
        val many = "GASKIN 1\n" + (0..SkinScheme.MAX_LAYERS).joinToString("") { "layer\tl$it\tx.png\tbody\t0\t0\t1\t0\t1\t---\n" }
        try { SkinScheme.parse(many); fail() } catch (x: SkinScheme.Invalid) { assertEquals("too_many_layers", x.reason) }
    }

    /** D-124 STUDIO-GAP-PORTRAIT: per-direction places; old schemes read and write exactly as before. */
    @Test fun portrait_places_compatible() {
        val v1 = "GASKIN 1\nname\told\nmaterial\tnone\nlayer\tb1\tx.png\tbody\t0.2\t0.8\t1.5\t30.0\t1.0\t--k\nlayer\tk1\ty.png\tA\t0.5\t0.5\t1.0\t0.0\t1.0\t--k\n"
        val old = SkinScheme.parse(v1)
        val b = old.layers[0]
        assertEquals("an old scheme has no portrait place", null, b.portrait)
        assertEquals("portrait follows the landscape place", b.pose(false), b.pose(true))
        assertEquals("unchanged old scheme is written as version 1, byte for byte", v1, old.toText())
        // placing it in portrait leaves landscape alone, and the other way round
        val p = StickerPose(0.7f, 0.1f, 0.8f, -15f)
        val inPortrait = b.withPose(true, p)
        assertEquals(p, inPortrait.pose(true)); assertEquals(b.pose(false), inPortrait.pose(false))
        val l = StickerPose(0.3f, 0.3f, 1f, 0f)
        val inLandscape = b.withPose(false, l)
        assertEquals(l, inLandscape.pose(false))
        assertEquals("moving it in landscape keeps the portrait place the player saw", b.pose(true), inLandscape.pose(true))
        // round trip with portrait lines (version 2)
        val s2 = old.copy(layers = listOf(inPortrait, old.layers[1]))
        val t = s2.toText()
        assertTrue(t.startsWith("GASKIN 2\n")); assertTrue(t.contains("portrait\tb1\t0.7\t0.1\t0.8\t-15.0\n"))
        assertEquals(s2, SkinScheme.parse(t))
        // strict: unknown / key layer / duplicate / version 1 / out of range
        for (bad in listOf(
            "GASKIN 2\nportrait\tnope\t0\t0\t1\t0\n",
            "GASKIN 2\nlayer\tk\ty.png\tA\t0.5\t0.5\t1\t0\t1\t--k\nportrait\tk\t0\t0\t1\t0\n",
            "GASKIN 2\nlayer\tb\tx.png\tbody\t0\t0\t1\t0\t1\t---\nportrait\tb\t0\t0\t1\t0\nportrait\tb\t0\t0\t1\t0\n",
            "GASKIN 1\nlayer\tb\tx.png\tbody\t0\t0\t1\t0\t1\t---\nportrait\tb\t0\t0\t1\t0\n",
        )) try { SkinScheme.parse(bad); fail(bad) } catch (x: SkinScheme.Invalid) { assertEquals(bad, "bad_portrait", x.reason) }
        try { SkinScheme.parse("GASKIN 2\nlayer\tb\tx.png\tbody\t0\t0\t1\t0\t1\t---\nportrait\tb\t9\t0\t1\t0\n"); fail() } catch (x: SkinScheme.Invalid) { assertEquals("bad_number", x.reason) }
        // a pack carries the portrait places
        val pk = read(pack(scheme.copy(layers = scheme.layers.map { if (it.target == StickerLayer.BODY) it.withPose(true, p) else it })))
        assertTrue(pk.scheme.layers.filter { it.target == StickerLayer.BODY }.all { it.portrait == p })
    }

    @Test fun pack_roundTrip() {
        val p = read(pack())
        assertEquals(scheme, p.scheme)
        assertTrue(p.files.keys == files.keys && p.files.all { (k, v) -> v.contentEquals(files.getValue(k)) })
    }

    @Test fun pack_rejects_paths_extras_missing_hash() {
        val t = scheme.toText().toByteArray(); val s = files.getValue("star.png"); val c = files.getValue("cat.png")
        rejected(zip("scheme.txt" to t, "../cat.png" to c), "bad_path")
        rejected(zip("scheme.txt" to t, "sub/cat.png" to c), "bad_path")
        rejected(zip("scheme.txt" to t, "run.sh" to c), "bad_name")
        rejected(zip("scheme.txt" to t, "star.png" to s, "cat.png" to c, "dog.png" to s, "sha256.txt" to sums("scheme.txt" to t, "star.png" to s, "cat.png" to c, "dog.png" to s)), "extra_file")
        rejected(zip("scheme.txt" to t, "star.png" to s, "sha256.txt" to sums("scheme.txt" to t, "star.png" to s)), "missing_file")
        val tampered = c.copyOf().also { it[40] = (it[40] + 1).toByte() }
        rejected(zip("scheme.txt" to t, "star.png" to s, "cat.png" to tampered, "sha256.txt" to sums("scheme.txt" to t, "star.png" to s, "cat.png" to c)), "hash")
        rejected(zip("star.png" to s), "no_scheme")
        rejected("not a zip at all".toByteArray(), "no_scheme")
    }

    @Test fun pack_rejects_bombs_bigImages_nonPng() {
        // 20 MB of zeros compresses to a few KB: stopped at the per-file limit while reading, never fully inflated
        rejected(zip("scheme.txt" to scheme.toText().toByteArray(), "star.png" to ByteArray(20 * 1024 * 1024)), "too_large_file")
        val t = SkinScheme(layers = listOf(StickerLayer("a", "big.png"))).toText().toByteArray()
        val big = png(4096, 64)
        rejected(zip("scheme.txt" to t, "big.png" to big, "sha256.txt" to sums("scheme.txt" to t, "big.png" to big)), "image_size")
        val notPng = "GIF89a....................................".toByteArray()
        val t2 = SkinScheme(layers = listOf(StickerLayer("a", "x.png"))).toText().toByteArray()
        rejected(zip("scheme.txt" to t2, "x.png" to notPng, "sha256.txt" to sums("scheme.txt" to t2, "x.png" to notPng)), "not_png")
        try { SkinPack.read(ByteArrayInputStream(ByteArray(10)), SkinPack.MAX_TOTAL + 1); fail() } catch (x: SkinPack.Rejected) { assertEquals("pack_size", x.reason) }
    }
}
