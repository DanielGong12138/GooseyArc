// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.saves

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.designsystem.GaBottomSheet
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialog
import xyz.goosegba.arc.core.designsystem.SheetAction
import xyz.goosegba.arc.core.gamedata.Backup
import xyz.goosegba.arc.core.gamedata.BackupHealth
import xyz.goosegba.arc.core.gamedata.BackupResult
import xyz.goosegba.arc.core.gamedata.BackupSource
import xyz.goosegba.arc.core.gamedata.GameDataStore
import xyz.goosegba.arc.core.gamedata.GbaDetected
import xyz.goosegba.arc.core.gamedata.GbaSaveType
import xyz.goosegba.arc.core.gamedata.PrefsStore
import xyz.goosegba.arc.core.gamedata.RestoreResult
import xyz.goosegba.arc.core.gamedata.SavImport
import xyz.goosegba.arc.core.gamedata.SavRules
import xyz.goosegba.arc.core.gamedata.SlotImport
import xyz.goosegba.arc.core.gamedata.SlotInfo
import xyz.goosegba.arc.core.gamedata.SlotStore
import xyz.goosegba.arc.core.gamedata.StateCompat
import xyz.goosegba.arc.core.gamedata.StateContainer
import xyz.goosegba.arc.core.gamedata.StateDecode
import xyz.goosegba.arc.core.gamedata.StateProblem
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Platform
import java.io.File

/** The game whose saves a sheet shows. [romSource] is a file path or a content URI (for GBA save-type detection). */
data class SaveTarget(val contentId: String, val title: String, val platform: Platform, val romSource: String?, val data: GameDataStore)

fun gameDataRoot(ctx: Context) = File(ctx.filesDir, "gamedata")
fun gameData(ctx: Context, contentId: String) = GameDataStore(gameDataRoot(ctx), contentId)

/** Internal save buffer size used when importing a SAV before the core reported one (SAVE_SPEC §2.3). */
fun defaultSavSize(p: Platform): Int = when (p.filterGroup) {
    Platform.GBA -> if (p == Platform.GBA_EXTENDED) 512 * 1024 else 128 * 1024
    Platform.NDS -> 512 * 1024
    else -> 32 * 1024
}

// ---- texts --------------------------------------------------------------------------------------------

@Composable
fun problemText(p: StateProblem?): String = stringResource(
    when (p) {
        StateProblem.NOT_A_STATE -> R.string.sv_p_not_state
        StateProblem.UNSUPPORTED_FORMAT -> R.string.sv_p_format
        StateProblem.TRUNCATED -> R.string.sv_p_truncated
        StateProblem.CHECKSUM -> R.string.sv_p_checksum
        StateProblem.TOO_LARGE -> R.string.sv_p_too_large
        StateProblem.BAD_HEADER, null -> R.string.sv_p_bad_header
    },
)

@Composable
fun compatText(c: StateCompat, currentTitle: String): String = when (c) {
    is StateCompat.OtherGame -> stringResource(R.string.sv_c_other_game, c.title, currentTitle)
    is StateCompat.OtherCore -> stringResource(R.string.sv_c_other_core, c.coreName)
    is StateCompat.OtherCoreVersion -> stringResource(R.string.sv_c_other_version, c.version)
    is StateCompat.OtherPlatform -> stringResource(R.string.sv_c_other_platform, c.platform.shortName)
    StateCompat.Ok -> ""
}

@Composable
fun backupSourceText(s: BackupSource): String = stringResource(
    when (s) {
        BackupSource.START -> R.string.sv_b_start
        BackupSource.MANUAL -> R.string.sv_b_manual
        BackupSource.BEFORE_RESTORE -> R.string.sv_b_before_restore
        BackupSource.BEFORE_IMPORT -> R.string.sv_b_before_import
        BackupSource.BEFORE_DELETE -> R.string.sv_b_before_delete
        BackupSource.BEFORE_TYPE_CHANGE -> R.string.sv_b_before_type
        BackupSource.BEFORE_STATE_LOAD -> R.string.sv_b_before_state_load
        BackupSource.LEGACY -> R.string.sv_b_legacy
        BackupSource.RECOVERED -> R.string.sv_b_recovered
    },
)

