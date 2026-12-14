// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.app.Activity
import android.content.Intent
import android.provider.DocumentsContract
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.runtime.saveable.rememberSaveable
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
import xyz.goosegba.arc.core.data.storage.GrantResult
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.data.storage.StorageStatus
import xyz.goosegba.arc.core.designsystem.DialogButton
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialog
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.designsystem.GaHintBar
import xyz.goosegba.arc.core.designsystem.PillButton
import xyz.goosegba.arc.core.designsystem.TrayCard
import xyz.goosegba.arc.core.designsystem.Wordmark
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.storage.Resolution
import xyz.goosegba.arc.core.storage.SyncEngine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Grant flow shared by the first-start prompt and the storage page (UNIFIED_STORAGE §12.2): create the folder through
 * MediaStore (Android 10+), open the system folder picker at it, check the choice, then offer recovery when the
 * folder already holds GooseyArc data (reinstall). [start] begins the flow; messages go to [onMessage].
 */
class GrantFlow(val start: () -> Unit)

@Composable
fun rememberGrantFlow(onMessage: (String) -> Unit, onDone: () -> Unit = {}): GrantFlow {
    val scope = rememberCoroutineScope()
    val wrong = stringResource(R.string.st_wrong_folder, StorageHub.shownPath)
    val failed = stringResource(R.string.st_grant_failed)
    val okText = stringResource(R.string.st_granted_ok, StorageHub.shownPath)
    var askRestore by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf(false) }
    var restoreText by remember { mutableStateOf<String?>(null) }
    val ctx = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data
        if (r.resultCode != Activity.RESULT_OK || uri == null) { onMessage(failed); onDone(); return@rememberLauncherForActivityResult }
        scope.launch {
            when (withContext(Dispatchers.IO) { StorageHub.onTreePicked(uri) }) {
                GrantResult.OK -> {
                    onMessage(okText)
                    if (StorageHub.hasExistingData()) askRestore = true else onDone()
                }
                GrantResult.WRONG_FOLDER -> { onMessage(wrong); onDone() }
                GrantResult.FAILED -> { onMessage(failed); onDone() }
            }
        }
    }
    val restoreDone = stringResource(R.string.st_restore_done)
    val relinkedText = stringResource(R.string.st_restore_roms)
    val missingText = stringResource(R.string.st_missing_roms)
    if (askRestore) {
        GaDialog(
            title = stringResource(R.string.st_found_title), text = stringResource(R.string.st_found_text),
            confirm = stringResource(R.string.st_restore), onConfirm = {
                askRestore = false; restoring = true
                scope.launch {
                    val r = StorageHub.recover()
                    restoring = false
                    restoreText = restoreSummary(r, restoreDone, relinkedText, missingText)
                }
            },
            dismiss = stringResource(R.string.st_onboard_later), onDismiss = { askRestore = false; onDone() },
        )
    }
    if (restoring) GaDialogFrame(stringResource(R.string.st_restore_running), emptyList(), onDismiss = {}, tag = "storageRestoring") {}
    restoreText?.let { t ->
        GaDialog(title = stringResource(R.string.st_restore), text = t, confirm = stringResource(R.string.set_done), onConfirm = { restoreText = null; onDone() }, dismiss = null, onDismiss = { restoreText = null; onDone() })
    }
    return remember {
        GrantFlow {
            scope.launch {
                withContext(Dispatchers.IO) { StorageHub.createFolder() }
                runCatching { picker.launch(StorageHub.accessIntent()) }.onFailure { onMessage(failed) }
            }
        }
    }
}

fun restoreSummary(r: StorageHub.Recovery, done: String, relinked: String, missing: String): String = buildString {
    append(done.format(r.games, r.report.restored.size, r.report.identical.size, r.report.conflicts.size, r.report.rejected.size))
    if (StorageWiring.relinked > 0) append("\n").append(relinked.format(StorageWiring.relinked))
    if (StorageWiring.missingRoms.isNotEmpty()) append("\n").append(missing.format(StorageWiring.missingRoms.joinToString("、")))
}

