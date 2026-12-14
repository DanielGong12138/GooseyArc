// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.backup.Category
import xyz.goosegba.arc.core.backup.ReadResult
import xyz.goosegba.arc.core.data.backup.BackupFailure
import xyz.goosegba.arc.core.data.backup.BackupHub
import xyz.goosegba.arc.core.data.backup.BackupInfo
import xyz.goosegba.arc.core.data.backup.BackupOutcome
import xyz.goosegba.arc.core.data.backup.BackupPlace
import xyz.goosegba.arc.core.data.backup.BackupProgress
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.data.storage.StorageStatus
import xyz.goosegba.arc.core.designsystem.FilterTag
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialog
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.designsystem.GaHintBar
import xyz.goosegba.arc.core.designsystem.PillButton
import xyz.goosegba.arc.core.designsystem.SettingRow
import xyz.goosegba.arc.core.designsystem.TrayCard
import xyz.goosegba.arc.core.designsystem.Wordmark
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.storage.Kind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Page frame shared by the data vault pages: back, wordmark, title, a centred list. */
@Composable
fun VaultPage(title: String, tag: String, onBack: () -> Unit, overlay: @Composable () -> Unit = {}, content: LazyListScope.() -> Unit) {
    Box(Modifier.fillMaxSize().background(GaColors.Bg).windowInsetsPadding(WindowInsets.safeDrawing).testTag(tag), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 14.dp).testTag("$tag:list"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(18.dp)).background(GaColors.Surface).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.lib_back), color = GaColors.Ink, modifier = Modifier.clickable(onClick = onBack).padding(horizontal = 10.dp, vertical = 14.dp).testTag("vaultBack"))
                    Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        Wordmark(64.dp, tint = GaColors.Faint)
                        Text(title, style = MaterialTheme.typography.headlineSmall, color = GaColors.Ink)
                    }
                }
            }
            content()
            item { Spacer(Modifier.size(24.dp)) }
        }
        overlay()
    }
}

/** "数据保险箱": entry to the Phase 2 data pages (reached from 存储与数据; no home-screen button). */
@Composable
fun VaultScreen(onBack: () -> Unit, onOpen: (String) -> Unit) {
    val interrupted by xyz.goosegba.arc.core.data.backup.RestoreHub.interrupted.collectAsState()
    VaultPage(stringResource(R.string.vt_title), "vaultScreen", onBack, overlay = {
        interrupted?.let { GaDialog(stringResource(R.string.vt_restore), stringResource(R.string.rs_interrupted), stringResource(R.string.set_done), { xyz.goosegba.arc.core.data.backup.RestoreHub.interruptedSeen() }, null, { xyz.goosegba.arc.core.data.backup.RestoreHub.interruptedSeen() }) }
    }) {
        item { VaultReminders(onOpen) }
        item {
            TrayCard {
                Box(Modifier.testTag("vault:backup")) { SettingRow(stringResource(R.string.vt_backup), onClick = { onOpen(Routes.BACKUP) }) }
                Box(Modifier.testTag("vault:restore")) { SettingRow(stringResource(R.string.vt_restore), onClick = { onOpen(Routes.RESTORE) }) }
                Box(Modifier.testTag("vault:media")) { SettingRow(stringResource(R.string.mb_title), onClick = { onOpen(Routes.MEDIA_BACKUP) }) }
                Box(Modifier.testTag("vault:timeline")) { SettingRow(stringResource(R.string.vt_timeline), onClick = { onOpen(Routes.VAULT_TIMELINE) }) }
                Box(Modifier.testTag("vault:locks")) { SettingRow(stringResource(R.string.vt_locks), stringResource(R.string.vt_locks_desc_short), onClick = { onOpen(Routes.VAULT_LOCKS) }) }
                Box(Modifier.testTag("vault:integrity")) { SettingRow(stringResource(R.string.vt_integrity), onClick = { onOpen(Routes.VAULT_INTEGRITY) }) }
                Box(Modifier.testTag("vault:space")) { SettingRow(stringResource(R.string.vt_space), onClick = { onOpen(Routes.VAULT_SPACE) }) }
                Box(Modifier.testTag("vault:cleanup")) { SettingRow(stringResource(R.string.cl_title), onClick = { onOpen(Routes.VAULT_CLEANUP) }) }
            }
        }
        item { TrayCard { ReminderSwitch() } }
    }
}

