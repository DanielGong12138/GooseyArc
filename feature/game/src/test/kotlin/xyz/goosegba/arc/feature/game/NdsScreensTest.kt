// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** NDS dual-screen geometry against the measured 1.6-rc5 screenshots S08-01…S08-09 (±3 px). */
class NdsScreensTest {
    private val dp = 2.625f
    private val lw = 2400f; private val lh = 1080f
    private val pw = 1080f; private val ph = 2400f

    private fun near(msg: String, exp: Float, act: Float, tol: Float = 3f) = assertTrue("$msg: expected $exp, was $act", abs(exp - act) <= tol)
    private fun check(name: String, r: ScreenRect?, x: Float, y: Float, w: Float, h: Float) {
        requireNotNull(r) { "$name hidden" }
        near("$name x", x, r.left); near("$name y", y, r.top); near("$name w", w, r.width); near("$name h", h, r.height)
        near("$name 4:3", r.width * 3f / 4f, r.height, 0.5f)
    }
    private fun d(kind: NdsLayoutKind, land: Boolean, swapped: Boolean = false) =
        if (land) NdsScreens.defaults(kind, swapped, lw, lh, dp, true) else NdsScreens.defaults(kind, swapped, pw, ph, dp, false)

    @Test fun landscapeMatchesS08_01to04() {
        d(NdsLayoutKind.SIDE_BY_SIDE, true).let { check("sbs top", it[NdsScreen.TOP], 16f, 16f, 1180f, 885f); check("sbs bottom", it[NdsScreen.BOTTOM], 1204f, 16f, 1180f, 885f) }
        d(NdsLayoutKind.STACKED, true).let { check("stk top", it[NdsScreen.TOP], 853f, 16f, 694f, 520f); check("stk bottom", it[NdsScreen.BOTTOM], 853f, 544f, 694f, 520f) }
        d(NdsLayoutKind.BIG_SMALL, true).let { check("big", it[NdsScreen.TOP], 501f, 16f, 1398f, 1049f); check("small", it[NdsScreen.BOTTOM], 16f, 16f, 401f, 300f) }
        d(NdsLayoutKind.SINGLE, true).let { check("single", it[NdsScreen.TOP], 501f, 16f, 1398f, 1049f); assertNull(it[NdsScreen.BOTTOM]) }
    }

    @Test fun portraitMatchesS08_06to09() {
        d(NdsLayoutKind.STACKED, false).let { check("stk top", it[NdsScreen.TOP], 63f, 32f, 955f, 716f); check("stk bottom", it[NdsScreen.BOTTOM], 63f, 756f, 955f, 716f) }
        d(NdsLayoutKind.SIDE_BY_SIDE, false).let { check("sbs top", it[NdsScreen.TOP], 0f, 32f, 536f, 402f); check("sbs bottom", it[NdsScreen.BOTTOM], 544f, 32f, 536f, 402f) }
        d(NdsLayoutKind.BIG_SMALL, false).let { check("big", it[NdsScreen.TOP], 0f, 32f, 1080f, 810f); check("small", it[NdsScreen.BOTTOM], 16f, 858f, 454f, 340f) }
        d(NdsLayoutKind.SINGLE, false).let { check("single", it[NdsScreen.TOP], 0f, 32f, 1080f, 810f); assertNull(it[NdsScreen.BOTTOM]) }
    }

    @Test fun defaultsAndSwap() {
        assertEquals(NdsLayoutKind.SIDE_BY_SIDE, NdsScreens.defaultKind(true))
        assertEquals(NdsLayoutKind.STACKED, NdsScreens.defaultKind(false))
        for (k in listOf(NdsLayoutKind.STACKED, NdsLayoutKind.SIDE_BY_SIDE, NdsLayoutKind.BIG_SMALL)) for (land in listOf(true, false)) {
            val a = d(k, land); val b = d(k, land, swapped = true)
            assertEquals("$k $land", a[NdsScreen.TOP], b[NdsScreen.BOTTOM]); assertEquals(a[NdsScreen.BOTTOM], b[NdsScreen.TOP])
        }
        val s = d(NdsLayoutKind.SINGLE, true, swapped = true)
        assertNull(s[NdsScreen.TOP]); check("single bottom", s[NdsScreen.BOTTOM], 501f, 16f, 1398f, 1049f)
        assertEquals(NdsScreens.SwapLabel.EXCHANGE, NdsScreens.swapLabel(NdsConfig(NdsLayoutKind.STACKED)))
        assertEquals(NdsScreens.SwapLabel.EXCHANGE, NdsScreens.swapLabel(NdsConfig(NdsLayoutKind.SIDE_BY_SIDE)))
        assertEquals(NdsScreens.SwapLabel.SWITCH_MAIN, NdsScreens.swapLabel(NdsConfig(NdsLayoutKind.BIG_SMALL)))
        assertEquals(NdsScreens.SwapLabel.SHOW_BOTTOM, NdsScreens.swapLabel(NdsConfig(NdsLayoutKind.SINGLE)))
        assertEquals(NdsScreens.SwapLabel.SHOW_TOP, NdsScreens.swapLabel(NdsConfig(NdsLayoutKind.SINGLE, swapped = true)))
    }