/** First start (X-STORE-01): asks once; "以后再说" keeps everything working and leaves the entry in settings. */
@Composable
fun StorageOnboarding() {
    var show by rememberSaveable { mutableStateOf(StorageHub.initialized && StorageHub.onboardingDue()) }
    var hint by remember { mutableStateOf<String?>(null) }
    val declinedHint = stringResource(R.string.st_declined_hint)
    val flow = rememberGrantFlow(onMessage = { show = false; hint = it })
    if (show) {
        GaDialogFrame(
            stringResource(R.string.st_onboard_title),
            listOf(
                DialogButton(stringResource(R.string.st_onboard_later), tag = "storageLater") { StorageHub.decline(); show = false; hint = declinedHint },
                DialogButton(stringResource(R.string.st_onboard_ok), tag = "storageGrant") { show = false; flow.start() },
            ),
            onDismiss = { StorageHub.decline(); show = false; hint = declinedHint },
            tag = "storageOnboarding",
        ) {
            val previous = StorageHub.previousCandidateFolder()
            val message = if (previous != null) stringResource(R.string.st_candidate_upgrade, previous)
                else stringResource(R.string.st_onboard_text)
            Text(message, fontSize = 16.sp, lineHeight = 23.sp, color = GaColors.Ink)
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.st_onboard_where, StorageHub.shownPath), fontSize = 13.sp, color = GaColors.Muted)
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { GaHintBar(hint, onGone = { hint = null }) }
}