/** Reminders on the vault page: each leads to the page where it is handled. */
@Composable
private fun VaultReminders(onOpen: (String) -> Unit) {
    val backup = stringResource(R.string.rm_go_backup); val storage = stringResource(R.string.rm_go_storage); val space = stringResource(R.string.rm_go_space)
    ReminderCard { k ->
        when (k) {
            xyz.goosegba.arc.core.backup.ReminderKind.NO_RECENT_BACKUP -> backup to { onOpen(Routes.BACKUP) }
            xyz.goosegba.arc.core.backup.ReminderKind.LOW_SPACE -> space to { onOpen(Routes.VAULT_SPACE) }
            else -> storage to { onOpen(Routes.STORAGE) }
        }
    }
}

private val groups: List<Pair<Int, List<Category>>> = listOf(
    R.string.bk_group_saves to listOf(Category.GAME_SAV, Category.SAVE_STATES, Category.SAV_BACKUPS, Category.RESUME, Category.CHEATS),
    R.string.bk_group_library to listOf(Category.LIBRARY, Category.FAVORITES, Category.ALBUMS, Category.NOTES, Category.PLAY_HISTORY),
    R.string.bk_group_media to listOf(Category.SCREENSHOTS, Category.LAYOUTS, Category.BACKGROUNDS, Category.COVERS),
    R.string.bk_group_settings to listOf(Category.CONTROLLERS, Category.SETTINGS, Category.DEX_PACKS, Category.DELETIONS),
)

private val savesOnly = setOf(Category.GAME_SAV, Category.SAVE_STATES, Category.SAV_BACKUPS, Category.RESUME, Category.CHEATS)

@Composable
fun categoryLabel(c: Category): String = when (c) {
    Category.GAME_SAV -> stringResource(R.string.bk_cat_GAME_SAV)
    Category.SAVE_STATES -> stringResource(R.string.bk_cat_SAVE_STATES)
    Category.SAV_BACKUPS -> stringResource(R.string.bk_cat_SAV_BACKUPS)
    Category.RESUME -> stringResource(R.string.bk_cat_RESUME)
    Category.CHEATS -> stringResource(R.string.bk_cat_CHEATS)
    Category.LIBRARY -> stringResource(R.string.bk_cat_LIBRARY)
    Category.FAVORITES -> stringResource(R.string.bk_cat_FAVORITES)
    Category.ALBUMS -> stringResource(R.string.bk_cat_ALBUMS)
    Category.NOTES -> stringResource(R.string.bk_cat_NOTES)
    Category.PLAY_HISTORY -> stringResource(R.string.bk_cat_PLAY_HISTORY)
    Category.SCREENSHOTS -> stringResource(R.string.bk_cat_SCREENSHOTS)
    Category.LAYOUTS -> stringResource(R.string.bk_cat_LAYOUTS)
    Category.BACKGROUNDS -> stringResource(R.string.bk_cat_BACKGROUNDS)
    Category.COVERS -> stringResource(R.string.bk_cat_COVERS)
    Category.CONTROLLERS -> stringResource(R.string.bk_cat_CONTROLLERS)
    Category.SETTINGS -> stringResource(R.string.bk_cat_SETTINGS)
    Category.DEX_PACKS -> stringResource(R.string.bk_cat_DEX_PACKS)
    Category.DELETIONS -> stringResource(R.string.bk_cat_DELETIONS)
    else -> c.name
}

fun backupDate(ms: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date(ms))

