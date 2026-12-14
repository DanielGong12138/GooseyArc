// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.library

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.data.RecordingsHub
import xyz.goosegba.arc.core.designsystem.DialogButton
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.gameNameOr
import xyz.goosegba.arc.core.designsystem.GaDialog
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.designsystem.GaHintBar
import xyz.goosegba.arc.core.designsystem.PillButton
import xyz.goosegba.arc.core.designsystem.Wordmark
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Game
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.storage.RecordingEntry
import java.io.File
import java.text.DateFormat
import java.util.Date

@Composable
private fun RecThumb(e: RecordingEntry, modifier: Modifier = Modifier) {
    val bmp by produceState<Bitmap?>(null, e.path, e.missing) { value = if (e.missing) null else RecordingsHub.thumbnail(e, 320) }
    Box(modifier.clip(RoundedCornerShape(8.dp)).background(GaColors.Well), contentAlignment = Alignment.Center) {
        bmp?.let { Image(it.asImageBitmap(), e.name, Modifier.fillMaxSize().testTag("recThumb"), contentScale = ContentScale.Fit) }
            ?: Text(if (e.missing) stringResource(R.string.rec_missing) else "▶", color = GaColors.Faint, fontSize = 12.sp)
    }
}

private fun sizeText(b: Long): String = if (b >= 1 shl 20) "%.1f MB".format(b / 1048576.0) else "%d KB".format((b / 1024).coerceAtLeast(1))
private fun durText(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }

