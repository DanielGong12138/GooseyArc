// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Batch 5 portrait presets A–D (X-NDS-P1…P4) on phones from 16:9 to 21:9 at several densities:
 * screens stay 4:3, inside the view and apart; no key covers a screen, another key or the view edge;
 * B keeps A's key places; C's screens are the widest; D keeps its face keys at least 0.70 × B size.
 */
class NdsPortraitPresetsTest {
    /** (width px, height px, density): 16:9, 18:9, 19.5:9, 20:9, 21:9 and a low-density phone. */
    private val phones = listOf(
        Triple(1080f, 1920f, 2.625f), Triple(1080f, 2160f, 2.625f), Triple(1170f, 2532f, 3f),
        Triple(1080f, 2400f, 2.625f), Triple(1080f, 2520f, 2.625f), Triple(720f, 1600f, 2f),
    )

    private data class Box(val l: Float, val t: Float, val r: Float, val b: Float) {
        fun overlaps(o: Box) = l < o.r && o.l < r && t < o.b && o.t < b
    }
    private fun ScreenRect.box() = Box(left, top, right, bottom)

    private fun keyBoxes(g: NdsPortraitPresets.Geometry, w: Float, h: Float, dp: Float, skip: Set<PadKey>): Map<PadKey, Box> =
        g.keys.filterKeys { it !in skip }.mapValues { (k, p) ->
            val (bw, bh) = PadSizes.of(k, false)
            val hw = bw * dp * p.scale / 2f; val hh = bh * dp * p.scale / 2f
            Box(p.cx * w - hw, p.cy * h - hh, p.cx * w + hw, p.cy * h + hh)
        }

    @Test fun everyPresetOnEveryPhone() {
        for (kind in NdsPortraitPresets.KINDS) for ((w, h, dp) in phones) for (swapped in listOf(false, true)) {
            val tag = "$kind ${w.toInt()}x${h.toInt()}@$dp swapped=$swapped"
            val g = NdsPortraitPresets.geometry(kind, swapped, w, h, dp)
            val top = assertNotNull(tag, g.screens[NdsScreen.TOP]).let { g.screens[NdsScreen.TOP]!! }
            val bottom = g.screens[NdsScreen.BOTTOM]!!
            for (s in listOf(top, bottom)) {
                assertEquals("$tag 4:3", 0.75f, s.height / s.width, 0.001f)
                assertTrue("$tag inside: $s", s.left >= -0.5f && s.right <= w + 0.5f && s.top >= -0.5f && s.bottom <= h + 0.5f)
                // B keeps its upper screen as a small (but whole) thumbnail; everything else stays large.
                // D's lower screen sits between the pad and the diamond, so it is the one that narrows (≥ 135 dp).
                val small = s.width < maxOf(top.width, bottom.width)
                val min = when {
                    kind == NdsLayoutKind.PORTRAIT_TOUCH_FOCUS && small -> 110f
                    kind == NdsLayoutKind.PORTRAIT_CLASSIC_HANDHELD && small -> 135f
                    // D equal: both screens take the lower screen's size (decided by the keys beside it).
                    kind == NdsLayoutKind.PORTRAIT_CLASSIC_EQUAL -> 135f
                    else -> 150f
                }
                assertTrue("$tag usable size: $s", s.width >= min * dp)
            }
            assertFalse("$tag screens apart", top.box().overlaps(bottom.box()))
            // Keys: REWIND is hidden until rewind is on but must also fit; MENU is replaced by the header pill.
            val keys = keyBoxes(g, w, h, dp, skip = setOf(PadKey.MENU))
            for ((k, b) in keys) {
                assertTrue("$tag $k inside the view: $b", b.l >= -0.5f && b.r <= w + 0.5f && b.t >= -0.5f && b.b <= h + 0.5f)
                for (s in listOf(top, bottom)) assertFalse("$tag $k covers a screen", b.overlaps(s.box()))
            }
            val list = keys.entries.toList()
            // Round keys (D-pad, A B X Y, rewind) are compared as circles, the rest as rectangles.
            val round = setOf(PadKey.DPAD, PadKey.A, PadKey.B, PadKey.X, PadKey.Y, PadKey.REWIND)
            for (i in list.indices) for (j in i + 1 until list.size) {
                val (ka, ba) = list[i]; val (kb, bb) = list[j]
                val hit = if (ka in round && kb in round) {
                    val dx = (ba.l + ba.r - bb.l - bb.r) / 2f; val dy = (ba.t + ba.b - bb.t - bb.b) / 2f
                    kotlin.math.hypot(dx, dy) < (ba.r - ba.l) / 2f + (bb.r - bb.l) / 2f
                } else ba.overlaps(bb)
                assertFalse("$tag $ka overlaps $kb", hit)
            }
            // Chips stay inside, off the screens and off the keys.
            for (c in g.chips) {
                val b = Box(c.center.x - c.width / 2, c.center.y - c.height / 2, c.center.x + c.width / 2, c.center.y + c.height / 2)
                assertTrue("$tag chip ${c.id} inside", b.l >= -0.5f && b.r <= w + 0.5f && b.t >= -0.5f && b.b <= h + 0.5f)
                for (s in listOf(top, bottom)) assertFalse("$tag chip ${c.id} on a screen", b.overlaps(s.box()))
                for ((k, kb) in keys) assertFalse("$tag chip ${c.id} on $k", b.overlaps(kb))
            }
        }
    }

