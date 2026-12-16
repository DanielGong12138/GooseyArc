// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.designsystem.CheatIcon
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaFullScreenLayer
import xyz.goosegba.arc.core.gamedata.Cheat
import xyz.goosegba.arc.core.gamedata.CheatLines
import xyz.goosegba.arc.core.gamedata.CheatLines.Check
import xyz.goosegba.arc.core.gamedata.CheatLines.Kind
import xyz.goosegba.arc.core.i18n.R

private val corners = RoundedCornerShape(11.dp)

@Composable
private fun formatLabel(kind: Kind) = when (kind) {
    Kind.GBA_AUTO -> stringResource(R.string.ch_fmt_auto)
    Kind.GBA_CB -> "CB"
    Kind.GBA_RAW -> "RAW"
    Kind.GBA_V12 -> "V1/V2"
    Kind.GBA_V3 -> "V3"
    Kind.GBA_GS_V12_RAW, Kind.GB_GAMESHARK -> "GS"
    Kind.GBA_GS_V12 -> stringResource(R.string.ch_fmt_encrypted)
    Kind.GBA_AR_V3 -> stringResource(R.string.ch_fmt_v3_encrypted)
    Kind.GBA_AR_V3_RAW -> "V3 RAW"
    Kind.NDS_AR -> "AR"
    Kind.FC_GAME_GENIE -> "Game Genie"
    Kind.FC_RAW -> "RAW"
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun AddCheatDialog(
    onSave: suspend (Cheat) -> CheatSave, onDismiss: () -> Unit, initialName: String = "", initialCode: String = "",
    enabled: Boolean = true, kind: Kind? = null, title: String? = null, initialFormat: Kind? = null,
    checkProgram: suspend (Check.Ok) -> Boolean = { false },
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var name by remember { mutableStateOf(TextFieldValue(initialName, TextRange(initialName.length))) }
    var code by remember { mutableStateOf(TextFieldValue(initialCode, TextRange(initialCode.length))) }
    var error by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    val options = remember(kind) { CheatEditorInput.formats(kind) }
    var format by remember(kind, initialFormat) {
        mutableStateOf(CheatEditorInput.initial(kind, initialFormat))
    }
    val needName = stringResource(R.string.ch_need_name)
    val needCode = stringResource(R.string.ch_need_code)
    val badRaw = stringResource(R.string.ch_bad_raw)
    val badLine = stringResource(R.string.ch_bad_line)
    val ambiguous = stringResource(R.string.ch_ambiguous)
    val rejected = stringResource(R.string.ch_check_failed)
    val full = stringResource(R.string.ch_full, CHEAT_SLOTS)
    val saveFailed = stringResource(R.string.ch_save_failed)
    val emptyClipboard = stringResource(R.string.ch_clip_empty)
    val close = stringResource(R.string.pm_bind_close)

    fun submit(cheat: Cheat, check: Check.Ok? = null) {
        checking = true
        scope.launch {
            try {
                if (check != null && !checkProgram(check)) error = rejected
                else when (onSave(cheat)) {
                    CheatSave.SAVED -> onDismiss()
                    CheatSave.FULL -> error = full
                    CheatSave.FAILED -> error = saveFailed
                }
            } finally { checking = false }
        }
    }

    fun save() {
        if (checking) return
        val label = name.text.trim()
        if (label.isEmpty()) { error = needName; return }
        if (code.text.isBlank()) { error = needCode; return }
        // Only test sessions and sessions without a cheat engine retain free input.
        if (kind == null) {
            val lines = code.text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val raw = format == Kind.GBA_RAW
            if (raw && lines.any { !Regex("[0-9A-Fa-f]{1,8}:[0-9A-Fa-f]{1,8}").matches(it) }) {
                error = badRaw
                return
            }
            submit(Cheat(label, if (raw) "RAW" else "AUTO", lines.joinToString("\n"), enabled))
            return
        }
        when (val program = CheatLines.checkInput(format, code.text)) {
            Check.Empty -> error = needCode
            is Check.Ambiguous -> error = ambiguous.format(program.line)
            is Check.Bad -> error = badLine.format(program.line, program.text)
            is Check.Ok -> {
                val cheat = Cheat(label, program.kind.name, program.lines.joinToString("\n"), enabled)
                submit(cheat, program.takeIf { it.kind.needsCoreCheck })
            }
        }
    }

    GaFullScreenLayer(onBack = { if (!checking) onDismiss() }) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout).imePadding()
            .padding(horizontal = 13.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            val card = RoundedCornerShape(22.dp)
            Column(Modifier.widthIn(max = 500.dp).fillMaxWidth().clip(card).background(GaColors.Surface)
                .border(1.dp, GaColors.Line, card).testTag("addCheat").verticalScroll(rememberScrollState())
                .padding(start = 22.dp, end = 22.dp, top = 10.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    CheatIcon(Modifier.padding(end = 9.dp), add = title == null)
                    Text(title ?: stringResource(R.string.ch_add_title), Modifier.weight(1f),
                        color = GaColors.Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Box(Modifier.size(44.dp).clip(corners).clickable(enabled = !checking, role = Role.Button, onClick = onDismiss)
                        .semantics { contentDescription = close }.testTag("cheatClose"), contentAlignment = Alignment.Center) {
                        Text("✕", color = GaColors.Ink, fontSize = 21.sp)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.ch_format), color = GaColors.Ink, fontSize = 16.sp)
                    val selected = remember { BringIntoViewRequester() }
                    LaunchedEffect(format) {
                        withFrameNanos { }
                        selected.bringIntoView()
                    }
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (choice in options) {
                            val on = format == choice
                            Box(Modifier.heightIn(min = 44.dp).clip(corners)
                                .then(if (on) Modifier.bringIntoViewRequester(selected) else Modifier)
                                .background(if (on) GaColors.Accent else GaColors.Surface2)
                                .border(1.dp, GaColors.Line, corners)
                                .selectable(on, enabled = !checking, role = Role.RadioButton) { format = choice; error = null }
                                .testTag("cheatFormat_${choice.name}").padding(horizontal = 13.dp),
                                contentAlignment = Alignment.Center) {
                                Text(formatLabel(choice), color = if (on) GaColors.OnAccent else GaColors.Ink, fontSize = 16.sp)
                            }
                        }
                    }
                }
                CheatField(name, stringResource(R.string.ch_name_hint), !checking, { name = it; error = null })
                CheatField(code, stringResource(R.string.ch_code_hint), !checking, { code = it; error = null }) {
                    val text = try {
                        context.getSystemService(ClipboardManager::class.java)?.primaryClip?.let { clip ->
                            CheatEditorInput.paste(clip.itemCount) { clip.getItemAt(it).text }
                        }
                    } catch (_: SecurityException) { null }
                    if (text.isNullOrBlank()) error = emptyClipboard else {
                        val start = code.selection.min
                        val insert = CheatEditorInput.insertion(if (kind != null) format else null, code.text, start, text)
                        code = TextFieldValue(code.text.replaceRange(start, code.selection.max, insert), TextRange(start + insert.length))
                        error = null
                    }
                }
                error?.let { Text(it, color = GaColors.Danger, fontSize = 14.sp, modifier = Modifier.testTag("cheatError")) }
                Text(stringResource(when {
                    kind == null -> R.string.ch_code
                    format == Kind.GB_GAMESHARK -> R.string.ch_real_gb_help
                    format == Kind.NDS_AR -> R.string.ch_real_nds_help
                    format.fc -> R.string.ch_real_fc_help
                    format == Kind.GBA_AUTO -> R.string.ch_gba_auto_help
                    format == Kind.GBA_RAW -> R.string.ch_real_gba_help
                    format == Kind.GBA_CB -> R.string.ch_cb_help
                    else -> R.string.ch_gba_long_help
                }), color = GaColors.Muted, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.testTag("cheatFormatHelp"))
                Box(Modifier.align(Alignment.CenterHorizontally).fillMaxWidth(.76f).heightIn(min = 54.dp)
                    .clip(corners).background(GaColors.Accent).clickable(enabled = !checking, role = Role.Button, onClick = ::save)
                    .testTag("cheatSave"), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.ch_save), color = GaColors.OnAccent, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun CheatField(value: TextFieldValue, hint: String, enabled: Boolean, edit: (TextFieldValue) -> Unit,
                       paste: (() -> Unit)? = null) {
    val single = paste == null
    Row(Modifier.fillMaxWidth().clip(corners).background(GaColors.Well).border(1.dp, GaColors.Line, corners),
        verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(value, edit, enabled = enabled, singleLine = single, maxLines = if (single) 1 else 5,
            keyboardOptions = if (single) KeyboardOptions.Default else
                KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
            textStyle = TextStyle(color = GaColors.Ink, fontSize = if (single) 17.sp else 15.sp,
                fontFamily = if (single) FontFamily.Default else FontFamily.Monospace),
            cursorBrush = SolidColor(GaColors.Accent),
            modifier = Modifier.weight(1f).heightIn(min = 54.dp).semantics { contentDescription = hint }
                .testTag(if (single) "cheatName" else "cheatCode"),
            decorationBox = { inner ->
                Box(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
                    if (value.text.isEmpty()) Text(hint, color = GaColors.Muted, fontSize = 17.sp)
                    inner()
                }
            })
        if (paste != null) {
            Box(Modifier.heightIn(min = 54.dp).clip(corners).background(GaColors.Accent)
                .clickable(enabled = enabled, role = Role.Button, onClick = paste).testTag("cheatPaste")
                .padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.ch_paste), color = GaColors.OnAccent, fontSize = 17.sp)
            }
        }
    }
}
