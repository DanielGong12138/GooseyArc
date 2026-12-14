// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.max
import kotlin.math.min

/*
 * E3-F single-hand layouts and mirroring (X-INPUT-01). Pure Kotlin: every position is computed from the real layout
 * canvas (px, density, safe insets), never from the phone width alone, and checked by JVM tests on several screen sizes.
 *
 * Both only move controls in space. Nothing here touches what a key does: PadKey / CustomKey identity, bits (mapping),
 * combo and turbo kinds, labels, icons, the D-pad direction logic, the game picture's content or direction, the NDS
 * screens' identity, touch mapping or swap — the pad resolves touches from the moved rectangles exactly as before.
 */

/** Which saved layout of a family and orientation (and NDS preset) is in use. */
enum class LayoutVariant { STANDARD, LEFT, RIGHT, MIRROR;
    /** Suffix of the store key / file name ("" for the original layout, so old keys and files stay as they are). */
    val suffix: String get() = if (this == STANDARD) "" else name

    companion object {
        fun of(s: String?): LayoutVariant = entries.firstOrNull { it.name == s } ?: STANDARD
        /** The variants a player can pick in the editor's layout menu (MIRROR appears once one was saved). */
        val ONE_HAND = listOf(LEFT, RIGHT)
    }
}

enum class Hand { LEFT, RIGHT }

/**
 * Which variant is in use, per family + orientation (+ NDS portrait preset): a portable setting (settings.json, E0-S sync,
 * full backup) under [KEY], e.g. {"GBA-land":"RIGHT","NDS-port-PORTRAIT_BALANCED":"LEFT"}. Missing = the original layout.
 */
object ActiveLayouts {
    const val KEY = "padlayout.active"

    fun slot(f: LayoutFamily, landscape: Boolean, preset: NdsLayoutKind? = null) =
        "${f.name}-${if (landscape) "land" else "port"}" + (preset?.let { "-${it.name}" } ?: "")

    fun decode(s: String?): Map<String, LayoutVariant> = runCatching {
        val o = org.json.JSONObject(s ?: return emptyMap())
        o.keys().asSequence().mapNotNull { k -> LayoutVariant.entries.firstOrNull { it.name == o.optString(k) }?.takeIf { it != LayoutVariant.STANDARD }?.let { k to it } }.toMap()
    }.getOrDefault(emptyMap())

    fun encode(m: Map<String, LayoutVariant>): String? {
        val o = org.json.JSONObject()
        for ((k, v) in m.toSortedMap()) if (v != LayoutVariant.STANDARD) o.put(k, v.name)
        return if (o.length() == 0) null else o.toString()
    }
}

/** The layout canvas: the view in px, its density and the safe insets (display cutout) in px. */
data class LayoutCanvas(
    val w: Float, val h: Float, val dp: Float,
    val safeLeft: Float = 0f, val safeTop: Float = 0f, val safeRight: Float = 0f, val safeBottom: Float = 0f,
) {
    /** The vertical mirror axis: the middle of the usable band between the left and right insets (px). */
    val axis: Float get() = (safeLeft + w - safeRight) / 2f
}

object LayoutMirror {
    /** Half width (px) of a key as drawn, so a mirrored key stays fully inside the view. */
    fun halfWidth(key: PadKey?, p: Placement, landscape: Boolean, dp: Float): Float {
        val (bw, bh) = key?.let { PadSizes.of(it, landscape) } ?: PadSizes.custom(landscape)
        val upright = key == PadKey.FF && p.vertical
        return (if (upright) bh else bw) * dp * p.scale / 2f
    }

    /** One x (fraction of the view) reflected on the usable band's axis; kept inside the view for a key [half] px wide. */
    fun x(cx: Float, c: LayoutCanvas, half: Float = 0f): Float {
        val px = 2f * c.axis - cx * c.w
        val lo = half; val hi = c.w - half
        return (if (lo <= hi) px.coerceIn(lo, hi) else c.w / 2f) / c.w
    }