/**
 * E5-E recordings (X-PLAY-09): only GooseyArc's own recordings, newest first; play (system player), rename, share,
 * export a copy, delete after confirmation, and copy out the ones kept inside the app when the folder was not writable.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun RecordingsScreen(games: List<Game>, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val all by RecordingsHub.all.collectAsState()
    var hint by remember { mutableStateOf<String?>(null) }
    var platform by remember { mutableStateOf<Platform?>(null) }
    var renaming by remember { mutableStateOf<RecordingEntry?>(null) }
    var deleting by remember { mutableStateOf<RecordingEntry?>(null) }
    var exporting by remember { mutableStateOf<RecordingEntry?>(null) }
    val names = games.associateBy { it.id }
    LaunchedEffect(Unit) { if (RecordingsHub.initialized) RecordingsHub.refresh() }
    val failedRename = stringResource(R.string.rec_rename_fail)
    val failedDelete = stringResource(R.string.rec_delete_fail)
    val cannotOpen = stringResource(R.string.rec_cannot_open)
    val exportDone = stringResource(R.string.shot_exported)
    val failedExport = stringResource(R.string.shot_failed)
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { dest ->
        val e = exporting
        exporting = null
        if (dest != null && e != null) scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val input = if (e.source == "private") File(e.path).inputStream() else ctx.contentResolver.openInputStream(RecordingsHub.uriOf(e)!!)!!
                    input.use { i -> ctx.contentResolver.openOutputStream(dest, "wt")!!.use { o -> i.copyTo(o, 256 * 1024) } }
                }.isSuccess
            }
            hint = if (ok) exportDone else failedExport
        }
    }
    val present = listOf(Platform.GB, Platform.GBC, Platform.GBA, Platform.NDS).filter { p -> all.any { runCatching { Platform.valueOf(it.platform).filterGroup }.getOrNull() == p } }
    val shown = all.filter { platform == null || runCatching { Platform.valueOf(it.platform).filterGroup }.getOrNull() == platform }
    Box(Modifier.fillMaxSize().background(GaColors.Bg).windowInsetsPadding(WindowInsets.safeDrawing).testTag("recScreen"), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 1000.dp).fillMaxWidth().padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Column {
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(18.dp)).background(GaColors.Surface).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.lib_back), color = GaColors.Ink, modifier = Modifier.clickable(onClick = onBack).padding(horizontal = 10.dp, vertical = 14.dp))
                        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                            Wordmark(64.dp, tint = GaColors.Faint)
                            Text(stringResource(R.string.rec_title), style = MaterialTheme.typography.headlineSmall, color = GaColors.Ink, maxLines = 1)
                        }
                        if (all.any { it.source == "private" }) PillButton(stringResource(R.string.rec_export), onClick = {
                            scope.launch {
                                val n = RecordingsHub.retryPending({ id -> names[id]?.platform }, { id -> names[id]?.title })
                                hint = if (n > 0) ctx.getString(R.string.rec_exported, n) else ctx.getString(R.string.rec_export_none)
                            }
                        }, modifier = Modifier.testTag("recExportPending"))
                        PillButton(stringResource(R.string.rec_refresh), onClick = { scope.launch { RecordingsHub.refresh() } }, modifier = Modifier.testTag("recRefresh"))
                    }
                    Row(Modifier.padding(top = 10.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LibraryChip(stringResource(R.string.lib_filter_all), platform == null, { platform = null })
                        for (p in present) LibraryChip(p.shortName, platform == p, { platform = if (platform == p) null else p }, GaColors.platformAccent(p))
                    }
                    if (shown.isEmpty()) Text(stringResource(R.string.rec_empty), color = GaColors.Muted, fontSize = 14.sp, modifier = Modifier.padding(10.dp).testTag("recEmpty"))
                }
            }
            items(shown, key = { it.path }) { e ->
                // D-133 UI-D07: the actions get the whole card width under the picture and wrap onto a second line when
                // they do not fit (portrait), so share / export / delete are never cut off at the card edge.
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(GaColors.Surface).padding(10.dp).testTag("recItem")) {
                  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    RecThumb(e, Modifier.size(120.dp, 80.dp))
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(e.name, color = GaColors.Ink, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("recName"))
                        // D-133 UI-D06: the game's library name, never its content id
                        Text(gameNameOr(names[e.gameId]?.title, e.gameId) + " · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(e.takenAt)), color = GaColors.Muted, fontSize = 12.sp, modifier = Modifier.testTag("recGame"))
                        Text(stringResource(R.string.rec_info, durText(e.durationMs), sizeText(e.sizeBytes), e.width, e.height, if (e.hasAudio) stringResource(R.string.rec_info_audio) else ""), color = GaColors.Muted, fontSize = 12.sp, modifier = Modifier.testTag("recInfo"))
                        if (e.source == "private") Text(stringResource(R.string.rec_pending), color = GaColors.Accent, fontSize = 12.sp, modifier = Modifier.testTag("recPendingMark"))
                        if (e.missing) Text(stringResource(R.string.rec_missing), color = GaColors.Faint, fontSize = 12.sp)
                    }
                  }
                        FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val uri = RecordingsHub.uriOf(e)
                            PillButton(stringResource(R.string.rec_play), enabled = uri != null && !e.missing, primary = true, onClick = {
                                val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                runCatching { ctx.startActivity(view) }.onFailure { hint = cannotOpen }
                            }, modifier = Modifier.testTag("recPlay"))
                            PillButton(stringResource(R.string.rec_rename), enabled = !e.missing, onClick = { renaming = e }, modifier = Modifier.testTag("recRename"))
                            PillButton(stringResource(R.string.rec_share), enabled = uri != null && !e.missing, onClick = {
                                val send = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                runCatching { ctx.startActivity(Intent.createChooser(send, ctx.getString(R.string.rec_share)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }.onFailure { hint = cannotOpen }
                            }, modifier = Modifier.testTag("recShare"))
                            PillButton(stringResource(R.string.shot_export), enabled = !e.missing, onClick = { exporting = e; exporter.launch(e.name) }, modifier = Modifier.testTag("recExport"))
                            PillButton(stringResource(R.string.rec_delete), onClick = { deleting = e }, modifier = Modifier.testTag("recDelete"))
                        }
                }
            }
        }
        GaHintBar(hint, onGone = { hint = null })
    }
    renaming?.let { e ->
        var text by remember(e.path) { mutableStateOf(e.name.removeSuffix(".mp4")) }
        GaDialogFrame(stringResource(R.string.rec_rename), listOf(
            DialogButton(stringResource(R.string.cancel), tag = "recRenameCancel") { renaming = null },
            DialogButton(stringResource(R.string.note_save), tag = "recRenameOk") { scope.launch { if (!RecordingsHub.rename(e, text)) hint = failedRename; renaming = null } },
        ), onDismiss = { renaming = null }, tag = "recRenameDialog") {
            Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp)).background(GaColors.Bg).border(1.dp, GaColors.Line, RoundedCornerShape(10.dp)).padding(10.dp)) {
                BasicTextField(text, { text = it.take(80) }, singleLine = true, textStyle = TextStyle(color = GaColors.Ink, fontSize = 15.sp), cursorBrush = SolidColor(GaColors.Accent), modifier = Modifier.fillMaxWidth().testTag("recRenameField"))
            }
        }
    }
    deleting?.let { e ->
        GaDialog(
            title = stringResource(R.string.rec_delete), text = stringResource(R.string.rec_delete_q, e.name),
            confirm = stringResource(R.string.rec_delete), onConfirm = { scope.launch { if (!RecordingsHub.delete(e)) hint = failedDelete; deleting = null } },
            dismiss = stringResource(R.string.cancel), onDismiss = { deleting = null }, danger = true,
        )
    }
}
