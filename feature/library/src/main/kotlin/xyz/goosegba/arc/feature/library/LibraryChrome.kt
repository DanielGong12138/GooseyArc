// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.library

import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDimens

/*
 * Library-only building blocks of the 1.6-rc5 look (UI_VISUAL_REFERENCE §1, §3; DESIGN_TOKENS §3–§5).
 * Kept in feature:library for batch 1 so other pages keep their current look until the owner
 * confirms the library page.
 */

/**
 * "Hard tray": #262D37 panel, 1 dp light edge, darker thickness edge at the bottom, a small fixing
 * dot in each corner, no outer drop shadow.
 */
@Composable
fun Tray(modifier: Modifier = Modifier, contentPadding: Dp = 10.dp, content: @Composable BoxScope.() -> Unit) {
    val shape = RoundedCornerShape(GaDimens.RadiusCard)
    Box(
        modifier
            .drawBehind {
                // Thickness edge: a slightly lower, darker copy peeking out under the panel.
                drawRoundRect(GaColors.TrayEdge, topLeft = Offset(0f, 2.dp.toPx()), size = size, cornerRadius = CornerRadius(GaDimens.RadiusCard.toPx()))
            }
            .clip(shape)
            .background(GaColors.Tray)
            .border(1.dp, Color(0x24FFFFFF), shape)
            .drawBehind {
                val r = GaDimens.TrayDot.toPx() / 2f
                val i = GaDimens.TrayDotInset.toPx()
                for (p in listOf(Offset(i, i), Offset(size.width - i, i), Offset(i, size.height - i), Offset(size.width - i, size.height - i))) {
                    drawCircle(GaColors.TrayDot, r, p)
                }
            }
            .padding(contentPadding),
        content = content,
    )
}

/** Top-bar pill: accent "＋ 导入" or surface2 "设置" with a 1 dp light edge; 33 dp high. */
@Composable
fun TopPill(text: String, primary: Boolean, onClick: () -> Unit, tag: String? = null) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier
            .height(GaDimens.TopButtonHeight)
            .clip(shape)
            .background(if (primary) GaColors.Accent else GaColors.Surface2)
            .then(if (primary) Modifier else Modifier.border(1.dp, Color(0x24FFFFFF), shape))
            .clickable(role = Role.Button, onClick = onClick)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (primary) GaColors.OnAccent else GaColors.Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** Larger empty-state button (≈40 dp): "＋ 选择游戏文件" (accent) / "扫描文件夹" (secondary). */
@Composable
fun EmptyStateButton(text: String, primary: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier
            .height(GaDimens.EmptyButtonHeight)
            .clip(shape)
            .background(if (primary) GaColors.Accent else GaColors.Surface2)
            .then(if (primary) Modifier else Modifier.border(1.dp, Color(0x24FFFFFF), shape))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (primary) GaColors.OnAccent else GaColors.Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** Filter chip (platform chips fill with their platform colour per F-LIB-06): selected = accent fill + dark text; unselected = surface + light edge + light text. */
@Composable
fun LibraryChip(text: String, selected: Boolean, onClick: () -> Unit, selectedColor: Color = GaColors.Accent) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier
            .height(GaDimens.ChipHeight)
            .clip(shape)
            .background(if (selected) selectedColor else GaColors.Surface)
            .then(if (selected) Modifier else Modifier.border(1.dp, Color(0x24FFFFFF), shape))
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (selected) GaColors.OnAccent else GaColors.Ink, fontSize = 14.sp, maxLines = 1)
    }
}

/** Full-width pill search field, 40 dp, ⌕ on the left. */
@Composable
fun LibrarySearchField(text: String, hint: String, onChange: (String) -> Unit, onDone: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Row(
        Modifier.fillMaxWidth().height(GaDimens.SearchHeight).clip(shape).background(GaColors.Surface)
            .border(1.dp, Color(0x24FFFFFF), shape).padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("⌕", color = GaColors.Muted, fontSize = 15.sp)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) {
            if (text.isEmpty()) Text(hint, color = GaColors.Faint, fontSize = 14.sp, maxLines = 1)
            BasicTextField(
                text, onChange, singleLine = true, textStyle = TextStyle(color = GaColors.Ink, fontSize = 14.sp),
                cursorBrush = SolidColor(GaColors.Accent), modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { onDone() }),
            )
        }
        if (text.isNotEmpty()) Text("✕", color = GaColors.Muted, modifier = Modifier.clickable { onChange("") }.padding(10.dp))
    }
}

/** Solid platform badge (badge colour + white bold text), radius 6. */
@Composable
fun SolidPlatformBadge(label: String, color: Color) {
    Box(Modifier.clip(RoundedCornerShape(GaDimens.RadiusBadge)).background(color).padding(horizontal = 5.dp, vertical = 1.dp)) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
    }
}

/** Small slot illustration at the right of the hint row: a dark groove with an accent dot. */
@Composable
fun HintSlotGlyph(modifier: Modifier = Modifier) {
    Canvas(modifier.size(width = 112.dp, height = 22.dp)) {
        drawRoundRect(Color(0xFF1D2229), cornerRadius = CornerRadius(6.dp.toPx()))
        val inset = 6.dp.toPx()
        val gh = 7.dp.toPx()
        drawRoundRect(
            Color(0xFF05070A), topLeft = Offset(inset, (size.height - gh) / 2f), size = Size(size.width - 2 * inset, gh),
            cornerRadius = CornerRadius(gh / 2f),
        )
        drawCircle(GaColors.Accent, radius = 1.6.dp.toPx(), center = Offset(size.width - inset + 1.dp.toPx(), 3.5.dp.toPx()))
    }
}

/** Equal-width cells in a row; [count] slots are always laid out so partial rows keep the grid. */
@Composable
fun TrayRow(columns: Int, cells: List<@Composable () -> Unit>) {
    Tray(Modifier.fillMaxWidth(), contentPadding = 0.dp) {
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(GaDimens.GridGap),
        ) {
            for (i in 0 until columns) {
                Box(Modifier.weight(1f)) { cells.getOrNull(i)?.invoke() }
            }
        }
    }
}