/** "存储与数据" (X-STORE-11). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StorageScreen(onBack: () -> Unit, onVault: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by StorageHub.status.collectAsState()
    val sum by StorageHub.summary.collectAsState()
    var hint by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var conflicts by remember { mutableStateOf<List<SyncEngine.ConflictInfo>>(emptyList()) }
    var usage by remember { mutableStateOf<List<StorageHub.Usage>>(emptyList()) }
    var unsyncedDel by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh, sum) {
        unsyncedDel = withContext(Dispatchers.IO) { StorageHub.unsyncedDeletions() }
        withContext(Dispatchers.IO) { StorageHub.refreshStatus() }
        conflicts = withContext(Dispatchers.IO) { runCatching { StorageHub.onEvents { StorageHub.core.engine.conflicts() } }.getOrDefault(emptyList()) }
        usage = StorageHub.usage()
    }
    val flow = rememberGrantFlow(onMessage = { hint = it }, onDone = { refresh++ })
    val openFailed = stringResource(R.string.st_open_failed, StorageHub.shownPath)
    val migrateDone = stringResource(R.string.st_migrate_done)
    val migrateNoSpace = stringResource(R.string.st_migrate_nospace)
    val restoreDone = stringResource(R.string.st_restore_done)
    val relinkedText = stringResource(R.string.st_restore_roms)
    val missingText = stringResource(R.string.st_missing_roms)
    val resolveFailed = stringResource(R.string.st_resolve_failed)
    val cacheCleared = stringResource(R.string.st_cache_cleared)
    var resultText by remember { mutableStateOf<String?>(null) }
    fun size(b: Long?) = if (b == null) "—" else Formatter.formatShortFileSize(ctx, b)

    Box(Modifier.fillMaxSize().background(GaColors.Bg).windowInsetsPadding(WindowInsets.safeDrawing).testTag("storageScreen"), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 14.dp).testTag("storageList"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(18.dp)).background(GaColors.Surface).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.lib_back), color = GaColors.Ink, modifier = Modifier.clickable(onClick = onBack).padding(horizontal = 10.dp, vertical = 14.dp).testTag("storageBack"))
                    Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        Wordmark(64.dp, tint = GaColors.Faint)
                        Text(stringResource(R.string.st_title), style = MaterialTheme.typography.headlineSmall, color = GaColors.Ink)
                    }
                }
            }
            item {
                TrayCard(title = stringResource(R.string.st_folder)) {
                    if (status != StorageStatus.GRANTED) StorageHub.previousCandidateFolder()?.let {
                        Text(stringResource(R.string.st_candidate_upgrade, it), color = GaColors.Muted, fontSize = 14.sp)
                    }
                    Text(StorageHub.shownPath, color = GaColors.Ink, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("storagePath"))
                    Text(statusText(status), color = if (status == StorageStatus.GRANTED) GaColors.Ink else GaColors.Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp).testTag("storageStatus"))
                    Spacer(Modifier.size(10.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (status != StorageStatus.GRANTED) PillButton(stringResource(if (status == StorageStatus.GRANT_LOST) R.string.st_regrant else R.string.st_grant), onClick = {
                            // Keep the old root identity through cancellation and the new grant.
                            if (status == StorageStatus.GRANT_LOST && StorageHub.previousCandidateFolder() == null) StorageHub.forgetFolder()
                            flow.start()
                        }, primary = true, modifier = Modifier.testTag("storageGrantBtn"))
                        if (status == StorageStatus.GRANTED) {
                            PillButton(stringResource(R.string.st_open), onClick = {
                                val t = StorageHub.tree()
                                val ok = t != null && runCatching {
                                    ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(t.documentUri(""), DocumentsContract.Document.MIME_TYPE_DIR).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                                }.isSuccess
                                if (!ok) hint = openFailed
                            }, modifier = Modifier.testTag("storageOpen"))
                            PillButton(stringResource(R.string.st_regrant), onClick = { flow.start() }, modifier = Modifier.testTag("storageRegrant"))
                        }
                    }
                }
            }
            item {
                TrayCard(title = stringResource(R.string.st_sync_title)) {
                    CountRow(stringResource(R.string.st_synced), sum.synced, "cntSynced")
                    CountRow(stringResource(R.string.st_pending), sum.pending, "cntPending")
                    CountRow(stringResource(R.string.st_failed), sum.failed, "cntFailed")
                    CountRow(stringResource(R.string.st_needs_grant), sum.needsGrant, "cntGrant")
                    CountRow(stringResource(R.string.st_conflicts), sum.conflicts, "cntConflicts")
                    if (sum.unsynced > 0) Text(stringResource(R.string.st_unsynced_warn, sum.unsynced), color = GaColors.Ink, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp).testTag("storageUnsyncedWarn"))
                    if (unsyncedDel > 0) Text(stringResource(R.string.st_deletions_unsynced, unsyncedDel), color = GaColors.Ink, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp).testTag("storageDeletionsWarn"))
                    Spacer(Modifier.size(8.dp))
                    PillButton(stringResource(R.string.st_sync_now), onClick = { StorageHub.syncNow(); refresh++ }, enabled = status == StorageStatus.GRANTED, modifier = Modifier.testTag("storageSyncNow"))
                }
            }
            if (conflicts.isNotEmpty()) item {
                TrayCard(title = stringResource(R.string.st_conflict_title)) {
                    for (c in conflicts) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("conflict:" + c.path)) {
                            Text(c.path, color = GaColors.Ink, fontSize = 13.sp)
                            Text(conflictText(c), color = GaColors.Muted, fontSize = 12.sp)
                            Text(stringResource(R.string.st_conflict_sizes, size(c.internalSize), size(c.publicSize)) +
                                (c.publicModified?.takeIf { it > 0 }?.let { " · " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date(it)) } ?: ""), color = GaColors.Muted, fontSize = 12.sp)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                                for ((label, choice) in listOf(R.string.st_use_internal to Resolution.USE_INTERNAL, R.string.st_import_public to Resolution.IMPORT_PUBLIC, R.string.st_keep_both to Resolution.KEEP_BOTH)) {
                                    PillButton(stringResource(label), onClick = {
                                        scope.launch {
                                            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
                                            val err = withContext(Dispatchers.IO) { StorageHub.onEvents { StorageHub.core.engine.resolve(c.path, choice, stamp) } }
                                            if (err != null) hint = resolveFailed.format(err)
                                            refresh++
                                        }
                                    }, modifier = Modifier.testTag("resolve:${choice.name}:" + c.path))
                                }
                            }
                        }
                    }
                }
            }
            item {
                TrayCard(title = stringResource(R.string.st_data_title)) {
                    Text(stringResource(R.string.st_migrate_desc), color = GaColors.Muted, fontSize = 12.sp)
                    PillButton(stringResource(R.string.st_migrate), enabled = !busy && status == StorageStatus.GRANTED, onClick = {
                        busy = true
                        scope.launch {
                            val r = StorageHub.migrate(SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date()))
                            busy = false
                            resultText = if (r.noSpace) migrateNoSpace else migrateDone.format(r.files, r.synced, r.conflicts, r.failed)
                            refresh++
                        }
                    }, modifier = Modifier.padding(vertical = 6.dp).testTag("storageMigrate"))
                    Text(stringResource(R.string.st_restore_desc), color = GaColors.Muted, fontSize = 12.sp)
                    PillButton(stringResource(R.string.st_restore), enabled = !busy && status == StorageStatus.GRANTED, onClick = {
                        busy = true
                        scope.launch {
                            val r = StorageHub.recover()
                            busy = false
                            resultText = restoreSummary(r, restoreDone, relinkedText, missingText)
                            refresh++
                        }
                    }, modifier = Modifier.padding(vertical = 6.dp).testTag("storageRestore"))
                    PillButton(stringResource(R.string.vt_open), onClick = onVault, primary = true, modifier = Modifier.padding(vertical = 6.dp).testTag("storageVault"))
                }
            }
            item {
                // E2-F: the same reminders; grant and sync are handled on this page, the rest in the data vault
                val open = stringResource(R.string.vt_open)
                ReminderCard { k ->
                    when (k) {
                        xyz.goosegba.arc.core.backup.ReminderKind.GRANT_LOST, xyz.goosegba.arc.core.backup.ReminderKind.SYNC_FAILING,
                        xyz.goosegba.arc.core.backup.ReminderKind.DELETIONS_NOT_SYNCED -> null
                        else -> open to onVault
                    }
                }
            }
            item {
                TrayCard(title = stringResource(R.string.st_space_title)) {
                    for (u in usage) Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        Text(usageLabel(u.label), color = GaColors.Ink, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Text(size(u.bytes), color = GaColors.Muted, fontSize = 14.sp)
                    }
                    PillButton(stringResource(R.string.st_clear_cache), onClick = {
                        scope.launch { val n = StorageHub.clearCache(); hint = cacheCleared.format(size(n)); refresh++ }
                    }, modifier = Modifier.padding(top = 6.dp).testTag("storageClearCache"))
                }
            }
            item { Spacer(Modifier.size(24.dp)) }
        }
        if (busy) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("…", color = GaColors.Muted) }
        resultText?.let { t -> GaDialog(title = stringResource(R.string.st_title), text = t, confirm = stringResource(R.string.set_done), onConfirm = { resultText = null }, dismiss = null, onDismiss = { resultText = null }) }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { GaHintBar(hint, onGone = { hint = null }) }
    }
}

@Composable
private fun CountRow(label: String, n: Int, tag: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 28.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = GaColors.Ink, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(n.toString(), color = if (n > 0 && tag != "cntSynced") GaColors.Ink else GaColors.Muted, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    }
}

@Composable
private fun statusText(s: StorageStatus): String = stringResource(
    when (s) {
        StorageStatus.NOT_INITIALIZED -> R.string.st_status_NOT_INITIALIZED
        StorageStatus.CREATED_NEEDS_GRANT -> R.string.st_status_CREATED_NEEDS_GRANT
        StorageStatus.GRANTED -> R.string.st_status_GRANTED
        StorageStatus.GRANT_LOST -> R.string.st_status_GRANT_LOST
        StorageStatus.UNAVAILABLE -> R.string.st_status_UNAVAILABLE
    },
)

@Composable
private fun conflictText(c: SyncEngine.ConflictInfo): String = stringResource(
    when (c.kind) {
        xyz.goosegba.arc.core.storage.ConflictKind.PUBLIC_MISSING -> R.string.st_conflict_PUBLIC_MISSING
        xyz.goosegba.arc.core.storage.ConflictKind.PUBLIC_EXISTS -> R.string.st_conflict_PUBLIC_EXISTS
        else -> R.string.st_conflict_PUBLIC_CHANGED
    },
)

@Composable
private fun usageLabel(k: String): String = stringResource(
    when (k) {
        "saves" -> R.string.st_space_saves
        "states" -> R.string.st_space_states
        "backups" -> R.string.st_space_backups
        "backgrounds" -> R.string.st_space_backgrounds
        "covers" -> R.string.st_space_covers
        "roms" -> R.string.st_space_roms
        else -> R.string.st_space_cache
    },
)
