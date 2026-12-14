// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.backup.HealthItem
import xyz.goosegba.arc.core.backup.HealthKind
import xyz.goosegba.arc.core.backup.HealthReason
import xyz.goosegba.arc.core.backup.HealthStatus
import xyz.goosegba.arc.core.backup.SpaceGroup
import xyz.goosegba.arc.core.backup.SpaceReport
import xyz.goosegba.arc.core.data.backup.HealthHub
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.gameNameOr
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.designsystem.PillButton
import xyz.goosegba.arc.core.designsystem.SwitchRow
import xyz.goosegba.arc.core.designsystem.TrayCard
import xyz.goosegba.arc.core.i18n.R

@Composable
fun spaceGroupLabel(g: SpaceGroup): String = stringResource(
    when (g) {
        SpaceGroup.SAV -> R.string.sp_g_sav
        SpaceGroup.STATES -> R.string.sp_g_states
        SpaceGroup.RESUME -> R.string.sp_g_resume
        SpaceGroup.RESERVE -> R.string.sp_g_reserve
        SpaceGroup.SAV_BACKUPS -> R.string.sp_g_sav_backups
        SpaceGroup.VAULT -> R.string.sp_g_vault
        SpaceGroup.FULL_BACKUPS -> R.string.sp_g_full_backups
        SpaceGroup.SETTINGS -> R.string.sp_g_settings
        SpaceGroup.LAYOUTS -> R.string.sp_g_layouts
        SpaceGroup.COVERS -> R.string.sp_g_covers
        SpaceGroup.BACKGROUNDS -> R.string.sp_g_backgrounds
        SpaceGroup.SCREENSHOTS -> R.string.sp_g_screenshots
        SpaceGroup.RECORDINGS -> R.string.sp_g_recordings
        SpaceGroup.NOTES -> R.string.sp_g_notes
        SpaceGroup.LIBRARY -> R.string.sp_g_library
        SpaceGroup.ROMS -> R.string.sp_g_roms
        SpaceGroup.APP_DATA -> R.string.sp_g_app_data
        SpaceGroup.TEMP -> R.string.sp_g_temp
        SpaceGroup.TEST_DATA -> R.string.sp_g_test_data
        SpaceGroup.OTHER -> R.string.sp_g_other
    },
)

