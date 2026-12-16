// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.data.ImportReport
import xyz.goosegba.arc.core.designsystem.DialogButton
import xyz.goosegba.arc.core.designsystem.CheatIcon
import xyz.goosegba.arc.core.designsystem.GaBottomSheet
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.designsystem.GaOverlay
import xyz.goosegba.arc.core.designsystem.GaUnderlineField
import xyz.goosegba.arc.core.designsystem.SheetAction
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.CoverKind
import xyz.goosegba.arc.core.model.Game
import xyz.goosegba.arc.core.model.ImportRejection
import xyz.goosegba.arc.core.model.LibrarySort
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.RomIdentify

/*
 * Library sheets and dialogs restored from the 1.6-rc5 baseline (UI batch 2):
 * game menu S03-04..S03-08, import S03-01, import result S03-02/03, cover S03-09, rename S03-10,
 * remove S03-11, sort S02-14, series S02-09. Every row either does its real job or says honestly
 * which approved core / phase it waits for; nothing pretends a game ran.
 */

/** Callbacks of the game menu. */
class GameMenuActions(
    val start: (Game) -> Unit,
    val favorite: (Game) -> Unit,
    val pending: (Int) -> Unit,
    val rename: (Game) -> Unit,
    val toggleSeries: (Game) -> Unit,
    val cover: (Game) -> Unit,
    val remove: (Game) -> Unit,
    val multi: (Game) -> Unit,
    /** Batch 4: save system rows. */
    val startFromSav: (Game) -> Unit = {},
    val states: (Game) -> Unit = {},
    val saves: (Game) -> Unit = {},
    val importSav: (Game) -> Unit = {},
    val gbaType: (Game) -> Unit = {},
    val clearSaves: (Game) -> Unit = {},
    /** E1-A: play time and history of this game. */
    val playHistory: (Game) -> Unit = {},
    /** E1-C: this game's notes page. */
    val notes: (Game) -> Unit = {},
    /** E1-D: this game's screenshots. */
    val shots: (Game) -> Unit = {},
    /** E1-D: delete the game file (separate confirmation). */
    val deleteRom: (Game) -> Unit = {},
    /** E1-B: put the game into one or more of the player's albums. */
    val albums: (Game) -> Unit = {},
)

/** What the game menu needs to know about a game's saves (F-LIB-11). */
data class GameSaveSummary(val hasResume: Boolean, val states: Int, val hasSaves: Boolean, val hasBatteryRam: Boolean = false,
                           val fcBoard: RomIdentify.FcHeader? = null)

fun sizeLabel(bytes: Long): String = when {
    bytes >= 1L shl 20 -> "${bytes shr 20} MB"
    else -> "${(bytes shr 10).coerceAtLeast(1)} KB"
}

