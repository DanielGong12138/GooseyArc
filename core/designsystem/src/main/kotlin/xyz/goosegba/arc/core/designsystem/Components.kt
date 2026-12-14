// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Pill button (UI_SPEC §4.2: radius 16–18). Primary uses the accent colour. */
@Composable
fun PillButton(text: String, onClick: () -> Unit, primary: Boolean = false, enabled: Boolean = true, modifier: Modifier = Modifier) {
    val accent = LocalGaAccent.current
    val bg = if (primary) accent else GaColors.Surface2
    val fg = if (primary) GaColors.OnAccent else GaColors.Ink
    Box(
        modifier
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (enabled) bg else bg.copy(alpha = 0.4f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = fg, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Filter tag (UI_SPEC §5.1 / §4.3: spacing 8, padding 13×7). */
@Composable
fun FilterTag(text: String, selected: Boolean, onClick: () -> Unit, selectedColor: Color = LocalGaAccent.current) {
    Box(
        Modifier
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) selectedColor else GaColors.Surface)
            .border(1.dp, GaColors.Line, RoundedCornerShape(16.dp))
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (selected) GaColors.OnAccent else GaColors.Ink, fontSize = 12.sp, maxLines = 1)
    }
}

/** "Tray" card: dark panel with a thicker bottom edge and four fixing dots (UI_SPEC §1, §5.2, §11). */
@Composable
fun TrayCard(modifier: Modifier = Modifier, title: String? = null, trailing: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val accent = LocalGaAccent.current
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF0A0F15))
            .padding(bottom = 3.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(GaColors.Surface)
            .border(1.dp, GaColors.Line, RoundedCornerShape(14.dp))
            .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 9.dp),
    ) {
        if (title != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(3.dp).height(14.dp).background(accent))
                Spacer(Modifier.width(8.dp))
                Text(title, style = androidx.compose.material3.MaterialTheme.typography.titleSmall, color = GaColors.Ink, modifier = Modifier.weight(1f))
                if (trailing != null) Text(trailing, fontSize = 11.sp, color = GaColors.Muted)
            }
        }
        // D-133 UI-D15: the body lines up with the title's accent bar (it used to sit 8 dp further left, flush with the card)
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp), content = content)
    }
}

/** Settings row: title + description + right-side value (UI_SPEC §11). */
@Composable
fun SettingRow(title: String, description: String? = null, value: String? = null, onClick: (() -> Unit)? = null) {
    val accent = LocalGaAccent.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(10.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = GaColors.Ink)
            if (description != null) Text(description, fontSize = 12.sp, color = GaColors.Muted)
        }
        // capped: an unbounded value took the whole row and squeezed the title column to one character per line
        if (value != null) Text(value, fontSize = 13.sp, color = accent, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 8.dp).then(Modifier.widthIn(max = 200.dp)))
        if (onClick != null) Text(" ›", color = GaColors.Faint, fontSize = 15.sp)
    }
}

@Composable
fun SwitchRow(title: String, description: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    val accent = LocalGaAccent.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Switch) { onChange(!checked) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = GaColors.Ink)
            if (description != null) Text(description, fontSize = 12.sp, color = GaColors.Muted)
        }
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = accent.copy(alpha = 0.45f), checkedThumbColor = GaColors.Ink),
        )
    }
}

/**
 * A titled slider. For a two-way value (−x…+x around 0) [centerMark] draws a tick at the neutral 0 under the track,
 * [ends] names the two directions under its ends, and [hint] adds one short line of explanation.
 */
@Composable
fun SliderRow(
    title: String, valueText: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, onChange: (Float) -> Unit,
    centerMark: Boolean = false, ends: Pair<String, String>? = null, hint: String? = null, onFinished: () -> Unit,
) {
    val accent = LocalGaAccent.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 15.sp, color = GaColors.Ink, modifier = Modifier.weight(1f))
            Text(valueText, fontSize = 13.sp, color = accent)
        }
        Box(Modifier.fillMaxWidth()) {
            Slider(
                value = value, onValueChange = onChange, valueRange = range, steps = steps, onValueChangeFinished = onFinished,
                colors = SliderDefaults.colors(thumbColor = GaColors.Ink, activeTrackColor = accent),
            )
            // the track is symmetric, so 0 of a −x…+x range is its middle
            if (centerMark) Box(Modifier.align(Alignment.BottomCenter).size(width = 2.dp, height = 8.dp).background(GaColors.Muted).testTag("sliderZero"))
        }
        if (ends != null || centerMark) Row(Modifier.fillMaxWidth()) {
            Text(ends?.first.orEmpty(), fontSize = 11.sp, color = GaColors.Faint, modifier = Modifier.weight(1f))
            if (centerMark) Text("0", fontSize = 11.sp, color = GaColors.Muted)
            Text(ends?.second.orEmpty(), fontSize = 11.sp, color = GaColors.Faint, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
        }
        if (hint != null) Text(hint, fontSize = 12.sp, color = GaColors.Faint, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
fun Divider() = HorizontalDivider(color = GaColors.Line, thickness = 1.dp)

/** Platform badge (UI_SPEC §4.2 radius 6): colour always paired with the platform name. */
@Composable
fun PlatformBadge(label: String, color: Color) {
    Box(Modifier.clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.22f)).padding(horizontal = 6.dp, vertical = 2.dp)) {
        Text(label, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = color)
    }
}

@Composable
fun Dot(color: Color, size: Int = 6) = Box(Modifier.size(size.dp).clip(CircleShape).background(color))
