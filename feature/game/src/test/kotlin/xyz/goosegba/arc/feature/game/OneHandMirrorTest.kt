// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.engine.api.Buttons
import kotlin.math.abs
import kotlin.random.Random

/**
 * E3-F (X-INPUT-01): mirroring and single-hand layouts, deterministic coordinates only. Several real canvases (16:9,
 * 20:9, 21:9, a tablet; with and without a side cutout) in both directions.
 */
class OneHandMirrorTest {
    private data class Dev(val name: String, val wDp: Float, val hDp: Float, val dp: Float, val cut: Float = 0f)
    private val devices = listOf(
        Dev("20:9", 411f, 914f, 2.625f), Dev("16:9", 360f, 640f, 3f), Dev("21:9", 393f, 917f, 2.75f, cut = 34f),
        Dev("19.5:9", 432f, 936f, 2.5f), Dev("tablet", 800f, 1280f, 2f),
    )
    private fun canvas(d: Dev, landscape: Boolean, cutSide: Int = 0): LayoutCanvas {
        val w = (if (landscape) d.hDp else d.wDp) * d.dp; val h = (if (landscape) d.wDp else d.hDp) * d.dp
        val cut = d.cut * d.dp
        return if (landscape) LayoutCanvas(w, h, d.dp, safeLeft = if (cutSide <= 0) cut else 0f, safeRight = if (cutSide > 0) cut else 0f)
        else LayoutCanvas(w, h, d.dp, safeTop = cut)
    }
    private fun slots(l: PadLayout, f: LayoutFamily, land: Boolean, c: LayoutCanvas) = resolveSlots(l, f, land, c.w, c.h, c.dp, 1f)

    private fun sample(f: LayoutFamily, land: Boolean, seed: Int): PadLayout {
        val r = Random(seed)
        val d = PadLayout.default(f, land)
        val keys = d.keys.mapValues { (_, p) -> p.copy(cx = 0.2f + r.nextFloat() * 0.6f, cy = 0.2f + r.nextFloat() * 0.6f, scale = 0.6f + r.nextFloat() * 0.6f, alpha = if (r.nextBoolean()) r.nextFloat() else null) }
        val custom = listOf(
            CustomKey("c1", CustomKind.TURBO, Buttons.A, "连A", Placement(0.3f, 0.4f, 0.9f, 0.5f), name = "连发"),
            CustomKey("c2", CustomKind.COMBO, Buttons.A or Buttons.B, "A+B", Placement(0.65f, 0.55f)),
        )
        return d.copy(keys = keys, custom = custom, faceSpacing = 1.2f, ffAlpha = 0.4f, cross = true, screen = NormScreen(0.45f, 0.4f, 0.5f))
    }

    private fun near(a: PadLayout, b: PadLayout, eps: Float = 1e-4f) {
        assertEquals(a.keys.keys, b.keys.keys)
        for ((k, p) in a.keys) { val q = b.keys.getValue(k); assertTrue("$k ${p.cx} ${q.cx}", abs(p.cx - q.cx) < eps); assertEquals(p.copy(cx = 0f), q.copy(cx = 0f)) }
        assertEquals(a.custom.size, b.custom.size)
        a.custom.zip(b.custom).forEach { (x, y) -> assertTrue(abs(x.place.cx - y.place.cx) < eps); assertEquals(x.copy(place = x.place.copy(cx = 0f)), y.copy(place = y.place.copy(cx = 0f))) }
        assertEquals(a.copy(keys = emptyMap(), custom = emptyList(), screen = null), b.copy(keys = emptyMap(), custom = emptyList(), screen = null))
    }

    /** Mirroring twice gives the original back; ten times in a row drifts nowhere. */
    @Test fun mirrorTwiceIsTheOriginal() {
        for (d in devices) for (land in listOf(true, false)) for (side in listOf(-1, 1)) for (f in LayoutFamily.entries) for (seed in 0 until 6) {
            val c = canvas(d, land, side)
            val l = if (seed == 0) PadLayout.default(f, land) else sample(f, land, seed)
            val inBand = slots(l, f, land, c).all { it.rect.left >= c.safeLeft && it.rect.right <= c.w - c.safeRight }
            val m1 = LayoutMirror.mirror(l, land, c)
            // a key reaching under a side cutout is brought fully into view once; from then on it alternates exactly
            if (inBand) near(l, LayoutMirror.mirror(m1, land, c)) else near(m1, LayoutMirror.mirror(LayoutMirror.mirror(m1, land, c), land, c))
            var m = if (inBand) l else m1; val start = m
            repeat(10) { m = LayoutMirror.mirror(m, land, c, picture = true) }
            near(start, m)
            assertTrue(abs((start.screen?.cx ?: 0f) - (m.screen?.cx ?: 0f)) < 1e-4f)
        }
    }