@Composable
fun gbaTypeText(t: GbaSaveType): String = stringResource(
    when (t) {
        GbaSaveType.AUTO -> R.string.sv_t_auto
        GbaSaveType.SRAM_32K -> R.string.sv_t_sram32
        GbaSaveType.FLASH_64K -> R.string.sv_t_flash64
        GbaSaveType.FLASH_128K -> R.string.sv_t_flash128
        GbaSaveType.EEPROM_8K -> R.string.sv_t_eeprom8k
        GbaSaveType.EEPROM_512 -> R.string.sv_t_eeprom512
        GbaSaveType.SRAM_64K -> R.string.sv_t_sram64
    },
)

/** Reads the ROM once to find the public save-library id string (F-SAV-06). */
suspend fun detectGbaSaveType(ctx: Context, source: String?): GbaDetected = withContext(Dispatchers.IO) {
    if (source == null) return@withContext GbaDetected.NONE
    runCatching {
        val stream = if (source.startsWith("content:") || source.startsWith("file:")) ctx.contentResolver.openInputStream(Uri.parse(source)) else File(source).inputStream()
        stream?.use { s -> SavRules.detectGba(s.readBytes()) } ?: GbaDetected.NONE
    }.getOrDefault(GbaDetected.NONE)
}

/** File work on the I/O pool, after any background save of a game that was just left (SaveWriteGate). */
private suspend fun io(block: () -> Unit) = withContext(Dispatchers.IO) { SaveWriteGate.awaitAll(); block() }

// ---- save manager -------------------------------------------------------------------------------------

/**
 * "存档管理" (F-SAV-03, S06-08 ~ S06-13): in-game save, backups, continue point, save states, clear all.
 * [running] = opened from the pause menu: restoring and deleting the SAV are refused there, and a manual
 * backup first waits for [flushSav] (SAVE_SPEC §6.2 ⑦⑧).
 */
