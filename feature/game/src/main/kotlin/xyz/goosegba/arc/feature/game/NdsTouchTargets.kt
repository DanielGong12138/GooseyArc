// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.ui.geometry.Offset
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Place the preset's separately clickable controls outside the actual digitizer.
 * Include the extra hit area Compose gives small pills, even where the face is transparent.
 * Preserve positions for unaffected presets and never shrink a game screen to create room.
 */
internal fun fitNdsChips(
    preset: NdsPortraitPresets.Geometry, enlarged: Boolean, lower: ScreenRect?, keys: List<KeySlot>,
    w: Int, h: Int, dp: Float, minimum: Float,
): List<NdsPortraitPresets.Chip> {
    val chips = if (!enlarged) preset.chips else preset.chips.filter { it.id != "enlarge" } +
        listOfNotNull(preset.header?.let { NdsPortraitPresets.Chip("restore", it.center, 104f * dp, 30f * dp) })
    if (lower == null) return chips
    fun hit(c: NdsPortraitPresets.Chip): AvoidArea {
        val x = maxOf(minimum, c.width) / 2 + 1
        val y = maxOf(minimum, c.height) / 2 + 1
        return AvoidArea(c.center.x - x, c.center.y - y, c.center.x + x, c.center.y + y)
    }
    fun intercepts(c: NdsPortraitPresets.Chip) = hit(c).let { a ->
        !c.info && a.r > lower.left && a.b > lower.top && a.l < lower.right && a.t < lower.bottom
    }
    val moving = chips.filter(::intercepts)
    if (moving.isEmpty()) return chips
    val fixed = chips.filterNot(::intercepts).toMutableList()
    val blocked = mutableListOf(PerfObstacle(AvoidArea(lower.left, lower.top, lower.right, lower.bottom), PerfAutoPlace.KEY))
    for (k in keys) {
        val r = k.rect
        blocked += PerfObstacle(AvoidArea(r.left, r.top, r.right, r.bottom), PerfAutoPlace.KEY)
    }
    for (chip in fixed) blocked += PerfObstacle(hit(chip), PerfAutoPlace.KEY)
    for (chip in moving.sortedBy { it.id != "menu" }) {
        val bw = ceil(maxOf(chip.width, minimum)).toInt() + 2
        val bh = ceil(maxOf(chip.height, minimum)).toInt() + 2
        val preferred = LivePosition.fromPixels(chip.center.x - bw / 2f, chip.center.y - bh / 2f, w - bw, h - bh)
        // With no legal location, system Back still opens the pause menu.
        val (x, y) = preferred.place(w, h, bw, bh, blocked, (2f * dp).roundToInt()) ?: continue
        val moved = chip.copy(center = Offset(x + bw / 2f, y + bh / 2f))
        fixed += moved
        blocked += PerfObstacle(hit(moved), PerfAutoPlace.KEY)
    }
    return fixed
}
