// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * NDS dual-screen geometry (NDS_SPEC §2–§5, F-NDS-01…04), pure Kotlin so it is tested on the JVM.
 *
 * Default rectangles are measured on the 1.6-rc5 screenshots S08-01…S08-09 (2400 × 1080 landscape /
 * 1080 × 2400 portrait, 420 dpi, 1 dp = 2.625 px):
 *   landscape  side-by-side  x 16 / 1204, y 16, 1180 × 885        → margin 6.1 dp, gap 3 dp, flush top
 *              stacked       x 853, y 16 / 544, 694 × 520          → height split, centred
 *              big + small   main x 501 y 16 1398 × 1049; small x 16 y 16 401 × 300
 *                            → main = full height minus margins, centred; small = key column (18 % W) minus margins
 *              single        = main of big + small
 *   portrait   stacked       x 63, y 32 / 755, 955 × 716           → both screens ≈ 60 % of the height, centred
 *              side-by-side  x 0 / 544, y 32, 536 × 402             → half width each
 *              big + small   main x 0 y 32 1080 × 810; small x 16 y 857 454 × 340 (42 % W) below, left
 *              single        = main of big + small
 * Every screen is 4:3 (256 × 192 native).
 */

/**
 * The four original layouts (S08-01…S08-09), then four portrait-only presets added by the owner in batch 5
 * (extension X-NDS-P1…P4, see [NdsPortraitPresets]); the presets are never used in landscape.
 */
enum class NdsLayoutKind {
    STACKED, BIG_SMALL, SIDE_BY_SIDE, SINGLE,
    PORTRAIT_BALANCED, PORTRAIT_TOUCH_FOCUS, PORTRAIT_FULL_WIDTH, PORTRAIT_CLASSIC_HANDHELD,
    /**
     * Retired D2 (equal-screen comparison for D). The owner kept D on 2026-12-01 (D-073): D2 is no longer
     * offered; the value stays so that saved settings still decode, and a saved D2 choice opens as D
     * ([NdsPortraitPresets.migrate]). D2's own saved keys / positions are kept, never deleted.
     */
    PORTRAIT_CLASSIC_EQUAL,
    /**
     * E4-E (X-DISPLAY-05): picture-in-picture inside the game view, in both orientations — one screen is the main
     * picture, the other floats over it ([NdsScreens.pipMain]). Not Android's system picture-in-picture. Added after the
     * eight standard layouts, which stay as they are.
     */
    PIP,
}
enum class NdsScreen { TOP, BOTTOM }

/** A screen rectangle in px. */
data class ScreenRect(val left: Float, val top: Float, val width: Float, val height: Float) {
    val right get() = left + width
    val bottom get() = top + height
    val cx get() = left + width / 2f
    val cy get() = top + height / 2f
    fun contains(x: Float, y: Float) = x in left..right && y in top..bottom
}

/** A user-adjusted screen, relative to the view: centre and width as fractions (height follows 4:3). */
data class NormScreen(val cx: Float, val cy: Float, val w: Float) {
    fun encode() = "%.5f,%.5f,%.5f".format(java.util.Locale.ROOT, cx, cy, w)

    companion object {
        fun decode(s: String?): NormScreen? = s?.split(',')?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 3 }?.let { NormScreen(it[0], it[1], it[2]) }
    }
}

/** What the player chose for one game and orientation. */
data class NdsConfig(
    val kind: NdsLayoutKind,
    /** Swap: exchange positions (stacked / side-by-side), the main screen (big + small), or the shown screen (single). */
    val swapped: Boolean = false,
    /** Adjusted positions for this layout, by screen (F-NDS-03). */
    val custom: Map<NdsScreen, NormScreen> = emptyMap(),
)

object NdsScreens {
    /** Logical LCDs may be swapped. A hidden or untouched slot is never
     * reconstructed from the fitted display or reset by a sibling edit. */
    internal fun applyEdits(config: NdsConfig, changed: Map<NdsScreen, ScreenRect?>,
        defaults: Map<NdsScreen, ScreenRect?>, w: Float, h: Float, landscape: Boolean): NdsConfig {
        if (changed.isEmpty() || w <= 0f || h <= 0f) return config
        val next = config.custom.toMutableMap()
        for ((screen, r) in changed) {
            val slot = slotOf(config, screen)
            if (r == null || r == defaults[screen]) next.remove(slot)
            else next[slot] = clampFor(config, screen, toNorm(r, w, h), w, h, landscape)
        }
        return config.copy(custom = next)
    }

