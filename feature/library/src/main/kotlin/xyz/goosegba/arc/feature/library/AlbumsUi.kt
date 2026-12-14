// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.data.AlbumsHub
import xyz.goosegba.arc.core.database.AlbumEntity
import xyz.goosegba.arc.core.database.AlbumGameEntity
import xyz.goosegba.arc.core.designsystem.DialogButton
import xyz.goosegba.arc.core.designsystem.GaBottomSheet
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialog
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.designsystem.GaDimens
import xyz.goosegba.arc.core.designsystem.SheetAction
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Game
import xyz.goosegba.arc.core.model.Platform

private enum class AlbumSort { CUSTOM, NAME, UPDATED }

@Composable
private fun PageHeader(back: String, title: String, trailing: String?, onBack: () -> Unit, onTrailing: () -> Unit, trailingTag: String) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(18.dp)).background(GaColors.Surface).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("‹ $back", color = GaColors.Muted, fontSize = 15.sp, modifier = Modifier.clickable(onClick = onBack).padding(8.dp).testTag("albumBack"))
        Text(title, color = GaColors.Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 8.dp))
        if (trailing != null) TopPill(trailing, true, onTrailing, tag = trailingTag)
    }
}

@Composable
private fun NameDialog(title: String, initial: String, onOk: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    GaDialogFrame(title, listOf(
        DialogButton(stringResource(R.string.cancel), tag = "albumNameCancel", onClick = onDismiss),
        DialogButton(stringResource(R.string.note_save), tag = "albumNameOk") { if (text.isNotBlank()) onOk(text) },
    ), onDismiss = onDismiss, tag = "albumNameDialog") {
        Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp)).background(GaColors.Bg).border(1.dp, GaColors.Line, RoundedCornerShape(10.dp)).padding(10.dp)) {
            if (text.isEmpty()) Text(stringResource(R.string.album_name_hint), color = GaColors.Faint, fontSize = 15.sp)
            BasicTextField(text, { text = it.take(AlbumsHub.NAME_MAX) }, singleLine = true, textStyle = TextStyle(color = GaColors.Ink, fontSize = 15.sp), cursorBrush = SolidColor(GaColors.Accent), modifier = Modifier.fillMaxWidth().testTag("albumNameField"))
        }
    }
}

