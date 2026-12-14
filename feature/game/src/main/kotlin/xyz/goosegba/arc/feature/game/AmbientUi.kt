// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.i18n.R

/**
 * E4-B section of "画面背景 / 机身皮肤": the dynamic ambient background for the scope chosen at the top of the page
 * (all / one platform family, both / one direction). Default off. Only the parameters the chosen effect really uses
 * are shown, each with its live value. Every effect keeps its own parameters (switching A / B / C loses nothing);
 * "恢复默认参数" resets only the current effect's parameters in this scope — never the background pictures, other effects,
 * or other platforms / directions. Removing a value removes its settings record, so the public copy follows (E0-S, D-098).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AmbientSection(settings: SettingsStore, scope: BgScope, effectiveFamily: LayoutFamily, effectiveLandscape: Boolean) {
    val co = rememberCoroutineScope()
    val keys = remember(effectiveFamily, effectiveLandscape) { AmbientConfig.keys(effectiveFamily, effectiveLandscape) }
    val ownKey = AmbientConfig.key(scope)
    val own by remember(ownKey) { settings.text(ownKey) }.collectAsState(initial = null)
    val chainVals = keys.map { k -> remember(k) { settings.text(k) }.collectAsState(initial = null).value }
    val effective = AmbientConfig.resolve(keys.zip(chainVals).toMap(), effectiveFamily, effectiveLandscape)
    val cfg = own?.let { AmbientConfig.fromJson(it) } ?: effective
    var draft by remember(ownKey, own) { mutableStateOf(cfg) }
    fun save(c: AmbientConfig) { draft = c; co.launch { settings.setText(ownKey, c.toJson()) } }

    Column(Modifier.fillMaxWidth().padding(top = 14.dp).testTag("ambientSection")) {
        Text(stringResource(R.string.amb_title), color = GaColors.Muted, fontSize = 13.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
            for ((m, res) in listOf(AmbientMode.OFF to R.string.amb_off, AmbientMode.COLOR to R.string.amb_color, AmbientMode.BLUR to R.string.amb_blur, AmbientMode.GLOW to R.string.amb_glow)) {
                AmbChip(stringResource(res), draft.mode == m, "amb_${m.key}") { save(draft.copy(mode = m)) }
            }
        }
        if (own == null && effective.on) Text(stringResource(R.string.amb_inherited), color = GaColors.Faint, fontSize = 12.sp, modifier = Modifier.testTag("ambientInherited"))
        for (p in AmbientConfig.PARAMS.getValue(draft.mode)) {
            val label = when (p) {
                AmbientParam.STRENGTH -> R.string.amb_strength; AmbientParam.BRIGHTNESS -> R.string.amb_brightness
                AmbientParam.SATURATION -> R.string.amb_saturation; AmbientParam.BLUR -> R.string.amb_blur_amount
                AmbientParam.RANGE -> R.string.amb_range; AmbientParam.SPEED -> R.string.amb_speed
            }
            val value = draft.params.get(p)
            val pct = kotlin.math.round(value * 100f).toInt()
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(label), color = GaColors.Ink, fontSize = 13.sp, modifier = Modifier.width(76.dp))
                Slider(
                    value, { v -> draft = draft.withParams(draft.mode, draft.params.with(p, v)) },
                    valueRange = AmbientConfig.RANGES.getValue(p), onValueChangeFinished = { save(draft) },
                    colors = SliderDefaults.colors(thumbColor = GaColors.Ink, activeTrackColor = GaColors.Accent, inactiveTrackColor = Color(0xFF4A5563)),
                    modifier = Modifier.weight(1f).height(30.dp).testTag("amb_p_${p.key}"),
                )
                // the live value (brightness is an offset: -100 % … +100 %; saturation 100 % = the picture's own)
                Text(
                    if (p == AmbientParam.BRIGHTNESS) stringResource(R.string.amb_value_signed, pct) else stringResource(R.string.amb_value_pct, pct),
                    color = GaColors.Ink, fontSize = 13.sp, textAlign = androidx.compose.ui.text.style.TextAlign.End,
                    modifier = Modifier.width(52.dp).testTag("amb_value_${p.key}"),
                )
            }
        }
        if (draft.on && !draft.isDefault(draft.mode)) {
            Text(
                stringResource(R.string.amb_reset), color = GaColors.Accent, fontSize = 13.sp,
                modifier = Modifier.padding(top = 6.dp).clip(RoundedCornerShape(14.dp)).clickable { save(draft.resetParams(draft.mode)) }
                    .padding(horizontal = 10.dp, vertical = 6.dp).testTag("ambientReset"),
            )
        }
        Text(stringResource(R.string.amb_notice), color = GaColors.Faint, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun AmbChip(text: String, on: Boolean, tag: String, onClick: () -> Unit) {
    Text(
        text, fontSize = 13.sp, color = if (on) GaColors.OnAccent else GaColors.Ink,
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) GaColors.Accent else xyz.goosegba.arc.feature.saves.SaveColors.Button)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp).testTag(tag),
    )
}