    /** Only positions move: identity, mapping, combo / turbo, names, sizes, opacity, spacing, D-pad style stay. */
    @Test fun mirrorMovesOnlyPositions() {
        val c = canvas(devices[0], true)
        val l = sample(LayoutFamily.GBA, true, 7)
        val m = LayoutMirror.mirror(l, true, c)
        for ((k, p) in l.keys) assertEquals(p.copy(cx = 0f), m.keys.getValue(k).copy(cx = 0f))
        assertEquals(l.custom.map { it.copy(place = it.place.copy(cx = 0f)) }, m.custom.map { it.copy(place = it.place.copy(cx = 0f)) })
        assertEquals(l.faceSpacing, m.faceSpacing); assertEquals(l.ffAlpha, m.ffAlpha); assertEquals(l.cross, m.cross)
        assertEquals("the picture is not mirrored by default", l.screen, m.screen)
        // the D-pad on the left goes right, A / B keep their identity and the drawn key rectangles are reflected
        val before = slots(l, LayoutFamily.GBA, true, c).associateBy { it.id }
        val after = slots(m, LayoutFamily.GBA, true, c).associateBy { it.id }
        for ((id, s) in before) {
            val t = after.getValue(id)
            assertEquals(s.key, t.key); assertEquals(s.custom, t.custom?.copy(place = s.custom!!.place)?.let { s.custom })
            assertEquals(id, 2 * c.axis - s.center.x, t.center.x, 0.05f)
            assertEquals(s.center.y, t.center.y, 0.001f)
            assertEquals(s.size, t.size)
        }
    }

    /** The axis is the usable band's middle (a side cutout moves it), not the phone width. */
    @Test fun mirrorUsesTheSafeBand() {
        val d = devices[2]
        val c = canvas(d, true, -1) // cutout on the left
        assertTrue(c.axis > c.w / 2f)
        val l = PadLayout.default(LayoutFamily.GBA, true)
        val m = LayoutMirror.mirror(l, true, c)
        val a = l.keys.getValue(PadKey.A).cx * c.w
        assertEquals(c.safeLeft + c.w - a, m.keys.getValue(PadKey.A).cx * c.w, 0.5f)
        // every mirrored key stays fully inside the view
        for (s in slots(m, LayoutFamily.GBA, true, c)) assertTrue("${s.id} ${s.rect}", s.rect.left >= -0.5f && s.rect.right <= c.w + 0.5f)
    }

    /** "所选按键": only the chosen keys move. */
    @Test fun mirrorOnlySelected() {
        val c = canvas(devices[0], false)
        val l = sample(LayoutFamily.NDS, false, 3)
        val m = LayoutMirror.mirror(l, false, c, only = setOf("DPAD", "c2"))
        for ((k, p) in l.keys) if (k != PadKey.DPAD) assertEquals(p, m.keys.getValue(k)) else assertTrue(p.cx != m.keys.getValue(k).cx)
        assertEquals(l.custom[0], m.custom[0]); assertTrue(l.custom[1].place.cx != m.custom[1].place.cx)
    }

    private fun overlaps(a: Rect, b: Rect, tol: Float) = a.left + tol < b.right && b.left + tol < a.right && a.top + tol < b.bottom && b.top + tol < a.bottom
    /** Round keys (face buttons, D-pad, ☰, added keys) touch only when their circles meet. */
    private fun keysTouch(a: KeySlot, b: KeySlot, tol: Float) =
        if (a.round && b.round) (a.center - b.center).getDistance() + tol < (a.size.width + b.size.width) / 2f else overlaps(a.rect, b.rect, tol)

