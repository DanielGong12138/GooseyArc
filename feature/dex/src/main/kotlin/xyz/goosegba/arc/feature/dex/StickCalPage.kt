// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.dex

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.PadTester
import xyz.goosegba.arc.core.model.StickCalibration

/**
 * E6-C (X-INPUT-05): left-stick calibration. The live preview uses the controller test's events (raw and calibrated
 * position, the directions the game would get). "取中心" takes the resting position from the last samples; every
 * change is saved at once (global for all controllers); "恢复默认" returns to max(flat, 0.32) with no offset.
 */
internal class CalSampler {
    val samples = ArrayDeque<Pair<Float, Float>>()
    fun add(x: Float, y: Float) { samples.addLast(x to y); while (samples.size > 30) samples.removeFirst() }
}

internal fun LazyListScope.stickCalItems(
    tester: PadTester, cal: StickCalibration, sampler: CalSampler, onChange: (StickCalibration) -> Unit, onCenterRefused: () -> Unit, message: String?,
) {
    val d = tester.all().lastOrNull { it.axes.isNotEmpty() }
    val x = d?.axes?.get(PadTester.Axis.LX) ?: 0f; val y = d?.axes?.get(PadTester.Axis.LY) ?: 0f
    if (d != null) sampler.add(x, y)
    item(key = "calLive") {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(GaColors.Surface).padding(14.dp).testTag("calLive")) {
            if (d == null) Text(stringResource(R.string.sc_move_stick), fontSize = 14.sp, color = GaColors.Muted)
            else {
                val (cx, cy) = cal.apply(x, y)
                val dirs = cal.directions(x, y, 0f)
                val names = listOf("←", "→", "↑", "↓").filterIndexed { i, _ -> dirs[i] }.joinToString(" ").ifEmpty { "—" }
                Text(d.name, fontSize = 14.sp, color = GaColors.Ink)
                Text("%s %.2f, %.2f   %s %.2f, %.2f".format(stringResource(R.string.sc_raw), x, y, stringResource(R.string.sc_cal), cx, cy), fontSize = 13.sp, color = GaColors.Muted)
                Text(stringResource(R.string.sc_dirs, names), fontSize = 13.sp, color = GaColors.Ink, modifier = Modifier.testTag("calDirs"))
            }
            message?.let { Text(it, fontSize = 12.sp, color = GaColors.Accent, modifier = Modifier.testTag("calMessage")) }
        }
    }
    item(key = "calCenter") {
        Button(stringResource(R.string.sc_center, cal.centerX, cal.centerY), "calCenter") {
            val c = StickCalibration.centerFrom(sampler.samples.toList())
            if (c == null) onCenterRefused() else onChange(cal.copy(centerX = c.first, centerY = c.second))
        }
    }
    item(key = "calDead") {
        Labeled(stringResource(R.string.sc_dead, cal.dead?.let { "%.2f".format(it) } ?: stringResource(R.string.sc_dead_auto)), "calDead") {
            Slider(value = cal.dead ?: 0.32f, onValueChange = { onChange(cal.copy(dead = (Math.round(it * 100) / 100f))) }, valueRange = 0.05f..0.9f)
        }
    }
    item(key = "calSens") {
        Labeled(stringResource(R.string.sc_sens, cal.sensitivity), "calSens") {
            Slider(value = cal.sensitivity, onValueChange = { onChange(cal.copy(sensitivity = Math.round(it * 10) / 10f)) }, valueRange = 0.5f..2f)
        }
    }
    item(key = "calInvX") { Button(stringResource(if (cal.invertX) R.string.sc_invx_on else R.string.sc_invx_off), "calInvX") { onChange(cal.copy(invertX = !cal.invertX)) } }
    item(key = "calInvY") { Button(stringResource(if (cal.invertY) R.string.sc_invy_on else R.string.sc_invy_off), "calInvY") { onChange(cal.copy(invertY = !cal.invertY)) } }
    item(key = "calReset") { Button(stringResource(R.string.sc_reset) + if (cal.isDefault) " ✓" else "", "calReset") { onChange(StickCalibration()) } }
}

@Composable
private fun Button(text: String, tag: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(GaColors.Surface).clickable(onClick = onClick).heightIn(min = 52.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) { Text(text, fontSize = 15.sp, color = GaColors.Ink) }
}

@Composable
private fun Labeled(label: String, tag: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(GaColors.Surface).padding(14.dp).testTag(tag), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, fontSize = 14.sp, color = GaColors.Ink)
        content()
    }
}