    @Test fun touchFocusKeepsBalancedKeyPlaces() {
        for ((w, h, dp) in phones) {
            val a = NdsPortraitPresets.geometry(NdsLayoutKind.PORTRAIT_BALANCED, false, w, h, dp)
            val b = NdsPortraitPresets.geometry(NdsLayoutKind.PORTRAIT_TOUCH_FOCUS, false, w, h, dp)
            for (k in listOf(PadKey.L, PadKey.R, PadKey.DPAD, PadKey.A, PadKey.B, PadKey.X, PadKey.Y, PadKey.SELECT, PadKey.START, PadKey.FF)) {
                assertEquals("$k x", a.keys[k]!!.cx, b.keys[k]!!.cx, 0.0001f)
                assertEquals("$k y", a.keys[k]!!.cy, b.keys[k]!!.cy, 0.0001f)
            }
            // B: equal screens in A; a small whole upper screen and a large lower one in B.
            assertEquals(a.screens[NdsScreen.TOP]!!.width, a.screens[NdsScreen.BOTTOM]!!.width, 0.5f)
            assertTrue(b.screens[NdsScreen.BOTTOM]!!.width > 1.6f * b.screens[NdsScreen.TOP]!!.width)
        }
    }

    @Test fun fullWidthHasTheLargestEqualScreensAndLrBetween() {
        for ((w, h, dp) in phones) {
            val c = NdsPortraitPresets.geometry(NdsLayoutKind.PORTRAIT_FULL_WIDTH, false, w, h, dp)
            val t = c.screens[NdsScreen.TOP]!!; val b = c.screens[NdsScreen.BOTTOM]!!
            assertEquals(t.width, b.width, 0.5f)
            fun area(m: Map<NdsScreen, ScreenRect?>) = m.values.sumOf { (it!!.width * it.height).toDouble() }
            for (k in NdsPortraitPresets.KINDS - NdsLayoutKind.PORTRAIT_FULL_WIDTH) {
                val o = NdsPortraitPresets.geometry(k, false, w, h, dp)
                assertTrue("C shows the most picture vs $k (${w}x$h)", area(c.screens) >= area(o.screens))
            }
            // L, ⇄, R in one row between the two screens; no L / R below the lower screen.
            val y = c.keys[PadKey.L]!!.cy * h
            assertTrue(y > t.bottom && y < b.top)
            assertEquals(y, c.keys[PadKey.R]!!.cy * h, 0.5f); assertEquals(y, c.keys[PadKey.SWAP]!!.cy * h, 0.5f)
            assertTrue(c.keys[PadKey.L]!!.cx < c.keys[PadKey.SWAP]!!.cx && c.keys[PadKey.SWAP]!!.cx < c.keys[PadKey.R]!!.cx)
        }
    }

    @Test fun classicHandheldStructure() {
        for (kind in listOf(NdsLayoutKind.PORTRAIT_CLASSIC_HANDHELD, NdsLayoutKind.PORTRAIT_CLASSIC_EQUAL)) for ((w, h, dp) in phones) {
            val d = NdsPortraitPresets.geometry(kind, false, w, h, dp)
            assertTrue(d.crossDpad); assertEquals(2, d.shells.size); assertNotNull(d.hinge)
            val bs = d.screens[NdsScreen.BOTTOM]!!
            // Cross pad left of the lower screen, the diamond right of it: X top, Y left, A right, B bottom.
            assertTrue(d.keys[PadKey.DPAD]!!.cx * w < bs.left && d.keys[PadKey.Y]!!.cx * w > bs.right)
            val k = d.keys
            assertTrue(k[PadKey.X]!!.cy < k[PadKey.A]!!.cy && k[PadKey.B]!!.cy > k[PadKey.A]!!.cy && k[PadKey.Y]!!.cx < k[PadKey.A]!!.cx)
            assertTrue(listOf(PadKey.A, PadKey.B, PadKey.X, PadKey.Y).all { k[it]!!.scale >= 0.70f })
            // L — ⇄ — R on the hinge bar.
            val hy = d.hinge!!.center.y
            assertEquals(hy, k[PadKey.L]!!.cy * h, 0.5f); assertEquals(hy, k[PadKey.SWAP]!!.cy * h, 0.5f)
        }
    }

