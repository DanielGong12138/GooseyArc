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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.data.ScreenshotsHub
import xyz.goosegba.arc.core.database.ScreenshotEntity
import xyz.goosegba.arc.core.designsystem.DialogButton
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.gameNameOr
import xyz.goosegba.arc.core.designsystem.GaDialog
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.designsystem.GaFullScreenLayer
import xyz.goosegba.arc.core.designsystem.GaHintBar
import xyz.goosegba.arc.core.designsystem.PillButton
import xyz.goosegba.arc.core.designsystem.Wordmark
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Game
import xyz.goosegba.arc.core.model.Platform
import java.text.DateFormat
import java.util.Date

private enum class ShotSort { NEWEST, OLDEST, GAME }

@Composable
private fun Thumb(s: ScreenshotEntity, edge: Int, modifier: Modifier = Modifier) {
    val bmp by produceState<Bitmap?>(null, s.path, s.missing) { value = if (s.missing) null else ScreenshotsHub.bitmap(s, edge) }
    Box(modifier.clip(RoundedCornerShape(8.dp)).background(GaColors.Well), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), s.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit, filterQuality = FilterQuality.None)
        else Text(stringResource(if (s.missing) R.string.shot_missing else R.string.shot_loading), color = GaColors.Faint, fontSize = 12.sp)
    }
}

/** Screenshot album (X-LIB-06): one game ([game]) or all games. */
@Composable
fun ScreenshotsScreen(game: Game?, games: List<Game>, onSetCover: (Game, android.net.Uri) -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val all by ScreenshotsHub.all.collectAsState(initial = emptyList())
    var platform by remember { mutableStateOf<Platform?>(null) }
    var sort by remember { mutableStateOf(ShotSort.NEWEST) }
    var open by remember { mutableStateOf<ScreenshotEntity?>(null) }
    var hint by remember { mutableStateOf<String?>(null) }
    val names = games.associateBy { it.id }
    val refreshed = stringResource(R.string.shot_refreshed)
    // Opening the page refreshes quietly: the result is shown only when something changed; the button always answers.
    suspend fun refresh(quiet: Boolean = false) {
        val ids = games.map { it.id to it.platform }
        val (a, m) = ScreenshotsHub.refresh { folder -> ScreenshotsHub.gameOfFolder(folder, ids) }
        if (!quiet || a > 0 || m > 0) hint = refreshed.format(a, m)
    }
    LaunchedEffect(Unit) { refresh(quiet = true) }
    val shown = all.filter { (game == null || it.gameId == game.id) && (platform == null || runCatching { Platform.valueOf(it.platform).filterGroup }.getOrNull() == platform) }
        .let { l -> when (sort) { ShotSort.NEWEST -> l.sortedByDescending { it.takenAt }; ShotSort.OLDEST -> l.sortedBy { it.takenAt }; ShotSort.GAME -> l.sortedWith(compareBy({ names[it.gameId]?.title ?: it.gameId }, { -it.takenAt })) } }
    val present = listOf(Platform.GB, Platform.GBC, Platform.GBA, Platform.NDS).filter { p -> all.any { runCatching { Platform.valueOf(it.platform).filterGroup }.getOrNull() == p } }
    Box(Modifier.fillMaxSize().background(GaColors.Bg).windowInsetsPadding(WindowInsets.safeDrawing).testTag("shotsScreen"), contentAlignment = Alignment.TopCenter) {
        LazyVerticalGrid(GridCells.Adaptive(170.dp), Modifier.widthIn(max = 1100.dp).fillMaxWidth().padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(18.dp)).background(GaColors.Surface).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.lib_back), color = GaColors.Ink, modifier = Modifier.clickable(onClick = onBack).padding(horizontal = 10.dp, vertical = 14.dp))
                        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                            Wordmark(64.dp, tint = GaColors.Faint)
                            Text(game?.title ?: stringResource(R.string.shot_title), style = MaterialTheme.typography.headlineSmall, color = GaColors.Ink, maxLines = 1)
                        }
                        PillButton(stringResource(R.string.shot_refresh), onClick = { scope.launch { refresh() } }, modifier = Modifier.testTag("shotRefresh"))
                    }
                    Spacer(Modifier.size(10.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LibraryChip(stringResource(R.string.lib_filter_all), platform == null, { platform = null })
                        for (p in present) LibraryChip(p.shortName, platform == p, { platform = if (platform == p) null else p }, GaColors.platformAccent(p))
                        LibraryChip(stringResource(R.string.shot_sort_newest), sort == ShotSort.NEWEST, { sort = ShotSort.NEWEST })
                        LibraryChip(stringResource(R.string.shot_sort_oldest), sort == ShotSort.OLDEST, { sort = ShotSort.OLDEST })
                        if (game == null) LibraryChip(stringResource(R.string.shot_sort_game), sort == ShotSort.GAME, { sort = ShotSort.GAME })
                    }
                    if (shown.isEmpty()) Text(stringResource(R.string.shot_empty), color = GaColors.Muted, fontSize = 14.sp, modifier = Modifier.padding(10.dp).testTag("shotEmpty"))
                }
            }
            items(shown, key = { it.path }) { s ->
                Column(Modifier.clickable { open = s }.testTag("shot:" + s.name)) {
                    Thumb(s, 360, Modifier.fillMaxWidth().aspectRatio(1.5f))
                    Text(s.name, color = GaColors.Ink, fontSize = 12.sp, maxLines = 1)
                    Text((if (game == null) gameNameOr(names[s.gameId]?.title, s.gameId) + " · " else "") + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.takenAt)), color = GaColors.Faint, fontSize = 11.sp, maxLines = 1)
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.size(24.dp)) }
        }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { GaHintBar(hint, onGone = { hint = null }) }
    }
    open?.let { s -> ShotViewer(s, names[s.gameId], onSetCover = { g, u -> onSetCover(g, u); hint = ctx.getString(R.string.shot_cover_done) }, onHint = { hint = it }, onClose = { open = null }) }
}

