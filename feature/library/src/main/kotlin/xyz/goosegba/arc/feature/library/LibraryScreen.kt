// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.library

import xyz.goosegba.arc.core.designsystem.ReleaseDot
import xyz.goosegba.arc.core.designsystem.LocalReleaseNotice
import xyz.goosegba.arc.core.data.RomFiles
import xyz.goosegba.arc.core.data.RomFiles.Place as RomPlace
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.feature.saves.GbaSaveTypeSheet
import xyz.goosegba.arc.feature.saves.SaveManagerSheet
import xyz.goosegba.arc.feature.saves.SaveTarget
import xyz.goosegba.arc.feature.saves.SavImportFlow
import xyz.goosegba.arc.feature.saves.SlotListSheet
import xyz.goosegba.arc.feature.saves.gameData
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialog
import xyz.goosegba.arc.core.designsystem.GaDimens
import xyz.goosegba.arc.core.designsystem.GaHintBar
import xyz.goosegba.arc.core.designsystem.GooseMark
import xyz.goosegba.arc.core.designsystem.Wordmark
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Game
import xyz.goosegba.arc.core.model.LibraryEngine
import xyz.goosegba.arc.core.model.LibraryItem
import xyz.goosegba.arc.core.model.LibraryView
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.RomIdentify
import xyz.goosegba.arc.core.model.RelativeTime

/**
 * Game library home (F-LIB-01), batch-1 restoration of the 1.6-rc5 baseline
 * (UI_VISUAL_REFERENCE §3, 页面结构说明 §3.1): fixed top bar; then, scrolling underneath it,
 * hint row → continue + recent → "全部游戏" → search → chips → one tray per grid row.
 * Landscape 5 columns, portrait 2 columns; 12 dp page margin plus the display-cutout inset.
 */
/** Which sheet / dialog is open (one at a time, like 1.6-rc5). */
private sealed interface Overlay {
    data class Menu(val game: Game) : Overlay
    data object Import : Overlay
    data object Sort : Overlay
    data class Series(val key: String) : Overlay
    data class SeriesPick(val key: String) : Overlay
    data class Cover(val game: Game) : Overlay
    data class Rename(val game: Game) : Overlay
    data class Remove(val ids: List<String>, val title: String) : Overlay
    data class Message(val title: Int, val body: Int) : Overlay
    data class States(val game: Game) : Overlay
    data class Saves(val game: Game) : Overlay
    data class GbaType(val game: Game) : Overlay
    data class ImportSav(val game: Game) : Overlay
    data class ClearSaves(val game: Game) : Overlay
    data class PlayHistory(val game: Game) : Overlay
    data object Random : Overlay
    data class DeleteRom(val game: Game) : Overlay
    data class Albums(val game: Game) : Overlay
}

