// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.i18n.R

@Composable
internal fun SpeedPanel(
    controls: SpeedControls,
    onSpeed: (Int) -> Unit,
    onFrameMode: () -> Unit,
) {
    val config = controls.config
    var expanded by remember { mutableStateOf(false) }
    var slider by remember(config.percent) { mutableStateOf<Float?>(null) }
    val shown = slider?.let { SpeedConfig.fromSlider(it) } ?: config.percent
    val value = SpeedConfig.number(shown) + "×"
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            SpeedChoice(stringResource(R.string.speed_title) + "  " + value + if (expanded) "  ▴" else "  ▾",
                "gameSpeed", expanded || shown != 100, Modifier.weight(1.6f)) { expanded = !expanded }
            SpeedChoice(stringResource(R.string.speed_normal), "speedReset", shown == 100 && !controls.manual,
                Modifier.weight(1f)) { onSpeed(100) }
            SpeedChoice(stringResource(if (controls.manual) R.string.speed_resume else R.string.speed_step),
                "speedStepMode", controls.manual, Modifier.weight(1f), onFrameMode)
        }
        AnimatedVisibility(expanded) {
            Column(Modifier.fillMaxWidth().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                val description = stringResource(R.string.speed_title) + " " + value
                Slider(
                    value = slider ?: SpeedConfig.slider(config.percent),
                    onValueChange = { slider = it },
                    onValueChangeFinished = {
                        slider?.let { onSpeed(SpeedConfig.fromSlider(it)) }
                        slider = null
                    },
                    colors = SliderDefaults.colors(thumbColor = GaColors.Ink, activeTrackColor = GaColors.Accent,
                        inactiveTrackColor = Color(0xFF4A5563)),
                    modifier = Modifier.fillMaxWidth().testTag("speedSlider").semantics { contentDescription = description },
                )
                for (row in SpeedConfig.presets.chunked(4)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        row.forEach { p ->
                            val number = SpeedConfig.number(p)
                            SpeedChoice(number + "×", "pauseSpeed$number", shown == p, Modifier.weight(1f)) { onSpeed(p) }
                        }
                    }
                }
                CustomSpeed(config.percent, onSpeed)
                SpeedChoice(stringResource(if (config.muteSlow) R.string.speed_mute else R.string.speed_resample),
                    "speedMute", config.muteSlow, Modifier.fillMaxWidth()) {
                    controls.update(config.copy(muteSlow = !config.muteSlow))
                }
                SpeedChoice(stringResource(if (config.showButton) R.string.speed_show else R.string.speed_hide) +
                    "   " + SpeedConfig.number(config.slow) + "×", "speedVisibility", config.showButton, Modifier.fillMaxWidth()) {
                    controls.update(config.copy(showButton = !config.showButton))
                }
                Text(stringResource(R.string.speed_help), fontSize = 12.sp, lineHeight = 18.sp,
                    color = GaColors.Muted, modifier = Modifier.padding(5.dp))
            }
        }
    }
}

@Composable
private fun CustomSpeed(rate: Int, onSpeed: (Int) -> Unit) {
    var text by remember(rate) { mutableStateOf(SpeedConfig.number(rate)) }
    val entered = SpeedConfig.parse(text)
    val focus = LocalFocusManager.current
    fun submit() {
        if (entered != null) {
            focus.clearFocus()
            onSpeed(entered)
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val label = stringResource(R.string.speed_custom)
        Text(label, color = GaColors.Muted, fontSize = 13.sp)
        BasicTextField(
            text, { text = it.take(12) }, singleLine = true,
            textStyle = TextStyle(color = GaColors.Ink, fontSize = 16.sp),
            cursorBrush = SolidColor(GaColors.Accent),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(Color(0xFF10141A))
                .padding(13.dp).testTag("speedCustom").semantics { contentDescription = label },
        )
        Text("×", color = GaColors.Muted)
        SpeedChoice(stringResource(R.string.speed_apply), "speedApply", entered != null, Modifier) { submit() }
    }
    if (entered == null) Text(stringResource(R.string.speed_bounds), color = GaColors.Accent, fontSize = 12.sp)
}

@Composable
private fun SpeedChoice(text: String, tag: String, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.clip(RoundedCornerShape(12.dp))
        .background(if (active) GaColors.Accent.copy(alpha = .18f) else Color(0xFF252B34))
        .clickable(onClick = onClick).testTag(tag).heightIn(min = 48.dp).padding(horizontal = 7.dp),
        contentAlignment = Alignment.Center) {
        Text(text, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold,
            color = if (active) GaColors.Accent else GaColors.Ink)
    }
}
