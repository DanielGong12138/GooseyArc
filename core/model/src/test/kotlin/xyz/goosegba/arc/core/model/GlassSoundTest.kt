// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** X-MOTION-04: synthesis is deterministic, never clips, decays, and the gate stops piling up. */
class GlassSoundTest {
    private fun energy(p: ShortArray, from: Int, to: Int) = (from until to).sumOf { p[it].toDouble() * p[it] } / (to - from)

    @Test fun deterministic_variantsDiffer_noClip() {
        for (tier in GlassSound.Tier.entries) {
            val a = GlassSound.click(tier, 0)
            assertArrayEquals(a, GlassSound.click(tier, 0))
            assertFalse(a.contentEquals(GlassSound.click(tier, 1)))
            val peak = a.maxOf { abs(it.toInt()) }
            assertTrue("$tier peak $peak", peak <= (GlassSound.PEAK * tier.level * 32767 + 2).toInt())
            assertTrue(peak > 1000)
        }
    }

    @Test fun decays_andStrongerIsLouderAndLonger() {
        val p = GlassSound.click(GlassSound.Tier.NORMAL, 2)
        val q = p.size / 5
        assertTrue(energy(p, 0, q) > 50 * energy(p, p.size - q, p.size))
        assertTrue(abs(p.last().toInt()) <= 2)
        val light = GlassSound.click(GlassSound.Tier.LIGHT, 0); val strong = GlassSound.click(GlassSound.Tier.STRONG, 0)
        assertTrue(strong.size > light.size)
        assertTrue(strong.maxOf { abs(it.toInt()) } > light.maxOf { abs(it.toInt()) })
    }

    @Test fun tiers_gate_pan() {
        assertNull(GlassSound.tierFor(0.1f))
        assertEquals(GlassSound.Tier.LIGHT, GlassSound.tierFor(0.5f))
        assertEquals(GlassSound.Tier.STRONG, GlassSound.tierFor(4f))
        val g = GlassSound.Gate(60)
        assertEquals(GlassSound.Tier.NORMAL, g.allow(1.5f, 0))
        assertNull(g.allow(1.5f, 30_000_000))           // within cooldown
        assertNull(g.allow(0.05f, 200_000_000))          // too soft
        assertEquals(GlassSound.Tier.LIGHT, g.allow(0.5f, 200_000_000))
        assertEquals(2, g.played); assertEquals(1, g.dropped)
        val (l, r) = GlassSound.pan(0f)                  // right wall
        assertTrue(r > l && l > 0.2f)
        val (l2, r2) = GlassSound.pan(Math.PI.toFloat())
        assertTrue(l2 > r2)
    }

    @Test fun wav_header() {
        val w = GlassSound.wav(ShortArray(10))
        assertEquals("RIFF", String(w, 0, 4)); assertEquals("WAVE", String(w, 8, 4)); assertEquals(44 + 20, w.size)
    }
}