    @Test fun adjustClampsAndKeepsAspect() {
        val wild = NdsScreens.clamp(NormScreen(-0.5f, 1.7f, 3f))
        assertEquals(0f, wild.cx); assertEquals(1f, wild.cy); assertEquals(1f, wild.w)
        assertEquals(0.15f, NdsScreens.clamp(NormScreen(0.5f, 0.5f, 0.01f)).w)
        val c = NdsConfig(NdsLayoutKind.SIDE_BY_SIDE, custom = mapOf(NdsScreen.BOTTOM to NormScreen(0.7f, 0.4f, 0.36f)))
        val r = NdsScreens.rects(c, lw, lh, dp, true)
        val b = r[NdsScreen.BOTTOM]!!
        near("cx", 0.7f * lw, b.cx); near("w", 0.36f * lw, b.width); near("4:3", b.width * 0.75f, b.height, 0.5f)
        assertEquals(36, NdsScreens.percent(b, lw))
        assertEquals(NdsScreens.defaults(NdsLayoutKind.SIDE_BY_SIDE, false, lw, lh, dp, true)[NdsScreen.TOP], r[NdsScreen.TOP]) // other screen untouched
        // round trip through prefs keys
        val prefs = mapOf(
            NdsScreens.kindKey(true) to "SIDE_BY_SIDE",
            NdsScreens.posKey(true, NdsLayoutKind.SIDE_BY_SIDE, NdsScreen.BOTTOM) to NormScreen(0.7f, 0.4f, 0.36f).encode(),
            NdsScreens.swapKey(true, NdsLayoutKind.SIDE_BY_SIDE) to "true",
        )
        val loaded = NdsScreens.load(prefs, true)
        assertEquals(NdsLayoutKind.SIDE_BY_SIDE, loaded.kind); assertTrue(loaded.swapped)
        assertEquals(0.36f, loaded.custom[NdsScreen.BOTTOM]!!.w, 1e-4f)
        assertEquals(NdsLayoutKind.STACKED, NdsScreens.load(emptyMap(), false).kind) // portrait remembered separately
    }

    @Test fun adjustedPairExchangesPositionsAndStylusWithoutChangingItsSlots() {
        for (kind in listOf(NdsLayoutKind.BIG_SMALL, NdsLayoutKind.STACKED, NdsLayoutKind.SIDE_BY_SIDE,
            NdsLayoutKind.PORTRAIT_TOUCH_FOCUS, NdsLayoutKind.PIP)) for (land in listOf(false, true)) {
            if (land && kind == NdsLayoutKind.PORTRAIT_TOUCH_FOCUS) continue
            val w = if (land) lw else pw
            val h = if (land) lh else ph
            val custom = mapOf(NdsScreen.TOP to NormScreen(.35f, .46f, .52f),
                NdsScreen.BOTTOM to NormScreen(.83f, .28f, .22f))
            for (slots in listOf(custom, custom - NdsScreen.TOP, custom - NdsScreen.BOTTOM)) {
                val a = NdsConfig(kind, custom = slots)
                val b = a.copy(swapped = true)
                val before = NdsScreens.rects(a, w, h, dp, land)
                val after = NdsScreens.rects(b, w, h, dp, land)
                val touch = after.getValue(NdsScreen.BOTTOM)!!
                assertEquals(before[NdsScreen.TOP], touch)
                assertEquals(before[NdsScreen.BOTTOM], after[NdsScreen.TOP])
                assertEquals(128 to 96, NdsScreens.toCore(touch.cx + .1f, touch.cy + .1f, touch))
                assertEquals(NdsScreen.TOP, NdsScreens.slotOf(b, NdsScreen.BOTTOM))
                assertEquals(before, NdsScreens.rects(b.copy(swapped = false), w, h, dp, land))
            }
        }
    }

    @Test fun touchMappingEdgesAndScale() {
        val b = ScreenRect(1204f, 16f, 1180f, 885f)
        assertEquals(0 to 0, NdsScreens.toCore(b.left, b.top, b))
        assertEquals(255 to 191, NdsScreens.toCore(b.right, b.bottom, b))
        assertEquals(128 to 96, NdsScreens.toCore(b.cx, b.cy, b))
        // outside → clamped to the edge (drag continues along the border)
        assertEquals(0 to 191, NdsScreens.toCore(b.left - 500f, b.bottom + 300f, b))
        assertEquals(255 to 0, NdsScreens.toCore(b.right + 1f, b.top - 1f, b))
        // after resizing / moving, the same relative point maps to the same core point
        val small = ScreenRect(16f, 858f, 454f, 340.5f)
        assertEquals(NdsScreens.toCore(b.left + b.width * 0.25f, b.top + b.height * 0.75f, b), NdsScreens.toCore(small.left + small.width * 0.25f, small.top + small.height * 0.75f, small))
    }