    /**
     * Mirrors the chosen controls left ↔ right. [only] = ids (PadKey names / custom ids) to move; null = every control.
     * [picture]: also mirror the GB / GBC / GBA picture's place (off by default; the picture itself is never flipped).
     * Only cx changes: cy, size, opacity, the upright dial, face spacing, names, kinds and bits stay as they are.
     * Reflecting twice gives the original back (within float rounding) for every control inside the usable band.
     */
    fun mirror(l: PadLayout, landscape: Boolean, c: LayoutCanvas, only: Set<String>? = null, picture: Boolean = false): PadLayout {
        fun chosen(id: String) = only == null || id in only
        val keys = l.keys.mapValues { (k, p) -> if (!chosen(k.name)) p else p.copy(cx = x(p.cx, c, halfWidth(k, p, landscape, c.dp))) }
        val custom = l.custom.map { k -> if (!chosen(k.id)) k else k.copy(place = k.place.copy(cx = x(k.place.cx, c, halfWidth(null, k.place, landscape, c.dp)))) }
        val screen = if (picture && l.screen != null) l.screen.copy(cx = x(l.screen.cx, c)) else l.screen
        return l.copy(keys = keys, custom = custom, screen = screen)
    }
}

/**
 * Single-hand layouts: every key of the platform gathered on one side, within the thumb's reach, sized for one thumb.
 * Built as the right-hand version (positions in dp measured from the usable band's right edge and from the top / bottom
 * of the controls area); the left-hand version is its mirror on the same canvas, so both are exact counterparts.
 * Independent of the player's standard layout, which is never changed; the player's added keys come along (same ids,
 * mapping, names) and are placed next to the cluster.
 */
object OneHandLayouts {
    /** The keys of the thumb area (the D-pad, the action keys and the shoulders). */
    val CORE = setOf(PadKey.DPAD, PadKey.A, PadKey.B, PadKey.X, PadKey.Y, PadKey.L, PadKey.R)

    /** A key's place in the right-hand template: [d] dp left of the right edge; [y] dp in the view; [s] scale. */
    private data class T(val d: Float, val y: Float, val s: Float)

    /**
     * [base] supplies what is kept from the player's layout (added keys, opacity per key, dial opacity, D-pad style).
     * [nds]: the NDS portrait preset in use (its own rows and chips), null for the family layouts.
     */
    fun build(family: LayoutFamily, landscape: Boolean, hand: Hand, c: LayoutCanvas, base: PadLayout, nds: NdsPortraitPresets.Geometry? = null, avoid: List<Rect> = emptyList()): PadLayout? {
        val right = buildRight(family, landscape, c, base, nds, avoid) ?: return null
        if (hand == Hand.RIGHT) return right
        // An NDS preset's chip-row keys (⇅, dial, rewind) stay in the preset's frame: only the cluster is mirrored.
        val fixed = if (family == LayoutFamily.NDS) fixedIn(nds, c) else emptySet()
        val ids = (right.keys.keys.filter { it !in fixed }.map { it.name } + right.custom.map { it.id }).toSet()
        return keepOrder(LayoutMirror.mirror(right, landscape, c, only = ids, picture = true), fixed)
    }

    /** Pairs that keep their left-to-right order in the left-hand layout (L left of R, SELECT left of START). */
    internal val ORDERED_PAIRS = listOf(PadKey.L to PadKey.R, PadKey.SELECT to PadKey.START)

    /**
     * The left-hand layout is the right-hand one mirrored, except that a pair in [ORDERED_PAIRS] swaps places back so it
     * reads as on the device (otherwise R would sit left of L). Only the two centres swap; each key keeps its own size.
     */
    private fun keepOrder(l: PadLayout, fixed: Set<PadKey>): PadLayout {
        var keys = l.keys
        for ((a, b) in ORDERED_PAIRS) {
            if (a in fixed || b in fixed) continue
            val pa = keys[a] ?: continue; val pb = keys[b] ?: continue
            if (pa.cx > pb.cx) keys = keys + (a to pa.copy(cx = pb.cx, cy = pb.cy)) + (b to pb.copy(cx = pa.cx, cy = pa.cy))
        }
        return l.copy(keys = keys)
    }

    /**
     * NDS portrait presets with a single-hand version: A and B; C and D only as candidates for the owner's review
     * ([CANDIDATES], L / ⇄ / R on a bar between the screens), off unless [candidates] is set.
     */
    fun supports(kind: NdsLayoutKind?): Boolean = kind == null || !NdsPortraitPresets.isPreset(kind) ||
        kind == NdsLayoutKind.PORTRAIT_BALANCED || kind == NdsLayoutKind.PORTRAIT_TOUCH_FOCUS || (candidates && kind in CANDIDATES)

