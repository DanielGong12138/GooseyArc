// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.model.Platform

/**
 * D-133 UI-D01 / UI-D02: the landscape defaults fitted to the view. For every phone shape from 16:9 to 21:9 and the
 * usual densities: every key fully on screen, no two keys overlapping, GBA / GB keys clear of the picture, and the NDS
 * small keys clear of the touch screen whenever the band under the screens holds them.
 */
class FittedLayoutsTest {
    /** (width px, height px, density): NX809J 2688 × 1216, the rc5 reference 2400 × 1080, 16:9 … 21:9 and a tablet. */
    private val canvases = listOf(
        Triple(2688f, 1216f, 2.8125f), Triple(2688f, 1216f, 2.625f), Triple(2688f, 1216f, 3.0f),
        Triple(2400f, 1080f, 2.625f), Triple(2400f, 1080f, 2.75f), Triple(1920f, 1080f, 2.625f), Triple(2160f, 1080f, 2.625f),
        Triple(2340f, 1080f, 2.625f), Triple(2520f, 1080f, 2.625f), Triple(3200f, 1440f, 3.5f), Triple(1600f, 720f, 1.75f),
        Triple(2560f, 1600f, 2.0f),
    )

    private fun slots(l: PadLayout, f: LayoutFamily, c: LayoutCanvas, hidden: Set<PadKey> = emptySet()) =
        resolveSlots(l, f, true, c.w, c.h, c.dp, 0.85f, hidden)

    private fun inside(r: Rect, c: LayoutCanvas) = r.left >= -0.5f && r.top >= -0.5f && r.right <= c.w + 0.5f && r.bottom <= c.h + 0.5f
    private fun overlap(a: Rect, b: Rect) = a.left < b.right - 0.5f && b.left < a.right - 0.5f && a.top < b.bottom - 0.5f && b.top < a.bottom - 0.5f

    /** Round keys (A / B / X / Y, D-pad, ☰, rewind) are discs: two discs overlap when their centres are closer than the radii. */
    private fun hit(a: KeySlot, b: KeySlot): Boolean =
        if (a.round && b.round) (a.center - b.center).getDistance() < (minOf(a.size.width, a.size.height) + minOf(b.size.width, b.size.height)) / 2f - 0.5f
        else overlap(a.rect, b.rect)

    private fun noOverlaps(s: List<KeySlot>, what: String) {
        for (i in s.indices) for (j in i + 1 until s.size)
            assertTrue("$what: ${s[i].id} overlaps ${s[j].id}", !hit(s[i], s[j]))
    }

    @Test fun defaultPairUsesAvailableWidthAndLeavesSavedLayoutsAlone() {
        for ((w, h, d) in canvases + listOf(Triple(2688f, 1216f, 3.25f), Triple(1040f, 810f, 2f))) {
            val c = LayoutCanvas(w, h, d, 33f, 8f, 10f, 6f)
            val cfg = NdsConfig(NdsLayoutKind.SIDE_BY_SIDE)
            fun fit(n: NdsConfig, saved: Boolean = false) = FittedLayouts.sideBySide(c, n, saved, LayoutVariant.STANDARD)
            assertTrue(fit(cfg, true) == null)
            assertTrue(fit(cfg.copy(custom = mapOf(NdsScreen.TOP to NormScreen(.5f,.5f,.3f)))) == null)
            assertTrue(FittedLayouts.sideBySide(c, cfg, false, LayoutVariant.MIRROR) == null)
            val normal = fit(cfg)!!
            val reversed = fit(cfg.copy(swapped = true))!!
            assertEquals(normal.screens[NdsScreen.TOP], reversed.screens[NdsScreen.BOTTOM])
            assertEquals(normal.keys, reversed.keys)
            val keys = slots(normal.keys, LayoutFamily.NDS, c)
            noOverlaps(keys, c.toString())
            for (screen in normal.screens.values.filterNotNull()) {
                assertEquals(screen.width * .75f, screen.height, .001f)
                val (x, y) = NdsScreens.toCore(screen.cx, screen.cy, screen)
                assertTrue(x in 127..128 && y in 95..96)
                assertTrue(screen.width > .44f * (w - c.safeLeft - c.safeRight))
                assertTrue(screen.left >= c.safeLeft && screen.right <= w - c.safeRight)
                assertTrue(screen.top >= c.safeTop && screen.bottom <= h - c.safeBottom + .01f)
                for (slot in keys) assertTrue(inside(slot.rect, c))
            }
        }
    }