@Composable
fun SaveManagerSheet(
    t: SaveTarget,
    running: Boolean,
    flushSav: (suspend () -> Boolean)?,
    onChanged: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var hint by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<Confirm?>(null) }
    var savSize by remember { mutableStateOf<Long?>(null) }
    var savTime by remember { mutableStateOf<Long?>(null) }
    var backups by remember { mutableStateOf<List<Backup>>(emptyList()) }
    var slots by remember { mutableStateOf<List<SlotInfo>>(emptyList()) }
    var vault by remember { mutableStateOf<Map<String, xyz.goosegba.arc.core.gamedata.VaultEntry>>(emptyMap()) }
    var resumeTime by remember { mutableStateOf<Long?>(null) }
    var resumeThumb by remember { mutableStateOf<ByteArray?>(null) }
    LaunchedEffect(version) {
        io {
            savSize = t.data.sav.size(); savTime = t.data.sav.lastModified()
            backups = t.data.backups.list()
            slots = t.data.slots.list()
            vault = t.data.vault.all()
            val r = t.data.resume.read() as? StateDecode.Ok
            resumeTime = r?.file?.header?.updatedAt ?: t.data.resume.file.takeIf { it.isFile }?.lastModified()
            resumeThumb = r?.file?.thumbnail
        }
    }
    fun refresh() { version++; onChanged() }

    val msg = SaveMessages.rememberAll()
    val exportSav = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) scope.launch {
            val ok = io2 {
                val bytes = t.data.sav.read() ?: return@io2 false
                val type = GbaSaveType.parse(t.data.prefs[PrefsStore.GBA_SAVE_TYPE])
                val out = SavRules.exportBytes(bytes, t.platform, t.data.sav.reportedSize(), type, if (t.platform.filterGroup == Platform.GBA) detectGbaSaveType(ctx, t.romSource) else GbaDetected.NONE)
                ctx.contentResolver.openOutputStream(uri)?.use { it.write(out) } != null
            }
            hint = if (ok) msg.exported else msg.exportFailed
        }
    }

    val savLabel = stringResource(R.string.sv_sav)
    GaBottomSheet(
        stringResource(R.string.sv_manage_title), stringResource(R.string.sv_manage_sub, t.title), emptyList(), onDismiss,
        tag = "saveManager", hint = hint, onHintGone = { hint = null },
    ) {
        SectionTitle(stringResource(R.string.sv_sec_sav))
        if (savSize != null) {
            SaveRow({ SavMark() }, savLabel, "${sizeText(savSize!!)} · ${timeLong(savTime ?: 0)}", listOf(
                RowButton(stringResource(R.string.sv_export), tag = "smExportSav") { exportSav.launch("${t.title}.sav") },
                RowButton(stringResource(R.string.sv_delete), danger = true, tag = "smDeleteSav") {
                    if (running) hint = msg.deleteSavRunning else confirm = Confirm.DeleteSav
                },
            ), tag = "smSav")
        } else {
            Text(stringResource(R.string.sv_no_sav), fontSize = 13.sp, color = GaColors.Faint, modifier = Modifier.padding(vertical = 6.dp))
        }

        SectionTitle(stringResource(R.string.sv_sec_backups))
        SaveRow({ SavMark() }, stringResource(R.string.sv_backup_now), null, listOf(
            RowButton(stringResource(R.string.sv_backup), tag = "smBackupNow") {
                scope.launch {
                    if (flushSav != null && !flushSav()) { hint = msg.stillSaving; return@launch }
                    val r = io2 { t.data.backups.create(t.data.sav.read(), BackupSource.MANUAL) }
                    hint = when (r) {
                        is BackupResult.Created -> msg.backedUp
                        is BackupResult.SameAsExisting -> if (r.markedManual) msg.sameMarked else msg.sameExists
                        BackupResult.ManualFull -> msg.manualFull
                        BackupResult.NothingToBackUp -> msg.noSav
                        is BackupResult.Failed -> msg.backupFailed
                    }
                    refresh()
                }
            },
        ), tag = "smBackupRow")
        if (backups.isEmpty()) {
            Text(stringResource(R.string.sv_no_backups), fontSize = 13.sp, color = GaColors.Faint, modifier = Modifier.padding(vertical = 6.dp).testTag("smNoBackups"))
        }
        backups.forEachIndexed { i, b ->
            val warn = when (b.health) {
                BackupHealth.CORRUPT -> stringResource(R.string.sv_b_corrupt)
                BackupHealth.UNVERIFIED -> stringResource(R.string.sv_b_unverified)
                BackupHealth.OK -> null
            }
            SaveRow({ SavMark() }, backupSourceText(b.source), "${timeLong(b.createdAt)} · ${sizeText(b.size)} · SHA-256 ${b.sha256.take(8)}", listOf(
                RowButton(stringResource(R.string.sv_restore), enabled = b.health != BackupHealth.CORRUPT, tag = "smRestore$i") {
                    if (running) hint = msg.restoreRunning else confirm = Confirm.Restore(b)
                },
                RowButton(stringResource(R.string.sv_delete), danger = true, tag = "smDelBackup$i") { confirm = Confirm.DeleteBackup(b) },
            ), tag = "smBackup$i", warn = warn)
        }

        SectionTitle(stringResource(R.string.sv_sec_resume))
        if (resumeTime != null) {
            val thumb = rememberThumb(resumeThumb)
            SaveRow({ SlotWell(thumb, 60.dp, 40.dp, radius = 6.dp) }, stringResource(R.string.sv_resume), timeLong(resumeTime!!), listOf(
                RowButton(stringResource(R.string.sv_delete), danger = true, tag = "smDelResume") { confirm = Confirm.DeleteResume },
            ), tag = "smResume")
        } else {
            Text(stringResource(R.string.sv_no_resume), fontSize = 13.sp, color = GaColors.Faint, modifier = Modifier.padding(vertical = 6.dp))
        }

        SectionTitle(stringResource(R.string.sv_sec_states))
        val saved = slots.filter { it.state != null || it.problem != null }
        if (saved.isEmpty()) Text(stringResource(R.string.sv_no_states), fontSize = 13.sp, color = GaColors.Faint, modifier = Modifier.padding(vertical = 6.dp))
        val order = t.data.slots.displayOrder(slots)
        for (s in order.mapNotNull { id -> saved.firstOrNull { it.slot == id } }) {
            val thumb = rememberThumb(s.thumbnail)
            val detail = s.state?.let { h -> vaultPrefix(vault[h.stableId]) + timeLong(h.updatedAt) + if (h.core.isTestCore) " · " + stringResource(R.string.sv_mock_mark) else "" } ?: problemText(s.problem)
            SaveRow({ SlotWell(thumb, 60.dp, 40.dp, radius = 6.dp) }, slotName(s.slot, list = true), detail, listOf(
                RowButton(stringResource(R.string.sv_delete), danger = true, tag = "smDelSlot${s.slot}") { confirm = Confirm.DeleteSlot(s.slot) },
            ), tag = "smSlot${s.slot}")
        }

        Hairline()
        SaveRow({ Text("⊘", fontSize = 18.sp, color = GaColors.Danger) }, stringResource(R.string.sv_clear_all), null, listOf(
            RowButton(stringResource(R.string.sv_clear), danger = true, tag = "smClearAll") { if (running) hint = msg.deleteSavRunning else confirm = Confirm.ClearAll },
        ))
    }

    val slotNames = (0 until SlotStore.COUNT).map { slotName(it, list = true) }
    when (val c = confirm) {
        null -> Unit
        Confirm.DeleteSav -> GaDialog(stringResource(R.string.sv_q_delete_sav), stringResource(R.string.sv_q_delete_sav_text), stringResource(R.string.sv_delete), {
            confirm = null
            scope.launch {
                val r = io2 { t.data.backups.create(t.data.sav.read(), BackupSource.BEFORE_DELETE) }
                if (r is BackupResult.Failed) { hint = msg.backupFailed; return@launch }
                io { t.data.sav.delete(); t.data.resume.delete() }
                hint = msg.deleted; refresh()
            }
        }, stringResource(R.string.sv_cancel), { confirm = null }, danger = true)
        is Confirm.Restore -> GaDialog(stringResource(R.string.sv_q_restore), stringResource(R.string.sv_q_restore_text, backupSourceText(c.b.source), timeLong(c.b.createdAt)), stringResource(R.string.sv_restore), {
            confirm = null
            scope.launch {
                val r = io2 { t.data.backups.restore(c.b, t.data.sav, gameRunning = running).also { if (it == RestoreResult.Restored) t.data.resume.delete() } }
                hint = when (r) {
                    RestoreResult.Restored -> msg.restored
                    RestoreResult.GameRunning -> msg.restoreRunning
                    RestoreResult.Corrupt -> msg.corrupt
                    is RestoreResult.ProtectFailed -> msg.protectFailed
                    is RestoreResult.Failed -> msg.restoreFailed
                }
                refresh()
            }
        }, stringResource(R.string.sv_cancel), { confirm = null })
        is Confirm.DeleteBackup -> GaDialog(stringResource(R.string.sv_q_delete_backup), stringResource(R.string.sv_q_cannot_undo), stringResource(R.string.sv_delete), {
            confirm = null; scope.launch { if (!io2 { t.data.backups.delete(c.b) }) hint = msg.locked; refresh() }
        }, stringResource(R.string.sv_cancel), { confirm = null }, danger = true)
        Confirm.DeleteResume -> GaDialog(stringResource(R.string.sv_q_delete_resume), stringResource(R.string.sv_q_delete_resume_text), stringResource(R.string.sv_delete), {
            confirm = null; scope.launch { io { t.data.resume.delete() }; refresh() }
        }, stringResource(R.string.sv_cancel), { confirm = null }, danger = true)
        is Confirm.DeleteSlot -> GaDialog(stringResource(R.string.sv_q_delete_slot, slotNames[c.slot]), stringResource(R.string.sv_q_delete_slot_text), stringResource(R.string.sv_delete), {
            confirm = null; scope.launch { if (!io2 { t.data.slots.delete(c.slot) }) hint = msg.locked; refresh() }
        }, stringResource(R.string.sv_cancel), { confirm = null }, danger = true)
        Confirm.ClearAll -> GaDialog(stringResource(R.string.sv_q_clear_all), stringResource(R.string.sv_q_clear_all_text), stringResource(R.string.sv_clear), {
            confirm = null; scope.launch { val kept = io2 { t.data.clearSaves() }; hint = if (kept > 0) msg.clearedKept.format(kept) else msg.cleared; refresh() }
        }, stringResource(R.string.sv_cancel), { confirm = null }, danger = true)
        else -> Unit
    }
}