    /** C and D single-hand candidates (preview only until the owner decides). */
    val CANDIDATES = setOf(NdsLayoutKind.PORTRAIT_FULL_WIDTH, NdsLayoutKind.PORTRAIT_CLASSIC_HANDHELD)
    @Volatile var candidates = false

    /** How an NDS portrait preset is framed: A / B (rows below the screens), C (bar between the screens), D (handheld body). */
    internal enum class PresetStyle { BALANCED, BAR, CLASSIC }
    internal fun presetStyle(nds: NdsPortraitPresets.Geometry, c: LayoutCanvas): PresetStyle = when {
        nds.hinge != null -> PresetStyle.CLASSIC
        nds.keys[PadKey.SWAP]?.let { s -> nds.keys[PadKey.L]?.let { l -> kotlin.math.abs(s.cy - l.cy) * c.h / c.dp < 20f } } == true -> PresetStyle.BAR
        else -> PresetStyle.BALANCED
    }
    /** Keys that keep the preset's own places (its chip row, header, bar or hinge). */
    private val PRESET_FIXED = mapOf(
        PresetStyle.BALANCED to setOf(PadKey.SWAP, PadKey.FF, PadKey.MENU),
        PresetStyle.BAR to setOf(PadKey.SWAP, PadKey.FF, PadKey.MENU, PadKey.L, PadKey.R, PadKey.SELECT, PadKey.START),
        PresetStyle.CLASSIC to setOf(PadKey.SWAP, PadKey.FF, PadKey.MENU, PadKey.L, PadKey.R, PadKey.SELECT, PadKey.START),
    )
    fun fixedIn(nds: NdsPortraitPresets.Geometry?, c: LayoutCanvas): Set<PadKey> = nds?.let { PRESET_FIXED.getValue(presetStyle(it, c)) } ?: emptySet()

