// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.app.Activity
import android.content.Intent
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.backup.Action
import xyz.goosegba.arc.core.backup.BackupProblem
import xyz.goosegba.arc.core.backup.Category
import xyz.goosegba.arc.core.backup.RestoreEngine
import xyz.goosegba.arc.core.backup.RestoreMode
import xyz.goosegba.arc.core.backup.RestoreOptions
import xyz.goosegba.arc.core.backup.RestorePlan
import xyz.goosegba.arc.core.data.backup.BackupHub
import xyz.goosegba.arc.core.data.backup.BackupInfo
import xyz.goosegba.arc.core.data.backup.RestoreHub
import xyz.goosegba.arc.core.designsystem.DialogButton
import xyz.goosegba.arc.core.designsystem.FilterTag
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialog
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.designsystem.PillButton
import xyz.goosegba.arc.core.designsystem.TrayCard
import xyz.goosegba.arc.core.i18n.R

/** The backup the restore page opens first (set by "恢复…" on the backup page). */
object RestoreRequest { @Volatile var pending: BackupInfo? = null }

@Composable
fun problemText(p: BackupProblem, d: String): String = when (p) {
    BackupProblem.NOT_A_BACKUP -> stringResource(R.string.rs_bad_NOT_A_BACKUP)
    BackupProblem.CORRUPT -> stringResource(R.string.rs_bad_CORRUPT, d)
    BackupProblem.UNSUPPORTED_VERSION -> stringResource(R.string.rs_bad_UNSUPPORTED_VERSION)
    BackupProblem.UNSAFE_PATH -> stringResource(R.string.rs_bad_UNSAFE_PATH, d)
    BackupProblem.DUPLICATE_ENTRY -> stringResource(R.string.rs_bad_DUPLICATE_ENTRY, d)
    BackupProblem.NOT_ALLOWED_FILE -> stringResource(R.string.rs_bad_NOT_ALLOWED_FILE, d)
    BackupProblem.TOO_LARGE -> stringResource(R.string.rs_bad_TOO_LARGE, d)
    BackupProblem.SUSPICIOUS_COMPRESSION -> stringResource(R.string.rs_bad_SUSPICIOUS_COMPRESSION, d)
    BackupProblem.TOO_MANY_FILES -> stringResource(R.string.rs_bad_TOO_MANY_FILES, d)
    BackupProblem.MISMATCH -> stringResource(R.string.rs_bad_MISMATCH, d)
    BackupProblem.NO_SPACE -> stringResource(R.string.rs_bad_NO_SPACE)
    BackupProblem.IO -> stringResource(R.string.rs_bad_IO, d)
}

@Composable
fun actionLabel(a: Action): String = stringResource(
    when (a) {
        Action.ADD -> R.string.rs_act_ADD
        Action.OVERWRITE -> R.string.rs_act_OVERWRITE
        Action.SAME -> R.string.rs_act_SAME
        Action.CONFLICT -> R.string.rs_act_CONFLICT
        Action.INCOMPATIBLE -> R.string.rs_act_INCOMPATIBLE
        Action.LOCKED -> R.string.rs_act_LOCKED
        Action.REJECTED -> R.string.rs_act_REJECTED
    },
)

