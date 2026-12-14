// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sin

/**
 * GooseyArc Quick Menu (X-PLAY-01, E3-A): configuration, ring geometry, the relative "hold & slide" selector and the
 * menu-key tap / long-press rule. Pure Kotlin (no Compose, no Android) so every rule is checked by JVM tests.
 */

/** Every quick function. [id] is what is stored; never renamed. [ready] = can be offered at all in this version. */
enum class QuickAction(val id: String, val icon: String, val ready: Boolean = true) {
    QUICK_SAVE("qs", "⇩"),
    QUICK_LOAD("ql", "⇧"),
    SCREENSHOT("shot", "◉"),
    DEX("dex", "◈"),
    NOTES("notes", "✎"),
    MUTE("mute", "♪"),
    LAYOUT("layout", "▤"),
    FILTERS("filter", "◐"),
    REWIND("rewind", "↺"),
    SPEED("speed", "»"),
    PAUSE("pause", "Ⅱ"),
    /** E3-G key lock (X-INPUT-02): choose keys to keep pressed. Not in the default ring; the player adds it. */
    KEY_LOCK("keylock", "⇓"),
    /** The full pause menu: always in the ring, always last, never configurable away. */
    FULL_MENU("menu", "☰"),
    LIBRARY("lib", "⌂"),
    /** E3-I (X-PLAY-06, D-097): random play and game switching, both through the safe continuous game switch. */
    RANDOM("random", "⚂"),
    SWITCH("switch", "⇄"),
    /** Reset Game (D-103): clockwise arrow, unlike the anticlockwise rewind. Not in the default ring; the player adds it. */
    RESET("reset", "↻"),
    /** E5-E recording (X-PLAY-09): start / stop. Not in the default ring; the player adds it. */
    RECORD("record", "●"),
    /** Phase 6 MOTION (X-MOTION-05): switch between the D-pad and the last tilt mode; recalibrate the centre. Not in the default ring. */
    TILT("tilt", "⟲"),
    RECALIBRATE("recal", "⊙"),
    ;

    companion object {
        fun of(id: String): QuickAction? = entries.firstOrNull { it.id == id }
        /** What the player can place in the ring (the full menu has its own fixed place). */
        val choosable: List<QuickAction> get() = entries.filter { it != FULL_MENU }
    }
}

enum class RingStyle { RING, LIST }
enum class RingPosition { CENTER, MENU_KEY, CUSTOM }
enum class RingTouch {
    /** Hold & Slide: keep the finger down, slide a little around where it was, release to run. */
    SLIDE,
    /** Hold to Open, Tap to Select. */
    TAP,
}

/**
 * One configuration: per layout family (GB / GBC, GBA, NDS) and orientation. [count] 5…8 places in the ring, one of them
 * the fixed full menu, so at most count − 1 own functions are shown. [items] keeps every chosen function in order, also
 * the ones that do not fit the current count (lowering the count never deletes them). [customX]/[customY] are the
 * ring centre as fractions of the usable screen.
 */