    @Test fun overlayTouchOwnershipMatchesVisibleKeysAndFollowsSwappedScreen() {
        val c = LayoutCanvas(2688f, 1216f, 3.25f)
        val cfg = NdsConfig(NdsLayoutKind.SIDE_BY_SIDE)
        val fit = FittedLayouts.sideBySide(c, cfg, false, LayoutVariant.STANDARD)!!
        val pair = fit.screens
        val keys = slots(fit.keys, LayoutFamily.NDS, c)
        val x = keys.first { it.key == PadKey.X }
        val point = x.center
        assertEquals(NdsScreen.BOTTOM, NdsScreens.screenAt(cfg, pair, point.x, point.y))
        assertTrue(!preferLowerTouch(keys, point, false))
        assertTrue(preferLowerTouch(keys, point, true))
        assertTrue(preferLowerTouch(listOf(x.copy(alpha = 0f)), point, false))
        val edge = androidx.compose.ui.geometry.Offset(point.x, x.rect.top - 2f)
        assertTrue(hitTest(listOf(x), edge, c.dp).isNotEmpty())
        assertTrue(preferLowerTouch(listOf(x), edge, false))
        val swapped = cfg.copy(swapped = true)
        val after = NdsScreens.rects(swapped, c.w, c.h, c.dp, true)
        assertEquals(NdsScreen.TOP, NdsScreens.screenAt(swapped, after, point.x, point.y))
        assertEquals(pair[NdsScreen.TOP], after[NdsScreen.BOTTOM])
    }

    @Test fun gbaAndGbLandscapeKeysClearOfEachOtherAndThePicture() {
        for ((w, h, d) in canvases) for (f in listOf(LayoutFamily.GBA, LayoutFamily.GB)) {
            val c = LayoutCanvas(w, h, d)
            val l = FittedLayouts.fitted(f, true, c)
            val s = slots(l, f, c)
            val what = "$f ${w.toInt()}x${h.toInt()}@$d"
            s.forEach { assertTrue("$what: ${it.id} off screen ${it.rect}", inside(it.rect, c)) }
            noOverlaps(s, what)
            val glass = machineGeometry(w, h, d, if (f == LayoutFamily.GB) Platform.GB else Platform.GBA, true, screen = l.screen).screen
            // ASSERTION-CHANGE D-134 D02: old test allowed keys on the picture below 2.1:1 and
            // required null screen. Keep full size wherever controls fit, require native aspect and
            // zero overlap even on 16:9 and tablets. See docs/dev-log/D134_LAYOUT.md.
            s.forEach { assertTrue("$what: ${it.id} on the picture", !overlap(it.rect, glass)) }
            val platform = if (f == LayoutFamily.GB) Platform.GB else Platform.GBA
            val full = machineGeometry(w, h, d, platform, true).screen
            assertEquals(what, minOf(full.width, w - 286.4f * d), glass.width, 0.01f)
            assertEquals(what, screenAspect(platform), glass.width / glass.height, 0.0001f)
        }
    }

    @Test fun gbaLandscapeWithASideCutoutKeepsKeysOffThePictureAndOutOfTheCutout() {
        // D-133 lead (D02 follow-up): a landscape display cutout on one side (A12 emulator: 136 px at 420 dpi = 52 dp; punch-hole
        // phones about 30-50 dp) narrows only that side's column; its keys shrink together instead of reaching onto the
        // picture or into the cutout. Seen on A12 2400 x 1080 before the change: L and the D-pad about 35 px on the picture.
        // insets in dp (a cutout's size follows the density): 30 dp and 52 dp (= A12's 136 px at 2.625)
        for ((w, h, d) in canvases.filter { it.first / it.second >= 2.1f }) for (insetDp in listOf(30f, 52f)) for (left in listOf(true, false))
            for (f in listOf(LayoutFamily.GBA, LayoutFamily.GB)) {
                val inset = insetDp * d
                val c = if (left) LayoutCanvas(w, h, d, safeLeft = inset) else LayoutCanvas(w, h, d, safeRight = inset)
                val l = FittedLayouts.fitted(f, true, c)
                val s = slots(l, f, c)
                val what = "$f ${w.toInt()}x${h.toInt()}@$d cutout ${insetDp.toInt()}dp ${if (left) "left" else "right"}"
                s.forEach { assertTrue("$what: ${it.id} off screen ${it.rect}", inside(it.rect, c)) }
                s.forEach { assertTrue("$what: ${it.id} in the cutout ${it.rect}", if (left) it.rect.left >= inset - 0.5f else it.rect.right <= w - inset + 0.5f) }
                noOverlaps(s, what)
                val glass = machineGeometry(w, h, d, if (f == LayoutFamily.GB) Platform.GB else Platform.GBA, true, screen = l.screen).screen
                s.forEach { assertTrue("$what: ${it.id} on the picture", !overlap(it.rect, glass)) }
                // ASSERTION-CHANGE D-134 D02: a shifted picture now carries an explicit screen.
                // Check its actual width and centre, not the previous sentinel.
                val platform = if (f == LayoutFamily.GB) Platform.GB else Platform.GBA
                assertEquals(what, machineGeometry(w, h, d, platform, true).screen.width, glass.width, 0.01f)
                assertEquals(what, c.axis, glass.center.x, 0.01f)
            }
    }