/** E2-D: "★ 名称 · 🔒 " before a slot's time when the save has vault info; the 10-slot layout itself is unchanged. */
@Composable
private fun vaultPrefix(e: xyz.goosegba.arc.core.gamedata.VaultEntry?): String {
    if (e == null) return ""
    val parts = listOfNotNull(
        e.name?.let { (if (e.important) "★ " else "") + it } ?: if (e.important) "★" else null,
        if (e.locked) stringResource(R.string.vl_locked) else null,
    )
    return if (parts.isEmpty()) "" else parts.joinToString(" · ") + " · "
}

private suspend fun <T> io2(block: suspend () -> T): T = withContext(Dispatchers.IO) { SaveWriteGate.awaitAll(); block() }

private sealed interface Confirm {
    data object DeleteSav : Confirm
    data class Restore(val b: Backup) : Confirm
    data class DeleteBackup(val b: Backup) : Confirm
    data object DeleteResume : Confirm
    data class DeleteSlot(val slot: Int) : Confirm
    data object ClearAll : Confirm
    data class ImportSlot(val slot: Int, val bytes: ByteArray) : Confirm
    data class LoadAfterImport(val slot: Int) : Confirm
    data class ImportSav(val data: ByteArray) : Confirm
}

/** Pre-resolved message strings (needed from coroutines). */
class SaveMessages(
    val exported: String, val exportFailed: String, val deleteSavRunning: String, val stillSaving: String, val backedUp: String,
    val sameMarked: String, val sameExists: String, val manualFull: String, val noSav: String, val backupFailed: String,
    val restoreRunning: String, val restored: String, val corrupt: String, val protectFailed: String, val restoreFailed: String,
    val deleted: String, val cleared: String, val imported: String, val importFailedSpace: String, val importFailed: String,
    val locked: String, val clearedKept: String,
) {
    companion object {
        @Composable
        fun rememberAll() = SaveMessages(
            stringResource(R.string.sv_m_exported), stringResource(R.string.sv_m_export_failed), stringResource(R.string.sv_m_delete_sav_running),
            stringResource(R.string.sv_m_still_saving), stringResource(R.string.sv_m_backed_up), stringResource(R.string.sv_m_same_marked),
            stringResource(R.string.sv_m_same_exists), stringResource(R.string.sv_m_manual_full), stringResource(R.string.sv_m_no_sav),
            stringResource(R.string.sv_m_backup_failed), stringResource(R.string.sv_m_restore_running), stringResource(R.string.sv_m_restored),
            stringResource(R.string.sv_m_corrupt), stringResource(R.string.sv_m_protect_failed), stringResource(R.string.sv_m_restore_failed),
            stringResource(R.string.sv_m_deleted), stringResource(R.string.sv_m_cleared), stringResource(R.string.sv_m_imported),
            stringResource(R.string.sv_m_import_failed_space), stringResource(R.string.sv_m_import_failed),
            stringResource(R.string.sv_m_locked), stringResource(R.string.sv_m_cleared_kept),
        )
    }
}