    @Test fun presetsAreSavedPerKindAndNeverLoadedInLandscape() {
        val prefs = mapOf(
            NdsScreens.kindKey(false) to NdsLayoutKind.PORTRAIT_FULL_WIDTH.name,
            NdsScreens.kindKey(true) to NdsLayoutKind.PORTRAIT_FULL_WIDTH.name, // a stray value must not leak into landscape
            NdsScreens.swapKey(false, NdsLayoutKind.PORTRAIT_BALANCED) to "true",
        )
        val port = NdsScreens.load(prefs, false)
        assertEquals(NdsLayoutKind.PORTRAIT_FULL_WIDTH, port.kind); assertFalse(port.swapped) // A's swap does not leak into C
        assertEquals(NdsLayoutKind.SIDE_BY_SIDE, NdsScreens.load(prefs, true).kind)
        assertTrue(NdsScreens.posKey(false, NdsLayoutKind.PORTRAIT_BALANCED, NdsScreen.TOP) != NdsScreens.posKey(false, NdsLayoutKind.PORTRAIT_TOUCH_FOCUS, NdsScreen.TOP))
    }

    @Test fun swapExchangesPositionsAndTouchFollowsTheLowerScreen() {
        val (w, h, dp) = phones[3]
        for (kind in NdsPortraitPresets.KINDS) {
            val a = NdsPortraitPresets.geometry(kind, false, w, h, dp).screens
            val b = NdsPortraitPresets.geometry(kind, true, w, h, dp).screens
            assertEquals(a[NdsScreen.TOP], b[NdsScreen.BOTTOM]); assertEquals(a[NdsScreen.BOTTOM], b[NdsScreen.TOP])
            // After the swap the touch rectangle is wherever the NDS lower screen now is.
            val lower = b[NdsScreen.BOTTOM]!!
            assertEquals(0 to 0, NdsScreens.toCore(lower.left, lower.top, lower))
            assertEquals(255 to 191, NdsScreens.toCore(lower.right, lower.bottom, lower))
        }
    }

    @Test fun classicEqualKeepsTheKeysAndMatchesTheScreens() {
        for ((w, h, dp) in phones) {
            val d = NdsPortraitPresets.geometry(NdsLayoutKind.PORTRAIT_CLASSIC_HANDHELD, false, w, h, dp)
            val e = NdsPortraitPresets.geometry(NdsLayoutKind.PORTRAIT_CLASSIC_EQUAL, false, w, h, dp)
            val et = e.screens[NdsScreen.TOP]!!; val eb = e.screens[NdsScreen.BOTTOM]!!
            assertEquals("equal widths ${w}x$h", et.width, eb.width, 0.5f)
            // The lower screen, and so the keys beside it, are the same size as in the current D.
            assertEquals(d.screens[NdsScreen.BOTTOM]!!.width, eb.width, 0.5f)
            for (k in listOf(PadKey.DPAD, PadKey.A, PadKey.B, PadKey.X, PadKey.Y)) assertEquals("$k scale", d.keys[k]!!.scale, e.keys[k]!!.scale, 0.0001f)
            assertTrue(e.speakers.size == 2 && e.hinge != null)
        }
    }

    @Test fun enlargedTopIsTemporaryAndHidesTheTouchScreen() {
        for ((w, h, dp) in phones) {
            val b = NdsPortraitPresets.geometry(NdsLayoutKind.PORTRAIT_TOUCH_FOCUS, false, w, h, dp)
            val big = NdsPortraitPresets.enlargedTop(b.screens, w)
            val t = big[NdsScreen.TOP]!!
            assertEquals(null, big[NdsScreen.BOTTOM])
            assertEquals(0.75f, t.height / t.width, 0.001f)
            assertTrue("larger than either screen", t.width >= b.screens.values.maxOf { it!!.width } - 0.5f)
            // Stays inside the area of the two screens: no key is covered.
            val top = b.screens.values.minOf { it!!.top }; val bottom = b.screens.values.maxOf { it!!.bottom }
            assertTrue(t.top >= top - 0.5f && t.bottom <= bottom + 0.5f && t.left >= -0.5f && t.right <= w + 0.5f)
            for ((k, p) in b.keys) if (k != PadKey.SWAP && k != PadKey.MENU) {
                val (bw, bh) = PadSizes.of(k, false)
                val hw = bw * dp * p.scale / 2f; val hh = bh * dp * p.scale / 2f
                val kb = Box(p.cx * w - hw, p.cy * h - hh, p.cx * w + hw, p.cy * h + hh)
                assertFalse("$k under the enlarged screen", kb.overlaps(t.box()))
            }
        }
    }

