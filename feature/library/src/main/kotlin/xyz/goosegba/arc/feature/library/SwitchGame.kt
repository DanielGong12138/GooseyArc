// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.data.AlbumsHub
import xyz.goosegba.arc.core.data.PlayStatsHub
import xyz.goosegba.arc.core.designsystem.DialogButton
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.designsystem.GaDimens
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Game
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.playstats.PlayStats

/** What the switch picker shows. RECENT = games really played, newest first (never the current one); ALBUM = one album. */
private enum class SwitchFilter { RECENT, ALL, FAVORITES, ALBUM }

/**
 * E3-I (X-PLAY-06) "切换游戏": opened from the quick menu over the held game. The current game is shown but cannot be
 * chosen; every other game that can run is offered as a cartridge. Choosing one asks first ("保存并切换"); only after
 * that does the game screen save, end and release the current session and play the insert animation.
 */
@Composable
fun SwitchGameScreen(games: List<Game>, currentId: String, canRun: (Game) -> Boolean, onPick: (Game) -> Unit, onBack: () -> Unit, leaveNotice: String? = null) {
    BackHandler(onBack = onBack)
    val current = games.firstOrNull { it.id == currentId }
    var recent by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(Unit) { recent = PlayStats.history(PlayStatsHub.sessions()).map { it.gameId }.distinct() }
    var filter by remember { mutableStateOf<SwitchFilter?>(null) }
    var platform by remember { mutableStateOf<Platform?>(null) }
    // the library's own albums (Expansion Phase 1, AlbumsHub): no second list of games
    val albums by AlbumsHub.albums.collectAsState(initial = emptyList())
    val members by AlbumsHub.members.collectAsState(initial = emptyList())
    var albumId by remember { mutableStateOf<String?>(null) }
    val album = albums.firstOrNull { it.id == albumId }
    val albumGames = album?.let { a -> members.filter { it.albumId == a.id }.map { it.gameId }.toSet() }
    var asking by remember { mutableStateOf<Game?>(null) }
    var random by remember { mutableStateOf(false) }
    val runnable = games.filter { it.id != currentId && canRun(it) }
    val byId = runnable.associateBy { it.id }
    val recentGames = recent.mapNotNull { byId[it] }
    // "最近" first when there is any real play history; otherwise everything
    val f = (filter ?: if (recentGames.isNotEmpty()) SwitchFilter.RECENT else SwitchFilter.ALL).let { if (it == SwitchFilter.ALBUM && albumGames == null) SwitchFilter.ALL else it }
    val base = when (f) {
        SwitchFilter.RECENT -> recentGames
        SwitchFilter.ALL -> runnable
        SwitchFilter.FAVORITES -> runnable.filter { it.favorite }
        SwitchFilter.ALBUM -> runnable.filter { albumGames != null && it.id in albumGames }
    }
    val shown = base.filter { platform == null || it.platform.filterGroup == platform }
    val present = Platform.libraryGroups.filter { p -> runnable.any { it.platform.filterGroup == p } }
    Box(Modifier.fillMaxSize().background(GaColors.Bg).windowInsetsPadding(WindowInsets.safeDrawing).testTag("switchGame")) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val cols = if (maxWidth > maxHeight) GaDimens.ColumnsLandscape else GaDimens.ColumnsPortrait
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
                Row(Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(18.dp)).background(GaColors.Surface).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("‹ " + stringResource(R.string.sw_back), color = GaColors.Muted, fontSize = 15.sp, modifier = Modifier.clickable(onClick = onBack).padding(8.dp).testTag("switchBack"))
                    Text(stringResource(R.string.sw_title), color = GaColors.Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 8.dp))
                    if (runnable.isNotEmpty()) TopPill("⚂ " + stringResource(R.string.qa_random), false, { random = true }, tag = "switchRandom")
                }
                Text(stringResource(R.string.sw_pick_sub, current?.title ?: "—"), color = GaColors.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp).testTag("switchSub"))
                Spacer(Modifier.size(10.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(GaDimens.ChipGap)) {
                    if (recentGames.isNotEmpty()) LibraryChip(stringResource(R.string.sw_recent), f == SwitchFilter.RECENT, { filter = SwitchFilter.RECENT })
                    LibraryChip(stringResource(R.string.lib_filter_all), f == SwitchFilter.ALL, { filter = SwitchFilter.ALL })
                    LibraryChip(stringResource(R.string.lib_filter_fav), f == SwitchFilter.FAVORITES, { filter = SwitchFilter.FAVORITES })
                    for (a in albums) Box(Modifier.testTag("switchAlbum:" + a.name)) {
                        LibraryChip("📚 " + a.name, f == SwitchFilter.ALBUM && albumId == a.id, { filter = SwitchFilter.ALBUM; albumId = a.id })
                    }
                    for (p in present) LibraryChip(p.shortName, platform == p, { platform = if (platform == p) null else p }, GaColors.platformAccent(p))
                }
                Spacer(Modifier.size(11.dp))
                // the game being played: shown first, never selectable
                val cells = (if (current != null) listOf<Game?>(null) else emptyList()) + shown
                if (shown.isEmpty()) Text(stringResource(R.string.sw_empty), color = GaColors.Muted, fontSize = 14.sp, modifier = Modifier.padding(8.dp).testTag("switchEmpty"))
                cells.chunked(cols).forEach { row ->
                    TrayRow(cols, row.map { g -> @Composable {
                        if (g == null && current != null) {
                            Column(Modifier.alpha(0.55f).testTag("switchCurrent")) {
                                CartridgeSlot(current.platform, current.title, favorite = current.favorite, selected = true, cover = rememberCover(current.coverPath), onClick = {})
                                Text(current.title, color = GaColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.padding(top = 6.dp))
                                Text("▶ " + stringResource(R.string.sw_playing), color = GaColors.Accent, fontSize = 11.sp)
                            }
                        } else if (g != null) {
                            Column {
                                CartridgeSlot(g.platform, g.title, favorite = g.favorite, cover = rememberCover(g.coverPath), onClick = { asking = g }, modifier = Modifier.testTag("switchCart:" + g.title))
                                Text(g.title, color = GaColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.padding(top = 6.dp).testTag("switchGame:" + g.title))
                                Text(g.platform.shortName, color = GaColors.Faint, fontSize = 11.sp)
                            }
                        }
                    } })
                    Spacer(Modifier.size(12.dp))
                }
                Spacer(Modifier.size(24.dp))
            }
        }
    }
    asking?.let { g -> SwitchConfirmDialog(current?.title ?: "", g, onConfirm = { asking = null; onPick(g) }, onDismiss = { asking = null }, leaveNotice = leaveNotice) }
    if (random) GameRandomSwitch(games, currentId, canRun, albumScope = if (f == SwitchFilter.ALBUM && album != null && albumGames != null) album.name to albumGames else null, onPick = { g -> random = false; onPick(g) }, onBack = { random = false }, leaveNotice = leaveNotice)
}