// ---- library: save-state list (S06-07) ----------------------------------------------------------------

/**
 * "即时存档" from the game menu (F-SLOT-02 / F-SLOT-04, S06-07): every slot with 读取 / 导出 / 导入,
 * long-press drag to re-order. 读取 opens the game straight into that slot.
 */
@Composable
fun SlotListSheet(t: SaveTarget, onPlaySlot: (Int) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var slots by remember { mutableStateOf<List<SlotInfo>>(emptyList()) }
    var vault by remember { mutableStateOf<Map<String, xyz.goosegba.arc.core.gamedata.VaultEntry>>(emptyMap()) }
    var order by remember { mutableStateOf((0 until SlotStore.COUNT).toList()) }
    var hint by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<Confirm?>(null) }
    var exportSlot by remember { mutableIntStateOf(0) }
    var importSlot by remember { mutableIntStateOf(0) }
    LaunchedEffect(version) { io { slots = t.data.slots.list(); vault = t.data.vault.all(); order = t.data.slots.displayOrder(slots) } }
    val msg = SaveMessages.rememberAll()
    val otherGameFmt = stringResource(R.string.sv_c_other_game)
    val invalidPrefix = stringResource(R.string.sv_m_import_invalid)
    val problems = StateProblem.entries.associateWith { problemText(it) }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) scope.launch {
            val ok = io2 { t.data.slots.exportBytes(exportSlot)?.let { b -> ctx.contentResolver.openOutputStream(uri)?.use { it.write(b) } != null } ?: false }
            hint = if (ok) msg.exported else msg.exportFailed
        }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val bytes = io2 {
                ctx.contentResolver.openInputStream(uri)?.use { s ->
                    val buf = s.readNBytesCompat(StateContainer.MAX_BYTES + 1)
                    buf
                }
            }
            when {
                bytes == null -> hint = msg.importFailed
                else -> when (val d = StateContainer.decode(bytes)) {
                    is StateDecode.Invalid -> hint = "$invalidPrefix${problems[d.problem]}"
                    is StateDecode.Ok -> when {
                        d.file.header.contentId != t.contentId -> hint = otherGameFmt.format(d.file.header.gameTitle, t.title)
                        t.romSource != null && !xyz.goosegba.arc.core.gamedata.SaveRecognition.compatibleSnapshot(
                            d.file, t.contentId, t.platform, xyz.goosegba.arc.core.data.backup.BackupHub.currentInstallCore(t.platform)
                        ) -> hint = ctx.getString(xyz.goosegba.arc.feature.saves.R.string.mg_core)
                        slots.getOrNull(importSlot)?.let { it.state != null || it.problem != null } != false -> confirm = Confirm.ImportSlot(importSlot, bytes)
                        else -> doImport(t, importSlot, bytes, msg, otherGameFmt, invalidPrefix, problems) { h, loadAsk -> hint = h; version++; if (loadAsk) confirm = Confirm.LoadAfterImport(importSlot) }
                    }
                }
            }
        }
    }
    val names = (0 until SlotStore.COUNT).map { slotName(it, list = true) }
    val emptyText = stringResource(R.string.sv_empty)
    val mockMark = stringResource(R.string.sv_mock_mark)

    GaBottomSheet(stringResource(R.string.sv_states_title), null, emptyList(), onDismiss, tag = "slotList", hint = hint, onHintGone = { hint = null }) { close ->
        val scroll = rememberScrollState()
        ReorderableStrip(order, 64.dp, vertical = true, scroll = scroll, onDrop = { o -> order = o; scope.launch { io { t.data.slots.setOrder(o) } } }) { id, lifted ->
            val s = slots.firstOrNull { it.slot == id }
            val thumb = rememberThumb(s?.thumbnail)
            Box(Modifier.fillMaxWidth().height(64.dp).then(if (lifted) Modifier.padding(0.dp) else Modifier)) {
                SaveRow({ SlotWell(thumb, 60.dp, 40.dp, radius = 6.dp) }, names[id],
                    s?.state?.let { h -> vaultPrefix(vault[h.stableId]) + timeLong(h.updatedAt) + if (h.core.isTestCore) " · $mockMark" else "" } ?: s?.problem?.let { problems[it] } ?: emptyText,
                    buildList {
                        if (s?.state != null) {
                            add(RowButton(stringResource(R.string.sv_load), tag = "slRead$id", accent = true) { close { onPlaySlot(id) } })
                            add(RowButton(stringResource(R.string.sv_export), tag = "slExport$id") { exportSlot = id; export.launch("${t.title}_${names[id]}_${stampForFile(s.state!!.updatedAt)}.${StateContainer.EXTENSION}") })
                        }
                        add(RowButton(stringResource(R.string.sv_import), tag = "slImport$id") { importSlot = id; import.launch(arrayOf("*/*")) })
                    }, tag = "slRow$id")
            }
        }
    }

    when (val c = confirm) {
        is Confirm.ImportSlot -> GaDialog(stringResource(R.string.sv_q_replace_slot, names[c.slot]), stringResource(R.string.sv_q_others_kept), stringResource(R.string.sv_replace), {
            confirm = null
            scope.launch { doImport(t, c.slot, c.bytes, msg, otherGameFmt, invalidPrefix, problems) { h, loadAsk -> hint = h; version++; if (loadAsk) confirm = Confirm.LoadAfterImport(c.slot) } }
        }, stringResource(R.string.sv_cancel), { confirm = null })
        is Confirm.LoadAfterImport -> GaDialog(stringResource(R.string.sv_q_load_now), stringResource(R.string.sv_q_load_now_text, names[c.slot]), stringResource(R.string.sv_load_and_play), {
            confirm = null; onDismiss(); onPlaySlot(c.slot)
        }, stringResource(R.string.sv_later), { confirm = null })
        else -> Unit
    }
}