    @Test fun presetsKeepClearOfADisplayCutout() {
        // A tall notch (Android "display cutout" emulation): 48 dp at the top, 24 dp at the bottom.
        for (kind in NdsPortraitPresets.KINDS) for ((w, h, dp) in phones) {
            val top = 48f * dp; val bottom = 24f * dp
            val g = NdsPortraitPresets.geometry(kind, false, w, h, dp, top, bottom)
            for (s in g.screens.values.filterNotNull()) assertTrue("$kind screen under the cutout", s.top >= top - 0.5f && s.bottom <= h - bottom + 0.5f)
            for ((k, p) in g.keys) if (k != PadKey.MENU) {
                val (bw, bh) = PadSizes.of(k, false)
                val hh = bh * dp * p.scale / 2f
                assertTrue("$kind $k under the cutout", p.cy * h - hh >= top - 0.5f && p.cy * h + hh <= h - bottom + 0.5f)
                assertTrue(p.cx * w - bw * dp * p.scale / 2f >= -0.5f)
            }
            for (c in g.chips) assertTrue("$kind chip ${c.id} under the cutout", c.center.y - c.height / 2 >= top - 0.5f)
            // Without a cutout nothing changes.
            assertEquals(NdsPortraitPresets.geometry(kind, false, w, h, dp), NdsPortraitPresets.geometry(kind, false, w, h, dp, 0f, 0f))
        }
    }

    /** D-073: D is kept, D2 leaves the list; a saved D2 choice opens as D and D2's own data is not touched. */
    @Test fun retiredD2OpensAsDAndKeepsItsData() {
        assertEquals(
            listOf(NdsLayoutKind.PORTRAIT_BALANCED, NdsLayoutKind.PORTRAIT_TOUCH_FOCUS, NdsLayoutKind.PORTRAIT_FULL_WIDTH, NdsLayoutKind.PORTRAIT_CLASSIC_HANDHELD),
            NdsPortraitPresets.KINDS,
        )
        // the eight standard layouts are unchanged; E4-E picture-in-picture is a separate ninth layout after them
        assertEquals(8, NdsLayoutKind.entries.count { it !in NdsPortraitPresets.RETIRED && it != NdsLayoutKind.PIP })
        assertEquals(NdsLayoutKind.PIP, NdsLayoutKind.entries.last())
        val d2 = NdsLayoutKind.PORTRAIT_CLASSIC_EQUAL
        val prefs = mapOf(
            NdsScreens.kindKey(false) to d2.name,
            NdsScreens.swapKey(false, d2) to "true",
            NdsScreens.posKey(false, d2, NdsScreen.TOP) to "0.50000,0.30000,0.40000",
        )
        val c = NdsScreens.load(prefs, false)
        assertEquals(NdsLayoutKind.PORTRAIT_CLASSIC_HANDHELD, c.kind)
        assertEquals("D2 swap is not applied to D", false, c.swapped)
        assertTrue("D2 positions are not applied to D", c.custom.isEmpty())
        // landscape never uses a portrait preset, retired or not
        assertEquals(NdsLayoutKind.SIDE_BY_SIDE, NdsScreens.load(mapOf(NdsScreens.kindKey(true) to d2.name), true).kind)
        // D keeps its own design: a larger top screen above an equal-width-to-D2 lower screen (reference 777 × 583 / 497 × 372)
        val g = NdsPortraitPresets.geometry(NdsLayoutKind.PORTRAIT_CLASSIC_HANDHELD, false, 1080f, 2400f, 2.625f, 136f, 0f)
        assertTrue(g.screens[NdsScreen.TOP]!!.width > g.screens[NdsScreen.BOTTOM]!!.width * 1.3f)
        assertEquals(777f, g.screens[NdsScreen.TOP]!!.width, 2f); assertEquals(497f, g.screens[NdsScreen.BOTTOM]!!.width, 2f)
    }
}