/** Game menu (long-press or "···"): same row set and order as S03-04 ~ S03-07, by game state (F-LIB-11). */
@Composable
fun GameMenuSheet(g: Game, now: Long, a: GameMenuActions, onDismiss: () -> Unit, saves: GameSaveSummary? = null, romMissing: Boolean = false) {
    val isGba = g.platform.filterGroup == Platform.GBA
    val fc = g.platform == Platform.FC
    val actions = buildList {
        // With a continue point the first row continues it, and "从游戏内存档启动" skips it once (F-RUN-04).
        if (saves?.hasResume == true) {
            add(SheetAction("▶", stringResource(R.string.act_continue), null, accent = true, tag = "menuStart") { a.start(g) })
            val skip = if (fc && !saves.hasBatteryRam) R.string.fc_skip_resume else R.string.act_from_sav
            add(SheetAction("↺", stringResource(skip), stringResource(R.string.act_from_sav_desc), tag = "menuFromSav") { a.startFromSav(g) })
        } else {
            add(SheetAction("▶", stringResource(R.string.act_start), null, accent = true, tag = "menuStart") { a.start(g) })
        }
        add(SheetAction(if (g.favorite) "★" else "☆", stringResource(if (g.favorite) R.string.act_fav_remove else R.string.act_fav_add), null, tag = "menuFav") { a.favorite(g) })
        add(SheetAction("❒", stringResource(R.string.album_add_to), null, tag = "menuAlbums") { a.albums(g) })
        if (isGba) add(SheetAction("▣", stringResource(R.string.act_gba_save_type), null, divider = true, tag = "menuGbaType") { a.gbaType(g) })
        val n = saves?.states ?: 0
        add(SheetAction("◫", stringResource(R.string.act_states), if (n > 0) stringResource(R.string.act_states_n, n) else stringResource(R.string.act_states_none), divider = !isGba, tag = "menuStates") { a.states(g) })
        if (!fc || saves?.hasBatteryRam == true || saves?.hasSaves == true) {
            add(SheetAction("▤", stringResource(R.string.act_save_manage), null, tag = "menuSaves") { a.saves(g) })
        }
        if (g.isDemo) {
            add(SheetAction("⇣", stringResource(R.string.act_sav_import), stringResource(R.string.act_sav_import_desc), tag = "menuImportSav") { a.importSav(g) })
        } else {
            add(SheetAction("⇣", stringResource(xyz.goosegba.arc.feature.saves.R.string.mg_import),
                stringResource(xyz.goosegba.arc.feature.saves.R.string.mg_scope), tag = "menuImportSav") { a.importSav(g) })
        }
        add(SheetAction("", stringResource(R.string.act_cheats), if (fc) "Game Genie / RAW" else null, iconContent = { CheatIcon() }) { a.pending(R.string.act_wait_cheats) })
        add(SheetAction("⏱", stringResource(R.string.act_play_history), null, divider = true, tag = "menuPlayHistory") { a.playHistory(g) })
        add(SheetAction("✐", stringResource(R.string.act_notes), null, tag = "menuNotes") { a.notes(g) })
        add(SheetAction("▨", stringResource(R.string.act_shots), null, tag = "menuShots") { a.shots(g) })
        add(SheetAction("✎", stringResource(R.string.act_rename), null, tag = "menuRename") { a.rename(g) })
        add(
            SheetAction(
                "◧", stringResource(if (g.excludeFromSeries) R.string.act_group_on else R.string.act_group_off),
                null, tag = "menuGroup",
            ) { a.toggleSeries(g) },
        )
        add(
            SheetAction(
                "▣", stringResource(R.string.act_cover),
                stringResource(R.string.act_cover_desc, stringResource(if (g.coverKind == CoverKind.CUSTOM) R.string.cover_custom else R.string.cover_default)),
                tag = "menuCover",
            ) { a.cover(g) },
        )
        add(SheetAction("⊖", stringResource(R.string.act_remove), null, tag = "menuRemove") { a.remove(g) })
        add(SheetAction("☑", stringResource(R.string.act_multi), null, tag = "menuMulti") { a.multi(g) })
        // "清除存档…" appears only when the game has saves (F-LIB-11).
        if (saves?.hasSaves == true) add(SheetAction("⊘", stringResource(R.string.act_clear), null, danger = true, tag = "menuClearSaves") { a.clearSaves(g) })
        if (!g.isDemo && g.source != null) add(SheetAction("⌫", stringResource(R.string.act_rom_delete), stringResource(R.string.act_rom_delete_desc), danger = true, tag = "menuRomDelete") { a.deleteRom(g) })
    }
    val board = saves?.fcBoard?.let {
        listOf(if (it.nes2) "NES 2.0" else "iNES", "Mapper " + it.mapper + if (it.submapper == 0) "" else "." + it.submapper,
            if (it.pal) "PAL" else "NTSC").joinToString(" · ")
    }
    val sub = listOfNotNull(if (fc) "FC / NES" else g.platform.shortName, sizeLabel(g.sizeBytes), relative(g.lastPlayedAtMillis, now)).joinToString(" · ") +
        (board?.let { "\n$it" } ?: "") +
        (if (romMissing) "\n" + stringResource(R.string.rom_missing_note) else "")
    GaBottomSheet(g.title, sub, actions, onDismiss, tag = "gameMenu")
}

@Composable
internal fun supportedFormats(fcEnabled: Boolean): String {
    val extensions = RomIdentify.gameExtensions(fcEnabled) + RomIdentify.archiveExtensions
    return stringResource(R.string.lib_formats, extensions.joinToString(" ") { ".$it" })
}