private suspend fun doImport(
    t: SaveTarget, slot: Int, bytes: ByteArray, msg: SaveMessages, otherGameFmt: String, invalidPrefix: String,
    problems: Map<StateProblem, String>, done: (String, Boolean) -> Unit,
) {
    when (val r = io2 { t.data.slots.import(slot, bytes) }) {
        is SlotImport.Ok -> done(msg.imported, true)
        is SlotImport.OtherGame -> done(otherGameFmt.format(r.title, t.title), false)
        is SlotImport.Invalid -> done("$invalidPrefix${problems[r.problem]}", false)
        is SlotImport.Failed -> done(if (r.noSpace) msg.importFailedSpace else msg.importFailed, false)
        SlotImport.Locked -> done(msg.locked, false)
    }
}

/** Reads at most [limit] bytes (enough to tell "too large" from a valid file). */
fun java.io.InputStream.readNBytesCompat(limit: Long): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    var total = 0L
    while (total < limit) {
        val n = read(buf, 0, minOf(buf.size.toLong(), limit - total).toInt())
        if (n < 0) break
        out.write(buf, 0, n); total += n
    }
    return out.toByteArray()
}

// ---- library: import SAV (F-SAV-05) --------------------------------------------------------------------

/**
 * "导入 SAV 存档": pick a file → size rules (SAVE_SPEC §3.2) → confirm "将所选存档导入「游戏名」并进入游戏？"
 * → back up the current SAV ("导入前") → atomic write → drop the continue point → [onImported] starts the game.
 */