    const val NATIVE_W = 256
    const val NATIVE_H = 192
    const val MARGIN_DP = 6.1f
    /** E4-E: least top of the default floating screen (24 dp system top gesture band + margin). */
    const val PIP_SUB_TOP_DP = 30f
    const val GAP_DP = 3.05f
    const val PORTRAIT_TOP_DP = 12.2f
    /** Landscape key column on each side (NDS_SPEC §2: "左右各约 18% 的宽度留作按键列"). */
    const val KEY_COLUMN = 0.18f
    const val STACK_HEIGHT_PORTRAIT = 0.60f
    const val SMALL_PORTRAIT = 0.42f
    /** Adjust limits (NDS_SPEC §4): width 15 %–100 % of the view width, centre inside the view. */
    const val MIN_W = 0.15f
    const val MAX_W = 1.0f
    /** Keys that overlap a visible screen are drawn at this opacity (DESIGN_TOKENS: "约 55% 不透明"). */
    const val KEY_ALPHA_OVER_SCREEN = 0.55f

    fun defaultKind(landscape: Boolean) = if (landscape) NdsLayoutKind.SIDE_BY_SIDE else NdsLayoutKind.STACKED

    // ---- E4-E picture-in-picture ------------------------------------------------------------------------------------
    /** Default floating screen width: landscape a share of the main picture, portrait a share of the view width. */
    const val PIP_SUB_LAND = 0.34f
    const val PIP_SUB_PORT = 0.44f
    /**
     * Smallest floating screen (width share of the view): still readable, and the lower screen still takes a stylus
     * (landscape 20 % ≈ 480 px on a 2400 px view, about 1.9 px per native pixel; portrait 36 % ≈ 390 px, about 1.5).
     */
    const val PIP_MIN_LAND = 0.20f
    const val PIP_MIN_PORT = 0.36f
    /** Largest floating screen: it stays a picture over a picture. */
    const val PIP_MAX_LAND = 0.55f
    const val PIP_MAX_PORT = 0.80f
    /** Floating screen opacity, percent; default fully opaque. */
    const val PIP_ALPHA_MIN = 30
    const val PIP_ALPHA_DEFAULT = 100

    /** Which screen is the main picture in PIP: the top screen unless swapped. Swapping never changes which screen is which. */
    fun pipMain(c: NdsConfig) = if (c.swapped) NdsScreen.BOTTOM else NdsScreen.TOP
    fun pipSub(c: NdsConfig) = if (c.swapped) NdsScreen.TOP else NdsScreen.BOTTOM
    /**
     * In a pair the saved rectangles are slots. Swapping changes which LCD occupies each slot.
     * Single-screen mode retains an independent position for each LCD.
     */
    fun slotOf(c: NdsConfig, s: NdsScreen): NdsScreen = if (c.kind != NdsLayoutKind.SINGLE && c.swapped) other(s) else s
    fun other(s: NdsScreen) = if (s == NdsScreen.TOP) NdsScreen.BOTTOM else NdsScreen.TOP

    /** Drawing order, bottom-most first: PIP draws the main picture, then the floating screen; the others top, then bottom. */
    fun drawOrder(c: NdsConfig): List<NdsScreen> = if (c.kind == NdsLayoutKind.PIP) listOf(pipMain(c), pipSub(c)) else listOf(NdsScreen.TOP, NdsScreen.BOTTOM)

    /**
     * Which screen a finger at ([x], [y]) is on: the top-most visible screen whose drawn rectangle holds the point,
     * by [drawOrder]. A floating screen covers the main picture under it, so a touch there never reaches the screen
     * below; only a point that resolves to the logical lower screen becomes a stylus.
     */
    fun screenAt(c: NdsConfig, rects: Map<NdsScreen, ScreenRect?>, x: Float, y: Float): NdsScreen? =
        drawOrder(c).lastOrNull { rects[it]?.contains(x, y) == true }

