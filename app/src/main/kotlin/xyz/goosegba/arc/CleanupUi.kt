// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.designsystem.DialogButton
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.designsystem.PillButton
import xyz.goosegba.arc.core.designsystem.SettingRow
import xyz.goosegba.arc.core.designsystem.TrayCard
import xyz.goosegba.arc.core.i18n.R

@Composable
private fun cleanTitle(k: CleanKind): String = stringResource(
    when (k) {
        CleanKind.CACHE -> R.string.cl_cache
        CleanKind.SCREENSHOTS -> R.string.cl_screenshots
        CleanKind.RECORDINGS -> R.string.cl_recordings
        CleanKind.NOTES -> R.string.cl_notes
        CleanKind.OLD_SAVES -> R.string.cl_old_saves
        CleanKind.FULL_BACKUPS -> R.string.cl_full_backups
        CleanKind.ROM_COPIES -> R.string.cl_roms
        CleanKind.SETTINGS -> R.string.cl_settings
        CleanKind.ALL -> R.string.cl_all
    },
)

@Composable
private fun cleanDesc(k: CleanKind): String = when (k) {
    CleanKind.CACHE -> stringResource(R.string.cl_cache_desc)
    CleanKind.SCREENSHOTS -> stringResource(R.string.cl_screenshots_desc)
    CleanKind.RECORDINGS -> "" // not listed on this page (D-132-C 1.4)
    CleanKind.NOTES -> stringResource(R.string.cl_notes_desc)
    CleanKind.OLD_SAVES -> stringResource(R.string.cl_old_saves_desc, DataCleaner.OLD_SAVE_DAYS)
    CleanKind.FULL_BACKUPS -> stringResource(R.string.cl_full_backups_desc)
    CleanKind.ROM_COPIES -> stringResource(R.string.cl_roms_desc)
    CleanKind.SETTINGS -> stringResource(R.string.cl_settings_desc)
    CleanKind.ALL -> stringResource(R.string.cl_all_desc)
}

@Composable
private fun scopeText(r: CleanReport): String {
    val ctx = LocalContext.current
    val parts = ArrayList<String>()
    if (r.kind != CleanKind.SETTINGS) parts += stringResource(R.string.cl_items, r.items)
    if (r.bytes > 0) parts += Formatter.formatShortFileSize(ctx, r.bytes)
    if (r.keptLocked > 0) parts += stringResource(R.string.cl_kept_locked, r.keptLocked)
    return parts.joinToString(" · ")
}

