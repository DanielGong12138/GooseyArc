// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.data.backup.BackupHub
import xyz.goosegba.arc.core.data.backup.BackupInfo
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.gameNameOr
import xyz.goosegba.arc.core.designsystem.GaDialog
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.designsystem.GaHintBar
import xyz.goosegba.arc.core.designsystem.PillButton
import xyz.goosegba.arc.core.designsystem.TrayCard
import xyz.goosegba.arc.core.gamedata.GameDataStore
import xyz.goosegba.arc.core.gamedata.SlotStore
import xyz.goosegba.arc.core.gamedata.VaultCheckStatus
import xyz.goosegba.arc.core.gamedata.VaultItem
import xyz.goosegba.arc.core.i18n.R
import java.io.File

/** One game's lockable saves on the vault page. */
private data class GameVault(val store: GameDataStore, val title: String?, val items: List<VaultItem>)

/** What the vault page asks the player to confirm. */
private sealed interface VaultAsk {
    data class UnlockItem(val g: GameVault, val item: VaultItem) : VaultAsk
    data class UnlockBackup(val info: BackupInfo) : VaultAsk
}

/** Loads every game that has a save state or SAV backup (private game data folders, nothing public is scanned). */
private fun loadGames(root: File): List<GameVault> =
    root.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }.mapNotNull { dir ->
        val store = GameDataStore(root, dir.name)
        val items = runCatching { store.vaultItems() }.getOrDefault(emptyList())
        if (items.isEmpty()) return@mapNotNull null
        val title = StorageHub.core.knownGame(dir.name)?.title ?: (items.firstOrNull { it is VaultItem.State } as? VaultItem.State)?.header?.gameTitle
        GameVault(store, title, items)
    }.sortedByDescending { g -> g.items.count { it.locked } }

@Composable
private fun slotText(slot: Int) = if (slot == SlotStore.QUICK) stringResource(R.string.vl_slot_quick) else stringResource(R.string.vl_slot_n, slot)

@Composable
private fun checkText(s: VaultCheckStatus) = when (s) {
    VaultCheckStatus.OK -> stringResource(R.string.vl_check_OK)
    VaultCheckStatus.CHANGED -> stringResource(R.string.vl_check_CHANGED)
    VaultCheckStatus.DAMAGED -> stringResource(R.string.vl_check_DAMAGED)
    VaultCheckStatus.MISSING -> stringResource(R.string.vl_check_MISSING)
}

@Composable
private fun LockChip(locked: Boolean) {
    Text(
        if (locked) stringResource(R.string.vl_locked) else stringResource(R.string.vl_unlocked),
        color = if (locked) GaColors.Bg else GaColors.Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(if (locked) GaColors.Ink else GaColors.Surface).padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
private fun VaultRow(tag: String, title: String, lines: List<String>, locked: Boolean, check: VaultCheckStatus?, onEdit: (() -> Unit)? = null, important: Boolean = false, thumb: ByteArray? = null, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        if (thumb != null) {
            xyz.goosegba.arc.feature.saves.SlotWell(xyz.goosegba.arc.feature.saves.rememberThumb(thumb), 60.dp, 40.dp, radius = 6.dp)
            androidx.compose.foundation.layout.Spacer(Modifier.padding(start = 10.dp))
        }
        Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (important) Text("★", color = GaColors.Accent, fontSize = 14.sp, modifier = Modifier.testTag("$tag:important"))
                Text(title, color = GaColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                LockChip(locked)
            }
            for (l in lines) Text(l, color = GaColors.Muted, fontSize = 12.sp)
            if (check != null) Text(checkText(check), color = if (check == VaultCheckStatus.OK) GaColors.Muted else GaColors.Ink, fontSize = 12.sp, fontWeight = if (check == VaultCheckStatus.OK) FontWeight.Normal else FontWeight.Bold, modifier = Modifier.testTag("$tag:check"))
        }
        // D-133 UI-D15: lock / edit side by side, centred on the row (stacked they did not line up with the text)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            PillButton(if (locked) stringResource(R.string.vl_unlock) else stringResource(R.string.vl_lock), onToggle, modifier = Modifier.testTag("$tag:toggle"))
            if (onEdit != null) PillButton(stringResource(R.string.vi_edit), onEdit, modifier = Modifier.testTag("$tag:edit"))
        }
    }
}