    @Test fun pairedKeysRetainTheirTouchSizeAcrossSafeAreas() {
        for ((w, h, d) in canvases) for ((left, right) in listOf(52f to 0f, 0f to 52f, 72f to 16f, 30f to 30f)) {
            val c = LayoutCanvas(w, h, d, left * d, 8f * d, right * d, 16f * d)
            val l = FittedLayouts.fitted(LayoutFamily.GBA, true, c)
            val what = "$c"
            assertTrue(what, FittedLayouts.fits(LayoutFamily.GBA, l, c))
            val keys = slots(l, LayoutFamily.GBA, c).associateBy { it.key }
            for ((a, b) in listOf(PadKey.L to PadKey.R, PadKey.SELECT to PadKey.START, PadKey.A to PadKey.B)) {
                assertEquals(what, keys.getValue(a).size, keys.getValue(b).size)
                assertEquals(what, PadSizes.of(a, true).first * d, keys.getValue(a).size.width, 0.01f)
            }
            val glass = machineGeometry(w, h, d, Platform.GBA, true, screen = l.screen).screen
            assertEquals(what, 1.5f, glass.width / glass.height, 0.0001f)
            assertTrue(what, glass.top >= c.safeTop && glass.bottom <= h - c.safeBottom)
        }
    }

    @Test fun shortLandscapeUsesBothColumnsWithoutClipping() {
        for (h in listOf(270f, 300f, 330f, 350f)) {
            val c = LayoutCanvas(660f, h, 1f, safeRight = 60f)
            val l = FittedLayouts.fitted(LayoutFamily.GBA, true, c)
            assertTrue("$c", FittedLayouts.fits(LayoutFamily.GBA, l, c))
            assertTrue(l.keys.getValue(PadKey.A).scale * 73f >= 48f)
        }
    }

    @Test fun gbaLandscapeWithoutCutoutIsUnchangedByTheCutoutRule() {
        // reverse proof: with no inset both side factors are 1, so every key keeps the scale it had (1, the D-pad >= MIN_DPAD)
        for ((w, h, d) in canvases) {
            val l = FittedLayouts.fitted(LayoutFamily.GBA, true, LayoutCanvas(w, h, d))
            l.keys.forEach { (k, p) -> if (k == PadKey.DPAD) assertTrue("$k ${p.scale}", p.scale >= FittedLayouts.MIN_DPAD - 1e-4f) else assertEquals("$k", 1f, p.scale, 1e-4f) }
        }
    }

    @Test fun storedGbaDefaultDoesNotFitTheFittedOneDoes() {
        // UI-D02: the stored (rc5) default lays SELECT / START, B, the D-pad and the dial over the machine's picture even on
        // the 2400 × 1080 view it was measured on, and on NX809J; FittedLayouts.fits() keeps a stored default only where
        // it fits, so in practice the fitted one is used on every phone shape
        for (c in listOf(LayoutCanvas(2400f, 1080f, 2.625f), LayoutCanvas(2688f, 1216f, 2.8125f))) {
            assertTrue(!FittedLayouts.fits(LayoutFamily.GBA, PadLayout.default(LayoutFamily.GBA, true), c))
            assertTrue(FittedLayouts.fits(LayoutFamily.GBA, FittedLayouts.fitted(LayoutFamily.GBA, true, c), c))
        }
    }

    @Test fun referenceGbaPictureKeepsItsFullSize() {
        // 2400 × 1080 (A12, the rc5 reference): the D-pad gives a little size, the picture none
        assertEquals(null, FittedLayouts.fitted(LayoutFamily.GBA, true, LayoutCanvas(2400f, 1080f, 2.625f)).screen)
    }