@Composable
private fun ShotViewer(s: ScreenshotEntity, g: Game?, onSetCover: (Game, android.net.Uri) -> Unit, onHint: (String) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val exportDone = stringResource(R.string.shot_exported)
    val failed = stringResource(R.string.shot_failed)
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { dest ->
        val src = ScreenshotsHub.uriOf(s)
        if (dest != null && src != null) scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openInputStream(src)!!.use { i -> ctx.contentResolver.openOutputStream(dest, "wt")!!.use { o -> i.copyTo(o) } } }.isSuccess }
            onHint(if (ok) exportDone else failed)
        }
    }
    GaFullScreenLayer(onBack = onClose) {
        Column(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(WindowInsets.safeDrawing).testTag("shotViewer")) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { Thumb(s, 1600, Modifier.fillMaxSize()) }
            Text(s.name + (g?.let { " · " + it.title } ?: ""), color = GaColors.Ink, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 12.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(stringResource(R.string.shot_rename), onClick = { renaming = true }, enabled = !s.missing, modifier = Modifier.testTag("shotRename"))
                PillButton(stringResource(R.string.shot_delete), onClick = { deleting = true }, modifier = Modifier.testTag("shotDelete"))
                PillButton(stringResource(R.string.shot_export), onClick = { exporter.launch(s.name) }, enabled = !s.missing, modifier = Modifier.testTag("shotExport"))
                PillButton(stringResource(R.string.shot_share), enabled = !s.missing, onClick = {
                    ScreenshotsHub.uriOf(s)?.let { u ->
                        val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        runCatching { ctx.startActivity(Intent.createChooser(send, ctx.getString(R.string.shot_share)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }.onFailure { onHint(failed) }
                    }
                }, modifier = Modifier.testTag("shotShare"))
                if (g != null) PillButton(stringResource(R.string.shot_set_cover), enabled = !s.missing, onClick = { ScreenshotsHub.uriOf(s)?.let { onSetCover(g, it) } }, modifier = Modifier.testTag("shotCover"))
                PillButton(stringResource(R.string.shot_close), primary = true, onClick = onClose, modifier = Modifier.testTag("shotClose"))
            }
        }
    }
    if (renaming) {
        var text by remember { mutableStateOf(s.name.removeSuffix(".png")) }
        GaDialogFrame(stringResource(R.string.shot_rename), listOf(
            DialogButton(stringResource(R.string.cancel), tag = "shotRenameCancel") { renaming = false },
            DialogButton(stringResource(R.string.note_save), tag = "shotRenameOk") {
                scope.launch { if (!ScreenshotsHub.rename(s, text)) onHint(failed); renaming = false; onClose() }
            },
        ), onDismiss = { renaming = false }, tag = "shotRenameDialog") {
            Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp)).background(GaColors.Bg).border(1.dp, GaColors.Line, RoundedCornerShape(10.dp)).padding(10.dp)) {
                BasicTextField(text, { text = it.take(80) }, singleLine = true, textStyle = TextStyle(color = GaColors.Ink, fontSize = 15.sp), cursorBrush = SolidColor(GaColors.Accent), modifier = Modifier.fillMaxWidth().testTag("shotRenameField"))
            }
        }
    }
    if (deleting) GaDialog(
        title = stringResource(R.string.shot_delete_title), text = stringResource(R.string.shot_delete_text, s.name),
        confirm = stringResource(R.string.shot_delete), onConfirm = { scope.launch { if (!ScreenshotsHub.delete(s)) onHint(failed); deleting = false; onClose() } },
        dismiss = stringResource(R.string.cancel), onDismiss = { deleting = false }, danger = true,
    )
}