    /** The limits for one screen of [c]: PIP's floating screen stays wholly inside the view and within its size range. */
    /** PIP width limits of a screen as fractions of the view width (null for the other layouts). */
    fun pipWidthRange(c: NdsConfig, s: NdsScreen, landscape: Boolean): ClosedFloatingPointRange<Float>? {
        if (c.kind != NdsLayoutKind.PIP) return null
        val hi = if (s == pipSub(c)) (if (landscape) PIP_MAX_LAND else PIP_MAX_PORT) else MAX_W
        return min(if (landscape) PIP_MIN_LAND else PIP_MIN_PORT, hi)..hi
    }

    fun clampFor(c: NdsConfig, s: NdsScreen, n: NormScreen, w: Float, h: Float, landscape: Boolean): NormScreen {
        val range = pipWidthRange(c, s, landscape) ?: return clamp(n)
        val sw = n.w.coerceIn(range)
        // wholly inside the view (4:3 also limited by the view height)
        val fitW = min(sw, h * 4f / 3f / w)
        // A full-height PIP at e.g. 2400 × 960 can round to 0.50000006.
        // Its centre must be exactly halfway down, never an empty clamp range.
        val hw = fitW / 2f; val hh = min(0.5f, fitW * w * 0.75f / h / 2f)
        return NormScreen(n.cx.coerceIn(hw, 1f - hw), n.cy.coerceIn(hh, 1f - hh), fitW)
    }

    /**
     * Default rectangles (null = screen hidden) for a [w] × [h] px view.
     *
     * [cutTop] … [cutRight]: display-cutout safe insets in px (the game is drawn under a notch or punch
     * hole). The original four layouts keep their rc5 geometry when there is no cutout (all insets 0);
     * with a cutout only the edge that touches it moves (D-074): screens start below / beside the safe
     * area, keep 4:3, and the portrait "上下双屏" keeps its lower edge so the keys below are not covered.
     */
    fun defaults(
        kind: NdsLayoutKind, swapped: Boolean, w: Float, h: Float, dp: Float, landscape: Boolean,
        cutTop: Float = 0f, cutBottom: Float = 0f, cutLeft: Float = 0f, cutRight: Float = 0f,
    ): Map<NdsScreen, ScreenRect?> {
        if (NdsPortraitPresets.isPreset(kind)) return NdsPortraitPresets.geometry(kind, swapped, w, h, dp, cutTop, cutBottom).screens
        if (kind == NdsLayoutKind.PIP) return pipDefaults(swapped, w, h, dp, landscape, cutTop, cutBottom, cutLeft, cutRight)
        val m = MARGIN_DP * dp
        val gap = GAP_DP * dp
        val portraitTop = PORTRAIT_TOP_DP * dp
        val top = if (landscape) max(m, cutTop) else max(portraitTop, cutTop)
        val bottomPad = if (landscape) max(m, cutBottom) else 0f
        val l = if (landscape) max(m, cutLeft) else cutLeft
        val rt = if (landscape) max(m, cutRight) else cutRight
        val midX = (l + w - rt) / 2f
        fun r(left: Float, t: Float, width: Float) = ScreenRect(left, t, width, width * 3f / 4f)
        // "first" / "second" before swapping; first = top screen.
        val (first, second) = when (kind) {
            NdsLayoutKind.SIDE_BY_SIDE -> {
                val half = (w - l - rt - gap) / 2f
                // Preserve both 4:3 LCDs even on an ultra-wide viewport. Controls are overlays.
                val sw = if (landscape) min(half, (h - top - bottomPad) * 4f / 3f) else half
                r(midX - gap / 2f - sw, top, sw) to r(midX + gap / 2f, top, sw)
            }
            NdsLayoutKind.STACKED -> if (landscape) {
                val sh = (h - top - bottomPad - gap) / 2f
                val sw = sh * 4f / 3f
                r(midX - sw / 2f, top, sw) to r(midX - sw / 2f, top + sh + gap, sw)
            } else {
                // lower edge stays where rc5 has it (portraitTop + 60 % of the height); a cutout only shrinks the pair
                val sh = (portraitTop + h * STACK_HEIGHT_PORTRAIT - top - gap) / 2f
                val sw = min(sh * 4f / 3f, w - l - rt)
                r(midX - sw / 2f, top, sw) to r(midX - sw / 2f, top + sw * 0.75f + gap, sw)
            }
            else -> if (landscape) {
                // On a tablet or folded window a height-only fit put the right
                // edge of the swapped touch LCD outside the view. Reserve only
                // the other LCD and the gap, never a column for the pad keys.
                val full = (h - top - bottomPad) * 4f / 3f
                val small = r(l, top, min(w * KEY_COLUMN - 2 * m, full))
                val start = if (kind == NdsLayoutKind.SINGLE) l else small.right + gap
                val mw = min(full, w - rt - start)
                val x = max(start, min((w - mw) / 2f, w - rt - mw))
                r(x, top, mw) to small
            } else {
                // Near-square portrait windows must fit both screens vertically.
                val pair = kind == NdsLayoutKind.BIG_SMALL
                val available = h - top - cutBottom - (if (pair) 2 * gap else 0f)
                val width = min(w - l - rt, available * 4f / 3f / (if (pair) 1f + SMALL_PORTRAIT else 1f))
                val main = r(midX - width / 2f, top, width)
                main to r(max(m, l), main.bottom + 2 * gap, width * SMALL_PORTRAIT)
            }
        }
        return when (kind) {
            NdsLayoutKind.SINGLE ->
                if (!swapped) mapOf(NdsScreen.TOP to first, NdsScreen.BOTTOM to null) else mapOf(NdsScreen.TOP to null, NdsScreen.BOTTOM to first)
            else ->
                if (!swapped) mapOf(NdsScreen.TOP to first, NdsScreen.BOTTOM to second) else mapOf(NdsScreen.TOP to second, NdsScreen.BOTTOM to first)
        }
    }