    @Test fun nx809jGbaPictureKeepsItsFullSize() {
        // UI-D02 device: the columns beside the full-size picture hold the keys, the picture is not made smaller
        val l = FittedLayouts.fitted(LayoutFamily.GBA, true, LayoutCanvas(2688f, 1216f, 2.8125f))
        assertEquals(null, l.screen)
    }

    @Test fun ndsLandscapeDiamondNeverOverlapsAndStaysOnScreen() {
        for ((w, h, d) in canvases) for (kind in listOf(NdsLayoutKind.SIDE_BY_SIDE, NdsLayoutKind.STACKED, NdsLayoutKind.BIG_SMALL, NdsLayoutKind.SINGLE, NdsLayoutKind.PIP)) {
            val c = LayoutCanvas(w, h, d)
            val screens = NdsScreens.defaults(kind, false, w, h, d, true).values.filterNotNull()
            val l = FittedLayouts.fitted(LayoutFamily.NDS, true, c, screens)
            val what = "NDS $kind ${w.toInt()}x${h.toInt()}@$d"
            val s = slots(l, LayoutFamily.NDS, c)
            s.forEach { assertTrue("$what: ${it.id} off screen ${it.rect}", inside(it.rect, c)) }
            // the keys that were overlapping (UI-D01): A, B, X, Y, the D-pad, L, R never overlap each other
            val big = s.filter { it.key in setOf(PadKey.A, PadKey.B, PadKey.X, PadKey.Y, PadKey.DPAD, PadKey.L, PadKey.R) }
            noOverlaps(big, what)
            // A is never covered by any other key
            val a = s.first { it.key == PadKey.A }
            s.filter { it !== a }.forEach { assertTrue("$what: ${it.id} covers A", !hit(it, a)) }
            if (kind == NdsLayoutKind.SIDE_BY_SIDE || (kind == NdsLayoutKind.STACKED && w / h >= 2.0f)) noOverlaps(s, what)
        }
    }

    @Test fun compactNdsKeepsControlsSeparateAfterSwap() {
        val canvases = listOf(1440f, 1480f).flatMap { width ->
            listOf(0f to 0f, 82f to 0f, 0f to 82f).map { (left, right) ->
                LayoutCanvas(width, 720f, 2.625f, safeLeft = left, safeRight = right)
            }
        }
        for (swapped in listOf(false, true)) for (c in canvases) {
            val screens = NdsScreens.defaults(NdsLayoutKind.SIDE_BY_SIDE, swapped, c.w, c.h, c.dp, true,
                cutLeft = c.safeLeft, cutRight = c.safeRight)
            val bottom = screens.getValue(NdsScreen.BOTTOM)!!
            val touch = Rect(bottom.left, bottom.top, bottom.right, bottom.bottom)
            val layout = FittedLayouts.fitted(LayoutFamily.NDS, true, c, screens.values.filterNotNull(), bottom)
            val keys = slots(layout, LayoutFamily.NDS, c)
            noOverlaps(keys, "$c swapped=$swapped")
            keys.forEach {
                assertTrue(it.id, inside(it.rect, c) && it.rect.left >= c.safeLeft && it.rect.right <= c.w - c.safeRight)
            }
            for (key in listOf(PadKey.SELECT, PadKey.START, PadKey.SWAP, PadKey.MENU, PadKey.FF, PadKey.REWIND))
                assertTrue("$key overlaps touch", !overlap(keys.first { it.key == key }.rect, touch))
        }
    }

    @Test fun overlappingNdsScreensAreOneObstacleEvenWhenIntegerScalingMakesThemEqual() {
        val c = LayoutCanvas(1280f, 960f, 2f)
        for (swapped in listOf(false, true)) for (mode in ScaleMode.entries) {
            val same = NormScreen(.5f, .5f, .75f)
            val second = if (mode == ScaleMode.INTEGER) same.copy(w = .70f) else same
            val config = NdsConfig(NdsLayoutKind.BIG_SMALL, swapped,
                mapOf(NdsScreen.TOP to same, NdsScreen.BOTTOM to second))
            val raw = NdsScreens.rects(config, c.w, c.h, c.dp, true)
            val screens = DisplayFit.ndsRects(raw, mode)
            val bottom = screens.getValue(NdsScreen.BOTTOM)!!
            assertEquals(bottom, screens[NdsScreen.TOP])
            val fit = FittedLayouts.fitted(LayoutFamily.NDS, true, c, screens.values.filterNotNull(), bottom)
            assertEquals(FittedLayouts.fitted(LayoutFamily.NDS, true, c, listOf(bottom), bottom), fit)
            assertEquals(NdsScreen.BOTTOM, NdsScreens.screenAt(config, screens, bottom.cx, bottom.cy))
            slots(fit, LayoutFamily.NDS, c).forEach { assertTrue(it.id, inside(it.rect, c)) }
        }
    }