@Composable
private fun placeLabel(p: BackupPlace): String = stringResource(
    when (p) {
        BackupPlace.PUBLIC_TREE -> R.string.bk_place_PUBLIC_TREE
        BackupPlace.PUBLIC_MEDIA -> R.string.bk_place_PUBLIC_MEDIA
        BackupPlace.PRIVATE -> R.string.bk_place_PRIVATE
        BackupPlace.PICKED -> R.string.bk_place_PICKED
    },
)

@Composable
fun failureText(f: BackupFailure, detail: String): String = when (f) {
    BackupFailure.NO_SPACE -> stringResource(R.string.bk_fail_NO_SPACE)
    BackupFailure.IO -> stringResource(R.string.bk_fail_IO, detail)
    BackupFailure.VERIFY -> stringResource(R.string.bk_fail_VERIFY, detail)
    BackupFailure.BUSY -> stringResource(R.string.bk_fail_BUSY)
    BackupFailure.NOTHING_CHOSEN -> stringResource(R.string.bk_fail_NOTHING_CHOSEN)
}

/** "完整备份" (E2-A, X-SAVE-01). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BackupScreen(onBack: () -> Unit, onRestore: (BackupInfo) -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by StorageHub.status.collectAsState()
    val progress by BackupHub.progress.collectAsState()
    var chosen by remember { mutableStateOf(Category.selectable.toSet()) }
    var outcome by remember { mutableStateOf<BackupOutcome?>(null) }
    var backups by remember { mutableStateOf<List<BackupInfo>?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var hint by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(refresh) { backups = BackupHub.list() }
    fun size(b: Long) = Formatter.formatShortFileSize(ctx, b)
    fun run(target: Uri?) {
        scope.launch {
            outcome = BackupHub.create(chosen, target)
            refresh++
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data
        if (r.resultCode == Activity.RESULT_OK && uri != null) run(uri)
    }
    val checkOk = stringResource(R.string.bk_check_ok)
    val checkBad = stringResource(R.string.bk_check_bad)
    val running = progress != null
    VaultPage(stringResource(R.string.vt_backup), "backupScreen", onBack, overlay = {
        progress?.let { p ->
            GaDialogFrame(stringResource(R.string.vt_backup), emptyList(), onDismiss = {}, tag = "backupRunning") {
                Text(
                    when (p.stage) {
                        BackupProgress.Stage.PREPARING -> stringResource(R.string.bk_running_PREPARING)
                        BackupProgress.Stage.COLLECTING -> stringResource(R.string.bk_running_COLLECTING)
                        BackupProgress.Stage.VERIFYING -> stringResource(R.string.bk_running_VERIFYING, size(p.bytes))
                        BackupProgress.Stage.PUBLISHING -> stringResource(R.string.bk_running_PUBLISHING, size(p.bytes))
                    },
                    color = GaColors.Ink, fontSize = 15.sp,
                )
            }
        }
        checking?.let { GaDialogFrame(stringResource(R.string.bk_check), emptyList(), onDismiss = {}, tag = "backupChecking") { Text(it, color = GaColors.Ink) } }
        when (val o = outcome) {
            is BackupOutcome.Done -> GaDialogFrame(stringResource(R.string.bk_done_title), listOf(xyz.goosegba.arc.core.designsystem.DialogButton(stringResource(R.string.set_done), tag = "dialogConfirm") { outcome = null }), onDismiss = { outcome = null }, tag = "backupDone") {
                val m = o.info.manifest
                Text(stringResource(R.string.bk_done_text, o.info.name, o.info.shown, size(o.info.size), m?.files?.size ?: 0, m?.games?.size ?: 0), color = GaColors.Ink, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.testTag("backupDoneText"))
                if (o.skipped.isNotEmpty()) Text(stringResource(R.string.bk_done_skipped, o.skipped.joinToString("、")), color = GaColors.Ink, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp).testTag("backupSkipped"))
                if (o.info.place == BackupPlace.PRIVATE) Text(stringResource(R.string.bk_done_private), color = GaColors.Ink, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp).testTag("backupPrivateWarn"))
            }
            is BackupOutcome.Failed -> GaDialog(stringResource(R.string.bk_failed_title), failureText(o.reason, o.detail), stringResource(R.string.set_done), { outcome = null }, null, { outcome = null })
            null -> Unit
        }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { GaHintBar(hint, onGone = { hint = null }) }
    }) {
        item {
            TrayCard(title = stringResource(R.string.bk_choose)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterTag(stringResource(R.string.bk_all), chosen == Category.selectable.toSet(), { chosen = Category.selectable.toSet() })
                    FilterTag(stringResource(R.string.bk_saves_only), chosen == savesOnly, { chosen = savesOnly })
                }
                for ((g, cats) in groups) {
                    Text(stringResource(g), color = GaColors.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (c in cats) Box(Modifier.testTag("bkCat:" + c.name)) {
                            FilterTag(categoryLabel(c), c in chosen, { chosen = if (c in chosen) chosen - c else chosen + c })
                        }
                    }
                }
                Text(stringResource(R.string.bk_never), color = GaColors.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
            }
        }
        item {
            TrayCard(title = stringResource(R.string.bk_where)) {
                Text(stringResource(R.string.bk_where_default, StorageHub.shownPath + "/" + Kind.BACKUPS.folder + "/"), color = GaColors.Ink, fontSize = 14.sp, modifier = Modifier.testTag("backupDefaultPlace"))
                // only where the backup would stay inside the app (lost on uninstall)
                if (status != StorageStatus.GRANTED && Build.VERSION.SDK_INT < 29) Text(
                    stringResource(R.string.bk_where_private),
                    color = GaColors.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp),
                )
                Spacer(Modifier.size(10.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(stringResource(R.string.bk_start), onClick = { run(null) }, primary = true, enabled = !running && chosen.isNotEmpty(), modifier = Modifier.testTag("backupStart"))
                    PillButton(stringResource(R.string.bk_where_pick), enabled = !running && chosen.isNotEmpty(), onClick = {
                        val name = xyz.goosegba.arc.core.backup.BackupFormat.fileName(BackupHub.stamp(System.currentTimeMillis()))
                        runCatching {
                            picker.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, name))
                        }
                    }, modifier = Modifier.testTag("backupPick"))
                }
            }
        }
        item {
            TrayCard(title = stringResource(R.string.bk_list)) {
                val list = backups
                if (list != null && list.isEmpty()) Text(stringResource(R.string.bk_list_empty), color = GaColors.Muted, fontSize = 13.sp, modifier = Modifier.testTag("backupListEmpty"))
                for (b in list.orEmpty()) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("backup:" + b.name)) {
                        Text(b.name, color = GaColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        val m = b.manifest
                        Text(
                            if (m != null) stringResource(R.string.bk_list_line, backupDate(m.createdAt), size(b.size), m.games.size) + " · " + placeLabel(b.place)
                            else size(b.size) + " · " + placeLabel(b.place),
                            color = GaColors.Muted, fontSize = 12.sp,
                        )
                        if (m == null) Text(stringResource(R.string.bk_list_unknown), color = GaColors.Muted, fontSize = 12.sp)
                        else if (m.games.any { it.testCore }) Text(stringResource(R.string.bk_test_core), color = GaColors.Muted, fontSize = 12.sp)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                            PillButton(stringResource(R.string.bk_check), enabled = !running && checking == null, onClick = {
                                checking = b.name
                                scope.launch {
                                    val r = BackupHub.check(b)
                                    checking = null
                                    hint = when (r) {
                                        is ReadResult.Ok -> checkOk.format(b.name, r.staged.manifest.files.size)
                                        is ReadResult.Bad -> checkBad.format(b.name, r.problem.name + ": " + r.detail)
                                    }
                                }
                            }, modifier = Modifier.testTag("backupCheck:" + b.name))
                            PillButton(stringResource(R.string.bk_restore), enabled = !running, onClick = { onRestore(b) }, modifier = Modifier.testTag("backupRestore:" + b.name))
                        }
                    }
                }
            }
        }
    }
}