/** "切换到这款游戏？": the chosen cartridge, what happens to the current game first, and that a failed save stops it. */
@Composable
fun SwitchConfirmDialog(currentTitle: String, g: Game, onConfirm: () -> Unit, onDismiss: () -> Unit, leaveNotice: String? = null) {
    GaDialogFrame(
        stringResource(R.string.sw_confirm_title),
        listOf(
            DialogButton(stringResource(R.string.cancel), tag = "switchCancel", onClick = onDismiss),
            DialogButton(stringResource(if (leaveNotice == null) R.string.sw_confirm_go else R.string.fc_switch), tag = "switchGo", onClick = onConfirm),
        ),
        onDismiss = onDismiss, tag = "switchConfirm",
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(150.dp)) { Tray(contentPadding = 8.dp) { CartridgeSlot(g.platform, g.title, favorite = g.favorite, cover = rememberCover(g.coverPath), onClick = {}) } }
            Column(Modifier.padding(start = 18.dp)) {
                Text(g.title, color = GaColors.Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("switchTitle"))
                Text(g.platform.shortName, color = GaColors.Muted, fontSize = 13.sp)
                Text(leaveNotice ?: stringResource(R.string.sw_confirm_body, currentTitle), color = GaColors.Faint, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

/** "随机游玩" in a game: the library's random card, never drawing the current game; confirming starts the safe switch. */
@Composable
fun GameRandomSwitch(games: List<Game>, currentId: String, canRun: (Game) -> Boolean, albumScope: Pair<String, Set<String>>? = null, onPick: (Game) -> Unit, onBack: () -> Unit, leaveNotice: String? = null) {
    val current = games.firstOrNull { it.id == currentId }?.title ?: ""
    RandomPlayDialog(
        games.filter { it.id != currentId }, canRun, albumScope = albumScope, onStart = onPick, onDismiss = onBack,
        note = leaveNotice ?: stringResource(R.string.sw_random_note, current),
        startLabel = stringResource(if (leaveNotice == null) R.string.sw_confirm_go else R.string.fc_switch),
    )
}