/** "空间统计" (E2-E): what takes space inside the app and in the public folder, counted apart, each file once. */
@Composable
fun VaultSpaceScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var report by remember { mutableStateOf<SpaceReport?>(null) }
    LaunchedEffect(Unit) { report = HealthHub.space(ctx) }
    fun size(b: Long) = Formatter.formatShortFileSize(ctx, b)
    VaultPage(stringResource(R.string.vt_space), "vaultSpace", onBack) {
        item {
            TrayCard {
                val r = report
                if (r == null) Text(stringResource(R.string.sp_counting), color = GaColors.Muted, fontSize = 13.sp)
                else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SpaceTotal(stringResource(R.string.sp_private), size(r.privateTotal), r.privateFree?.let { stringResource(R.string.sp_free, size(it)) }, Modifier.weight(1f).testTag("spacePrivateTotal"))
                        SpaceTotal(stringResource(R.string.sp_public, StorageHub.shownPath),
                            if (r.publicCounted) size(r.publicTotal) else stringResource(R.string.sp_public_unknown),
                            r.publicFree?.let { stringResource(R.string.sp_free, size(it)) }, Modifier.weight(1f).testTag("spacePublicTotal"))
                    }
                }
            }
        }
        val r = report
        if (r != null) item {
            TrayCard(title = stringResource(R.string.sp_by_group)) {
                Row(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                    Text("", Modifier.weight(1f))
                    Text(stringResource(R.string.sp_col_private), color = GaColors.Faint, fontSize = 11.sp, textAlign = TextAlign.End, modifier = Modifier.width(84.dp))
                    Text(stringResource(R.string.sp_col_public), color = GaColors.Faint, fontSize = 11.sp, textAlign = TextAlign.End, modifier = Modifier.width(84.dp))
                }
                val max = (r.lines.maxOfOrNull { it.totalBytes } ?: 1L).coerceAtLeast(1L)
                for (l in r.lines.sortedByDescending { it.totalBytes }) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp).testTag("space:" + l.group.name)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(spaceGroupLabel(l.group), color = GaColors.Ink, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            Text(if (l.privateFiles > 0) size(l.privateBytes) else "—", color = GaColors.Ink, fontSize = 13.sp, textAlign = TextAlign.End, modifier = Modifier.width(84.dp))
                            Text(if (!r.publicCounted) "?" else if (l.publicFiles > 0) size(l.publicBytes) else "—", color = GaColors.Ink, fontSize = 13.sp, textAlign = TextAlign.End, modifier = Modifier.width(84.dp))
                        }
                        // bar: inside the app (solid) and public (lighter), to scale with the largest group
                        Row(Modifier.fillMaxWidth().padding(top = 4.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(GaColors.Surface)) {
                            val a = l.privateBytes.toFloat() / max; val b = l.publicBytes.toFloat() / max
                            if (a > 0f) Box(Modifier.fillMaxHeight().fillMaxWidth(a.coerceIn(0.005f, 1f)).background(GaColors.Accent))
                            if (b > 0f) Box(Modifier.fillMaxHeight().fillMaxWidth((b / (1f - a).coerceAtLeast(0.001f)).coerceIn(0.005f, 1f)).background(GaColors.Muted))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SpaceTotal(title: String, value: String, sub: String?, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(GaColors.Bg).padding(12.dp)) {
        Text(title, color = GaColors.Muted, fontSize = 12.sp)
        Text(value, color = GaColors.Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        if (sub != null) Text(sub, color = GaColors.Faint, fontSize = 11.sp)
    }
}

@Composable
private fun kindLabel(k: HealthKind): String = stringResource(
    when (k) {
        HealthKind.SAV -> R.string.hc_k_sav
        HealthKind.STATE -> R.string.hc_k_state
        HealthKind.RESUME -> R.string.hc_k_resume
        HealthKind.SAV_BACKUP -> R.string.hc_k_sav_backup
        HealthKind.VAULT -> R.string.hc_k_vault
        HealthKind.PUBLIC_COPY -> R.string.hc_k_public
        HealthKind.FULL_BACKUP -> R.string.hc_k_full
    },
)

@Composable
fun healthReasonText(r: HealthReason): String = stringResource(
    when (r) {
        HealthReason.OK -> R.string.hc_r_ok
        HealthReason.SIZE_MISMATCH -> R.string.hc_r_size
        HealthReason.DAMAGED -> R.string.hc_r_damaged
        HealthReason.OTHER_GAME -> R.string.hc_r_other_game
        HealthReason.FALLBACK_USED -> R.string.hc_r_fallback
        HealthReason.TEST_CORE -> R.string.hc_r_test_core
        HealthReason.NO_CORE_HERE -> R.string.hc_r_no_core
        HealthReason.OTHER_CORE -> R.string.hc_r_other_core
        HealthReason.CORRUPT -> R.string.hc_r_corrupt
        HealthReason.UNVERIFIED_BACKUP -> R.string.hc_r_unverified_backup
        HealthReason.BAD_META -> R.string.hc_r_bad_meta
        HealthReason.LOCK_CHANGED -> R.string.hc_r_lock_changed
        HealthReason.LOCK_MISSING -> R.string.hc_r_lock_missing
        HealthReason.PUBLIC_MISSING -> R.string.hc_r_public_missing
        HealthReason.PUBLIC_DIFFERS -> R.string.hc_r_public_differs
        HealthReason.NOT_GRANTED -> R.string.hc_r_not_granted
        HealthReason.BAD_BACKUP -> R.string.hc_r_bad_backup
    },
)

@Composable
private fun statusLabel(s: HealthStatus): String = stringResource(
    when (s) { HealthStatus.OK -> R.string.hc_s_ok; HealthStatus.WARN -> R.string.hc_s_warn; HealthStatus.ERROR -> R.string.hc_s_error; HealthStatus.UNVERIFIED -> R.string.hc_s_unverified },
)

/** "完整性检查" (E2-E): read-only check of every save, backup, vault file and recovery copy. */
@Composable
fun VaultIntegrityScreen(onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<HealthItem>?>(null) }
    var running by remember { mutableStateOf(false) }
    var withFull by remember { mutableStateOf(false) }
    var showAll by remember { mutableStateOf(false) }
    var runs by remember { mutableIntStateOf(0) }
    VaultPage(stringResource(R.string.vt_integrity), "vaultIntegrity", onBack, overlay = {
        if (running) GaDialogFrame(stringResource(R.string.vt_integrity), emptyList(), onDismiss = {}, tag = "integrityRunning") { Text(stringResource(R.string.hc_running), color = GaColors.Ink) }
    }) {
        item {
            TrayCard {
                Text(stringResource(R.string.vt_integrity_desc), color = GaColors.Ink, fontSize = 13.sp, lineHeight = 19.sp)
                Box(Modifier.testTag("integrityFull")) { SwitchRow(stringResource(R.string.hc_full), stringResource(R.string.hc_full_desc), withFull) { withFull = it } }
                Row(Modifier.padding(top = 6.dp)) {
                    PillButton(stringResource(R.string.hc_start), {
                        running = true
                        scope.launch { items = HealthHub.integrity(withFull); running = false; runs++ }
                    }, primary = true, modifier = Modifier.testTag("integrityStart"))
                }
            }
        }
        val list = items
        if (list != null) {
            item {
                TrayCard(title = stringResource(R.string.hc_summary)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (s in listOf(HealthStatus.ERROR, HealthStatus.WARN, HealthStatus.UNVERIFIED, HealthStatus.OK)) {
                            Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(GaColors.Bg).padding(10.dp).testTag("integrityCount:" + s.name)) {
                                Text(list.count { it.status == s }.toString(), color = if (s == HealthStatus.ERROR && list.any { it.status == s }) GaColors.Danger else GaColors.Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                                Text(statusLabel(s), color = GaColors.Muted, fontSize = 11.sp)
                            }
                        }
                    }
                    if (list.any { it.reason == HealthReason.TEST_CORE }) Text(stringResource(R.string.hc_test_core_note), color = GaColors.Muted, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 8.dp))
                    Box(Modifier.testTag("integrityShowAll")) { SwitchRow(stringResource(R.string.hc_show_all), null, showAll) { showAll = it } }
                }
            }
            item {
                val shown = if (showAll) list else list.filter { it.status != HealthStatus.OK }
                TrayCard(title = stringResource(R.string.hc_items)) {
                    if (shown.isEmpty()) Text(stringResource(R.string.hc_no_problems), color = GaColors.Muted, fontSize = 13.sp, modifier = Modifier.testTag("integrityNoProblems"))
                    for ((cid, group) in shown.groupBy { it.contentId }) {
                        val title = cid?.let { gameNameOr(StorageHub.core.knownGame(it)?.title, it) } ?: stringResource(R.string.hc_general)
                        Text(title, color = GaColors.Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                        for (i in group) Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("integrity:" + i.kind.name + ":" + i.reason.name), verticalAlignment = Alignment.Top) {
                            Text(statusLabel(i.status), color = if (i.status == HealthStatus.ERROR) GaColors.Danger else if (i.status == HealthStatus.OK) GaColors.Muted else GaColors.Ink,
                                fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(64.dp))
                            Column(Modifier.weight(1f)) {
                                Text(kindLabel(i.kind) + if (i.name.isNotEmpty()) " · " + i.name.substringAfterLast('/') else "", color = GaColors.Ink, fontSize = 13.sp)
                                Text(healthReasonText(i.reason) + if (i.detail.isNotEmpty() && i.reason != HealthReason.OK) "（${i.detail}）" else "", color = GaColors.Muted, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}