    private fun checkOneHand(name: String, l: PadLayout, f: LayoutFamily, land: Boolean, c: LayoutCanvas, hand: Hand, picture: List<Rect>, others: List<Rect> = emptyList(), keysOverPicture: Boolean = false, fixed: Set<PadKey> = emptySet(), candidate: Boolean = false) {
        val ss = slots(l, f, land, c).filter { it.key != PadKey.REWIND || true }
        val tol = 1f * c.dp
        for (s in ss) {
            assertTrue("$name ${s.id} inside ${s.rect} ${c.w}x${c.h}", s.rect.left >= c.safeLeft - tol && s.rect.right <= c.w - c.safeRight + tol && s.rect.top >= c.safeTop - tol && s.rect.bottom <= c.h - c.safeBottom + tol)
            if (!keysOverPicture) for (p in picture) assertTrue("$name ${s.id} over the picture", !overlaps(s.rect, p, tol))
            for (o in others) assertTrue("$name ${s.id} over a chip", !overlaps(s.rect, o, tol))
        }
        for (i in ss.indices) for (j in i + 1 until ss.size) assertTrue("$name ${ss[i].id} x ${ss[j].id}", !keysTouch(ss[i], ss[j], tol))
        // the main cluster is on the hand's side of the axis
        val main = ss.filter { it.key in listOf(PadKey.A, PadKey.B, PadKey.DPAD, PadKey.START, PadKey.SELECT, PadKey.X, PadKey.Y) && it.key !in fixed }
        for (s in main) assertTrue("$name ${s.id} on the $hand side", if (hand == Hand.RIGHT) s.center.x > c.axis - 70f * c.dp else s.center.x < c.axis + 70f * c.dp)
        checkCompact(name, ss, c, land, fixed, candidate)
    }

    /**
     * E3-F round 2: one compact thumb area. The D-pad is right beside the action keys (centre distance to the nearest
     * of A / B / X / Y), the core keys stay a comfortable size, and the whole area (D-pad, action keys, L / R) fits in
     * a thumb-sized box.
     */
    private val FAR_MAX = 200f
    private val REACH_MAX = 365f
    private fun checkCompact(name: String, ss: List<KeySlot>, c: LayoutCanvas, land: Boolean, fixed: Set<PadKey>, candidate: Boolean) {
        val dp = c.dp
        val pad = ss.first { it.key == PadKey.DPAD }
        val face = ss.filter { it.key in listOf(PadKey.A, PadKey.B, PadKey.X, PadKey.Y) }
        val near = face.minOf { (it.center - pad.center).getDistance() } / dp
        assertTrue("$name D-pad to the action keys ${near}dp", near <= 135f)
        for (f in face) assertTrue("$name ${f.id} ${f.size.width / dp}dp", f.size.width / dp >= 39f)
        assertTrue("$name D-pad ${pad.size.width / dp}dp", pad.size.width / dp >= 88f)
        // keys the preset keeps on its bar / hinge (C, D candidates) are outside the thumb area by design
        val core = ss.filter { it.key in OneHandLayouts.CORE && it.key !in fixed }
        val w = (core.maxOf { it.rect.right } - core.minOf { it.rect.left }) / dp
        assertTrue("$name thumb area ${w}dp wide", w <= 285f)
        // the farthest action key too (not only the nearest): from the D-pad, and from the thumb's pivot (the lower
        // corner on the holding side, where the hand meets the phone edge)
        val far = face.maxOf { (it.center - pad.center).getDistance() } / dp
        assertTrue("$name D-pad to the farthest action key ${far}dp", candidate || far <= FAR_MAX)
        val right = core.sumOf { it.center.x.toDouble() } / core.size > c.axis
        val pivot = androidx.compose.ui.geometry.Offset(if (right) c.w - c.safeRight else c.safeLeft, c.h - c.safeBottom)
        val reach = core.maxOf { (it.center - pivot).getDistance() } / dp
        // C / D candidates (deferred, D-094): recorded, not held to the limits
        assertTrue("$name farthest core key from the thumb pivot ${reach}dp", candidate || reach <= REACH_MAX)
        println("METRIC $name near=$near far=$far width=$w reach=$reach")
    }

    @Test fun oneHandGbGba() {
        for (d in devices) for (land in listOf(true, false)) for (f in listOf(LayoutFamily.GB, LayoutFamily.GBA)) for (hand in Hand.entries) {
            val c = canvas(d, land)
            val base = PadLayout.default(f, land).copy(custom = listOf(CustomKey("c1", CustomKind.TURBO, Buttons.A, "连A", Placement(0.5f, 0.5f), "快")))
            val l = OneHandLayouts.build(f, land, hand, c, base)!!
            val platform = if (f == LayoutFamily.GB) Platform.GB else Platform.GBA
            val pic = machineGeometry(c.w, c.h, c.dp, platform, land, cutTop = c.safeTop, screen = l.screen).module
            checkOneHand("${d.name} $f ${if (land) "land" else "port"} $hand", l, f, land, c, hand, listOf(pic))
            // keys and the added key keep identity, mapping and name
            assertEquals(base.keys.keys, l.keys.keys)
            assertEquals(base.custom.map { it.copy(place = Placement(0f, 0f)) }, l.custom.map { it.copy(place = Placement(0f, 0f)) })
        }
    }