    @Test fun ndsWindowShorterThanDpadFitsKeysInsideSafeAreaWithoutChangingScreens() {
        for (c in listOf(LayoutCanvas(960f, 320f, 2f),
            LayoutCanvas(960f, 360f, 2f, safeTop = 32f, safeBottom = 26f, safeLeft = 50f),
            LayoutCanvas(720f, 368f, 2.625f, safeRight = 68f))) {
            for (kind in listOf(NdsLayoutKind.SINGLE, NdsLayoutKind.BIG_SMALL, NdsLayoutKind.PIP)) {
                val screens = NdsScreens.defaults(kind, true, c.w, c.h, c.dp, true,
                    c.safeTop, c.safeBottom, c.safeLeft, c.safeRight)
                val bottom = screens.getValue(NdsScreen.BOTTOM)!!
                val fit = FittedLayouts.fitted(LayoutFamily.NDS, true, c, screens.values.filterNotNull(), bottom)
                assertEquals(PadLayout.default(LayoutFamily.NDS, true).keys.keys, fit.keys.keys)
                assertEquals(null, fit.screen)
                val keys = slots(fit, LayoutFamily.NDS, c)
                noOverlaps(keys, "$kind $c")
                for (key in keys) with(key.rect) {
                    assertTrue("$kind $c ${key.id} $this", width > 0f && height > 0f &&
                        left >= c.safeLeft && top >= c.safeTop && right <= c.w - c.safeRight && this.bottom <= c.h - c.safeBottom)
                }
            }
        }
    }

    @Test fun ndsSideBySideSmallKeysLeaveTheTouchScreenOnPhones() {
        for ((w, h, d) in canvases.filter { it.first / it.second in 2.0f..2.25f }) {
            val c = LayoutCanvas(w, h, d)
            val screens = NdsScreens.defaults(NdsLayoutKind.SIDE_BY_SIDE, false, w, h, d, true)
            val bottom = screens[NdsScreen.BOTTOM]!!
            val touch = Rect(bottom.left, bottom.top, bottom.right, bottom.bottom)
            val l = FittedLayouts.fitted(LayoutFamily.NDS, true, c, screens.values.filterNotNull(), bottom)
            val s = slots(l, LayoutFamily.NDS, c)
            for (k in listOf(PadKey.SELECT, PadKey.START, PadKey.SWAP, PadKey.MENU, PadKey.FF, PadKey.REWIND))
                assertTrue("${w.toInt()}x${h.toInt()}@$d: $k on the touch screen", !overlap(s.first { it.key == k }.rect, touch))
        }
    }

    @Test fun ndsStackedLandscapeLeavesBothScreensFree() {
        for ((w, h, d) in canvases.filter { it.first / it.second >= 2.0f }) {
            val c = LayoutCanvas(w, h, d)
            val screens = NdsScreens.defaults(NdsLayoutKind.STACKED, false, w, h, d, true).values.filterNotNull()
            val l = FittedLayouts.fitted(LayoutFamily.NDS, true, c, screens)
            val s = slots(l, LayoutFamily.NDS, c)
            for (k in s) for (r in screens) assertTrue("${w.toInt()}x${h.toInt()}@$d: ${k.id} on a screen", !overlap(k.rect, Rect(r.left, r.top, r.right, r.bottom)))
        }
    }

    @Test fun portraitAndSavedLayoutsAreUntouched() {
        for (f in listOf(LayoutFamily.GB, LayoutFamily.GBA, LayoutFamily.NDS)) assertEquals(PadLayout.default(f, false), FittedLayouts.fitted(f, false, LayoutCanvas(1216f, 2688f, 2.8125f)))
        // no canvas yet (first frame): the stored default
        for (f in LayoutFamily.entries) assertEquals(PadLayout.default(f, true), FittedLayouts.fitted(f, true, LayoutCanvas(0f, 0f, 2.8125f)))
    }
}