@Composable
fun LibraryScreen(
    vm: LibraryViewModel,
    state: LibraryUiState,
    showDemoTools: Boolean,
    onOpenSettings: () -> Unit,
    /** Development builds: start the insert animation + MockCore test run; returns false when not handled. */
    onLaunch: ((Game, Rect?) -> Boolean)? = null,
    /** The game whose cartridge is being inserted: its slot shows empty meanwhile (UI_SPEC §7). */
    launchingId: String? = null,
    /** "图鉴" in the fixed top bar (DEX-001): Import → Dex → Settings. */
    onOpenDex: (() -> Unit)? = null,
    /** Development builds: open the game directly (a save-state slot, or "从游戏内存档启动"). */
    onOpenGame: ((Game, Int?, Boolean) -> Unit)? = null,
    /** E1-C: a game's notes page. */
    onOpenNotes: (Game) -> Unit = {},
    /** E1-D: a game's screenshots. */
    onOpenShots: (Game) -> Unit = {},
    /** E1-B (owner choice A): "收藏册" in the top bar opens the albums page. */
    onOpenAlbums: (() -> Unit)? = null,
    onLocalLink: (() -> Unit)? = null,
    /** A game picked on another page (album, random from an album): started here, with the usual insert animation. */
    pendingLaunch: Game? = null,
    onPendingHandled: () -> Unit = {},
    onMigrateSaves: ((String?) -> Unit)? = null,
) {
    val slotRects = remember { HashMap<String, Rect>() }
    var overlay by remember { mutableStateOf<Overlay?>(null) }
    var coverTarget by remember { mutableStateOf<String?>(null) }
    val importUi by vm.import.collectAsState()
    val hint by vm.hint.collectAsState()
    val selection by vm.selection.collectAsState()
    val selecting = selection != null
    val focus = LocalFocusManager.current
    val now = System.currentTimeMillis()

    // System pickers (Storage Access Framework / photo picker): no storage permission is requested.
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.importFiles(it) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { vm.scanFolder(it) }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val id = coverTarget
        coverTarget = null
        val g = state.all.firstOrNull { it.id == id }
        if (uri != null && g != null) vm.setCover(g, uri)
    }
    val pickFiles = { filePicker.launch(arrayOf("*/*")) }
    val pickFolder = { folderPicker.launch(null) }

    fun launch(g: Game, place: String = "slot") {
        if (onLaunch?.invoke(g, slotRects["$place:${g.id}"]) == true) return
        // Real check through the core registry; no approved core -> explain honestly.
        if (!vm.canRun(g)) overlay = Overlay.Message(R.string.not_ready_title, R.string.not_ready_body)
    }
    val import = { overlay = Overlay.Import }
    LaunchedEffect(pendingLaunch?.id) { pendingLaunch?.let { g -> onPendingHandled(); launch(g) } }
    fun menu(g: Game) { if (!selecting) overlay = Overlay.Menu(g) }

    val q = state.query
    val platformsPresent = state.all.map { it.platform.filterGroup }.toSet()

    BoxWithConstraints(Modifier.fillMaxSize().background(GaColors.Bg)) {
        val landscape = maxWidth > maxHeight
        Column(
            Modifier.fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
                .padding(horizontal = GaDimens.PageMargin),
        ) {
            LibraryTopBar(onImport = import, onOpenSettings = onOpenSettings, onOpenDex = onOpenDex, onOpenAlbums = onOpenAlbums, onLocalLink = onLocalLink)
            if (!selecting && onMigrateSaves != null) {
                xyz.goosegba.arc.feature.saves.PendingSaveHint(state.all) { onMigrateSaves(null) }
            }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val contentWidth = maxWidth
                val columns = when {
                    landscape -> if (contentWidth >= 1150.dp) 6 else GaDimens.ColumnsLandscape
                    else -> if (contentWidth >= 560.dp) 3 else GaDimens.ColumnsPortrait
                }
                val nameSize = if (landscape) 16.sp else 15.sp
                LazyColumn(
                    Modifier.fillMaxSize().testTag("libraryList"),
                    contentPadding = PaddingValues(bottom = 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
                ) {
                    // Continue + recently played (only after something has been played, F-LIB-03/04).
                    val last = state.lastGame
                    if (last != null) {
                        item(key = "continue") {
                            Spacer(Modifier.height(16.dp))
                            val recentList: @Composable (Dp) -> Unit = { w ->
                                Text(stringResource(R.string.lib_recent), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink)
                                Spacer(Modifier.height(10.dp))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(GaDimens.GridGap), modifier = Modifier.testTag("recentRow")) {
                                    items(state.recent.take(3), key = { it.id }) { g ->
                                        RecentCard(g, w, onClick = { if (!selecting) launch(g, "recent") }, onLong = { menu(g) }, vacant = launchingId == g.id, rects = slotRects)
                                    }
                                }
                            }
                            // Keep room for the cartridge, title and full Start button. Stack on short rows.
                            val continueWidth = (contentWidth * GaDimens.ContinueFractionLandscape).coerceAtLeast(360.dp)
                            if (landscape && (state.recent.isEmpty() || contentWidth >= continueWidth + 16.dp + GaDimens.RecentWidthLandscape)) {
                                Row(Modifier.fillMaxWidth()) {
                                    val cardMod = if (state.recent.isEmpty()) Modifier.fillMaxWidth() else Modifier.width(continueWidth)
                                    ContinueCard(last, now, cardMod.height(GaDimens.ContinueHeightLandscape), onClick = { if (!selecting) launch(last, "cont") }, onLong = { menu(last) }, vacant = launchingId == last.id, rects = slotRects)
                                    if (state.recent.isNotEmpty()) {
                                        Spacer(Modifier.width(16.dp))
                                        Column(Modifier.weight(1f).padding(top = 4.dp)) { recentList(GaDimens.RecentWidthLandscape) }
                                    }
                                }
                            } else {
                                ContinueCard(last, now, Modifier.fillMaxWidth().height(GaDimens.ContinueHeightPortrait), onClick = { if (!selecting) launch(last, "cont") }, onLong = { menu(last) }, vacant = launchingId == last.id, rects = slotRects)
                                if (state.recent.isNotEmpty()) {
                                    Spacer(Modifier.height(18.dp))
                                    recentList(GaDimens.RecentWidthPortrait)
                                }
                            }
                        }
                    }

                    // "全部游戏" + count.
                    item(key = "title") {
                        val r = state.result
                        val count = when {
                            state.all.isEmpty() -> stringResource(R.string.lib_empty_count)
                            r.shownGames != r.totalGames -> stringResource(R.string.lib_count_filtered, r.shownGames, r.totalGames)
                            r.mergedSeries > 0 -> stringResource(R.string.lib_count_merged, r.shownGames, r.mergedSeries)
                            else -> stringResource(R.string.lib_count, r.shownGames)
                        }
                        Row(Modifier.padding(top = 18.dp), verticalAlignment = Alignment.Bottom) {
                            Text(stringResource(R.string.lib_all_games), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink)
                            Spacer(Modifier.width(8.dp))
                            Text(count, fontSize = 12.sp, color = GaColors.Muted, modifier = Modifier.padding(bottom = 1.dp))
                        }
                    }

                    if (state.all.isEmpty() && state.loaded) {
                        // F-LIB-02 empty state: one full tray row of empty slots, two buttons, formats.
                        item(key = "empty") {
                            Column {
                                Spacer(Modifier.height(12.dp))
                                TrayRow(columns, List(columns) { { EmptyCell(nameSize, import) } })
                                Spacer(Modifier.height(14.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    EmptyStateButton(stringResource(R.string.lib_choose_files), primary = true, onClick = pickFiles)
                                    EmptyStateButton(stringResource(R.string.lib_scan_folder), primary = false, onClick = pickFolder)
                                }
                                Spacer(Modifier.height(10.dp))
                                Text(supportedFormats(vm.fcEnabled), fontSize = 12.sp, color = GaColors.Faint)
                                if (showDemoTools) {
                                    Spacer(Modifier.height(10.dp))
                                    EmptyStateButton(stringResource(R.string.lib_demo_load), primary = false, onClick = vm::seedDemo)
                                }
                            }
                        }
                    } else {
                        item(key = "search") {
                            Column {
                                Spacer(Modifier.height(10.dp))
                                LibrarySearchField(q.search, stringResource(R.string.lib_search_hint), vm::setSearch) { focus.clearFocus() }
                                Spacer(Modifier.height(10.dp))
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(GaDimens.ChipGap)) {
                                    LibraryChip(stringResource(R.string.lib_filter_all), q.platform == null, { vm.updateQuery { it.copy(platform = null) } })
                                    for (p in Platform.libraryGroups) {
                                        if (p in platformsPresent) {
                                            LibraryChip(if (p == Platform.FC) "FC / NES" else p.shortName, q.platform == p, { vm.updateQuery { it.copy(platform = p) } }, GaColors.platformAccent(p))
                                        }
                                    }
                                    LibraryChip(stringResource(R.string.lib_filter_fav), q.favoritesOnly, { vm.updateQuery { it.copy(favoritesOnly = !it.favoritesOnly) } })
                                    LibraryChip(stringResource(R.string.lib_sort_label, stringResource(sortLabel(q.sort))), false, { overlay = Overlay.Sort })
                                    LibraryChip(stringResource(R.string.lib_group), q.groupSeries, { vm.updateQuery { it.copy(groupSeries = !it.groupSeries) } })
                                    LibraryChip(stringResource(R.string.lib_multi), selecting, { if (selecting) vm.endSelect() else vm.startSelect() })
                                    LibraryChip(stringResource(R.string.rnd_chip), false, { overlay = Overlay.Random }) // E1-C random play
                                    // The chip names the view you switch TO: "☰ 列表" in slot view, "▦ 卡槽" in list view.
                                    LibraryChip(
                                        stringResource(if (q.view == LibraryView.SLOTS) R.string.lib_view_list else R.string.lib_view_slots), false,
                                        { vm.updateQuery { it.copy(view = if (it.view == LibraryView.SLOTS) LibraryView.LIST else LibraryView.SLOTS) } },
                                    )
                                }
                                Spacer(Modifier.height(11.dp))
                            }
                        }

                        val items = state.result.items
                        if (q.view == LibraryView.SLOTS) {
                            // Trailing "empty slot" only for all games without search / favourites (F-LIB-09);
                            // the last row is always completed with empty slots.
                            val unfiltered = q.platform == null && q.search.isBlank() && !q.favoritesOnly
                            val cells = buildList<@Composable () -> Unit> {
                                for (item in items) add {
                                    val checked = selection?.let { sel -> item.members.all { it.id in sel } } ?: false
                                    SlotCell(item, now, nameSize, selecting, checked, launchingId, slotRects,
                                        onClick = {
                                            when {
                                                selecting -> vm.toggleSelect(item)
                                                item.isSeries -> overlay = Overlay.Series(item.representative.seriesKey)
                                                else -> launch(item.representative)
                                            }
                                        },
                                        onLong = { if (selecting) vm.toggleSelect(item) else menu(item.representative) },
                                        onMore = { menu(item.representative) })
                                }
                                if (unfiltered) add { EmptyCell(nameSize, import) }
                                while (isNotEmpty() && size % columns != 0) add { EmptyCell(nameSize, import) }
                            }
                            val rows = cells.chunked(columns)
                            items(rows.size, key = { "row$it" }) { i ->
                                Box(Modifier.padding(bottom = GaDimens.GridGap)) { TrayRow(columns, rows[i]) }
                            }
                            // A filter with no match shows no tray at all, only the "0 / N" count (S02-11).
                            if (selecting) item(key = "multiSpace") { Spacer(Modifier.height(72.dp)) }
                        } else {
                            items(items, key = { it.representative.id }) { item ->
                                ListRow(item.representative, now, onClick = { if (selecting) vm.toggleSelect(item) else launch(item.representative) }, onMore = { menu(item.representative) })
                            }
                        }
                        if (showDemoTools && state.all.any { it.isDemo }) {
                            item(key = "demoClear") {
                                Box(Modifier.padding(top = 8.dp)) { EmptyStateButton(stringResource(R.string.lib_demo_clear), primary = false, onClick = vm::clearDemo) }
                            }
                        }
                    }
                }
            }
        }
        // Multi-select bar (S02-15), import progress and hints float over the list.
        val sel = selection
        if (sel != null) {
            val allIds = state.result.items.flatMap { it.members.map { g -> g.id } }.toSet()
            MultiSelectBar(
                count = state.result.items.count { item -> item.members.all { it.id in sel } },
                allSelected = allIds.isNotEmpty() && sel.containsAll(allIds),
                onAll = { vm.selectAll(state.result.items) },
                onRemove = {
                    if (sel.isEmpty()) vm.showHint(R.string.mu_pick_first)
                    else overlay = Overlay.Remove(sel.toList(), "")
                },
                onCancel = vm::endSelect,
                // S02-15: the bar spans the screen with a 12 dp edge, over the cutout side too.
                modifier = Modifier.align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(start = 12.dp, end = 12.dp, bottom = 15.dp),
            )
        }
        importUi.progress?.let { (i, n) -> ImportProgressBar(i, n, onCancel = vm::cancelImport) }
        GaHintBar(hint?.let { h -> if (h.n != null) stringResource(h.res, h.n) else stringResource(h.res) }, onGone = vm::clearHint)
    }
    BackHandler(enabled = selecting) { vm.endSelect() }

    // ---- sheets and dialogs
    val actions = GameMenuActions(
        start = { g -> launch(g) },
        favorite = { g -> vm.toggleFavorite(g); overlay = null },
        pending = { res -> overlay = Overlay.Message(R.string.not_yet_title, res) },
        rename = { g -> overlay = Overlay.Rename(g) },
        toggleSeries = { g -> vm.toggleSeries(g); overlay = null },
        cover = { g -> overlay = Overlay.Cover(g) },
        remove = { g -> overlay = Overlay.Remove(listOf(g.id), g.title) },
        multi = { g -> overlay = null; vm.startSelect(listOf(g.id)) },
        startFromSav = { g -> if (onOpenGame != null && (showDemoTools || vm.canRun(g))) onOpenGame(g, null, true) else overlay = Overlay.Message(R.string.not_ready_title, R.string.not_ready_body) },
        states = { g -> overlay = Overlay.States(g) },
        saves = { g -> overlay = Overlay.Saves(g) },
        importSav = { g ->
            if (g.isDemo || onMigrateSaves == null) overlay = Overlay.ImportSav(g)
            else { overlay = null; onMigrateSaves(g.id) }
        },
        gbaType = { g -> overlay = Overlay.GbaType(g) },
        clearSaves = { g -> overlay = Overlay.ClearSaves(g) },
        playHistory = { g -> overlay = Overlay.PlayHistory(g) },
        notes = { g -> overlay = null; onOpenNotes(g) },
        shots = { g -> overlay = null; onOpenShots(g) },
        deleteRom = { g -> overlay = Overlay.DeleteRom(g) },
        albums = { g -> overlay = Overlay.Albums(g) },
    )
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    fun target(g: Game) = SaveTarget(g.id, g.title, g.platform, g.source, gameData(ctx, g.id))
    var saveHint by remember { mutableStateOf<String?>(null) }
    val close = { overlay = null }
    when (val o = overlay) {
        is Overlay.Menu -> {
            val g = state.all.firstOrNull { it.id == o.game.id } ?: o.game
            var summary by remember(g.id, g.source) { mutableStateOf<GameSaveSummary?>(null) }
            LaunchedEffect(g.id, g.source) {
                summary = withContext(Dispatchers.IO) {
                    val d = gameData(ctx, g.id)
                    GameSaveSummary(d.resume.exists(), d.slots.list().count { it.state != null }, d.hasSaves(),
                        hasBatteryRam = g.platform == Platform.FC && d.importSavSize("fc", nds = false) != null,
                        fcBoard = if (g.platform != Platform.FC) null else g.source?.let { source ->
                            try {
                                val stream = if (source.startsWith("content://")) ctx.contentResolver.openInputStream(android.net.Uri.parse(source))
                                    else java.io.File(source).inputStream()
                                stream?.use {
                                    val header = ByteArray(16)
                                    java.io.DataInputStream(it).readFully(header)
                                    RomIdentify.fcHeader(header)?.takeIf { board -> board.bytes == g.sizeBytes }
                                }
                            } catch (_: java.io.IOException) { null }
                            catch (_: SecurityException) { null }
                            catch (_: IllegalArgumentException) { null } // Provider no longer understands the document URI.
                        })
                }
            }
            var romMissing by remember(g.id) { mutableStateOf(false) }
            LaunchedEffect(g.id) { if (!g.isDemo && g.source != null) romMissing = !RomFiles.locate(ctx, g).available }
            GameMenuSheet(g, now, actions, onDismiss = close, saves = summary, romMissing = romMissing)
        }
        is Overlay.States -> SlotListSheet(target(o.game), onPlaySlot = { slot ->
            overlay = null
            if (onOpenGame != null && (showDemoTools || vm.canRun(o.game))) onOpenGame(o.game, slot, false) else overlay = Overlay.Message(R.string.not_ready_title, R.string.not_ready_body)
        }, onDismiss = close)
        is Overlay.Saves -> SaveManagerSheet(target(o.game), running = false, flushSav = null, onChanged = {}, onDismiss = close)
        is Overlay.GbaType -> GbaSaveTypeSheet(target(o.game), onDismiss = close)
        is Overlay.ImportSav -> SavImportFlow(target(o.game), onImported = {
            if (onOpenGame != null && (showDemoTools || vm.canRun(o.game))) onOpenGame(o.game, null, true)
        }, onDone = { msg -> overlay = null; saveHint = msg })
        is Overlay.ClearSaves -> GaDialog(
            stringResource(R.string.sv_q_clear_all), stringResource(R.string.sv_q_clear_all_text), stringResource(R.string.sv_clear),
            { val d = gameData(ctx, o.game.id); overlay = null; scope.launch(Dispatchers.IO) { xyz.goosegba.arc.feature.saves.SaveWriteGate.await(o.game.id); d.clearSaves() } },
            stringResource(R.string.sv_cancel), close, danger = true,
        )
        is Overlay.PlayHistory -> PlayHistorySheet(o.game, onDismiss = close)
        is Overlay.Albums -> AddToAlbumsSheet(o.game, onDismiss = close)
        is Overlay.DeleteRom -> {
            var located by remember(o.game.id) { mutableStateOf<RomFiles.Location?>(null) }
            LaunchedEffect(o.game.id) { located = RomFiles.locate(ctx, o.game) }
            val loc = located
            if (loc != null) when (loc.place) {
                RomPlace.GOOSEYARC_FOLDER, RomPlace.APP_COPY -> GaDialog(
                    title = stringResource(R.string.rom_del_title),
                    text = stringResource(R.string.rom_del_text, o.game.title, loc.fileName, loc.shown),
                    confirm = stringResource(R.string.rom_del_confirm), danger = true,
                    onConfirm = { scope.launch { val ok = RomFiles.delete(ctx, o.game); overlay = null; saveHint = ctx.getString(if (ok) R.string.rom_del_done else R.string.rom_del_failed) } },
                    dismiss = stringResource(R.string.cancel), onDismiss = close,
                )
                RomPlace.PLAYERS_OWN -> GaDialog(stringResource(R.string.rom_del_own_title), stringResource(R.string.rom_del_own_text, loc.fileName), stringResource(R.string.ok), close, null, close)
                RomPlace.NONE -> GaDialog(stringResource(R.string.rom_del_title), stringResource(R.string.rom_del_none), stringResource(R.string.ok), close, null, close)
            }
        }
        Overlay.Random -> RandomPlayDialog(state.all, canRun = { g -> vm.canRun(g) || onLaunch != null }, albumScope = null, onStart = { g -> overlay = null; launch(g) }, onDismiss = close)
        Overlay.Import -> ImportSheet(vm.fcEnabled, onFiles = { overlay = null; pickFiles() }, onFolder = { overlay = null; pickFolder() }, onDismiss = close)
        Overlay.Sort -> SortSheet(q.sort, onPick = { s -> vm.updateQuery { it.copy(sort = s) }; overlay = null }, onDismiss = close)
        is Overlay.Series -> {
            val members = LibraryEngine.seriesMembers(state.all, o.key)
            if (members.isEmpty()) overlay = null
            else SeriesSheet(members, now, onPlay = { g -> overlay = null; launch(g) }, onManage = { overlay = Overlay.SeriesPick(o.key) }, onDismiss = close)
        }
        is Overlay.SeriesPick -> SeriesPickSheet(LibraryEngine.seriesMembers(state.all, o.key), now, onPick = { g -> overlay = Overlay.Menu(g) }, onDismiss = close)
        is Overlay.Cover -> {
            val g = state.all.firstOrNull { it.id == o.game.id } ?: o.game
            CoverSheet(
                g,
                onPick = { overlay = null; coverTarget = g.id; imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                onReset = { overlay = null; vm.resetCover(g) },
                onDismiss = close,
            )
        }
        is Overlay.Rename -> RenameDialog(o.game, onSave = { t -> vm.rename(o.game, t); overlay = null }, onDismiss = close)
        is Overlay.Remove -> RemoveDialog(
            if (o.ids.size == 1 && o.title.isNotEmpty()) stringResource(R.string.rm_title, o.title) else stringResource(R.string.rm_multi_title, o.ids.size),
            onConfirm = {
                if (selecting) vm.removeSelected() else vm.remove(o.ids)
                overlay = null
            },
            onDismiss = close,
        )
        is Overlay.Message -> GaDialog(stringResource(o.title), stringResource(o.body), stringResource(R.string.ok), close, null, close)
        null -> Unit
    }
    GaHintBar(saveHint, onGone = { saveHint = null })
    importUi.report?.let { r ->
        ImportResultDialog(r, onPlay = { id -> vm.dismissImport(); state.all.firstOrNull { it.id == id }?.let(::launch) }, onDismiss = vm::dismissImport)
    }
    if (importUi.nothingChosen) {
        GaHintBar(stringResource(R.string.imp_none), onGone = vm::dismissImport)
    }
}