    /**
     * PIP defaults: the main picture as large as the view allows (landscape: full height between the key columns, as the
     * big screen of 大小屏; portrait: full width at the top), the floating screen in the main picture's top-right
     * corner, inset by the margin. Both 4:3; nothing is stretched or cut.
     */
    private fun pipDefaults(swapped: Boolean, w: Float, h: Float, dp: Float, landscape: Boolean, cutTop: Float, cutBottom: Float, cutLeft: Float, cutRight: Float): Map<NdsScreen, ScreenRect?> {
        val m = MARGIN_DP * dp
        fun r(left: Float, t: Float, width: Float) = ScreenRect(left, t, width, width * 3f / 4f)
        val main = if (landscape) {
            val top = max(m, cutTop); val mh = h - top - max(m, cutBottom)
            val left = max(m, cutLeft); val right = w - max(m, cutRight)
            val mw = min(mh * 4f / 3f, right - left)
            r(max(left, min((w - mw) / 2f, right - mw)), top, mw)
        } else {
            val top = max(PORTRAIT_TOP_DP * dp, cutTop)
            r(cutLeft, top, w - cutLeft - cutRight)
        }
        val sw = if (landscape) main.width * PIP_SUB_LAND else w * PIP_SUB_PORT
        // The floating screen keeps its top edge below the system's top gesture band (status bar, 24 dp; found on A12:
        // a stroke starting there pulled the status bar instead of reaching the lower screen) and below a cutout.
        val sub = r(main.right - sw - m, maxOf(main.top + m, cutTop + m, PIP_SUB_TOP_DP * dp), sw)
        return if (!swapped) mapOf(NdsScreen.TOP to main, NdsScreen.BOTTOM to sub) else mapOf(NdsScreen.TOP to sub, NdsScreen.BOTTOM to main)
    }

    /** Final rectangles: defaults, then any adjusted screen of this layout (clamped; PIP by role, see [slotOf]). */
    fun rects(
        c: NdsConfig, w: Float, h: Float, dp: Float, landscape: Boolean,
        cutTop: Float = 0f, cutBottom: Float = 0f, cutLeft: Float = 0f, cutRight: Float = 0f,
    ): Map<NdsScreen, ScreenRect?> =
        defaults(c.kind, c.swapped, w, h, dp, landscape, cutTop, cutBottom, cutLeft, cutRight).mapValues { (s, d) ->
            if (d == null) null else c.custom[slotOf(c, s)]?.let { fromNorm(clampFor(c, s, it, w, h, landscape), w, h) } ?: d
        }

    fun toNorm(r: ScreenRect, w: Float, h: Float) = NormScreen(r.cx / w, r.cy / h, r.width / w)

    fun fromNorm(n: NormScreen, w: Float, h: Float): ScreenRect {
        val sw = n.w * w
        val sh = sw * 3f / 4f
        return ScreenRect(n.cx * w - sw / 2f, n.cy * h - sh / 2f, sw, sh)
    }