data class QuickMenuConfig(
    val style: RingStyle = RingStyle.RING,
    val position: RingPosition = RingPosition.CENTER,
    val customX: Float = 0.5f,
    val customY: Float = 0.5f,
    val count: Int = 8,
    val touch: RingTouch = RingTouch.SLIDE,
    val items: List<QuickAction> = DEFAULT_ITEMS,
) {
    init { require(count in COUNTS) }

    /** The functions shown, in order, for what this game and core can do: own functions, then the full menu. */
    fun shown(available: (QuickAction) -> Boolean): List<QuickAction> =
        items.filter { it != QuickAction.FULL_MENU && it.ready && available(it) }.take(count - 1) + QuickAction.FULL_MENU

    fun toJson(): String = JSONObject()
        .put("v", 1).put("style", style.name).put("position", position.name).put("x", customX.toDouble()).put("y", customY.toDouble())
        .put("count", count).put("touch", touch.name).put("items", JSONArray(items.map { it.id }))
        .toString()

    companion object {
        val COUNTS = 5..8
        val DEFAULT_ITEMS = listOf(
            QuickAction.QUICK_SAVE, QuickAction.QUICK_LOAD, QuickAction.SCREENSHOT, QuickAction.REWIND, QuickAction.SPEED,
            QuickAction.MUTE, QuickAction.NOTES, QuickAction.FILTERS, QuickAction.LAYOUT, QuickAction.LIBRARY,
        )

        /** Stored key in the portable settings (Settings/settings.json, so restart, backup and moving devices keep it). */
        fun key(family: LayoutFamily, landscape: Boolean) = "quickMenu.${family.name}.${if (landscape) "land" else "port"}"

        /** Reads a stored configuration; anything missing or unknown falls back to the default, never fails. */
        fun fromJson(s: String?): QuickMenuConfig {
            if (s.isNullOrBlank()) return QuickMenuConfig()
            return runCatching {
                val o = JSONObject(s)
                val d = QuickMenuConfig()
                val items = o.optJSONArray("items")?.let { a -> (0 until a.length()).mapNotNull { QuickAction.of(a.optString(it)) } }
                    ?.filter { it != QuickAction.FULL_MENU }?.distinct()
                QuickMenuConfig(
                    style = runCatching { RingStyle.valueOf(o.getString("style")) }.getOrDefault(d.style),
                    position = runCatching { RingPosition.valueOf(o.getString("position")) }.getOrDefault(d.position),
                    customX = o.optDouble("x", 0.5).toFloat().coerceIn(0f, 1f).takeUnless { it.isNaN() } ?: 0.5f,
                    customY = o.optDouble("y", 0.5).toFloat().coerceIn(0f, 1f).takeUnless { it.isNaN() } ?: 0.5f,
                    count = o.optInt("count", d.count).coerceIn(COUNTS.first, COUNTS.last),
                    touch = runCatching { RingTouch.valueOf(o.getString("touch")) }.getOrDefault(d.touch),
                    items = items ?: d.items,
                )
            }.getOrDefault(QuickMenuConfig())
        }
    }
}

/** Ring geometry per item count (dp). Every count is laid out on its own: equal angles, no hidden places. */
object RingGeometry {
    /** Angle between neighbours, degrees (5: 72°, 6: 60°, 7: ≈ 51.43°, 8: 45°). */
    fun step(n: Int): Double = 360.0 / n
    /** Radius of the circle through the key centres. */
    fun radius(n: Int): Float = when { n <= 5 -> 92f; n == 6 -> 96f; n == 7 -> 104f; else -> 108f }
    /** Key diameter: larger keys when there are fewer. */
    fun key(n: Int): Float = when { n <= 5 -> 66f; n == 6 -> 64f; n == 7 -> 62f; else -> 60f }
    const val HUB = 96f
    /** Disc radius: keys plus the rim. */
    fun disc(n: Int): Float = radius(n) + key(n) / 2f + 16f
    /** Clear gap between two neighbouring keys (dp). */
    fun gap(n: Int): Float = (2 * radius(n) * sin(PI / n)).toFloat() - key(n)
    /** Clear gap between the hub and the keys (dp). */
    fun hubGap(n: Int): Float = radius(n) - key(n) / 2f - HUB / 2f
    /** Centre angle of item [i] (degrees, 0 = up, clockwise). */
    fun angle(i: Int, n: Int): Double = step(n) * i
}

/** A rectangle in px (left, top, right, bottom): the usable screen without cutouts and system bars. */
data class Area(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val w get() = right - left
    val h get() = bottom - top
}

/**
 * Where the ring's centre goes (px): middle of the usable area, next to the menu key, or the player's custom point; in
 * every case moved inwards so the whole disc ([discPx] radius + [marginPx]) stays inside [area]. When the area is too
 * small for the disc, the centre of the area.
 */
fun ringCenter(cfg: QuickMenuConfig, area: Area, menuKey: Pair<Float, Float>?, discPx: Float, marginPx: Float, besidePx: Float = 0f): Pair<Float, Float> {
    val mid = (area.left + area.w / 2f) to (area.top + area.h / 2f)
    val want = when (cfg.position) {
        RingPosition.CENTER -> mid
        // next to the key, not on top of it: moved from the key towards the middle of the screen by [besidePx]
        RingPosition.MENU_KEY -> menuKey?.let { (kx, ky) ->
            val dx = mid.first - kx; val dy = mid.second - ky; val d = hypot(dx, dy)
            if (d < 1f || besidePx <= 0f) kx to ky else (kx + dx / d * besidePx) to (ky + dy / d * besidePx)
        } ?: mid
        RingPosition.CUSTOM -> (area.left + area.w * cfg.customX) to (area.top + area.h * cfg.customY)
    }
    val m = discPx + marginPx
    fun clamp(v: Float, lo: Float, hi: Float) = if (hi - lo < 2 * m) (lo + hi) / 2f else v.coerceIn(lo + m, hi - m)
    return clamp(want.first, area.left, area.right) to clamp(want.second, area.top, area.bottom)
}

