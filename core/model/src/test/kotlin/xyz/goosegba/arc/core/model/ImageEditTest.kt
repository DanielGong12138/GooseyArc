// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** X-STUDIO-03 pixel operations on generated test pictures (no third-party images). */
class ImageEditTest {
    private val W = 0xFFFFFFFF.toInt(); private val RED = 0xFFD02020.toInt()

    /** White background, red disc in the middle (radius 20 of a 64×64 picture). */
    private fun disc(): Argb { val a = Argb(64, 64); for (y in 0 until 64) for (x in 0 until 64) a.px[y * 64 + x] = if (hypot(x - 31.5, y - 31.5) < 20) RED else W; return a }

    @Test fun crop_rotate() {
        val a = Argb(4, 2, intArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
        assertEquals(Argb(2, 2, intArrayOf(2, 3, 6, 7)), ImageOps.crop(a, 1, 0, 2, 2))
        assertEquals(Argb(2, 4, intArrayOf(5, 1, 6, 2, 7, 3, 8, 4)), ImageOps.rotate(a, 1))
        assertEquals(a, ImageOps.rotate(ImageOps.rotate(a, 2), 2))
        assertEquals(a, ImageOps.rotate(ImageOps.rotate(a, 1), 3))
        assertEquals(Argb(1, 1, intArrayOf(8)), ImageOps.crop(a, 9, 9, 5, 5)) // clamped, never empty
    }

    @Test fun brush_erase_restore_soft() {
        val orig = disc(); val img = orig.copy()
        assertTrue(ImageOps.brush(img, 32f, 32f, 6f, 0.5f, erase = true, original = null) > 50)
        assertEquals(0, img.alpha(32, 32))
        val edge = img.alpha(37, 32); assertTrue("soft edge $edge", edge in 1..254)
        assertEquals(255, img.alpha(45, 32))
        ImageOps.brush(img, 32f, 32f, 7f, 0f, erase = false, original = orig)
        assertEquals(orig, img)
        assertEquals(255, orig.alpha(32, 32)) // the original never changes
    }

    @Test fun feather_softensOnlyTheEdge() {
        val (cut, _) = ImageOps.removeBackground(disc(), 30)
        val f = ImageOps.feather(cut, 2)
        assertEquals(255, f.alpha(32, 32))
        assertEquals(0, f.alpha(2, 2))
        val ring = (0 until 64).count { x -> f.alpha(x, 32) in 1..254 }
        assertTrue("soft ring pixels $ring", ring >= 2)
        for (i in f.px.indices) assertTrue(f.px[i] ushr 24 <= cut.px[i] ushr 24)
    }

    @Test fun colourBackgroundRemoval_keepsSubject_seedsAndKeepMarks() {
        val src = disc()
        val (out, share) = ImageOps.removeBackground(src, 30)
        assertEquals(0, out.alpha(0, 0)); assertEquals(255, out.alpha(32, 32))
        val bg = src.px.count { it == W } / 4096f
        assertEquals(bg, share, 0.001f)
        assertEquals(W, src[0, 0]) // source untouched
        // a white hole inside the disc is not reached from the edges; a seed removes it
        val holed = src.copy(); for (y in 30..33) for (x in 30..33) holed.px[y * 64 + x] = W
        assertEquals(255, ImageOps.removeBackground(holed, 30).first.alpha(31, 31))
        assertEquals(0, ImageOps.removeBackground(holed, 30, seeds = listOf(31 to 31)).first.alpha(31, 31))
        // keep marks protect pixels the fill would otherwise take
        val keep = setOf(0, 1, 2)
        val k = ImageOps.removeBackground(src, 30, keep = keep).first
        assertEquals(255, k.alpha(1, 0))
        // honest limit: a subject the same colour as the background is not separated (colour method only)
        val same = Argb(16, 16) { W }
        assertEquals(1f, ImageOps.removeBackground(same, 10).second, 0f)
    }

    @Test fun history_undo_redo_bounded() {
        val h = EditHistory(Argb(1, 1, intArrayOf(0)), limit = 3)
        for (i in 1..5) h.push(Argb(1, 1, intArrayOf(i)))
        assertTrue(h.undo()); assertTrue(h.undo()); assertTrue(h.undo())
        assertFalse("only 3 kept", h.undo())
        assertEquals(2, h.current.px[0])
        assertTrue(h.redo()); assertEquals(3, h.current.px[0])
        h.push(Argb(1, 1, intArrayOf(9))); assertFalse(h.canRedo)
    }

    private fun Argb(w: Int, h: Int, f: (Int) -> Int) = xyz.goosegba.arc.core.model.Argb(w, h, IntArray(w * h, f))

    @Test fun history_boundedByBytes_keepsOneUndo() {
        // 100 × 100 pictures are 40 000 bytes each; a 100 000-byte budget keeps the current one and one undo step
        val h = EditHistory(Argb(100, 100, IntArray(10_000)), limit = 20, maxBytes = 100_000)
        repeat(5) { k -> h.push(Argb(100, 100, IntArray(10_000) { k })) }
        assertEquals(1, h.undoSteps)
        assertTrue(h.bytes <= 100_000)
        assertTrue(h.undo()); assertEquals(3, h.current.px[0]); assertFalse(h.undo())
    }
}