/** Import panel (S03-01). */
@Composable
fun ImportSheet(fcEnabled: Boolean, onFiles: () -> Unit, onFolder: () -> Unit, onDismiss: () -> Unit) {
    GaBottomSheet(
        stringResource(R.string.imp_title), supportedFormats(fcEnabled),
        listOf(
            SheetAction("＋", stringResource(R.string.imp_files), null, tag = "impFiles", onClick = onFiles),
            SheetAction("▤", stringResource(R.string.imp_folder), stringResource(R.string.imp_folder_desc), tag = "impFolder", onClick = onFolder),
        ),
        onDismiss, tag = "importSheet",
    ) {
        if (fcEnabled) Text(stringResource(R.string.lib_fc_scope), fontSize = 12.sp, lineHeight = 17.sp, color = GaColors.Muted)
    }
}

/** Sort panel (S02-14): the current choice carries a ✓. */
@Composable
fun SortSheet(current: LibrarySort, onPick: (LibrarySort) -> Unit, onDismiss: () -> Unit) {
    GaBottomSheet(
        stringResource(R.string.sort_title), null,
        LibrarySort.entries.map { s -> SheetAction(if (s == current) "✓" else "", stringResource(sortLabel(s)), null, tag = "sort_${s.name}") { onPick(s) } },
        onDismiss, tag = "sortSheet",
    )
}

/** Version panel of a series (S02-09): newest first in orange, then "管理某个版本". */
@Composable
fun SeriesSheet(members: List<Game>, now: Long, onPlay: (Game) -> Unit, onManage: () -> Unit, onDismiss: () -> Unit) {
    val first = members.firstOrNull() ?: return
    val actions = members.mapIndexed { i, g ->
        SheetAction(
            "▷", g.title, stringResource(R.string.sr_row, g.versionLabel ?: "—", relative(g.lastPlayedAtMillis, now)),
            accent = i == 0, tag = "series_$i",
        ) { onPlay(g) }
    } + SheetAction("···", stringResource(R.string.sr_manage), null, divider = true, keepOpen = true, tag = "seriesManage", onClick = onManage)
    val name = first.title.let { t -> first.versionLabel?.let { v -> t.substringBefore(v).trim().trimEnd('-', '_', ' ').ifEmpty { t } } ?: t }
    GaBottomSheet(name, stringResource(R.string.sr_sub, members.size, first.platform.shortName), actions, onDismiss, tag = "seriesSheet")
}

/** "管理某个版本": pick which version's menu to open. */
@Composable
fun SeriesPickSheet(members: List<Game>, now: Long, onPick: (Game) -> Unit, onDismiss: () -> Unit) {
    GaBottomSheet(
        stringResource(R.string.sr_pick_title), null,
        members.mapIndexed { i, g -> SheetAction("···", g.title, stringResource(R.string.sr_row, g.versionLabel ?: "—", relative(g.lastPlayedAtMillis, now)), tag = "seriesPick_$i") { onPick(g) } },
        onDismiss, tag = "seriesPickSheet",
    )
}

/** Cover panel (S03-09): photo picker; "恢复默认封面" only while a custom cover is set (F-COV-03). */
@Composable
fun CoverSheet(g: Game, onPick: () -> Unit, onReset: () -> Unit, onDismiss: () -> Unit) {
    val actions = buildList {
        add(SheetAction("▣", stringResource(R.string.cv_pick), null, tag = "coverPick", onClick = onPick))
        if (g.coverKind == CoverKind.CUSTOM) add(SheetAction("↺", stringResource(R.string.cv_reset), null, tag = "coverReset", onClick = onReset))
    }
    GaBottomSheet(stringResource(R.string.cv_title), g.title, actions, onDismiss, tag = "coverSheet")
}