/**
 * Hold & Slide (relative, like a small virtual stick): the finger's movement from the point where the menu opened
 * picks the item in that direction. Inside the dead zone nothing is selected. A selection changes only when the
 * direction moves clearly past the border between two items ([hysteresisDeg]), so a trembling finger does not flicker.
 * All distances in dp.
 */
class SlideSelector(
    private val count: Int,
    private val deadZone: Float = 16f,
    private val releaseZone: Float = 11f,
    private val hysteresisDeg: Double = 7.0,
) {
    var selected: Int = -1
        private set
    /** Cursor: direction (unit) and strength 0…1 for drawing; (0,0) in the centre. */
    var cursorX = 0f; private set
    var cursorY = 0f; private set

    /** Updates with the finger's offset from the origin; returns the selected index or −1. */
    fun move(dx: Float, dy: Float): Int {
        val d = hypot(dx, dy)
        val inner = if (selected >= 0) releaseZone else deadZone
        if (d < inner) { selected = -1; cursorX = 0f; cursorY = 0f; return -1 }
        cursorX = dx / d * minOf(1f, d / (deadZone * 2.5f)); cursorY = dy / d * minOf(1f, d / (deadZone * 2.5f))
        // 0° = up, clockwise (screen y grows downwards)
        val deg = (Math.toDegrees(atan2(dx.toDouble(), -dy.toDouble())) + 360.0) % 360.0
        val step = 360.0 / count
        val nearest = (((deg + step / 2) / step).toInt()) % count
        if (selected < 0) { selected = nearest; return selected }
        if (nearest != selected) {
            val diff = angleDiff(deg, step * selected)
            if (diff > step / 2 + hysteresisDeg) selected = nearest
        }
        return selected
    }

    fun reset() { selected = -1; cursorX = 0f; cursorY = 0f }

    private fun angleDiff(a: Double, b: Double): Double { val d = ((a - b) % 360.0 + 360.0) % 360.0; return if (d > 180) 360 - d else d }
}

/** Same idea for the compact list: vertical movement steps through the rows. */
class ListSlideSelector(private val count: Int, private val deadZone: Float = 16f, private val rowStep: Float = 28f) {
    var selected = -1; private set
    fun move(dy: Float): Int {
        if (kotlin.math.abs(dy) < deadZone) { selected = -1; return -1 }
        val steps = ((kotlin.math.abs(dy) - deadZone) / rowStep).toInt()
        selected = if (dy > 0) steps.coerceAtMost(count - 1) else (count - 1 - steps).coerceAtLeast(0)
        return selected
    }
    fun reset() { selected = -1 }
}

/**
 * The menu key (X-PLAY-01): a press shorter than [LONG_MS] opens the full pause menu when released; holding it
 * [LONG_MS] opens the quick menu at that moment, and the release afterwards never opens the full menu.
 * Times are monotonic milliseconds of the input events themselves (MotionEvent / KeyEvent uptime), never wall time.
 */
class MenuKeyPress {
    enum class Result { NONE, FULL_MENU, QUICK_MENU, RELEASE_AFTER_QUICK, CANCELLED }
    private var downAt = -1L
    private var long = false
    val pressed get() = downAt >= 0
    val opened get() = long

    fun down(t: Long) { downAt = t; long = false }
    /** Called by the timer (or any later moment): opens the quick menu once the hold reached [LONG_MS]. */
    fun tick(t: Long): Result = if (downAt >= 0 && !long && t - downAt >= LONG_MS) { long = true; Result.QUICK_MENU } else Result.NONE
    /** The [LONG_MS] timer of this press ran out (measured by the caller's clock): opens the quick menu once. */
    fun timerFired(): Result = if (downAt >= 0 && !long) { long = true; Result.QUICK_MENU } else Result.NONE
    fun up(t: Long): Result {
        if (downAt < 0) return Result.NONE
        val r = when {
            long -> Result.RELEASE_AFTER_QUICK
            t - downAt >= LONG_MS -> Result.QUICK_MENU // the timer was late: still a long press, never the full menu
            else -> Result.FULL_MENU
        }
        downAt = -1; long = false
        return r
    }
    /** The gesture was taken away (system, background): nothing runs. */
    fun cancel(): Result { val was = downAt >= 0; downAt = -1; long = false; return if (was) Result.CANCELLED else Result.NONE }

    /** Owner decision 2026-12-03 (D-088): 200 ms replaces 1.5 s. Only the in-game menu key uses it. */
    companion object { const val LONG_MS = 200L }
}
