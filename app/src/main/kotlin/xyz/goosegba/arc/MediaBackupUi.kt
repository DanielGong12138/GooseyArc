// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.backup.MediaFormat
import xyz.goosegba.arc.core.backup.MediaKind
import xyz.goosegba.arc.core.data.backup.BackupHub
import xyz.goosegba.arc.core.data.backup.MediaBackupHub
import xyz.goosegba.arc.core.designsystem.DialogButton
import xyz.goosegba.arc.core.designsystem.FilterTag
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialog
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.designsystem.GaHintBar
import xyz.goosegba.arc.core.designsystem.PillButton
import xyz.goosegba.arc.core.designsystem.TrayCard
import xyz.goosegba.arc.core.i18n.R

/**
 * P6 §7.3 "媒体备份": screenshots, recordings or both into a `.gamedia` (separate from the full backup). Shows what is
 * there, the size and the free space before anything is written; restores a `.gamedia` after checking all of it and
 * showing what would be added, what is the same, what conflicts.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MediaBackupScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val progress by MediaBackupHub.progress.collectAsState()
    var kinds by remember { mutableStateOf(MediaKind.entries.toSet()) }
    var summary by remember { mutableStateOf<MediaBackupHub.Summary?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var outcome by remember { mutableStateOf<MediaBackupHub.Outcome?>(null) }
    var checking by remember { mutableStateOf(false) }
    var checked by remember { mutableStateOf<Pair<Uri, MediaBackupHub.Checked>?>(null) }
    var restored by remember { mutableStateOf<MediaBackupHub.Restored?>(null) }
    var hint by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(refresh) { summary = MediaBackupHub.summary() }
    fun size(b: Long) = Formatter.formatShortFileSize(ctx, b)
    fun run(target: Uri?) { scope.launch { outcome = MediaBackupHub.create(kinds, target); refresh++ } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { u -> if (u != null) run(u) }
    val opener = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) scope.launch { checking = true; checked = u to MediaBackupHub.check(u); checking = false }
    }
    val running = progress != null || checking
    VaultPage(stringResource(R.string.mb_title), "mediaBackupScreen", onBack, overlay = {
        progress?.let { p ->
            GaDialogFrame(stringResource(R.string.mb_title), emptyList(), onDismiss = {}, tag = "mediaRunning") {
                Text(stringResource(when (p.stage) { "verifying" -> R.string.mb_verifying; "restoring" -> R.string.mb_restoring; else -> R.string.mb_writing }, size(p.done), size(p.total)), color = GaColors.Ink, fontSize = 15.sp)
            }
        }
        if (checking && progress == null) GaDialogFrame(stringResource(R.string.mb_restore), emptyList(), onDismiss = {}, tag = "mediaChecking") { Text(stringResource(R.string.mb_checking), color = GaColors.Ink) }
        when (val o = outcome) {
            is MediaBackupHub.Outcome.Done -> GaDialogFrame(stringResource(R.string.bk_done_title), listOf(DialogButton(stringResource(R.string.set_done), tag = "dialogConfirm") { outcome = null }), onDismiss = { outcome = null }, tag = "mediaDone") {
                Text(stringResource(R.string.mb_done_text, o.shown, o.manifest.count(MediaKind.SCREENSHOTS), o.manifest.count(MediaKind.RECORDINGS), size(o.size)),
                    color = GaColors.Ink, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.testTag("mediaDoneText"))
            }
            is MediaBackupHub.Outcome.Failed -> GaDialog(stringResource(R.string.bk_failed_title), stringResource(when (o.reason) {
                MediaBackupHub.Reason.NOTHING -> R.string.mb_fail_nothing; MediaBackupHub.Reason.BUSY -> R.string.mb_fail_busy
                MediaBackupHub.Reason.NO_FOLDER -> R.string.mb_fail_folder; MediaBackupHub.Reason.NO_SPACE -> R.string.mb_fail_space
                MediaBackupHub.Reason.VERIFY -> R.string.mb_fail_verify; MediaBackupHub.Reason.IO -> R.string.mb_fail_io
            }) + if (o.detail.isNotEmpty()) "\n(${o.detail})" else "", stringResource(R.string.set_done), { outcome = null }, null, { outcome = null })
            null -> Unit
        }
        checked?.let { (u, c) ->
            when (c) {
                is MediaBackupHub.Checked.Bad -> GaDialog(stringResource(R.string.mb_restore), stringResource(R.string.mb_bad, c.problem, c.detail), stringResource(R.string.set_done), { checked = null }, null, { checked = null })
                is MediaBackupHub.Checked.Ok -> {
                    val p = c.plan
                    val free = c.freeBytes
                    val noRoom = free != null && free < p.addBytes + 64L * 1024 * 1024
                    GaDialog(
                        stringResource(R.string.mb_restore),
                        stringResource(R.string.mb_plan, p.manifest.count(MediaKind.SCREENSHOTS), p.manifest.count(MediaKind.RECORDINGS),
                            p.count(MediaBackupHub.Action.ADD), size(p.addBytes), p.count(MediaBackupHub.Action.SAME), p.count(MediaBackupHub.Action.CONFLICT),
                            p.count(MediaBackupHub.Action.REJECTED), c.freeBytes?.let { size(it) } ?: "—") + if (noRoom) "\n" + stringResource(R.string.mb_no_room) else "",
                        stringResource(R.string.mb_restore_go),
                        { checked = null; if (!noRoom && p.count(MediaBackupHub.Action.ADD) > 0) scope.launch { restored = MediaBackupHub.restore(u, p); refresh++ } },
                        stringResource(R.string.cancel), { checked = null },
                    )
                }
            }
        }
        restored?.let { r ->
            GaDialog(stringResource(R.string.mb_restore),
                r.failed?.let { f -> stringResource(R.string.mb_restore_failed, f, r.rolledBack) }
                    ?: stringResource(R.string.mb_restore_done, r.added.size, r.same, r.conflicts.size, r.rejected.size),
                stringResource(R.string.set_done), { restored = null }, null, { restored = null })
        }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { GaHintBar(hint, onGone = { hint = null }) }
    }) {
        item {
            TrayCard(title = stringResource(R.string.mb_what)) {
                val s = summary
                Text(
                    if (s == null) stringResource(R.string.mb_counting)
                    else stringResource(R.string.mb_summary, s.screenshots, size(s.screenshotBytes), s.recordings, size(s.recordingBytes), s.freeBytes?.let { size(it) } ?: "—"),
                    color = GaColors.Ink, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.testTag("mediaSummary"),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    Box(Modifier.testTag("mediaKind_both")) { FilterTag(stringResource(R.string.mb_both), kinds == MediaKind.entries.toSet(), { kinds = MediaKind.entries.toSet() }) }
                    Box(Modifier.testTag("mediaKind_shots")) { FilterTag(stringResource(R.string.mb_shots), kinds == setOf(MediaKind.SCREENSHOTS), { kinds = setOf(MediaKind.SCREENSHOTS) }) }
                    Box(Modifier.testTag("mediaKind_recs")) { FilterTag(stringResource(R.string.mb_recs), kinds == setOf(MediaKind.RECORDINGS), { kinds = setOf(MediaKind.RECORDINGS) }) }
                }
                if (s != null) {
                    val fits = s.fits(kinds)
                    Text(
                        stringResource(R.string.mb_this_backup, s.count(kinds), size(s.bytes(kinds))) + when (fits) { false -> "\n" + stringResource(R.string.mb_no_room); else -> "" },
                        color = if (fits == false) GaColors.Danger else GaColors.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp).testTag("mediaThis"),
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
                    val can = !running && s != null && s.count(kinds) > 0 && s.fits(kinds) != false
                    PillButton(stringResource(R.string.mb_start, MediaBackupHub.folder), onClick = { run(null) }, primary = true, enabled = can && s?.publicFolder == true, modifier = Modifier.testTag("mediaStart"))
                    PillButton(stringResource(R.string.bk_where_pick), enabled = can, onClick = { picker.launch(MediaFormat.fileName(BackupHub.stamp(System.currentTimeMillis()))) }, modifier = Modifier.testTag("mediaPick"))
                }
            }
        }
        item {
            TrayCard(title = stringResource(R.string.mb_restore)) {
                Text(stringResource(R.string.mb_restore_desc), color = GaColors.Muted, fontSize = 13.sp, lineHeight = 19.sp)
                PillButton(stringResource(R.string.mb_restore_pick), enabled = !running, onClick = { opener.launch(arrayOf("*/*")) }, modifier = Modifier.padding(top = 8.dp).testTag("mediaRestorePick"))
            }
        }
    }
}