/** Rename dialog (S03-10): underlined field, "取消" / "保存"; blank names are not saved (F-LIB-12). */
@Composable
fun RenameDialog(g: Game, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember(g.id) { mutableStateOf(g.title) }
    val save = { if (text.isNotBlank()) onSave(text.trim()) }
    GaDialogFrame(
        stringResource(R.string.rn_title),
        listOf(DialogButton(stringResource(R.string.cancel), tag = "dialogCancel", onClick = onDismiss), DialogButton(stringResource(R.string.rn_save), tag = "dialogConfirm") { save() }),
        onDismiss, tag = "renameDialog",
    ) {
        GaUnderlineField(text, { text = it }, onDone = { save() })
    }
}

/** Remove confirmation (S03-11), also for multi-select. */
@Composable
fun RemoveDialog(title: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    GaDialogFrame(
        title,
        listOf(DialogButton(stringResource(R.string.cancel), tag = "dialogCancel", onClick = onDismiss), DialogButton(stringResource(R.string.rm_btn), tag = "dialogConfirm", onClick = onConfirm)),
        onDismiss, tag = "removeDialog",
    ) {
        Text(stringResource(R.string.rm_body), fontSize = 16.sp, lineHeight = 23.sp, color = GaColors.Ink)
    }
}

/**
 * Import result (S03-02 / S03-03, F-IMP-07). A single new game gets "留在游戏库 / 开始游戏";
 * otherwise "✓ 新加入 / ＝ 已在游戏库 / ✕ 失败" with up to three names each.
 */
@Composable
fun ImportResultDialog(r: ImportReport, onPlay: (String) -> Unit, onDismiss: () -> Unit) {
    if (r.total == 1 && r.added.size == 1 && r.tailData.isEmpty() && !r.cancelled) {
        val g = r.added.single()
        GaDialogFrame(
            stringResource(R.string.imp_single_title),
            listOf(
                DialogButton(stringResource(R.string.imp_stay), tag = "dialogCancel", onClick = onDismiss),
                DialogButton(stringResource(R.string.imp_play), tag = "dialogConfirm") { onPlay(g.id) },
            ),
            onDismiss, tag = "importResult",
        ) { Text("${g.title} · ${g.platform.shortName}", fontSize = 17.sp, color = GaColors.Ink) }
        return
    }
    val processed = r.added.size + r.already.size + r.failed.size + r.skippedRemoved
    GaDialogFrame(
        if (r.cancelled) stringResource(R.string.imp_cancelled_title, processed) else stringResource(R.string.imp_done_title, r.total),
        listOf(DialogButton(stringResource(R.string.ok_short), tag = "dialogConfirm", onClick = onDismiss)),
        onDismiss, tag = "importResult",
    ) {
        val body = 17.sp
        Text(stringResource(R.string.imp_added, r.added.size), fontSize = body, color = GaColors.Ink)
        if (r.already.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.imp_already, r.already.size), fontSize = body, color = GaColors.Ink)
            names(r.already)
        }
        if (r.failed.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.imp_failed, r.failed.size), fontSize = body, color = GaColors.Ink)
            for (f in r.failed.take(3)) Text("· ${f.name}：${stringResource(reasonText(f.reason))}", fontSize = 15.sp, color = GaColors.Muted)
            if (r.failed.size > 3) Text("· …", fontSize = 15.sp, color = GaColors.Muted)
        }
        if (r.tailData.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.imp_tail), fontSize = 15.sp, color = GaColors.Accent)
            for (n in r.tailData.take(3)) Text("· $n", fontSize = 15.sp, color = GaColors.Muted)
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun names(list: List<String>) {
    for (n in list.take(3)) Text("· $n", fontSize = 17.sp, color = GaColors.Ink)
    if (list.size > 3) Text("· …", fontSize = 17.sp, color = GaColors.Ink)
}