/** An album card: a tray holding up to three stacked cartridges (cover game first), name and count underneath. */
@Composable
private fun AlbumCard(a: AlbumEntity, members: List<Game>, missing: Int, onOpen: () -> Unit, onMenu: () -> Unit, modifier: Modifier = Modifier) {
    val ordered = members.sortedByDescending { it.id == a.coverGameId }
    Column(modifier.clickable(onClick = onOpen).testTag("album:" + a.name)) {
        Tray(Modifier.fillMaxWidth(), contentPadding = 10.dp) {
            Box(Modifier.fillMaxWidth()) {
                val shown = ordered.take(3).reversed()
                shown.forEachIndexed { i, g ->
                    val depth = shown.size - 1 - i
                    Box(Modifier.fillMaxWidth(0.62f).offset(x = (depth * 22).dp, y = (depth * 6).dp)) { CartridgeSlot(g.platform, g.title, favorite = g.favorite, cover = rememberCover(g.coverPath), onClick = onOpen) }
                }
                if (shown.isEmpty()) Box(Modifier.fillMaxWidth(0.62f)) { CartridgeSlot(null, "", empty = true, onClick = onOpen) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(a.name, color = GaColors.Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(stringResource(R.string.album_count, members.size + missing), color = GaColors.Faint, fontSize = 12.sp)
            }
            Text("···", color = GaColors.Muted, fontSize = 18.sp, modifier = Modifier.clickable(onClick = onMenu).padding(8.dp).testTag("albumMenu:" + a.name))
        }
    }
}

/** "收藏册" page (owner choice A, preview E1B-A2 / A4). */
@Composable
fun AlbumsScreen(games: List<Game>, onOpen: (String) -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val albums by AlbumsHub.albums.collectAsState(initial = emptyList())
    val members by AlbumsHub.members.collectAsState(initial = emptyList())
    var query by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(AlbumSort.CUSTOM) }
    var creating by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<AlbumEntity?>(null) }
    var renaming by remember { mutableStateOf<AlbumEntity?>(null) }
    var deleting by remember { mutableStateOf<AlbumEntity?>(null) }
    val byId = games.associateBy { it.id }
    val shown = albums.filter { query.isBlank() || it.name.contains(query, true) }.let { l ->
        when (sort) { AlbumSort.CUSTOM -> l; AlbumSort.NAME -> l.sortedBy { it.name.lowercase() }; AlbumSort.UPDATED -> l.sortedByDescending { it.updatedAt } }
    }
    val landscape = LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
    Box(Modifier.fillMaxSize().background(GaColors.Bg).windowInsetsPadding(WindowInsets.safeDrawing).testTag("albumsScreen")) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
            PageHeader(stringResource(R.string.album_back_library), stringResource(R.string.album_title), stringResource(R.string.album_new), onBack, { creating = true }, "albumNew")
            Spacer(Modifier.size(10.dp)); LibrarySearchField(query, stringResource(R.string.album_search), { query = it }, {})
            Spacer(Modifier.size(10.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(GaDimens.ChipGap)) {
                LibraryChip(stringResource(R.string.album_sort_custom), sort == AlbumSort.CUSTOM, { sort = AlbumSort.CUSTOM })
                LibraryChip(stringResource(R.string.album_sort_name), sort == AlbumSort.NAME, { sort = AlbumSort.NAME })
                LibraryChip(stringResource(R.string.album_sort_updated), sort == AlbumSort.UPDATED, { sort = AlbumSort.UPDATED })
            }
            Spacer(Modifier.size(12.dp))
            if (albums.isEmpty()) Text(stringResource(R.string.album_empty), color = GaColors.Muted, fontSize = 14.sp, modifier = Modifier.padding(8.dp).testTag("albumEmpty"))
            val cols = if (landscape) 4 else 2
            shown.chunked(cols).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    for (i in 0 until cols) {
                        val a = row.getOrNull(i)
                        if (a == null) Spacer(Modifier.weight(1f)) else {
                            val ids = members.filter { it.albumId == a.id }
                            AlbumCard(a, ids.mapNotNull { byId[it.gameId] }, ids.count { it.gameId !in byId }, { onOpen(a.id) }, { menu = a }, Modifier.weight(1f))
                        }
                    }
                }
                Spacer(Modifier.size(14.dp))
            }
            Spacer(Modifier.size(24.dp))
        }
    }
    if (creating) NameDialog(stringResource(R.string.album_new_title), "", { n -> scope.launch { AlbumsHub.create(n); creating = false } }, { creating = false })
    renaming?.let { a -> NameDialog(stringResource(R.string.album_rename), a.name, { n -> scope.launch { AlbumsHub.rename(a.id, n); renaming = null } }, { renaming = null }) }
    menu?.let { a ->
        GaBottomSheet(a.name, null, listOf(
            SheetAction("✎", stringResource(R.string.album_rename), null, tag = "albumRename") { renaming = a },
            SheetAction("↑", stringResource(R.string.album_move_up), null, tag = "albumUp") { scope.launch { AlbumsHub.move(a.id, -1) } },
            SheetAction("↓", stringResource(R.string.album_move_down), null, tag = "albumDown") { scope.launch { AlbumsHub.move(a.id, 1) } },
            SheetAction("⊖", stringResource(R.string.album_delete), null, danger = true, tag = "albumDelete") { deleting = a },
        ), onDismiss = { menu = null }, tag = "albumSheet")
    }
    deleting?.let { a ->
        GaDialog(stringResource(R.string.album_delete_title), stringResource(R.string.album_delete_text, a.name), stringResource(R.string.album_delete),
            { scope.launch { AlbumsHub.delete(a.id); deleting = null } }, stringResource(R.string.cancel), { deleting = null }, danger = true)
    }
}