@Composable
fun SavImportFlow(t: SaveTarget, onImported: () -> Unit, onDone: (String?) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Pair<ByteArray, String?>?>(null) }
    var started by remember { mutableStateOf(false) }
    val msg = SaveMessages.rememberAll()
    val notSave = stringResource(R.string.sv_m_not_sav)
    val sizeFmt = stringResource(R.string.sv_m_sav_size)
    val empty = stringResource(R.string.sv_m_sav_empty)
    val ambiguous = stringResource(R.string.sv_m_sav_ambiguous)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) { onDone(null); return@rememberLauncherForActivityResult }
        scope.launch {
            val (r, coreId) = io2 {
                try {
                    // The same registry as game launch. Demo cards have no real ROM or cartridge owner.
                    val owner = t.romSource?.let {
                        val ref = StorageHub.gameRef(t.contentId) ?: return@io2 null
                        if (ref.coreTestOnly) null else ref.coreId.ifBlank { return@io2 null }
                    }
                    val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readNBytesCompat(SavRules.MAX_SAV_BYTES + 1) }
                        ?: return@io2 null
                    val nds = t.platform.filterGroup == Platform.NDS
                    val size = t.data.importSavSize(owner, nds)
                    val result = when {
                        t.platform == Platform.FC -> SavRules.importFcBytes(bytes, size.takeIf { owner == "fc" })
                        nds -> SavRules.importNdsBytes(bytes, size)
                        else -> SavRules.importBytes(bytes, size ?: defaultSavSize(t.platform))
                    }
                    result to owner
                } catch (_: java.io.IOException) {
                    null
                } catch (_: SecurityException) {
                    null
                }
            } ?: run { onDone(msg.importFailed); return@launch }
            when (r) {
                is SavImport.Ok -> pending = r.data to coreId
                is SavImport.Rejected -> onDone(
                    when (r.reason) {
                        SavImport.Reason.NOT_A_SAVE -> notSave
                        SavImport.Reason.EMPTY -> empty
                        SavImport.Reason.SIZE_MISMATCH -> sizeFmt.format(r.fileBytes / 1024, r.gameBytes / 1024)
                        SavImport.Reason.AMBIGUOUS -> ambiguous.format(r.fileBytes)
                    },
                )
            }
        }
    }
    LaunchedEffect(Unit) { if (!started) { started = true; picker.launch(arrayOf("*/*")) } }
    pending?.let { (data, coreId) ->
        GaDialog(stringResource(R.string.sv_q_import_sav), stringResource(R.string.sv_q_import_sav_text, t.title), stringResource(R.string.sv_import_and_play), {
            pending = null
            scope.launch {
                val ok = io2 {
                    runCatching { t.data.importSav(data, coreId) }.getOrDefault(false)
                }
                if (ok) { onDone(null); onImported() } else onDone(msg.importFailedSpace)
            }
        }, stringResource(R.string.sv_cancel), { pending = null; onDone(null) })
    }
}

// ---- GBA save type (F-SAV-06) ----------------------------------------------------------------------------