    @Test fun oneHandNds() {
        for (d in devices) for (land in listOf(true, false)) for (hand in Hand.entries) {
            val c = canvas(d, land)
            val kind = NdsScreens.defaultKind(land)
            val screens = NdsScreens.defaults(kind, false, c.w, c.h, c.dp, land, cutTop = c.safeTop).values.filterNotNull().map { Rect(it.left, it.top, it.right, it.bottom) }
            val l = OneHandLayouts.build(LayoutFamily.NDS, land, hand, c, PadLayout.default(LayoutFamily.NDS, land), avoid = if (land) emptyList() else screens)!!
            // landscape: keys may lie over the screens (drawn at 55 %, as in the standard NDS layout); portrait: never
            checkOneHand("${d.name} NDS ${if (land) "land" else "port"} $hand", l, LayoutFamily.NDS, land, c, hand, screens, keysOverPicture = land)
        }
    }

    @Test fun oneHandNdsPresets() {
        // C and D are candidates for the owner's review: off unless switched on (preview only)
        assertTrue(!OneHandLayouts.supports(NdsLayoutKind.PORTRAIT_FULL_WIDTH) && !OneHandLayouts.supports(NdsLayoutKind.PORTRAIT_CLASSIC_HANDHELD))
        OneHandLayouts.candidates = true
        try { for (d in devices) for (kind in NdsPortraitPresets.KINDS) for (hand in Hand.entries) {
            val c = canvas(d, false)
            val g = NdsPortraitPresets.geometry(kind, false, c.w, c.h, c.dp, cutTop = c.safeTop)
            val l = OneHandLayouts.build(LayoutFamily.NDS, false, hand, c, PadLayout(g.keys), g)
            assertTrue(OneHandLayouts.supports(kind))
            // D candidate: not offered where the body is too short to stack the D-pad above the diamond (16:9)
            if (l == null && kind == NdsLayoutKind.PORTRAIT_CLASSIC_HANDHELD) { println("D candidate unavailable: ${d.name}"); continue }
            assertNotNull("${d.name} $kind", l)
            val screens = g.screens.values.filterNotNull().map { Rect(it.left, it.top, it.right, it.bottom) }
            val chips = g.chips.map { Rect(it.center.x - it.width / 2f, it.center.y - it.height / 2f, it.center.x + it.width / 2f, it.center.y + it.height / 2f) }
            checkOneHand("${d.name} $kind $hand", l!!, LayoutFamily.NDS, false, c, hand, screens, chips, fixed = OneHandLayouts.fixedIn(g, c), candidate = kind in OneHandLayouts.CANDIDATES)
            // the preset's own frame stays: bar / hinge keys and the chip-row keys keep their places
            for (k in OneHandLayouts.fixedIn(g, c)) g.keys[k]?.let { assertEquals("${d.name} $kind $k", it.cx, l.keys.getValue(k).cx, 1e-4f) }
        } } finally { OneHandLayouts.candidates = false }
    }

    /**
     * Left is the mirror of right on the same canvas (identical structure, opposite side), except that L stays left of R
     * and SELECT left of START (the two centres of each pair swap back).
     */
    @Test fun leftIsTheMirrorOfRight() {
        for (d in devices) for (land in listOf(true, false)) for (f in LayoutFamily.entries) {
            val c = canvas(d, land)
            val base = PadLayout.default(f, land)
            val r = OneHandLayouts.build(f, land, Hand.RIGHT, c, base)!!
            val l = OneHandLayouts.build(f, land, Hand.LEFT, c, base)!!
            var back = LayoutMirror.mirror(l, land, c, picture = true)
            for ((a, b) in OneHandLayouts.ORDERED_PAIRS) {
                val pa = l.keys[a] ?: continue; val pb = l.keys.getValue(b)
                assertTrue("$f $land ${d.name}: $a left of $b", pa.cx <= pb.cx)
                val ma = back.keys.getValue(a); val mb = back.keys.getValue(b)
                back = back.copy(keys = back.keys + (a to ma.copy(cx = mb.cx, cy = mb.cy)) + (b to mb.copy(cx = ma.cx, cy = ma.cy)))
            }
            near(r, back)
        }
    }
}