/** One album (preview E1B-A3): its cartridges in trays, platform filter, add games, random from this album. */
@Composable
fun AlbumDetailScreen(albumId: String, games: List<Game>, canRun: (Game) -> Boolean, onPlay: (Game) -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val albums by AlbumsHub.albums.collectAsState(initial = emptyList())
    val members by AlbumsHub.members.collectAsState(initial = emptyList())
    val a = albums.firstOrNull { it.id == albumId }
    var platform by remember { mutableStateOf<Platform?>(null) }
    var adding by remember { mutableStateOf(false) }
    var random by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<Game?>(null) }
    val byId = games.associateBy { it.id }
    val mine = members.filter { it.albumId == albumId }.sortedBy { it.position }
    val inLib = mine.mapNotNull { byId[it.gameId] }
    val missing = mine.count { it.gameId !in byId }
    val shown = inLib.filter { platform == null || it.platform.filterGroup == platform }
    Box(Modifier.fillMaxSize().background(GaColors.Bg).windowInsetsPadding(WindowInsets.safeDrawing).testTag("albumDetail")) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val cols = if (maxWidth > maxHeight) GaDimens.ColumnsLandscape else GaDimens.ColumnsPortrait
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
                PageHeader(stringResource(R.string.album_title), a?.name ?: "", stringResource(R.string.album_add_games), onBack, { adding = true }, "albumAddGames")
                Text(stringResource(R.string.album_count, inLib.size + missing) + if (missing > 0) " · " + stringResource(R.string.album_missing, missing) else "",
                    color = GaColors.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp).testTag("albumSub"))
                Spacer(Modifier.size(10.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(GaDimens.ChipGap)) {
                    LibraryChip(stringResource(R.string.lib_filter_all), platform == null, { platform = null })
                    for (p in listOf(Platform.GB, Platform.GBC, Platform.GBA, Platform.NDS).filter { p -> inLib.any { it.platform.filterGroup == p } }) LibraryChip(p.shortName, platform == p, { platform = if (platform == p) null else p }, GaColors.platformAccent(p))
                    LibraryChip(stringResource(R.string.album_random), false, { random = true })
                }
                Spacer(Modifier.size(11.dp))
                if (inLib.isEmpty()) Text(stringResource(R.string.album_detail_empty), color = GaColors.Muted, fontSize = 14.sp, modifier = Modifier.padding(8.dp).testTag("albumDetailEmpty"))
                shown.chunked(cols).forEach { row ->
                    TrayRow(cols, row.map { g -> @Composable {
                        Column {
                            CartridgeSlot(g.platform, g.title, favorite = g.favorite, cover = rememberCover(g.coverPath), onClick = { onPlay(g) }, onLongClick = { menuFor = g })
                            Text(g.title, color = GaColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.padding(top = 6.dp).testTag("albumGame:" + g.title))
                            Text(g.platform.shortName, color = GaColors.Faint, fontSize = 11.sp)
                        }
                    } })
                    Spacer(Modifier.size(12.dp))
                }
                Spacer(Modifier.size(24.dp))
            }
        }
    }
    if (adding && a != null) AddGamesSheet(a, games, mine.map { it.gameId }.toSet(), { ids -> scope.launch { AlbumsHub.addGames(a.id, ids); adding = false } }, { adding = false })
    if (random && a != null) RandomPlayDialog(games, canRun, a.name to inLib.map { it.id }.toSet(), onStart = { g -> random = false; onPlay(g) }, onDismiss = { random = false })
    menuFor?.let { g ->
        GaBottomSheet(g.title, a?.name ?: "", listOf(
            SheetAction("▣", stringResource(R.string.album_set_cover), null, tag = "albumSetCover") { scope.launch { AlbumsHub.setCover(albumId, g.id) } },
            SheetAction("⊖", stringResource(R.string.album_remove_game), null, tag = "albumRemoveGame") { scope.launch { AlbumsHub.removeGame(albumId, g.id) } },
        ), onDismiss = { menuFor = null }, tag = "albumGameSheet")
    }
}