@Composable
fun GbaSaveTypeSheet(
    t: SaveTarget, onDismiss: () -> Unit,
    /** D-124 M-8: in a running game, the SAV is written to disk first (null in the library: no game runs). */
    flushSav: (suspend () -> Boolean)? = null,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var detected by remember { mutableStateOf<GbaDetected?>(null) }
    var current by remember { mutableStateOf(GbaSaveType.AUTO) }
    var choice by remember { mutableStateOf(GbaSaveType.AUTO) }
    var hint by remember { mutableStateOf<String?>(null) }
    var savBytes by remember { mutableStateOf<Long?>(null) }
    var confirmMismatch by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        current = io2 { GbaSaveType.parse(t.data.prefs[PrefsStore.GBA_SAVE_TYPE]) }
        choice = current
        savBytes = io2 { t.data.sav.size() }
        detected = detectGbaSaveType(ctx, t.romSource)
    }
    val doneMsg = stringResource(R.string.sv_m_type_set)
    val failMsg = stringResource(R.string.sv_m_type_failed)
    val flushFailMsg = stringResource(R.string.sv_m_type_flush_failed)
    // D-124 M-8: back up (after writing the running game's SAV to disk), then store the type for the next start.
    // The SAV file itself is never changed here: not truncated, not converted.
    fun apply() {
        scope.launch {
            if (flushSav != null && !flushSav()) { hint = flushFailMsg; return@launch }
            val ok = io2 {
                val b = t.data.backups.create(t.data.sav.read(), BackupSource.BEFORE_TYPE_CHANGE)
                if (b is BackupResult.Failed) false else runCatching {
                    // D-125 §十三: the save states and the continue point that exist now were made under the old type
                    if (choice != current) t.data.saveTypes.beforeTypeChange(t.data.snapshotIds(), current, choice)
                    t.data.prefs.set(PrefsStore.GBA_SAVE_TYPE, choice.name.takeIf { choice != GbaSaveType.AUTO })
                }.isSuccess
            }
            if (ok) current = choice
            hint = if (ok) doneMsg else failMsg
            savBytes = io2 { t.data.sav.size() }
        }
    }
    val detectedText = when (detected) {
        null -> stringResource(R.string.sv_t_detecting)
        GbaDetected.NONE -> stringResource(R.string.sv_t_not_found)
        GbaDetected.SRAM -> stringResource(R.string.sv_t_found, "SRAM")
        GbaDetected.FLASH_64K -> stringResource(R.string.sv_t_found, "Flash 64KB")
        GbaDetected.FLASH_128K -> stringResource(R.string.sv_t_found, "Flash 128KB")
        GbaDetected.EEPROM -> stringResource(R.string.sv_t_found, "EEPROM")
    }
    GaBottomSheet(
        stringResource(R.string.sv_type_title), detectedText,
        GbaSaveType.entries.map { ty ->
            SheetAction(if (ty == choice) "✓" else "", gbaTypeText(ty), if (ty == current) stringResource(R.string.sv_t_current) else null, keepOpen = true, tag = "gbaType_${ty.name}") { choice = ty }
        } + SheetAction("▣", stringResource(R.string.sv_type_apply), stringResource(R.string.sv_type_apply_desc), accent = true, divider = true, keepOpen = true, tag = "gbaTypeApply") {
            // a stored SAV of another size than the chosen chip: say what can happen and ask first
            val size = savBytes
            val want = choice.bytes
            if (choice != current && size != null && size > 0 && want != null && size != want.toLong()) confirmMismatch = true else apply()
        },
        onDismiss, tag = "gbaTypeSheet", hint = hint, onHintGone = { hint = null },
    ) {
        Text(
            savBytes?.takeIf { it > 0 }?.let { stringResource(R.string.sv_type_sav_now, (it + 1023) / 1024) } ?: stringResource(R.string.sv_type_sav_none),
            fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.padding(bottom = 4.dp).testTag("gbaTypeSav"),
        )
        Text(stringResource(R.string.sv_type_note), fontSize = 12.sp, color = GaColors.Faint, modifier = Modifier.padding(bottom = 6.dp))
    }
    if (confirmMismatch) GaDialog(
        stringResource(R.string.sv_q_type_mismatch),
        stringResource(R.string.sv_q_type_mismatch_text, ((savBytes ?: 0) + 1023) / 1024, gbaTypeText(choice), (choice.bytes ?: 0) / 1024),
        stringResource(R.string.sv_type_switch_anyway), { confirmMismatch = false; apply() },
        stringResource(R.string.sv_cancel), { confirmMismatch = false },
    )
}

