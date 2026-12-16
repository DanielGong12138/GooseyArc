// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/**
 * P6 §7.2 where the recording badge ("● 01:23  Ⅱ ■") sits, per platform family and orientation, stored in the portable
 * settings like the input and performance displays. [auto] (default) = the badge finds a free spot from the layout
 * shown (the performance display's automatic place, D-113: keys, the NDS touch screen, the other panels); else at
 * [x] / [y] as the player placed it. [scale] / [alpha] as on the other panels.
 *
 * The badge never takes a game touch: its pause / stop buttons work only where they cover no key and no touch screen
 * ([RecBadgeMath.buttonsLive]); where they would, the badge shows the time only and the game gets every touch.
 */
data class RecBadgeConfig(
    val auto: Boolean = true,
    val x: Float = 0.5f,
    val y: Float = 0.03f,
    val scale: Float = 1f,
    val alpha: Float = 0.9f,
) {
    fun toJson(): String = "{\"v\":1,\"auto\":$auto,\"x\":$x,\"y\":$y,\"scale\":$scale,\"alpha\":$alpha}"
    fun placement(): InputDisplayConfig = InputDisplayConfig(true, x, y, scale, alpha)

    companion object {
        val SCALES = 0.7f..1.6f
        val ALPHAS = 0.4f..1f
        fun key(family: LayoutFamily, landscape: Boolean) = "recBadge.${family.name}.${if (landscape) "land" else "port"}"

        /** Never fails: anything missing, unknown or out of range falls back to the default. */
        fun fromJson(s: String?): RecBadgeConfig {
            if (s.isNullOrBlank()) return RecBadgeConfig()
            val d = RecBadgeConfig()
            fun b(k: String, def: Boolean) = Regex(""""$k"\s*:\s*(true|false)""").find(s)?.groupValues?.get(1)?.toBoolean() ?: def
            fun f(k: String, def: Float, r: ClosedFloatingPointRange<Float>) =
                Regex(""""$k"\s*:\s*(-?[0-9.eE+-]+)""").find(s)?.groupValues?.get(1)?.toFloatOrNull()?.takeUnless { it.isNaN() }?.coerceIn(r) ?: def
            return RecBadgeConfig(b("auto", d.auto), f("x", d.x, 0f..1f), f("y", d.y, 0f..1f), f("scale", d.scale, SCALES), f("alpha", d.alpha, ALPHAS))
        }
    }
}

object RecBadgeMath {
    /**
     * Top-left of a [pw] x [ph] badge in a [w] x [h] layer: automatic (fewest keys / touch screen covered, nearest the top
     * centre — or the anchor of the layout) or the player's place; then stepped aside from bars and prompts in [avoid].
     */
    fun place(cfg: RecBadgeConfig, w: Float, h: Float, pw: Float, ph: Float, obstacles: List<PerfObstacle>, avoid: List<AvoidArea>, anchor: Pair<Float, Float>, step: Float, gap: Float): Pair<Float, Float> {
        val base = if (cfg.auto && pw > 0f) {
            val (x, y) = PerfAutoPlace.place(w, h, pw, ph, obstacles, anchor.first, anchor.second, step, gap)
            cfg.placement().copy(x = if (w > 0) x / w else 0f, y = if (h > 0) y / h else 0f)
        } else cfg.placement()
        return placePanel(base, w, h, pw, ph, avoid, gap)
    }

    /** A small button can accept a tap outside the drawn badge. Bound the
     * enlarged touch target on either side, including graphics-layer scale. */
    internal fun clearOfStylus(
        x: Float, y: Float, pw: Float, ph: Float, obstacles: List<PerfObstacle>,
        minimum: Float, scale: Float,
    ): Boolean {
        if (pw <= 0f || ph <= 0f) return false
        val pad = minimum * maxOf(scale, 1f) / 2f + 1f
        return obstacles.none {
            it.weight >= PerfAutoPlace.KEY && it.area.hits(x - pad, y - pad, pw + 2 * pad, ph + 2 * pad)
        }
    }

    /** The buttons work only when the badge covers no key and no touch screen (obstacles of [PerfAutoPlace.KEY] weight). */
    fun buttonsLive(x: Float, y: Float, pw: Float, ph: Float, obstacles: List<PerfObstacle>): Boolean = PerfAutoPlace.keyOverlap(x, y, pw, ph, obstacles) < 0.5
}