    /** Width 15–100 % of the view, centre inside the view: a screen can never be lost off-screen. */
    fun clamp(n: NormScreen) = NormScreen(n.cx.coerceIn(0f, 1f), n.cy.coerceIn(0f, 1f), n.w.coerceIn(MIN_W, MAX_W))

    /** "上屏 · 49%": width as a percentage of the view width. */
    fun percent(r: ScreenRect, w: Float) = (r.width / w * 100f).roundToInt()

    /**
     * Lower-screen stylus (F-NDS-04): px inside [bottom] → core coordinates 0..255 × 0..191, by the
     * rectangle's real position and scale (never raw screen pixels). Points outside are clamped to the
     * edge, so a drag that leaves the screen keeps going along the border.
     */
    fun toCore(x: Float, y: Float, bottom: ScreenRect): Pair<Int, Int> {
        // Use the same rounded destination edges as the renderer. Multiplying
        // a saved fraction by a new viewport can leave a sub-pixel remainder
        // in width/height that is lost on addition to the origin.
        val cx = ((x - bottom.left) / (bottom.right - bottom.left) * NATIVE_W).toInt().coerceIn(0, NATIVE_W - 1)
        val cy = ((y - bottom.top) / (bottom.bottom - bottom.top) * NATIVE_H).toInt().coerceIn(0, NATIVE_H - 1)
        return cx to cy
    }

    enum class SwapLabel { EXCHANGE, SWITCH_MAIN, SHOW_BOTTOM, SHOW_TOP, PIP_SWAP, PIP_SHOW }

    /**
     * Name of the ⇅ key for the current layout (NDS_SPEC §3). E4-E: while the floating screen of PIP is hidden for now,
     * the same key (in the game, the pause menu and the layout sheet) shows it again — always one tap away.
     */
    fun swapLabel(c: NdsConfig, pipHidden: Boolean = false): SwapLabel = when (c.kind) {
        NdsLayoutKind.BIG_SMALL, NdsLayoutKind.PORTRAIT_TOUCH_FOCUS -> SwapLabel.SWITCH_MAIN
        NdsLayoutKind.PIP -> if (pipHidden) SwapLabel.PIP_SHOW else SwapLabel.PIP_SWAP
        NdsLayoutKind.SINGLE -> if (c.swapped) SwapLabel.SHOW_TOP else SwapLabel.SHOW_BOTTOM
        else -> SwapLabel.EXCHANGE
    }

    /** Pref keys: layout per game + orientation; positions per game + orientation + layout + screen (NDS_SPEC §2). */
    fun kindKey(landscape: Boolean) = "nds.layout." + if (landscape) "land" else "port"
    fun swapKey(landscape: Boolean, kind: NdsLayoutKind) = "nds.swap." + (if (landscape) "land." else "port.") + kind.name
    fun posKey(landscape: Boolean, kind: NdsLayoutKind, s: NdsScreen) = "nds.pos." + (if (landscape) "land." else "port.") + kind.name + "." + s.name
    /** E4-E: floating screen opacity (percent) of the PIP layout, per game + orientation; missing = 100. */
    fun pipAlphaKey(landscape: Boolean) = "nds.pipAlpha." + if (landscape) "land" else "port"
    fun pipAlpha(prefs: Map<String, String>, landscape: Boolean) =
        prefs[pipAlphaKey(landscape)]?.toIntOrNull()?.coerceIn(PIP_ALPHA_MIN, 100) ?: PIP_ALPHA_DEFAULT

    fun load(prefs: Map<String, String>, landscape: Boolean): NdsConfig {
        val kind = prefs[kindKey(landscape)]?.let { v -> NdsLayoutKind.entries.firstOrNull { it.name == v } }
            ?.let { NdsPortraitPresets.migrate(it) }
            ?.takeUnless { landscape && NdsPortraitPresets.isPreset(it) } ?: defaultKind(landscape)
        val custom = NdsScreen.entries.mapNotNull { s -> NormScreen.decode(prefs[posKey(landscape, kind, s)])?.let { s to clamp(it) } }.toMap()
        return NdsConfig(kind, prefs[swapKey(landscape, kind)] == "true", custom)
    }
}