/** "存档保险箱" (E2-C): lock important save states, SAV backups and full backups; check the locked ones. */
@Composable
fun VaultLocksScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val root = remember { xyz.goosegba.arc.feature.saves.gameDataRoot(ctx) }
    var refresh by remember { mutableIntStateOf(0) }
    var games by remember { mutableStateOf<List<GameVault>?>(null) }
    var fulls by remember { mutableStateOf<List<BackupInfo>>(emptyList()) }
    var lockedFull by remember { mutableStateOf<Set<String>>(emptySet()) }
    var checks by remember { mutableStateOf<Map<String, VaultCheckStatus>?>(null) }
    var checking by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<VaultAsk?>(null) }
    var hint by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf<VaultFilter>(VaultFilter.All) }
    var editing by remember { mutableStateOf<Pair<GameVault, VaultItem>?>(null) }
    val lockFailed = stringResource(R.string.vl_lock_failed)
    val checkDoneFmt = stringResource(R.string.vl_check_done)

    LaunchedEffect(refresh) {
        withContext(Dispatchers.IO) {
            games = loadGames(root)
            fulls = BackupHub.list()
            lockedFull = BackupHub.vault.lockedIds()
        }
    }

    VaultPage(stringResource(R.string.vt_locks), "vaultLocks", onBack, overlay = {
        when (val a = ask) {
            null -> Unit
            is VaultAsk.UnlockItem -> GaDialog(stringResource(R.string.vl_unlock_title), stringResource(R.string.vl_unlock_text), stringResource(R.string.vl_unlock), {
                ask = null; scope.launch { withContext(Dispatchers.IO) { a.g.store.unlock(a.item) }; checks = null; refresh++ }
            }, stringResource(R.string.cancel), { ask = null }, danger = true)
            is VaultAsk.UnlockBackup -> GaDialog(stringResource(R.string.vl_unlock_title), stringResource(R.string.vl_unlock_text), stringResource(R.string.vl_unlock), {
                ask = null; scope.launch { withContext(Dispatchers.IO) { BackupHub.unlock(a.info) }; checks = null; refresh++ }
            }, stringResource(R.string.cancel), { ask = null }, danger = true)
        }
        editing?.let { (g, item) ->
            VaultInfoEditor(item.entry, onSave = { name, tags, note, important ->
                editing = null
                scope.launch { withContext(Dispatchers.IO) { g.store.vault.setInfo(item.id, name, tags, note, important) }; refresh++ }
            }, onDismiss = { editing = null })
        }
        if (checking) GaDialogFrame(stringResource(R.string.vl_check), emptyList(), onDismiss = {}, tag = "vaultChecking") { Text(stringResource(R.string.vl_checking), color = GaColors.Ink) }
        GaHintBar(hint, { hint = null }, Modifier.testTag("vaultHint"))
    }) {
        item {
            TrayCard {
                Text(stringResource(R.string.vt_locks_desc), color = GaColors.Ink, fontSize = 13.sp, lineHeight = 19.sp)
                Row(Modifier.padding(top = 10.dp)) {
                    PillButton(stringResource(R.string.vl_check), {
                        checking = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                val m = HashMap<String, VaultCheckStatus>()
                                for (g in loadGames(root)) for (c in g.store.checkLocked()) m[g.store.contentId + "/" + c.entry.id] = c.status
                                for ((e, s) in BackupHub.checkLocked(BackupHub.list())) m["full/" + e.id] = s
                                m
                            }
                            checks = result; checking = false
                            hint = checkDoneFmt.format(result.size, result.values.count { it == VaultCheckStatus.OK }, result.values.count { it != VaultCheckStatus.OK })
                        }
                    }, modifier = Modifier.testTag("vaultCheck"))
                }
            }
        }
        item {
            val allTags = games.orEmpty().flatMap { g -> g.items.flatMap { it.entry?.tags.orEmpty() } }.distinct().sorted()
            VaultFilterBar(filter, allTags) { filter = it }
        }
        item {
            TrayCard(title = stringResource(R.string.vl_games)) {
                val list = games?.map { g -> g.copy(items = g.items.filter { filter.matches(it) }) }?.filter { it.items.isNotEmpty() || filter == VaultFilter.All }
                if (list != null && list.isEmpty()) Text(stringResource(R.string.vl_empty), color = GaColors.Muted, fontSize = 13.sp, modifier = Modifier.testTag("vaultEmpty"))
                list?.forEach { g ->
                    Text(gameNameOr(g.title, g.store.contentId), color = GaColors.Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp))
                    for (item in g.items) {
                        val tag = "vaultItem:" + g.store.contentId + ":" + when (item) { is VaultItem.State -> "slot" + item.slot; is VaultItem.SavBackup -> item.backup.file.name }
                        val (title, lines) = when (item) {
                            is VaultItem.State -> slotText(item.slot) to listOfNotNull(
                                backupDate(item.header.updatedAt),
                                if (item.header.core.isTestCore) stringResource(R.string.vl_testcore) else null,
                            )
                            is VaultItem.SavBackup -> stringResource(R.string.vl_sav_backup) to listOf(backupDate(item.backup.createdAt))
                        }
                        val e = item.entry
                        val shownTitle = e?.name?.let { "$it · $title" } ?: title
                        val infoLines = listOfNotNull(
                            e?.tags?.takeIf { it.isNotEmpty() }?.joinToString("  ") { "#$it" },
                            e?.note?.let { n -> n.lineSequence().first().take(60) + if (n.length > 60 || n.contains('\n')) "…" else "" },
                        )
                        VaultRow(tag, shownTitle, lines + infoLines, item.locked, checks?.get(g.store.contentId + "/" + item.id),
                            onEdit = { editing = g to item }, important = e?.important == true,
                            thumb = (item as? VaultItem.State)?.thumbnail) {
                            if (item.locked) ask = VaultAsk.UnlockItem(g, item)
                            else scope.launch { withContext(Dispatchers.IO) { g.store.lock(item) }; checks = null; refresh++ }
                        }
                    }
                    // locked saves that are gone are shown, never as loadable
                    checks?.filter { (k, v) -> k.startsWith(g.store.contentId + "/") && v == VaultCheckStatus.MISSING }?.keys?.forEach { k ->
                        Text(stringResource(R.string.vl_missing_item, k.substringAfter('/')), color = GaColors.Ink, fontSize = 12.sp)
                    }
                }
            }
        }
        item {
            TrayCard(title = stringResource(R.string.vl_full)) {
                if (fulls.isEmpty()) Text(stringResource(R.string.vl_full_empty), color = GaColors.Muted, fontSize = 13.sp)
                for (b in fulls) {
                    val id = xyz.goosegba.arc.core.gamedata.VaultStore.backupId(b.name)
                    val locked = id in lockedFull
                    VaultRow("vaultFull:" + b.name, b.name, listOf(backupDate(b.modified)), locked, checks?.get("full/$id")) {
                        if (locked) ask = VaultAsk.UnlockBackup(b)
                        else scope.launch { val ok = BackupHub.lock(b); if (!ok) hint = lockFailed; checks = null; refresh++ }
                    }
                }
            }
        }
    }
}