    private fun buildRight(family: LayoutFamily, landscape: Boolean, c: LayoutCanvas, base: PadLayout, nds: NdsPortraitPresets.Geometry?, avoid: List<Rect>): PadLayout? {
        val dp = c.dp
        val R = (c.w - c.safeRight) / dp - 6f           // right edge of the usable band, with a small margin
        val top = c.safeTop / dp + 6f
        val bottom = (c.h - c.safeBottom) / dp - 6f
        val t = LinkedHashMap<PadKey, T>()
        var screen: NormScreen? = base.screen
        /** Keys placed from the top edge (not moved by the vertical fit below). */
        var topRow = emptySet<PadKey>()
        /** The cluster below this line (dp): under the top row, the picture or the screens. */
        var areaTop = top
        val nds = if (family == LayoutFamily.NDS) nds else null
        // E3-F round 2 (owner, 2026-12-04): one compact thumb area in the lower corner of the holding hand. The D-pad sits
        // right beside the action keys (same row), L / R just above them, SELECT / START / ☰ under or at the edge, the
        // low-use rewind and speed dial at the edge of the area. Sizes stay at or near the standard sizes.
        when {
            family != LayoutFamily.NDS && landscape -> {
                // Picture moved to the opposite side (same size as the default unless the band needs room); keys on the right.
                val band = 300f
                val aspect = if (family == LayoutFamily.GB) 10f / 9f else 3f / 2f
                val sh0 = c.h / dp - 14f - 27f - 3f
                val left = c.safeLeft / dp + 9f
                val sw = min(sh0 * aspect, R - band - 9f - left).coerceAtLeast(120f)
                val sh = sw / aspect
                screen = NormScreen((left + sw / 2f) * dp / c.w, (14f + sh / 2f) * dp / c.h, sw * dp / c.w)
                val b = bottom
                t[PadKey.A] = T(50f, b - 150f, 0.85f); t[PadKey.B] = T(118f, b - 105f, 0.85f)
                t[PadKey.DPAD] = T(222f, b - 125f, 0.75f)
                if (family == LayoutFamily.GBA) { t[PadKey.L] = T(222f, b - 240f, 0.6f); t[PadKey.R] = T(70f, b - 240f, 0.6f) }
                if (family == LayoutFamily.GBA) { t[PadKey.REWIND] = T(146f, b - 240f, 1f); t[PadKey.FF] = T(146f, b - 282f, 0.7f) }
                else { t[PadKey.REWIND] = T(222f, b - 210f, 1f); t[PadKey.FF] = T(110f, b - 210f, 0.7f) } // GB: no L / R row
                t[PadKey.SELECT] = T(205f, b - 26f, 0.75f); t[PadKey.START] = T(125f, b - 26f, 0.75f)
                t[PadKey.MENU] = T(40f, b - 30f, 1f)
            }
            family != LayoutFamily.NDS -> {
                // Portrait: the picture stays at the top (size unchanged); the thumb area fills the lower corner.
                val b = bottom
                t[PadKey.A] = T(48f, b - 172f, 1f); t[PadKey.B] = T(112f, b - 128f, 1f)
                t[PadKey.DPAD] = T(210f, b - 150f, 1f)
                if (family == LayoutFamily.GBA) { t[PadKey.L] = T(210f, b - 262f, 0.85f); t[PadKey.R] = T(70f, b - 262f, 0.85f) }
                t[PadKey.REWIND] = T(140f, if (family == LayoutFamily.GBA) b - 262f else b - 232f, 1f)
                t[PadKey.SELECT] = T(170f, b - 50f, 0.9f); t[PadKey.START] = T(98f, b - 50f, 0.9f)
                t[PadKey.MENU] = T(34f, b - 50f, 1f)
                t[PadKey.FF] = T(280f, b - 50f, 0.7f)
                val platform = if (family == LayoutFamily.GB) xyz.goosegba.arc.core.model.Platform.GB else xyz.goosegba.arc.core.model.Platform.GBA
                areaTop = machineGeometry(c.w, c.h, dp, platform, false, cutTop = c.safeTop, screen = base.screen).module.bottom / dp + 8f
            }
            landscape -> {
                // NDS landscape: the screens stay where the layout puts them (keys over a screen are drawn at 55 %).
                val b = bottom
                val o = 52f
                t[PadKey.A] = T(42f, b - 110f, 0.75f); t[PadKey.B] = T(42f + o, b - 110f + o, 0.75f)
                t[PadKey.X] = T(42f + o, b - 110f - o, 0.75f); t[PadKey.Y] = T(42f + 2 * o, b - 110f, 0.75f)
                t[PadKey.DPAD] = T(239f, b - 110f, 0.7f)
                t[PadKey.L] = T(239f, b - 225f, 0.55f); t[PadKey.R] = T(70f, b - 225f, 0.55f)
                t[PadKey.REWIND] = T(150f, b - 225f, 1f)
                t[PadKey.SELECT] = T(245f, b - 18f, 0.7f); t[PadKey.START] = T(170f, b - 18f, 0.7f)
                t[PadKey.MENU] = T(34f, top + 28f, 1f); t[PadKey.SWAP] = T(60f, top + 74f, 0.8f)
                t[PadKey.FF] = T(170f, top + 24f, 0.8f)
                topRow = setOf(PadKey.MENU, PadKey.SWAP, PadKey.FF); areaTop = top + 74f + 15f + 6f
            }
            nds == null -> {
                // NDS portrait, original layouts (screens above, the thumb area below them).
                val b = bottom
                val o = 48f; val fy = b - 125f
                t[PadKey.A] = T(40f, fy, 0.85f); t[PadKey.B] = T(40f + o, fy + o, 0.85f)
                t[PadKey.X] = T(40f + o, fy - o, 0.85f); t[PadKey.Y] = T(40f + 2 * o, fy, 0.85f)
                t[PadKey.DPAD] = T(218f, fy, 0.85f)
                t[PadKey.L] = T(218f, b - 230f, 0.8f); t[PadKey.R] = T(70f, b - 230f, 0.8f)
                t[PadKey.REWIND] = T(144f, b - 230f, 1f)
                t[PadKey.SELECT] = T(195f, b - 22f, 0.85f); t[PadKey.START] = T(125f, b - 22f, 0.85f)
                t[PadKey.MENU] = T(38f, b - 24f, 1f)
                t[PadKey.SWAP] = T(310f, b - 230f, 1f); t[PadKey.FF] = T(300f, b - 22f, 0.62f)
                val screens = avoid.ifEmpty {
                    NdsScreens.defaults(NdsScreens.defaultKind(false), false, c.w, c.h, dp, false, cutTop = c.safeTop).values.filterNotNull().map { Rect(it.left, it.top, it.right, it.bottom) }
                }
                areaTop = (screens.maxOfOrNull { it.bottom } ?: 0f) / dp + 8f
            }
            else -> {
                // NDS portrait preset: its own frame (screens, chips, rows) stays; the D-pad and X / Y / A / B gather in one
                // compact group on the holding side, in the preset's face row.
                fun row(k: PadKey) = (nds.keys[k]?.cy ?: 0.5f) * c.h / dp
                fun keep(k: PadKey) { nds.keys[k]?.let { p -> t[k] = T(R - p.cx * c.w / dp, p.cy * c.h / dp, p.scale) } }
                val style = presetStyle(nds, c)
                val face = row(PadKey.A); val fs = nds.keys[PadKey.A]?.scale ?: 1f
                val ks = min(0.85f, fs)
                val o = 48f * ks / 0.85f
                val half = 28f * ks
                val ds = min(0.85f, nds.keys[PadKey.DPAD]?.scale ?: 1f)
                when (style) {
                    PresetStyle.CLASSIC -> {
                        // D (candidate): the hinge bar (L — ⇄ — R) and the centre rows stay; the D-pad goes above the
                        // diamond in the holding-side column beside the lower screen; ⟲ moves to the other column.
                        val a = nds.keys.getValue(PadKey.A); val dd = nds.keys.getValue(PadKey.DPAD)
                        val ax = R - a.cx * c.w / dp
                        val oo = (a.cx - nds.keys.getValue(PadKey.Y).cx) * c.w / dp / 2f // the preset's own diamond
                        val lk = nds.keys.getValue(PadKey.L)
                        val padY = max(face - 25f, row(PadKey.L) + 41f * lk.scale / 2f + 6f + 56f * dd.scale) // clear of the hinge bar
                        val fy = padY + 56f * dd.scale + 10f + oo + 28f * a.scale
                        t[PadKey.A] = T(ax, fy, a.scale); t[PadKey.B] = T(ax + oo, fy + oo, a.scale)
                        t[PadKey.X] = T(ax + oo, fy - oo, a.scale); t[PadKey.Y] = T(ax + 2 * oo, fy, a.scale)
                        t[PadKey.DPAD] = T(ax + oo, padY, dd.scale)
                        // short bodies (16:9): the column is too low for both; the candidate is not offered there
                        val yHalf = 28f * a.scale
                        for (k in listOf(PadKey.SELECT, PadKey.START)) nds.keys[k]?.let { p ->
                            val sd = R - p.cx * c.w / dp; val sy = p.cy * c.h / dp; val sw = 62f * p.scale / 2f; val shh = 27f * p.scale / 2f
                            for (f in listOf(PadKey.Y, PadKey.B)) { val q = t.getValue(f)
                                if (kotlin.math.abs(q.d - sd) < yHalf + sw + 4f && kotlin.math.abs(q.y - sy) < yHalf + shh + 4f) return null }
                        }
                        t[PadKey.REWIND] = T(R - dd.cx * c.w / dp, row(PadKey.FF), 1f)
                        for (k in PRESET_FIXED.getValue(style)) keep(k)
                    }
                    else -> {
                        t[PadKey.A] = T(40f, face, ks); t[PadKey.B] = T(40f + o, face + o, ks)
                        t[PadKey.X] = T(40f + o, face - o, ks); t[PadKey.Y] = T(40f + 2 * o, face, ks)
                        val dpadD = 40f + 2 * o + half + 10f + 56f * ds
                        t[PadKey.DPAD] = T(dpadD, face, ds)
                        if (style == PresetStyle.BALANCED) {
                            val lr = row(PadKey.L); val sel = row(PadKey.SELECT)
                            t[PadKey.L] = T(dpadD, lr, 0.8f); t[PadKey.R] = T(70f, lr, 0.8f)
                            t[PadKey.REWIND] = T((dpadD + 70f) / 2f, lr, 1f) // between R and L
                            // SELECT / START right of the preset's own pill in that row (if any), never under it
                            val pill = nds.chips.filter { kotlin.math.abs(it.center.y / dp - sel) < 20f }.maxOfOrNull { (it.center.x + it.width / 2f) / dp }
                            val sh = 62f * 0.85f / 2f
                            val selD = min(130f, R - ((pill ?: 0f) + 6f + sh))
                            if (selD < 42f + 2 * sh + 4f) return null
                            t[PadKey.START] = T(42f, sel, 0.85f); t[PadKey.SELECT] = T(selD, sel, 0.85f)
                        } else {
                            // C (candidate): L — ⇄ — R stay on the bar between the screens, SELECT / START in their row;
                            // ⟲ above the gap between the D-pad and the diamond.
                            t[PadKey.REWIND] = T(40f + 2 * o + half + 5f, face - o - half + 4f, 1f)
                        }
                        for (k in PRESET_FIXED.getValue(style)) keep(k)
                    }
                }
            }
        }
        // Narrow canvases: the cluster is drawn closer together (places and sizes), never past the band's left edge.
        val fixed = fixedIn(nds, c)
        val leftEdge = c.safeLeft / dp + 6f
        val reach = t.filter { (k, _) -> k !in fixed && k in base.keys }.maxOfOrNull { (k, v) -> v.d + PadSizes.of(k, landscape).first * v.s / 2f } ?: 0f
        val k = if (reach > R - leftEdge) (R - leftEdge) / reach else 1f
        // Short canvases: the cluster below [areaTop] is drawn closer together vertically as well.
        val moving = t.filter { (key, _) -> key !in fixed && key !in topRow && key in base.keys }
        val tall = moving.maxOfOrNull { (key, v) -> bottom - v.y + PadSizes.of(key, landscape).second * v.s / 2f } ?: 0f
        val kv = if (nds == null && tall > bottom - areaTop) (bottom - areaTop) / tall else 1f
        val ks = min(k, kv)
        val keys = LinkedHashMap<PadKey, Placement>()
        for ((key, p) in base.keys) {
            val tt = t[key]?.let { when (key) { in fixed -> it; in topRow -> T(it.d * k, it.y, it.s * k); else -> T(it.d * k, bottom - (bottom - it.y) * kv, it.s * ks) } }
            keys[key] = if (tt == null) p else Placement(((R - tt.d) * dp) / c.w, (tt.y * dp) / c.h, tt.s, p.alpha, vertical = false)
        }
        val laid = base.copy(keys = keys, custom = emptyList(), faceSpacing = 1f, screen = if (family == LayoutFamily.NDS) base.screen else screen)
        if (base.custom.isEmpty()) return laid
        // Added keys: the nearest free places to the thumb, clear of every key, the picture, the screens and the chips.
        val taken = ArrayList<Rect>()
        resolveSlots(laid, family, landscape, c.w, c.h, dp, 1f).forEach { taken += it.rect }
        if (family != LayoutFamily.NDS) {
            val platform = if (family == LayoutFamily.GB) xyz.goosegba.arc.core.model.Platform.GB else xyz.goosegba.arc.core.model.Platform.GBA
            taken += machineGeometry(c.w, c.h, dp, platform, landscape, cutTop = c.safeTop, screen = laid.screen).module
        }
        taken += avoid
        val (bw, bh) = PadSizes.custom(landscape)
        val s = 0.85f
        val hw = bw * dp * s / 2f; val hh = bh * dp * s / 2f
        val gap = 6f * dp
        val core = laid.keys.filterKeys { it in CORE }.values
        val anchor = if (core.isEmpty()) Offset((R - 60f) * dp, (c.h - c.safeBottom) - 120f * dp)
            else Offset(core.map { it.cx }.average().toFloat() * c.w, core.minOf { it.cy } * c.h - 30f * dp)
        val custom = base.custom.map { key ->
            var best: Offset? = null; var bestD = Float.MAX_VALUE
            var y = c.safeTop + hh + gap
            while (y <= c.h - c.safeBottom - hh - gap) {
                var x = leftEdge * dp + hw
                while (x <= R * dp - hw) {
                    val r = Rect(x - hw - gap, y - hh - gap, x + hw + gap, y + hh + gap)
                    if (taken.none { it.overlaps(r) }) { val dd = (Offset(x, y) - anchor).getDistance(); if (dd < bestD) { bestD = dd; best = Offset(x, y) } }
                    x += 6f * dp
                }
                y += 6f * dp
            }
            val b = best ?: return@map key // no room: the key keeps its place from the standard layout
            taken += Rect(b.x - hw, b.y - hh, b.x + hw, b.y + hh)
            key.copy(place = key.place.copy(cx = b.x / c.w, cy = b.y / c.h, scale = s))
        }
        return laid.copy(custom = custom)
    }

}
