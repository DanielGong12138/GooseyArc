// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.feature.saves.SaveColors

/**
 * The screen areas the current layout gives the picture (px, before scaling) and the core's output size per screen.
 * GB / GBC / GBA: one area (the machine glass); NDS: one per visible screen, named.
 */
data class ScaleAreas(val areas: List<Pair<NdsScreen?, ScreenRect>>, val srcW: Int, val srcH: Int) {
    // Integer fits need whole pixels inside the real rectangle. A half-pixel
    // offset can cost an entire multiple when the width or height is exact.
    private fun fit(r: ScreenRect, mode: ScaleMode, cap: Int) =
        DisplayFit.fit(r.left, r.top, r.width, r.height, srcW, srcH, mode, cap)

    fun fits(config: DisplayConfig) = areas.map { (s, r) -> s to fit(r, config.scale, config.maxMultiple) }
    val maxMultiple get() = areas.maxOfOrNull { (_, r) -> fit(r, ScaleMode.INTEGER, 0).multiple } ?: 0

    fun factors(config: DisplayConfig) = areas.associate { (screen, r) ->
        // DualScreenView draws the original fractional rectangle in aspect mode.
        val width = if (screen != null && config.scale == ScaleMode.ASPECT) r.width
            else fit(r, config.scale, config.maxMultiple).width.toFloat()
        val region = if (screen == NdsScreen.BOTTOM) 1 else 0
        region to if (srcW > 0) width / srcW else 0f
    }

    companion object {
        fun nds(shown: Map<NdsScreen, ScreenRect?>) = ScaleAreas(
            shown.mapNotNull { (s, r) -> r?.let { s to it } }, NdsScreens.NATIVE_W, NdsScreens.NATIVE_H,
        )
    }
}

/**
 * E4-A section of the in-game "画面设置": 原始比例 / 整数倍, the multiple cap, and what the current layout really gets —
 * "6×（1440 × 960）" or, when 1 × does not fit, that the picture is scaled down with its aspect.
 */
@Composable
fun DisplayScaleSection(config: DisplayConfig, areas: ScaleAreas?, onChange: (DisplayConfig) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp).testTag("scaleSection")) {
        Text(stringResource(R.string.ds_scale), fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.padding(bottom = 6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ScaleChip(stringResource(R.string.ds_aspect), config.scale == ScaleMode.ASPECT, "scaleAspect") { onChange(config.copy(scale = ScaleMode.ASPECT)) }
            ScaleChip(stringResource(R.string.ds_integer), config.scale == ScaleMode.INTEGER, "scaleInteger") { onChange(config.copy(scale = ScaleMode.INTEGER)) }
        }
        val fits = areas?.fits(config).orEmpty()
        // What the current area can hold (largest over the visible screens) — kept apart from the player's cap.
        val most = areas?.maxMultiple ?: 0
        val cap = config.maxMultiple
        if (config.scale == ScaleMode.INTEGER) {
            if (most > 1 || cap > most) {
                Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ScaleChip(stringResource(R.string.ds_auto), cap == 0, "scaleMaxAuto") { onChange(config.copy(maxMultiple = 0)) }
                    for (n in 1..minOf(most, DisplayConfig.MAX_MULTIPLE)) ScaleChip("$n×", cap == n, "scaleMax$n") { onChange(config.copy(maxMultiple = n)) }
                    // A saved cap the current area cannot reach (smaller screen area, other layout): still shown and selected.
                    if (cap > most) ScaleChip("$cap×", true, "scaleMax$cap") {}
                }
            }
        }
        val topName = stringResource(R.string.ds_top); val bottomName = stringResource(R.string.ds_bottom)
        val line = when {
            fits.isEmpty() -> null
            fits.any { it.second.fallback } -> stringResource(R.string.ds_fallback)
            config.scale == ScaleMode.INTEGER -> fits.joinToString(" · ") { (s, f) ->
                val name = when (s) { NdsScreen.TOP -> topName + " "; NdsScreen.BOTTOM -> bottomName + " "; null -> "" }
                "$name${f.multiple}×（${f.width} × ${f.height}）"
            } + when {
                cap in 1 until most -> "\n" + stringResource(R.string.ds_cap_limited, cap, most)
                cap > most -> "\n" + stringResource(R.string.ds_cap_over, cap, most)
                else -> ""
            }
            else -> null
        }
        line?.let { Text(it, fontSize = 12.sp, color = if (fits.any { f -> f.second.fallback }) GaColors.Accent else GaColors.Faint, modifier = Modifier.padding(top = 6.dp).testTag("scaleLine")) }
    }
}

@Composable
private fun ScaleChip(text: String, on: Boolean, tag: String, onClick: () -> Unit) {
    Text(
        text, fontSize = 13.sp, color = if (on) GaColors.OnAccent else GaColors.Ink,
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) GaColors.Accent else SaveColors.Button)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp).testTag(tag),
    )
}