/** "安全删除" (E2-G): each kind on its own with its scope shown first; "删除全部数据" asks twice. */
@Composable
fun CleanupScreen(onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var ask by remember { mutableStateOf<CleanReport?>(null) }
    var askAllStep2 by remember { mutableStateOf<CleanReport?>(null) }
    var understood by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<CleanReport?>(null) }
    var refresh by remember { mutableStateOf(0) }
    val previews = remember { mutableStateOf<Map<CleanKind, CleanReport>>(emptyMap()) }
    LaunchedEffect(refresh) { previews.value = CleanKind.entries.associateWith { DataCleaner.preview(it) } }

    fun start(k: CleanKind) {
        running = true; ask = null; askAllStep2 = null; understood = false
        scope.launch { result = DataCleaner.run(k); running = false; refresh++ }
    }

    VaultPage(stringResource(R.string.cl_title), "cleanupScreen", onBack, overlay = {
        val cancel = stringResource(R.string.cancel)
        ask?.let { r ->
            if (r.kind == CleanKind.ALL) {
                GaDialogFrame(stringResource(R.string.cl_all_step1_title), listOf(
                    DialogButton(cancel, tag = "cleanCancel") { ask = null },
                    DialogButton(stringResource(R.string.cl_continue), danger = true, tag = "cleanContinue") { askAllStep2 = r; ask = null },
                ), onDismiss = { ask = null }, tag = "cleanAllStep1") {
                    Text(stringResource(R.string.cl_all_scope), color = GaColors.Ink, fontSize = 13.sp, lineHeight = 19.sp)
                    Text(scopeText(r), color = GaColors.Accent, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                    Text(stringResource(R.string.cl_all_kept), color = GaColors.Muted, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 8.dp))
                }
            } else {
                GaDialogFrame(cleanTitle(r.kind), listOf(
                    DialogButton(cancel, tag = "cleanCancel") { ask = null },
                    DialogButton(stringResource(R.string.cl_delete), danger = true, tag = "cleanConfirm") { start(r.kind) },
                ), onDismiss = { ask = null }, tag = "cleanAsk") {
                    Text(cleanDesc(r.kind), color = GaColors.Ink, fontSize = 13.sp, lineHeight = 19.sp)
                    Text(scopeText(r), color = GaColors.Accent, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                    Text(stringResource(R.string.cl_no_undo), color = GaColors.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
        askAllStep2?.let { r ->
            GaDialogFrame(stringResource(R.string.cl_all_step2_title), listOf(
                DialogButton(cancel, tag = "cleanCancel") { askAllStep2 = null; understood = false },
                DialogButton(stringResource(R.string.cl_all_confirm), danger = true, tag = "cleanAllConfirm") { if (understood) start(CleanKind.ALL) },
            ), onDismiss = { askAllStep2 = null; understood = false }, tag = "cleanAllStep2") {
                Text(stringResource(R.string.cl_all_risk), color = GaColors.Danger, fontSize = 13.sp, lineHeight = 19.sp)
                val tick = stringResource(R.string.cl_understood)
                Row(Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(8.dp)).clickable { understood = !understood }
                    .semantics { role = Role.Checkbox; contentDescription = tick }.testTag("cleanUnderstood").padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(20.dp).clip(RoundedCornerShape(4.dp)).border(2.dp, if (understood) GaColors.Danger else GaColors.Muted, RoundedCornerShape(4.dp))
                        .background(if (understood) GaColors.Danger else GaColors.Bg))
                    Text(tick, color = GaColors.Ink, fontSize = 13.sp, modifier = Modifier.padding(start = 10.dp))
                }
                if (!understood) Text(stringResource(R.string.cl_tick_first), color = GaColors.Faint, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
        if (running) GaDialogFrame(stringResource(R.string.cl_title), emptyList(), onDismiss = {}, tag = "cleanRunning") { Text(stringResource(R.string.cl_running), color = GaColors.Ink) }
        // the result comes as a dialog: the page may be scrolled anywhere when a deletion ends
        result?.let { r ->
            GaDialogFrame(stringResource(R.string.cl_result), listOf(DialogButton(stringResource(R.string.set_done), tag = "cleanResultOk") { result = null }),
                onDismiss = { result = null }, tag = "cleanResult") {
                Text(if (r.busy) stringResource(R.string.cl_busy) else cleanTitle(r.kind) + "：" + scopeText(r), color = GaColors.Ink, fontSize = 13.sp)
                if (r.failed > 0) Text(stringResource(R.string.cl_failed, r.failed), color = GaColors.Danger, fontSize = 12.sp)
                if (r.unsyncedDeletions > 0) Text(stringResource(R.string.cl_unsynced, r.unsyncedDeletions), color = GaColors.Danger, fontSize = 12.sp, lineHeight = 17.sp,
                    modifier = Modifier.padding(top = 4.dp).testTag("cleanUnsynced"))
            }
        }
    }) {
        item {
            TrayCard {
                Text(stringResource(R.string.cl_intro), color = GaColors.Muted, fontSize = 13.sp, lineHeight = 19.sp)
            }
        }
        item {
            TrayCard {
                // D-132-C 1.4: recordings are not cleaned here (DataCleaner reports 0 for them; they are deleted in the
                // recording manager), so the row that said "录像功能尚未提供" is not shown at all.
                for (k in CleanKind.entries.filter { it != CleanKind.ALL && it != CleanKind.RECORDINGS }) {
                    val p = previews.value[k]
                    val sub = cleanDesc(k) + (p?.let { "\n" + scopeText(it) } ?: "")
                    Box(Modifier.testTag("clean:" + k.name)) {
                        SettingRow(cleanTitle(k), sub, onClick = { scope.launch { ask = DataCleaner.preview(k) } })
                    }
                }
            }
        }
        item {
            TrayCard(title = stringResource(R.string.cl_danger_zone)) {
                Text(stringResource(R.string.cl_all_desc), color = GaColors.Muted, fontSize = 12.sp, lineHeight = 17.sp)
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(stringResource(R.string.cl_all), { scope.launch { ask = DataCleaner.preview(CleanKind.ALL) } }, modifier = Modifier.testTag("clean:ALL"))
                }
            }
        }
        item { Column(Modifier.padding(bottom = 24.dp)) {} }
    }
}
