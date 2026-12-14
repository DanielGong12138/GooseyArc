// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.backup.Reminder
import xyz.goosegba.arc.core.backup.ReminderKind
import xyz.goosegba.arc.core.data.backup.ReminderHub
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.PillButton
import xyz.goosegba.arc.core.designsystem.SwitchRow
import xyz.goosegba.arc.core.designsystem.TrayCard
import xyz.goosegba.arc.core.i18n.R

@Composable
private fun reminderText(r: Reminder): Pair<String, String> {
    val ctx = LocalContext.current
    return when (r.kind) {
        ReminderKind.NO_RECENT_BACKUP -> stringResource(R.string.rm_backup) to
            if (r.since == null) stringResource(R.string.rm_backup_never)
            else stringResource(R.string.rm_backup_since, DateUtils.getRelativeTimeSpanString(r.since!!, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS).toString())
        ReminderKind.IMPORTANT_NOT_SYNCED -> stringResource(R.string.rm_important) to stringResource(R.string.rm_important_desc, r.count)
        ReminderKind.GRANT_LOST -> stringResource(R.string.rm_grant) to stringResource(R.string.rm_grant_desc)
        ReminderKind.LOW_SPACE -> stringResource(R.string.rm_space) to stringResource(R.string.rm_space_desc, Formatter.formatShortFileSize(ctx, r.bytes))
        ReminderKind.SYNC_FAILING -> stringResource(R.string.rm_sync) to stringResource(R.string.rm_sync_desc, r.count)
        ReminderKind.DELETIONS_NOT_SYNCED -> stringResource(R.string.rm_deletions) to stringResource(R.string.rm_deletions_desc, r.count)
    }
}

/**
 * Reminders due now (E2-F), worked out when the page opens. [action] gives the button of a reminder (label and what it
 * does) or null when the page itself is where it is handled. Nothing is shown when no reminder is due.
 */
@Composable
fun ReminderCard(action: (ReminderKind) -> Pair<String, () -> Unit>?) {
    val due by ReminderHub.due.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { ReminderHub.refresh() }
    if (due.isEmpty()) return
    TrayCard(modifier = Modifier.testTag("reminders")) {
        for (r in due) Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("reminder:" + r.kind.name)) {
            val (title, desc) = reminderText(r)
            Text(title, color = if (r.kind == ReminderKind.GRANT_LOST || r.kind == ReminderKind.LOW_SPACE) GaColors.Danger else GaColors.Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(desc, color = GaColors.Ink, fontSize = 13.sp, lineHeight = 18.sp)
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                action(r.kind)?.let { (label, go) -> PillButton(label, go, primary = true) }
                PillButton(stringResource(R.string.rm_later), { scope.launch { ReminderHub.snooze(r.kind) } }, modifier = Modifier.testTag("reminderLater:" + r.kind.name))
            }
        }
    }
}

/** The settings switch for the in-app reminders. */
@Composable
fun ReminderSwitch() {
    var on by remember { mutableStateOf(ReminderHub.enabled) }
    val scope = rememberCoroutineScope()
    Box(Modifier.testTag("reminderSwitch")) {
        SwitchRow(stringResource(R.string.rm_switch), null, on) {
            on = it; ReminderHub.enabled = it
            if (it) scope.launch { ReminderHub.refresh() }
        }
    }
}