fun reasonText(r: ImportRejection): Int = when (r) {
    ImportRejection.ARCHIVE_UNSUPPORTED -> R.string.imp_r_archive
    ImportRejection.SAVE_FILE -> R.string.imp_r_save
    ImportRejection.PATCH_FILE -> R.string.imp_r_patch
    ImportRejection.STATE_FILE -> R.string.imp_r_state
    ImportRejection.NOT_A_GAME -> R.string.imp_r_notgame
    ImportRejection.TOO_SMALL -> R.string.imp_r_small
    ImportRejection.ZIP_NAME_UNREADABLE -> R.string.imp_r_zipname
    ImportRejection.ZIP_NO_GAME -> R.string.imp_r_zipnogame
    ImportRejection.INVALID -> R.string.imp_r_invalid
    ImportRejection.LIBRARY_FULL -> R.string.imp_r_full
    ImportRejection.NO_SPACE -> R.string.imp_r_space
    ImportRejection.NO_MEMORY -> R.string.imp_r_memory
    ImportRejection.READ_FAILED -> R.string.imp_r_read
    ImportRejection.TOO_LARGE -> R.string.imp_r_toolarge
    ImportRejection.CORRUPT_ARCHIVE -> R.string.imp_r_corrupt
    ImportRejection.ARCHIVE_TOO_LARGE -> R.string.imp_r_bomb
    ImportRejection.UNSAFE_ARCHIVE_PATH -> R.string.imp_r_unsafe_path
    ImportRejection.ARCHIVE_UNREADABLE -> R.string.imp_r_unreadable
}

/**
 * Multi-select action bar (S02-15): floating #17202B bar, 1 dp #333B45 edge, large radius —
 * "已选 N 款" | 全选 · 移出 (orange pill) · 取消.
 */
@Composable
fun MultiSelectBar(count: Int, allSelected: Boolean, onAll: () -> Unit, onRemove: () -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(GaColors.Surface)
            .border(1.dp, GaOverlay.Edge, RoundedCornerShape(22.dp))
            .clickable(enabled = false) {}
            .padding(start = 14.dp, end = 6.dp)
            .testTag("multiBar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.mu_selected, count), fontSize = 17.sp, fontWeight = FontWeight.Medium, color = GaColors.Ink, modifier = Modifier.weight(1f))
        Text(
            stringResource(if (allSelected) R.string.mu_none else R.string.mu_all), fontSize = 17.sp, color = GaColors.Ink,
            modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = onAll).padding(horizontal = 14.dp, vertical = 12.dp).testTag("multiAll"),
        )
        Box(
            Modifier.padding(horizontal = 6.dp).height(35.dp).clip(RoundedCornerShape(50)).background(GaColors.Accent)
                .clickable(role = Role.Button, onClick = onRemove).padding(horizontal = 18.dp).testTag("multiRemove"),
            contentAlignment = Alignment.Center,
        ) { Text(stringResource(R.string.mu_remove), fontSize = 17.sp, fontWeight = FontWeight.Medium, color = GaColors.OnAccent) }
        Text(
            stringResource(R.string.cancel), fontSize = 17.sp, color = GaColors.Muted,
            modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = onCancel).padding(horizontal = 14.dp, vertical = 12.dp).testTag("multiCancel"),
        )
    }
}

/** Non-blocking "正在导入 i / N" bar (F-IMP-07: the import runs in the background). */
@Composable
fun ImportProgressBar(i: Int, n: Int, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().padding(bottom = 22.dp), contentAlignment = Alignment.BottomCenter) {
        Row(
            Modifier.clip(RoundedCornerShape(22.dp)).background(GaColors.Surface).border(1.dp, GaOverlay.Edge, RoundedCornerShape(22.dp))
                .padding(horizontal = 20.dp, vertical = 12.dp).testTag("importProgress"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.width(8.dp).height(8.dp).clip(RoundedCornerShape(50)).background(GaColors.Accent))
            Text(if (n > 0) stringResource(R.string.imp_progress, i, n) else stringResource(R.string.imp_progress, 0, 0).substringBefore(" 0"), fontSize = 15.sp, color = GaColors.Ink)
            Text(
                stringResource(R.string.imp_cancel), fontSize = 15.sp, color = GaColors.Accent,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = onCancel).padding(horizontal = 8.dp, vertical = 4.dp).testTag("importCancel"),
            )
        }
    }
}

fun sortLabel(s: LibrarySort) = when (s) {
    LibrarySort.RECENT -> R.string.lib_sort_recent
    LibrarySort.NAME -> R.string.lib_sort_name
    LibrarySort.IMPORTED -> R.string.lib_sort_imported
}
