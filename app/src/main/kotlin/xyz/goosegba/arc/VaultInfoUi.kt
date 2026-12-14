// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.designsystem.DialogButton
import xyz.goosegba.arc.core.designsystem.FilterTag
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.designsystem.SwitchRow
import xyz.goosegba.arc.core.designsystem.TrayCard
import xyz.goosegba.arc.core.designsystem.gameNameOr
import xyz.goosegba.arc.core.gamedata.GameDataStore
import xyz.goosegba.arc.core.gamedata.TimelineEntry
import xyz.goosegba.arc.core.gamedata.TimelineKind
import xyz.goosegba.arc.core.gamedata.VaultEntry
import xyz.goosegba.arc.core.gamedata.VaultItem
import xyz.goosegba.arc.core.i18n.R

/** Filters of the vault page (E2-D). */
sealed interface VaultFilter {
    fun matches(i: VaultItem): Boolean
    data object All : VaultFilter { override fun matches(i: VaultItem) = true }
    data object Important : VaultFilter { override fun matches(i: VaultItem) = i.entry?.important == true }
    data object Locked : VaultFilter { override fun matches(i: VaultItem) = i.locked }
    data object States : VaultFilter { override fun matches(i: VaultItem) = i is VaultItem.State }
    data object Backups : VaultFilter { override fun matches(i: VaultItem) = i is VaultItem.SavBackup }
    data class Tag(val tag: String) : VaultFilter { override fun matches(i: VaultItem) = tag in i.entry?.tags.orEmpty() }
}

@Composable
fun VaultFilterBar(current: VaultFilter, tags: List<String>, onPick: (VaultFilter) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("vaultFilters"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterTag(stringResource(R.string.vi_f_all), current == VaultFilter.All, { onPick(VaultFilter.All) })
        FilterTag(stringResource(R.string.vi_f_important), current == VaultFilter.Important, { onPick(VaultFilter.Important) })
        FilterTag(stringResource(R.string.vi_f_locked), current == VaultFilter.Locked, { onPick(VaultFilter.Locked) })
        FilterTag(stringResource(R.string.vi_f_states), current == VaultFilter.States, { onPick(VaultFilter.States) })
        FilterTag(stringResource(R.string.vi_f_backups), current == VaultFilter.Backups, { onPick(VaultFilter.Backups) })
        for (t in tags) FilterTag("#$t", current == VaultFilter.Tag(t), { onPick(VaultFilter.Tag(t)) })
    }
}

@Composable
private fun InfoField(value: String, onChange: (String) -> Unit, hint: String, single: Boolean, tag: String) {
    // the hint doubles as the field's accessible name (screen readers; device tests tap the field through it)
    Box(Modifier.semantics { contentDescription = hint }.fillMaxWidth().heightIn(min = if (single) 44.dp else 96.dp).clip(RoundedCornerShape(10.dp)).background(GaColors.Bg).border(1.dp, GaColors.Line, RoundedCornerShape(10.dp)).padding(10.dp)) {
        if (value.isEmpty()) Text(hint, color = GaColors.Faint, fontSize = 15.sp)
        BasicTextField(value, onChange, singleLine = single, textStyle = TextStyle(color = GaColors.Ink, fontSize = 15.sp), cursorBrush = SolidColor(GaColors.Accent), modifier = Modifier.fillMaxWidth().testTag(tag))
    }
}

/** Name, tags (separated by spaces or commas), note and the important flag of one save (E2-D). */
@Composable
fun VaultInfoEditor(entry: VaultEntry?, onSave: (String?, List<String>, String?, Boolean) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(entry?.name ?: "") }
    var tags by remember { mutableStateOf(entry?.tags.orEmpty().joinToString(" ")) }
    var note by remember { mutableStateOf(entry?.note ?: "") }
    var important by remember { mutableStateOf(entry?.important == true) }
    GaDialogFrame(
        stringResource(R.string.vi_edit_title),
        listOf(
            DialogButton(stringResource(R.string.cancel), tag = "vaultInfoCancel", onClick = onDismiss),
            DialogButton(stringResource(R.string.note_save), tag = "vaultInfoSave") {
                onSave(name.trim().ifEmpty { null }, tags.split(' ', ',', '，', '、').map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }, note.ifBlank { null }, important)
            },
        ),
        onDismiss = onDismiss, tag = "vaultInfoEditor",
    ) {
        InfoField(name, { name = it.take(80) }, stringResource(R.string.vi_name_hint), single = true, tag = "vaultInfoName")
        Spacer(Modifier.size(8.dp))
        InfoField(tags, { tags = it.take(400) }, stringResource(R.string.vi_tags_hint), single = true, tag = "vaultInfoTags")
        Spacer(Modifier.size(8.dp))
        InfoField(note, { note = it.take(2000) }, stringResource(R.string.vi_note_hint), single = false, tag = "vaultInfoNote")
        Box(Modifier.testTag("vaultInfoImportant")) { SwitchRow(stringResource(R.string.vi_important), null, important) { important = it } }
    }
}

// ---- timeline ----------------------------------------------------------------------------------------------------