/**
 * Fixed top bar: goose mark + "GooseyArc" | "＋ 导入" (accent) "收藏册" "图鉴" "设置" (secondary, same style). Content
 * scrolls under it.
 *
 * D-132-C 1.1: brand and buttons are measured at their own width. When both fit, they share one line (buttons at the
 * end, as before). When they do not (narrow portrait screens, longer translations), the buttons move to a second line
 * of their own; if even that line is too narrow, it scrolls sideways, so every button — 设置 included — keeps its
 * full size and touch area. No fixed coordinates or per-device offsets.
 */
@Composable
private fun LibraryTopBar(onImport: () -> Unit, onOpenSettings: () -> Unit, onOpenDex: (() -> Unit)?, onOpenAlbums: (() -> Unit)? = null, onLocalLink: (() -> Unit)? = null) {
    val brand: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Unified brand (D-036): re-vectorised goose head + Noto Sans SC Black wordmark, same box as batch 1.
            // Keep the accepted batch-1 bar height (34 dp) so nothing below moves.
            Box(Modifier.height(34.dp), contentAlignment = Alignment.Center) { GooseMark(33.dp, Modifier.offset(x = 4.dp)) }
            Spacer(Modifier.width(14.dp))
            Wordmark(100.dp)
        }
    }
    val pills: @Composable () -> Unit = {
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            TopPill(stringResource(R.string.lib_import), primary = true, onClick = onImport)
            if (onOpenAlbums != null) {
                Spacer(Modifier.width(6.dp))
                TopPill(stringResource(R.string.album_title), primary = false, onClick = onOpenAlbums, tag = "libAlbums")
            }
            if (onOpenDex != null) {
                Spacer(Modifier.width(6.dp))
                TopPill(stringResource(R.string.dex_button), primary = false, onClick = onOpenDex, tag = "libDex")
            }
            Spacer(Modifier.width(6.dp))
            ReleaseDot { TopPill(stringResource(R.string.lib_settings), primary = false, onClick = onOpenSettings, tag = "libSettings") }
            if (onLocalLink != null) {
                Spacer(Modifier.width(6.dp))
                TopPill(stringResource(R.string.lib_local_link), primary = false, onClick = onLocalLink, tag = "libLink")
            }
        }
    }
    val gap = 12.dp
    val rowGap = 8.dp
    androidx.compose.ui.layout.Layout(
        contents = listOf(brand, pills),
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp).testTag("libTopBar"),
    ) { (brandM, pillsM), c ->
        val loose = c.copy(minWidth = 0, minHeight = 0)
        val b = brandM.first().measure(loose)
        val gapPx = gap.roundToPx()
        val pillsWidth = pillsM.first().maxIntrinsicWidth(c.maxHeight.coerceAtMost(Int.MAX_VALUE / 2))
        val oneLine = b.width + gapPx + pillsWidth <= c.maxWidth
        if (oneLine) {
            val p = pillsM.first().measure(loose)
            val h = maxOf(b.height, p.height)
            layout(c.maxWidth, h) {
                b.placeRelative(0, (h - b.height) / 2)
                p.placeRelative(c.maxWidth - p.width, (h - p.height) / 2)
            }
        } else {
            val p = pillsM.first().measure(loose.copy(maxWidth = c.maxWidth))
            val gapY = rowGap.roundToPx()
            layout(c.maxWidth, b.height + gapY + p.height) {
                b.placeRelative(0, 0)
                p.placeRelative(0, b.height + gapY)
            }
        }
    }
}