/** "＋ 添加游戏": tick several library games at once. */
@Composable
private fun AddGamesSheet(a: AlbumEntity, games: List<Game>, already: Set<String>, onAdd: (List<String>) -> Unit, onDismiss: () -> Unit) {
    var picked by remember { mutableStateOf(setOf<String>()) }
    GaDialogFrame(stringResource(R.string.album_add_games_title, a.name), listOf(
        DialogButton(stringResource(R.string.cancel), tag = "addGamesCancel", onClick = onDismiss),
        DialogButton(stringResource(R.string.album_add_n, picked.size), tag = "addGamesOk") { onAdd(picked.toList()) },
    ), onDismiss = onDismiss, tag = "addGamesDialog") {
        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            for (g in games.filter { !it.isDemo }.sortedBy { it.title.lowercase() }) {
                val inAlbum = g.id in already
                CheckRow(g.title, g.platform.shortName + if (inAlbum) " · " + stringResource(R.string.album_already) else "", inAlbum || g.id in picked, "addGame:" + g.title) {
                    if (!inAlbum) picked = if (g.id in picked) picked - g.id else picked + g.id
                }
            }
        }
    }
}

@Composable
private fun CheckRow(text: String, sub: String, checked: Boolean, tag: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(22.dp).clip(RoundedCornerShape(6.dp)).background(if (checked) GaColors.Accent else GaColors.Surface).border(1.5.dp, if (checked) GaColors.Accent else GaColors.Muted, RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) {
            if (checked) Text("✓", color = GaColors.OnAccent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.padding(start = 12.dp)) {
            Text(text, color = GaColors.Ink, fontSize = 16.sp, maxLines = 1)
            Text(sub, color = GaColors.Faint, fontSize = 12.sp)
        }
    }
}

/** Game menu → "加入收藏册" (preview E1B-C1): the same game can be in several albums. */
@Composable
fun AddToAlbumsSheet(g: Game, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val albums by AlbumsHub.albums.collectAsState(initial = emptyList())
    val members by AlbumsHub.members.collectAsState(initial = emptyList())
    var creating by remember { mutableStateOf(false) }
    val mine = members.filter { it.gameId == g.id }.map { it.albumId }.toSet()
    GaDialogFrame(stringResource(R.string.album_add_to), listOf(DialogButton(stringResource(R.string.set_done), tag = "addToAlbumsDone", onClick = onDismiss)), onDismiss = onDismiss, tag = "addToAlbums") {
        Text(g.title, color = GaColors.Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
            for (a in albums) {
                val n = members.count { it.albumId == a.id }
                CheckRow(a.name, stringResource(R.string.album_count, n), a.id in mine, "inAlbum:" + a.name) {
                    scope.launch { AlbumsHub.setMembership(g.id, if (a.id in mine) mine - a.id else mine + a.id) }
                }
            }
        }
        Text(stringResource(R.string.album_new), color = GaColors.Accent, fontSize = 15.sp, modifier = Modifier.clickable { creating = true }.padding(top = 8.dp).testTag("addToAlbumsNew"))
    }
    if (creating) NameDialog(stringResource(R.string.album_new_title), "", { n -> scope.launch { val a = AlbumsHub.create(n); AlbumsHub.addGames(a.id, listOf(g.id)); creating = false } }, { creating = false })
}

/** Albums a game belongs to, for the random-play album chip. */
fun albumScopes(albums: List<AlbumEntity>, members: List<AlbumGameEntity>): List<Pair<String, Set<String>>> =
    albums.map { a -> a.name to members.filter { it.albumId == a.id }.map { it.gameId }.toSet() }