/** "恢复与迁移" (E2-B, X-SAVE-02). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RestoreScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var backups by remember { mutableStateOf<List<BackupInfo>?>(null) }
    var session by remember { mutableStateOf<RestoreHub.Session?>(null) }
    var bad by remember { mutableStateOf<Pair<BackupProblem, String>?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var mode by remember { mutableStateOf(RestoreMode.MERGE) }
    var cats by remember { mutableStateOf<Set<Category>>(emptySet()) }
    val games = remember { mutableStateMapOf<String, Boolean>() }
    var plan by remember { mutableStateOf<RestorePlan?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<RestoreEngine.Outcome?>(null) }
    val expanded = remember { mutableStateMapOf<Action, Boolean>() }
    fun size(b: Long) = Formatter.formatShortFileSize(ctx, b)
    LaunchedEffect(Unit) { backups = BackupHub.list() }
    DisposableEffect(Unit) { onDispose { session?.let { RestoreHub.close(it) } } }
    val opening = stringResource(R.string.rs_opening)
    val planning = stringResource(R.string.rs_planning)
    val running = stringResource(R.string.rs_running)
    fun open(b: BackupInfo) {
        if (busy != null) return
        busy = opening
        scope.launch {
            session?.let { RestoreHub.close(it) }; session = null; plan = null
            when (val r = RestoreHub.open(b)) {
                is RestoreHub.Opened.Ok -> {
                    session = r.session
                    val present = r.session.staged.manifest.files.map { it.category }.toSet()
                    cats = Category.selectable.filter { it in present || (it == Category.FAVORITES && Category.LIBRARY in present) }.toSet()
                    games.clear(); r.session.staged.manifest.games.forEach { games[it.contentId] = true }
                }
                is RestoreHub.Opened.Bad -> bad = r.problem to r.detail
            }
            busy = null
        }
    }
    LaunchedEffect(Unit) { RestoreRequest.pending?.let { RestoreRequest.pending = null; open(it) } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data
        if (r.resultCode == Activity.RESULT_OK && uri != null) open(BackupHub.describe(uri))
    }

    VaultPage(stringResource(R.string.vt_restore), "restoreScreen", onBack, overlay = {
        busy?.let { GaDialogFrame(stringResource(R.string.vt_restore), emptyList(), onDismiss = {}, tag = "restoreBusy") { Text(it, color = GaColors.Ink) } }
        bad?.let { (p, d) -> GaDialog(stringResource(R.string.rs_bad_title), problemText(p, d), stringResource(R.string.set_done), { bad = null }, null, { bad = null }) }
        val p = plan
        if (confirm && p != null) GaDialog(
            stringResource(R.string.rs_confirm_title), stringResource(R.string.rs_confirm_text, p.writes.count { it.action != Action.OVERWRITE }, p.count(Action.OVERWRITE)),
            stringResource(R.string.rs_start), start@{
                val current = session ?: return@start
                if (!confirm || busy != null || plan !== p) return@start
                confirm = false; busy = running
                scope.launch {
                    val result = RestoreHub.apply(current)
                    plan = RestoreHub.plan(current, p.options)
                    backups = BackupHub.list()
                    busy = null
                    outcome = result
                }
            }, stringResource(R.string.cancel), { confirm = false },
        )
        when (val o = outcome) {
            is RestoreEngine.Outcome.Done -> GaDialogFrame(stringResource(R.string.rs_done_title), listOf(DialogButton(stringResource(R.string.set_done), tag = "dialogConfirm") { outcome = null }), onDismiss = { outcome = null }, tag = "restoreDone") {
                Text(stringResource(R.string.rs_done_text, o.applied), color = GaColors.Ink, fontSize = 15.sp)
                o.preRestoreBackup?.let { Text(stringResource(R.string.rs_done_pre, it.name), color = GaColors.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
                val missing = p?.missingRoms.orEmpty()
                if (missing.isNotEmpty()) Text(stringResource(R.string.rs_missing_roms, missing.joinToString("、") { it.title }), color = GaColors.Ink, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            }
            is RestoreEngine.Outcome.RolledBack -> GaDialogFrame(stringResource(R.string.rs_rolled_title), listOf(DialogButton(stringResource(R.string.set_done), tag = "dialogConfirm") { outcome = null }), onDismiss = { outcome = null }, tag = "restoreRolledBack") {
                Text(stringResource(R.string.rs_rolled_text, o.error), color = GaColors.Ink, fontSize = 15.sp)
                if (o.rollbackProblems.isNotEmpty()) Text(stringResource(R.string.rs_rolled_problems, o.rollbackProblems.joinToString("；")), color = GaColors.Ink, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            }
            is RestoreEngine.Outcome.NotStarted -> GaDialog(stringResource(R.string.rs_not_started_title), stringResource(R.string.rs_not_started_text, o.reason), stringResource(R.string.set_done), { outcome = null }, null, { outcome = null })
            null -> Unit
        }
    }) {
        val s = session
        if (s == null) {
            item {
                TrayCard(title = stringResource(R.string.rs_pick)) {
                    for (b in backups.orEmpty()) {
                        Row(Modifier.fillMaxWidth().clickable { open(b) }.padding(vertical = 8.dp).testTag("restorePick:" + b.name), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(if (b.name.startsWith(RestoreHub.PRE_RESTORE)) stringResource(R.string.rs_pre_label) + " · " + b.name else b.name, color = GaColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                Text((b.manifest?.let { backupDate(it.createdAt) + " · " } ?: "") + size(b.size), color = GaColors.Muted, fontSize = 12.sp)
                            }
                            Text(stringResource(R.string.rs_open) + " ›", color = GaColors.Muted, fontSize = 13.sp)
                        }
                    }
                    if (backups?.isEmpty() == true) Text(stringResource(R.string.bk_list_empty), color = GaColors.Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                    Spacer(Modifier.size(8.dp))
                    PillButton(stringResource(R.string.bk_open_file), onClick = {
                        runCatching { picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")) }
                    }, modifier = Modifier.testTag("restoreOpenFile"))
                }
            }
            item {
                TrayCard(title = stringResource(R.string.rs_migrate_title)) {
                    Text(stringResource(R.string.rs_migrate_text), color = GaColors.Muted, fontSize = 13.sp, lineHeight = 19.sp)
                }
            }
            return@VaultPage
        }
        val m = s.staged.manifest
        item {
            TrayCard(title = stringResource(R.string.rs_summary)) {
                Text(s.info.name, color = GaColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("restoreName"))
                Text(stringResource(R.string.rs_summary_line, backupDate(m.createdAt), "GooseyArc", m.app.versionName, m.files.size, size(m.totalBytes)), color = GaColors.Muted, fontSize = 12.sp)
                Text(stringResource(R.string.rs_games, m.games.size), color = GaColors.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterTag(stringResource(R.string.rs_all_games), games.values.all { it }, { val all = !games.values.all { it }; games.keys.toList().forEach { games[it] = all }; plan = null })
                    for (g in m.games) Box(Modifier.testTag("restoreGame:" + g.contentId)) {
                        FilterTag(g.title, games[g.contentId] == true, { games[g.contentId] = games[g.contentId] != true; plan = null })
                    }
                }
                for (g in m.games) if (g.testCore) Text(g.title + " · " + stringResource(R.string.rs_testcore), color = GaColors.Muted, fontSize = 11.sp)
            }
        }
        item {
            TrayCard(title = stringResource(R.string.rs_mode)) {
                for (md in RestoreMode.entries) Row(Modifier.fillMaxWidth().clickable { mode = md; plan = null }.padding(vertical = 6.dp).testTag("restoreMode:" + md.name), verticalAlignment = Alignment.Top) {
                    Text(if (mode == md) "●" else "○", color = if (mode == md) GaColors.Ink else GaColors.Faint, fontSize = 16.sp, modifier = Modifier.padding(end = 10.dp))
                    Column {
                        Text(stringResource(if (md == RestoreMode.MERGE) R.string.rs_mode_MERGE else R.string.rs_mode_OVERWRITE), color = GaColors.Ink, fontSize = 15.sp)
                        Text(stringResource(if (md == RestoreMode.MERGE) R.string.rs_mode_MERGE_desc else R.string.rs_mode_OVERWRITE_desc), color = GaColors.Muted, fontSize = 12.sp)
                    }
                }
            }
        }
        item {
            TrayCard(title = stringResource(R.string.rs_what)) {
                val present = m.files.map { it.category }.toSet()
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (c in Category.selectable.filter { it in present || (it == Category.FAVORITES && Category.LIBRARY in present) }) Box(Modifier.testTag("rsCat:" + c.name)) {
                        FilterTag(categoryLabel(c), c in cats, { cats = if (c in cats) cats - c else cats + c; plan = null })
                    }
                }
                Spacer(Modifier.size(10.dp))
                PillButton(stringResource(R.string.rs_preview), primary = plan == null, enabled = cats.isNotEmpty() && games.values.any { it }, onClick = preview@{
                    if (busy != null || session !== s) return@preview
                    busy = planning
                    scope.launch {
                        val chosenGames = games.filterValues { it }.keys.toSet()
                        plan = RestoreHub.plan(s, RestoreOptions(cats, games = if (chosenGames.size == m.games.size) null else chosenGames, mode = mode))
                        busy = null
                    }
                }, modifier = Modifier.testTag("restorePreview"))
            }
        }
        val p = plan ?: return@VaultPage
        item {
            TrayCard(title = stringResource(R.string.rs_plan)) {
                for (a in Action.entries) {
                    val list = p.items.filter { it.action == a }
                    if (list.isEmpty()) continue
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("plan:" + a.name)) {
                        Row(Modifier.fillMaxWidth().clickable { expanded[a] = expanded[a] != true }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(actionLabel(a), color = GaColors.Ink, fontSize = 14.sp, modifier = Modifier.weight(1f))
                            Text(list.size.toString(), color = GaColors.Ink, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.testTag("planCount:" + a.name))
                            Text(if (expanded[a] == true) "  ˄" else "  ˅", color = GaColors.Faint, fontSize = 13.sp)
                        }
                        if (expanded[a] == true) {
                            for (i in list.take(60)) Text(i.label + (i.reason?.let { " — $it" } ?: ""), color = GaColors.Muted, fontSize = 11.sp, maxLines = 2)
                            if (list.size > 60) Text(stringResource(R.string.rs_more, list.size - 60), color = GaColors.Faint, fontSize = 11.sp)
                        }
                    }
                }
                if (p.count(Action.INCOMPATIBLE) > 0) Text(stringResource(R.string.rs_incompatible_note), color = GaColors.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                if (p.missingRoms.isNotEmpty()) Text(stringResource(R.string.rs_missing_roms, p.missingRoms.joinToString("、") { it.title }), color = GaColors.Ink, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp).testTag("restoreMissingRoms"))
                Spacer(Modifier.size(10.dp))
                if (p.writes.isEmpty()) Text(stringResource(R.string.rs_nothing), color = GaColors.Muted, fontSize = 13.sp, modifier = Modifier.testTag("restoreNothing"))
                else PillButton(stringResource(R.string.rs_start), primary = true, onClick = { confirm = true }, modifier = Modifier.testTag("restoreStart"))
            }
        }
    }
}