/** Status line under a cartridge: "未玩过" / "N 分钟前", demo entries marked as such. */
@Composable
private fun statusText(g: Game, now: Long): String {
    val t = relative(g.lastPlayedAtMillis, now)
    return if (g.isDemo) stringResource(R.string.lib_status_demo, t) else t
}

@Composable
private fun SlotCell(item: LibraryItem, now: Long, nameSize: TextUnit, selecting: Boolean, checked: Boolean, launchingId: String?, rects: HashMap<String, Rect>, onClick: () -> Unit, onLong: () -> Unit, onMore: () -> Unit) {
    val g = item.representative
    Column {
        CartridgeSlot(
            modifier = Modifier.onGloballyPositioned { rects["slot:${g.id}"] = it.boundsInRoot() },
            vacant = launchingId == g.id,
            platform = g.platform, description = "${g.title}, ${g.platform.shortName}, ${relative(g.lastPlayedAtMillis, now)}",
            favorite = g.favorite, stacked = item.isSeries, cover = rememberCover(g.coverPath),
            selectMode = selecting, checked = checked, onClick = onClick, onLongClick = onLong,
        )
        Spacer(Modifier.height(8.dp))
        Text(g.title, fontSize = nameSize, fontWeight = FontWeight.Medium, color = GaColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (item.isSeries) {
            Text(
                stringResource(R.string.lib_series_latest, item.members.size, g.versionLabel ?: g.title),
                fontSize = 14.sp, color = GaColors.Accent, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            SolidPlatformBadge(g.platform.shortName, GaColors.platformBadge(g.platform))
            Spacer(Modifier.width(6.dp))
            Text(statusText(g, now), fontSize = 13.sp, color = GaColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(
                "···", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink,
                modifier = Modifier.clickable(onClick = onMore).padding(horizontal = 6.dp, vertical = 2.dp).testTag("more_${g.id}"),
            )
        }
    }
}

@Composable
private fun EmptyCell(nameSize: TextUnit, onImport: () -> Unit) {
    Column {
        CartridgeSlot(null, stringResource(R.string.lib_empty_slot), empty = true, onClick = onImport)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.lib_empty_slot_title), fontSize = nameSize, fontWeight = FontWeight.Medium, color = GaColors.Faint, maxLines = 1)
        Text(stringResource(R.string.lib_empty_slot), fontSize = 12.sp, color = GaColors.Muted, maxLines = 1)
    }
}

/**
 * Continue card (F-LIB-03): a small tray with the cartridge seated in a well, then
 * "继续游戏" / title / "平台 · 时间" / resume line, and the accent button on the right.
 * Without a resume snapshot (no approved core yet) the button reads "▶ 启动" per F-LIB-03,
 * and demo entries say so instead of claiming a resumable screen.
 */
@Composable
private fun ContinueCard(g: Game, now: Long, modifier: Modifier, onClick: () -> Unit, onLong: () -> Unit, vacant: Boolean, rects: HashMap<String, Rect>) {
    Tray(modifier, contentPadding = 0.dp) {
        Row(Modifier.fillMaxSize().padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.fillMaxHeight().aspectRatio(GaDimens.SlotAspect)) {
                CartridgeSlot(
                    g.platform, g.title, favorite = false, cover = rememberCover(g.coverPath), onClick = onClick, onLongClick = onLong, vacant = vacant,
                    modifier = Modifier.onGloballyPositioned { rects["cont:${g.id}"] = it.boundsInRoot() },
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.lib_continue), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = GaColors.Accent)
                Spacer(Modifier.height(2.dp))
                Text(g.title, fontSize = 17.sp, fontWeight = FontWeight.Medium, color = GaColors.Ink,
                    style = androidx.compose.material3.LocalTextStyle.current.copy(lineBreak = androidx.compose.ui.text.style.LineBreak.Heading),
                    maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 21.sp)
                Spacer(Modifier.height(2.dp))
                Text("${g.platform.shortName} · ${relative(g.lastPlayedAtMillis, now)}", fontSize = 14.sp, color = GaColors.Muted, maxLines = 1)
                // Only demo entries carry a note; a real game needs no line under the play time.
                if (g.isDemo) {
                    Text(stringResource(R.string.lib_continue_demo), fontSize = 14.sp, color = GaColors.Faint, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.height(38.dp).clip(RoundedCornerShape(50)).background(GaColors.Accent)
                    .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                // No resume snapshot can exist without an approved core → "▶ 启动" (F-LIB-03).
                Text(stringResource(R.string.lib_start_btn), color = GaColors.OnAccent, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
        }
    }
}

/** Recently played card: its own small tray, a well with the cartridge, the title below. */
@Composable
private fun RecentCard(g: Game, width: Dp, onClick: () -> Unit, onLong: () -> Unit, vacant: Boolean, rects: HashMap<String, Rect>) {
    Tray(Modifier.width(width), contentPadding = 0.dp) {
        Column(Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 10.dp)) {
            CartridgeSlot(
                g.platform, g.title, favorite = false, cover = rememberCover(g.coverPath), onClick = onClick, onLongClick = onLong, vacant = vacant,
                modifier = Modifier.onGloballyPositioned { rects["recent:${g.id}"] = it.boundsInRoot() },
            )
            Spacer(Modifier.height(6.dp))
            Text(g.title, fontSize = 14.sp, color = GaColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** List view row (S02-12): no tray, rounded default-cover thumbnail, title, badge + status, "···". */
@Composable
fun ListRow(g: Game, now: Long, onClick: () -> Unit, onMore: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DefaultCover(g.platform, Modifier.width(64.dp), cover = rememberCover(g.coverPath))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text((if (g.favorite) "★ " else "") + g.title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SolidPlatformBadge(g.platform.shortName, GaColors.platformBadge(g.platform))
                Spacer(Modifier.width(6.dp))
                g.versionLabel?.let { Text("$it · ", fontSize = 13.sp, color = GaColors.Accent) }
                Text(statusText(g, now), fontSize = 13.sp, color = GaColors.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Text("···", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink, modifier = Modifier.clickable(onClick = onMore).padding(10.dp))
    }
}

@Composable
fun relative(at: Long?, now: Long): String = when (val r = RelativeTime.of(at, now)) {
    RelativeTime.Never -> stringResource(R.string.time_never)
    RelativeTime.JustNow -> stringResource(R.string.time_just_now)
    is RelativeTime.Minutes -> stringResource(R.string.time_minutes, r.n.toInt())
    is RelativeTime.Hours -> stringResource(R.string.time_hours, r.n.toInt())
    RelativeTime.Yesterday -> stringResource(R.string.time_yesterday)
    is RelativeTime.Days -> stringResource(R.string.time_days, r.n.toInt())
    is RelativeTime.Date -> r.date.toString()
}
