// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * E4-A (X-DISPLAY-01): how the core picture is scaled inside the screen area the layout gives it (the machine glass for
 * GB / GBC / GBA, each screen rectangle for NDS). The area itself (default place or the layout editor's size and
 * position) is unchanged; only the picture inside it is placed.
 *
 *  - [ASPECT] "原始比例" (default, the behaviour before Phase 4): as large as the area allows with the core's aspect.
 *  - [INTEGER] "整数倍": the core's output size × n in whole device pixels, n the largest whole number that fits (or the
 *    player's cap), centred. Every source pixel becomes an n × n block. When even 1 × does not fit, the picture is
 *    scaled down with its aspect instead and [PictureFit.fallback] says so — never cropped, never stretched.
 *
 * There is no stretch mode: the screen areas already have the platform's aspect, and a stretched picture is not a wider
 * view of the game (no ROM is changed, no game-specific widening).
 */
enum class ScaleMode(val key: String) {
    ASPECT("aspect"), INTEGER("integer");

    companion object { fun of(key: String?) = entries.firstOrNull { it.key == key } ?: ASPECT }
}

/** Where the picture goes, in whole px of the area's coordinate space. [multiple] is n for an integer fit, else 0. */
data class PictureFit(val left: Int, val top: Int, val width: Int, val height: Int, val multiple: Int, val fallback: Boolean) {
    val right get() = left + width
    val bottom get() = top + height
    fun toScreenRect() = ScreenRect(left.toFloat(), top.toFloat(), width.toFloat(), height.toFloat())
}

/**
 * One platform group's display choice for one orientation (Settings/settings.json key [key]). E4-C adds the filter and
 * each filter's own strength (percent; a filter never chosen yet uses its [DisplayFilter.defaultPercent]). Only the
 * strengths the player changed are stored, under the stable filter ids.
 */
/**
 * E4-D: one change made in the 画面设置 sheet, as a change of only the fields it touches. It is applied to the value
 * stored at the moment of writing (one store transaction), so fields changed elsewhere meanwhile are kept.
 */
typealias DisplayPatch = (DisplayConfig) -> DisplayConfig

