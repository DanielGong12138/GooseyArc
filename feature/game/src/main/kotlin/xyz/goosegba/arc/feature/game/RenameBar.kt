// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaFullScreenLayer
import xyz.goosegba.arc.core.i18n.R

/**
 * Renaming an added key (owner 2026-12-02). A compact bar docked right above the on-screen keyboard instead of a centred
 * dialog: in landscape the keyboard leaves only about 70 dp, where a dialog's buttons end up out of reach. One row when
 * the screen is wide (landscape), two rows when it is narrow. The field takes the focus at once; the keyboard's done key
 * confirms like "确定". Only the display name changes — [function] says what the key does, which stays as it is.
 */
@Composable
internal fun RenameBar(
    initial: String,
    function: String,
    onCancel: () -> Unit,
    onDefault: () -> Unit,
    onConfirm: (String?) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val confirm = { onConfirm(CustomKeyNames.stored(text)) }
    GaFullScreenLayer(onBack = onCancel) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onCancel)
                .windowInsetsPadding(WindowInsets.displayCutout)
                .imePadding(),
            contentAlignment = Alignment.BottomCenter,
        ) {
            BoxWithConstraints(
                Modifier.fillMaxWidth().widthIn(max = 900.dp).padding(horizontal = 8.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(12.dp)).background(GaColors.Surface)
                    .border(1.dp, Color(0xFF333B45), RoundedCornerShape(12.dp))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .testTag("renameDialog"),
            ) {
                val wide = maxWidth >= 600.dp
                val note = @Composable {
                    Column(Modifier.widthIn(max = if (wide) 190.dp else 400.dp)) {
                        Text(stringResource(R.string.ep_rename_title), color = GaColors.Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        Text(
                            function, color = GaColors.Muted, fontSize = 11.sp, lineHeight = 13.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("renameHint"),
                        )
                    }
                }
                val field = @Composable { m: Modifier ->
                    Row(
                        m.heightIn(min = 40.dp).clip(RoundedCornerShape(8.dp)).background(GaColors.Surface2).padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicTextField(
                            text, { v -> text = CustomKeyNames.clean(v).let { c -> if (v.endsWith(" ") && CustomKeyNames.count(c) < CustomKeyNames.MAX) "$c " else c } },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { confirm() }),
                            textStyle = TextStyle(color = GaColors.Ink, fontSize = 17.sp),
                            cursorBrush = SolidColor(GaColors.Accent),
                            modifier = Modifier.weight(1f).focusRequester(focus).testTag("renameField"),
                        )
                        Text(
                            "${CustomKeyNames.count(text.trim())}/${CustomKeyNames.MAX}", color = GaColors.Muted, fontSize = 12.sp,
                            modifier = Modifier.padding(start = 8.dp).testTag("renameCount"),
                        )
                    }
                }
                val buttons = @Composable { scope: RowScope ->
                    with(scope) {
                        BarButton(stringResource(R.string.ep_rename_default), "renameDefault", onClick = onDefault)
                        BarButton(stringResource(R.string.ed_cancel), "renameCancel", onClick = onCancel)
                        BarButton(stringResource(R.string.ep_ok), "renameOk", primary = true, onClick = confirm)
                    }
                }
                if (wide) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        note(); field(Modifier.weight(1f)); buttons(this)
                    }
                } else {
                    Column {
                        note()
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                            field(Modifier.weight(1f))
                        }
                        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)) { buttons(this) }
                    }
                }
            }
        }
    }
}

@Composable
private fun BarButton(text: String, tag: String, primary: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(8.dp))
            .background(if (primary) GaColors.Accent else GaColors.Surface2)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp).testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = if (primary) Color(0xFF1A1206) else GaColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1) }
}