    /**
     * Cutout fix for the original layouts (D-074): with a punch hole / notch, screens stay out of the
     * safe inset, keep 4:3, never overlap each other, and the portrait "上下双屏" keeps its rc5 lower edge
     * (the keys below are not covered). Without a cutout everything is the rc5 geometry checked above.
     */
    @Test fun originalLayoutsAvoidTheCutout() {
        val phones = listOf(Triple(1080f, 1920f, 2.625f), Triple(1080f, 2400f, 2.625f), Triple(1080f, 2520f, 2.625f), Triple(720f, 1600f, 2f), Triple(1440f, 3200f, 3.5f))
        val originals = listOf(NdsLayoutKind.STACKED, NdsLayoutKind.BIG_SMALL, NdsLayoutKind.SIDE_BY_SIDE, NdsLayoutKind.SINGLE)
        for ((w, h, dens) in phones) for (k in originals) for (sw in listOf(false, true)) {
            for (cut in listOf(0f, 24f * dens, 52f * dens)) {
                val p = NdsScreens.defaults(k, sw, w, h, dens, false, cutTop = cut).values.filterNotNull()
                val ref = NdsScreens.defaults(k, sw, w, h, dens, false).values.filterNotNull()
                for (r in p) {
                    assertTrue("$k portrait top ${r.top} below cut $cut", r.top >= cut - 0.01f)
                    assertTrue("$k inside view", r.left >= -0.01f && r.right <= w + 0.01f)
                    near("$k 4:3", r.width * 0.75f, r.height, 0.5f)
                }
                if (p.size == 2) assertTrue("$k screens overlap", p[0].bottom <= p[1].top + 0.01f || p[1].bottom <= p[0].top + 0.01f || p[0].right <= p[1].left + 0.01f || p[1].right <= p[0].left + 0.01f)
                if (k == NdsLayoutKind.STACKED) near("stacked keeps its lower edge", ref.maxOf { it.bottom }, p.maxOf { it.bottom }, 0.5f)
                if (cut <= NdsScreens.PORTRAIT_TOP_DP * dens) assertEquals("no change when the hole fits the rc5 top margin", ref, p)
            }
            for (cut in listOf(0f, 30f * dens)) { // landscape: hole on the left or right edge
                for ((cl, cr) in listOf(cut to 0f, 0f to cut)) {
                    val l = NdsScreens.defaults(k, sw, h, w, dens, true, cutLeft = cl, cutRight = cr).values.filterNotNull()
                    for (r in l) {
                        assertTrue("$k landscape left ${r.left} vs cut $cl", r.left >= cl - 0.01f)
                        assertTrue("$k landscape right ${r.right} vs cut $cr", r.right <= h - cr + 0.01f)
                        assertTrue("$k landscape bottom", r.bottom <= w + 0.01f)
                        near("$k 4:3", r.width * 0.75f, r.height, 0.5f)
                    }
                    if (l.size == 2) assertTrue("$k landscape overlap", l[0].right <= l[1].left + 0.01f || l[1].right <= l[0].left + 0.01f || l[0].bottom <= l[1].top + 0.01f || l[1].bottom <= l[0].top + 0.01f)
                }
            }
        }
        // the measured devices (MuMu / Android 16 AVD: 1080 × 2400, 420 dpi, 136 px top inset)
        val stk = NdsScreens.defaults(NdsLayoutKind.STACKED, false, pw, ph, dp, false, cutTop = 136f)
        check("stk top cut", stk[NdsScreen.TOP], 97f, 136f, 885f, 664f)
        near("stk bottom edge as rc5", 1472f, stk[NdsScreen.BOTTOM]!!.bottom)
    }

    /** D-076: GB / GBC / GBA portrait machine keeps rc5 without a cutout; with one the glass starts below the safe inset. */
    @Test fun machinePortraitAvoidsTheCutout() {
        for (p in listOf(xyz.goosegba.arc.core.model.Platform.GB, xyz.goosegba.arc.core.model.Platform.GBC, xyz.goosegba.arc.core.model.Platform.GBA)) {
            val ref = machineGeometry(pw, ph, dp, p, false)
            assertEquals(ref, machineGeometry(pw, ph, dp, p, false, cutTop = 0f))
            assertEquals("small hole inside the rc5 margin: unchanged", ref, machineGeometry(pw, ph, dp, p, false, cutTop = 40f))
            val c = machineGeometry(pw, ph, dp, p, false, cutTop = 136f)
            assertTrue("$p glass ${c.screen.top} below the inset", c.screen.top >= 136f - 0.01f)
            near("$p same size", ref.screen.width, c.screen.width, 0.01f)
            assertEquals("landscape unchanged", machineGeometry(lw, lh, dp, p, true), machineGeometry(lw, lh, dp, p, true, cutTop = 136f))
        }
    }
}