data class DisplayConfig(
    val scale: ScaleMode = ScaleMode.ASPECT,
    /** Integer mode only: the largest multiple the player allows; 0 = as large as fits. */
    val maxMultiple: Int = 0,
    val filter: DisplayFilter = DisplayFilter.RAW,
    val strengths: Map<DisplayFilter, Int> = emptyMap(),
    /** E4-D colour adjustment (neutral by default; stored only when changed). */
    val adj: ColorAdjust = ColorAdjust(),
    val importedId: String? = null,
    val importedStrength: Int = 100,
) {
    fun strengthOf(f: DisplayFilter): Int = strengths[f] ?: f.defaultPercent
    /** Strength of the chosen filter as 0…1. */
    val strength: Float get() = (if (importedId == null) strengthOf(filter) else importedStrength) / 100f
    fun withImportedFilter(item: ImportedFilter) = copy(filter = DisplayFilter.RAW, importedId = item.id,
        importedStrength = if (importedId == item.id) importedStrength else 100)
    fun withStrength(f: DisplayFilter, percent: Int) = copy(strengths = strengths + (f to percent.coerceIn(0, 100)))
    /** "恢复默认" of the filter part: 原始像素, every strength back to its default (scaling and colour adjustment are kept). */
    fun filtersReset() = copy(filter = DisplayFilter.RAW, strengths = emptyMap(), importedId = null, importedStrength = 100)
    /** E4-D "恢复色彩默认": every colour adjustment back to neutral (scaling and filter are kept). */
    fun adjustReset() = copy(adj = ColorAdjust())
    /** Whether the picture needs the colour / filter stage at all. */
    val processed get() = filter != DisplayFilter.RAW || !adj.neutral || importedId != null && importedStrength > 0

    fun toJson(): String = buildString {
        append("{\"v\":1,\"scale\":\"${scale.key}\",\"max\":$maxMultiple")
        if (filter != DisplayFilter.RAW) append(",\"filter\":\"${filter.key}\"")
        if (filter == DisplayFilter.RAW && importedId?.matches(importKey) == true) {
            append(",\"imported\":\"$importedId\",\"mix\":${importedStrength.coerceIn(0, 100)}")
        }
        if (strengths.isNotEmpty()) append(",\"fs\":{").append(strengths.entries.sortedBy { it.key.ordinal }.joinToString(",") { "\"${it.key.key}\":${it.value}" }).append("}")
        if (!adj.neutral) {
            val parts = AdjustParam.entries.filter { adj.of(it) != 0 }.map { "\"${it.key}\":${adj.of(it)}" } + (if (adj.grey) listOf("\"grey\":1") else emptyList())
            append(",\"adj\":{").append(parts.joinToString(",")).append("}")
        }
        append("}")
    }

    companion object {
        const val MAX_MULTIPLE = 12
        private val importKey = Regex("[0-9a-f]{64}")

        /** Portable key per layout family (GB covers GB and GBC: same output size) and orientation. */
        fun key(family: LayoutFamily, landscape: Boolean) = "display.${family.name}.${if (landscape) "land" else "port"}"

        /** Never fails: anything missing, unknown or out of range falls back to the default. */
        fun fromJson(s: String?): DisplayConfig {
            if (s.isNullOrBlank()) return DisplayConfig()
            val scale = Regex(""""scale"\s*:\s*"([a-z]+)"""").find(s)?.groupValues?.get(1)
            val max = Regex(""""max"\s*:\s*(-?\d+)""").find(s)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..MAX_MULTIPLE } ?: 0
            val filter = DisplayFilter.of(Regex(""""filter"\s*:\s*"([a-z]+)"""").find(s)?.groupValues?.get(1))
            val fs = Regex(""""fs"\s*:\s*\{([^}]*)\}""").find(s)?.groupValues?.get(1).orEmpty()
            val strengths = Regex(""""([a-z]+)"\s*:\s*(-?\d+)""").findAll(fs).mapNotNull { m ->
                val f = DisplayFilter.entries.firstOrNull { it.key == m.groupValues[1] } ?: return@mapNotNull null
                val v = m.groupValues[2].toIntOrNull()?.takeIf { it in 0..100 } ?: return@mapNotNull null
                if (f == DisplayFilter.RAW) null else f to v
            }.toMap()
            val adjText = Regex(""""adj"\s*:\s*\{([^}]*)\}""").find(s)?.groupValues?.get(1).orEmpty()
            fun adjInt(k: String) = Regex(""""$k"\s*:\s*(-?\d+)""").find(adjText)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in -100..100 } ?: 0
            val adj = ColorAdjust(adjInt("t"), adjInt("b"), adjInt("c"), adjInt("s"), adjInt("g"), adjInt("grey") == 1)
            val id = if (filter == DisplayFilter.RAW)
                Regex(""""imported"\s*:\s*"([a-f0-9]{64})"""").find(s)?.groupValues?.get(1) else null
            val mix = if (id == null) 100 else Regex(""""mix"\s*:\s*(\d+)""").find(s)?.groupValues
                ?.get(1)?.toIntOrNull()?.takeIf { it in 0..100 } ?: 100
            return DisplayConfig(ScaleMode.of(scale), max, filter, strengths, adj, id, mix)
        }
    }
}

object DisplayFit {
    /** Largest whole n with src × n inside the area (0 when 1 × does not fit). A tiny tolerance absorbs float noise. */
    fun maxMultiple(areaW: Float, areaH: Float, srcW: Int, srcH: Int): Int {
        if (srcW <= 0 || srcH <= 0 || areaW <= 0f || areaH <= 0f) return 0
        return floor(minOf(areaW / srcW, areaH / srcH) + 1e-4f).toInt()
    }

    /**
     * Places a [srcW] × [srcH] picture in the area ([areaLeft], [areaTop], [areaW] × [areaH] px). Whole-pixel result,
     * centred (a leftover odd pixel goes to the right / bottom), always inside the area.
     */
    fun fit(areaLeft: Float, areaTop: Float, areaW: Float, areaH: Float, srcW: Int, srcH: Int, mode: ScaleMode, cap: Int = 0): PictureFit {
        if (srcW <= 0 || srcH <= 0 || areaW < 1f || areaH < 1f) return PictureFit(areaLeft.roundToInt(), areaTop.roundToInt(), 0, 0, 0, false)
        val l0 = kotlin.math.ceil(areaLeft - 1e-3f).toInt(); val t0 = kotlin.math.ceil(areaTop - 1e-3f).toInt()
        val l1 = floor(areaLeft + areaW + 1e-3f).toInt(); val t1 = floor(areaTop + areaH + 1e-3f).toInt()
        val aw = l1 - l0; val ah = t1 - t0 // whole pixels fully inside the area
        if (mode == ScaleMode.INTEGER) {
            var n = maxMultiple(aw.toFloat(), ah.toFloat(), srcW, srcH)
            if (cap > 0) n = minOf(n, cap)
            if (n >= 1) {
                val w = srcW * n; val h = srcH * n
                return PictureFit(l0 + (aw - w) / 2, t0 + (ah - h) / 2, w, h, n, false)
            }
        }
        val k = minOf(aw.toFloat() / srcW, ah.toFloat() / srcH)
        val w = (srcW * k + 1e-3f).toInt().coerceIn(1, aw); val h = (srcH * k + 1e-3f).toInt().coerceIn(1, ah) // as FrameView always did
        return PictureFit(l0 + (aw - w) / 2, t0 + (ah - h) / 2, w, h, 0, mode == ScaleMode.INTEGER)
    }

    /** NDS: each screen rectangle (in the stage's px) refitted for [mode]; hidden screens stay hidden. */
    fun ndsRects(rects: Map<NdsScreen, ScreenRect?>, mode: ScaleMode, cap: Int = 0): Map<NdsScreen, ScreenRect?> =
        if (mode == ScaleMode.ASPECT) rects
        else rects.mapValues { (_, r) -> r?.let { fit(it.left, it.top, it.width, it.height, NdsScreens.NATIVE_W, NdsScreens.NATIVE_H, mode, cap).toScreenRect() } }
}