private data class GameTimeline(val contentId: String, val title: String?, val entries: List<TimelineEntry>)

@Composable
private fun kindText(e: TimelineEntry): String = when (e.kind) {
    TimelineKind.SAVE_STATE -> stringResource(R.string.vi_k_state, e.slot ?: 0)
    TimelineKind.QUICK_SAVE -> stringResource(R.string.vl_slot_quick)
    TimelineKind.CONTINUE_POINT -> stringResource(R.string.vi_k_resume)
    TimelineKind.AUTO_BACKUP -> stringResource(R.string.vi_k_auto, e.source?.let { xyz.goosegba.arc.feature.saves.backupSourceText(it) } ?: "")
    TimelineKind.MANUAL_BACKUP -> stringResource(R.string.vi_k_manual)
    TimelineKind.RESTORE -> stringResource(R.string.vi_k_restore, e.id.removePrefix("backup:"))
    TimelineKind.OVERWRITTEN -> stringResource(R.string.vi_k_overwritten)
    TimelineKind.DELETED -> stringResource(R.string.vi_k_deleted)
}

/** "存档时间轴" (E2-D): every game's saves, backups, continue point and restores by time; gone saves are never loadable. */
@Composable
fun VaultTimelineScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val root = remember { xyz.goosegba.arc.feature.saves.gameDataRoot(ctx) }
    var games by remember { mutableStateOf<List<GameTimeline>?>(null) }
    var pick by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        games = withContext(Dispatchers.IO) {
            root.listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { dir ->
                val s = GameDataStore(root, dir.name)
                val entries = runCatching { s.timeline() }.getOrDefault(emptyList())
                if (entries.isEmpty()) return@mapNotNull null
                val title = StorageHub.core.knownGame(dir.name)?.title ?: entries.firstNotNullOfOrNull { (it.item as? VaultItem.State)?.header?.gameTitle }
                GameTimeline(dir.name, title, entries)
            }.sortedByDescending { g -> g.entries.firstOrNull()?.at ?: 0 }
        }
        if (pick == null) pick = games?.firstOrNull()?.contentId
    }
    VaultPage(stringResource(R.string.vt_timeline), "vaultTimeline", onBack) {
        val list = games
        // nothing to show while the saves are being read: no empty card
        if (list != null) item {
            TrayCard {
                if (list.isEmpty()) Text(stringResource(R.string.vi_tl_empty), color = GaColors.Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp).testTag("timelineEmpty"))
                else Row(Modifier.fillMaxWidth().padding(top = 3.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (g in list) FilterTag(gameNameOr(g.title, g.contentId), pick == g.contentId, { pick = g.contentId })
                }
            }
        }
        val g = games?.firstOrNull { it.contentId == pick }
        if (g != null) item {
            TrayCard(title = gameNameOr(g.title, g.contentId)) {
                for ((i, e) in g.entries.withIndex()) TimelineRow(e, last = i == g.entries.lastIndex)
            }
        }
    }
}

@Composable
private fun TimelineRow(e: TimelineEntry, last: Boolean) {
    val tag = "timeline:" + e.kind.name + ":" + e.at
    Row(Modifier.fillMaxWidth().testTag(tag)) {
        // rail: a dot per entry, hollow for history-only entries
        Column(Modifier.width(22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.padding(top = 5.dp).size(10.dp).clip(CircleShape).then(
                if (e.loadable) Modifier.background(if (e.item?.locked == true) GaColors.Accent else GaColors.Ink)
                else Modifier.border(1.5.dp, GaColors.Faint, CircleShape),
            ))
            if (!last) Box(Modifier.width(2.dp).heightIn(min = 38.dp).background(GaColors.Line))
        }
        Column(Modifier.weight(1f).padding(start = 8.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val name = e.item?.entry?.name
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (e.item?.entry?.important == true) Text("★", color = GaColors.Accent, fontSize = 13.sp)
                Text(name?.let { "$it · " + kindText(e) } ?: kindText(e), color = if (e.loadable) GaColors.Ink else GaColors.Muted, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            Text(backupDate(e.at), color = GaColors.Muted, fontSize = 12.sp)
            val status = when {
                e.kind == TimelineKind.RESTORE -> stringResource(R.string.vi_tl_restore_n, e.detail.toIntOrNull() ?: 0)
                !e.kind.loadable -> stringResource(R.string.vi_tl_gone)
                e.damaged -> stringResource(R.string.vi_tl_damaged)
                (e.item as? VaultItem.State)?.header?.core?.isTestCore == true -> stringResource(R.string.vl_testcore)
                else -> null
            }
            if (status != null) Text(status, color = GaColors.Muted, fontSize = 12.sp, modifier = Modifier.testTag("$tag:status"))
            if (e.item?.locked == true) Text(stringResource(R.string.vl_locked), color = GaColors.Accent, fontSize = 12.sp)
            e.item?.entry?.tags?.takeIf { it.isNotEmpty() }?.let { Text(it.joinToString("  ") { t -> "#$t" }, color = GaColors.Muted, fontSize = 12.sp) }
        }
    }
}
