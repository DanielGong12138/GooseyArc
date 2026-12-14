// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.designsystem.DialogButton
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.designsystem.GaOverlay
import xyz.goosegba.arc.core.designsystem.SwitchRow
import xyz.goosegba.arc.core.i18n.R

/** The running game's timer as the settings page sees it (read again every half second while the page is open). */
class TimerControls(
    val view: () -> PlayTimer,
    val start: (Int) -> Unit,
    val restart: () -> Unit,
    val cancel: () -> Unit,
    /** Start with a duration in milliseconds (device tests only: a timer of seconds instead of 15 minutes or more). */
    val startMs: (Long) -> Unit = {},
)

/** The open game's timer controls, like [GameRuntime.active]: read by device tests only; null when no game is open. */
object TimerHub { @Volatile var current: TimerControls? = null }

/** The two choices on the "time is up" note: continue (the timer ends) or the same duration again. */
@Composable
fun TimerNoteActions(minutes: Int, onContinue: () -> Unit, onAgain: () -> Unit) {
    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            stringResource(R.string.tm_continue), fontSize = 14.sp, color = GaColors.OnAccent, fontWeight = FontWeight.Bold,
            modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(GaColors.Accent).clickable(role = Role.Button, onClick = onContinue)
                .padding(horizontal = 16.dp, vertical = 8.dp).testTag("tmContinue"),
        )
        Text(
            stringResource(R.string.tm_again, minutes), fontSize = 14.sp, color = GaColors.Ink,
            modifier = Modifier.clip(RoundedCornerShape(20.dp)).border(1.dp, GaColors.Muted, RoundedCornerShape(20.dp)).clickable(role = Role.Button, onClick = onAgain)
                .padding(horizontal = 16.dp, vertical = 8.dp).testTag("tmAgain"),
        )
    }
}

/**
 * E3-E timed pause and continuous-play reminder (X-PLAY-05), in the in-game settings: the timer of this game session
 * (remaining play time, start / restart / cancel), the duration offered, the one-minute warning and the reminder
 * interval. Only the choices are stored ([PlayTimerConfig.KEY]); a running timer belongs to this session only.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TimerSettingsScreen(settings: SettingsStore, ctl: TimerControls?, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val cfg by remember { settings.text(PlayTimerConfig.KEY).map { PlayTimerConfig.fromJson(it) } }.collectAsState(initial = PlayTimerConfig())
    fun save(c: PlayTimerConfig) { scope.launch { settings.setText(PlayTimerConfig.KEY, c.toJson()) } }
    var tickVer by remember { mutableIntStateOf(0) }
    var asking by remember { mutableStateOf<TmAsk?>(null) }
    LaunchedEffect(Unit) { while (true) { delay(500); tickVer++ } }
    val conf = LocalConfiguration.current
    val land = conf.screenWidthDp > conf.screenHeightDp
    BackHandler { onBack() }

    Box(Modifier.fillMaxSize().background(GaColors.Bg).pointerInput(Unit) { detectTapGestures { } }.testTag("timerSettings")) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("‹", fontSize = 26.sp, color = GaColors.Ink, modifier = Modifier.clip(CircleShape).clickable(onClick = onBack).padding(horizontal = 8.dp).testTag("tmBack"))
                Text(stringResource(R.string.tm_title), fontSize = 22.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink, modifier = Modifier.weight(1f))
            }
            Text(stringResource(R.string.tm_sub), fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.padding(start = 8.dp, top = 2.dp, bottom = 8.dp))
            val left: @Composable ColumnScope.() -> Unit = {
                Label(stringResource(R.string.tm_group_timer))
                // the session's timer
                val t = tickVer.let { ctl?.view?.invoke() } // read again every half second
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(GaColors.Tray).padding(14.dp).testTag("tmStatus")) {
                    val big = when {
                        t == null || !t.active -> stringResource(R.string.tm_status_off)
                        t.expired -> stringResource(R.string.tm_status_done)
                        else -> stringResource(R.string.tm_status_left, clockText(t.remainingMs))
                    }
                    Text(big, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = if (t?.active == true) GaColors.Accent else GaColors.Muted, modifier = Modifier.testTag("tmRemaining"))
                    if (t?.active == true) Text(stringResource(R.string.tm_status_total, (t.totalMs / 60_000).toInt()), fontSize = 12.sp, color = GaColors.Muted)
                    if (ctl != null) Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val running = t?.active == true
                        // Changing the choice never touches a running timer; "重新计时" starts the chosen duration.
                        val label = when {
                            !running -> stringResource(R.string.tm_start)
                            t!!.totalMs != cfg.minutes * 60_000L -> stringResource(R.string.tm_restart_with, cfg.minutes)
                            else -> stringResource(R.string.tm_restart)
                        }
                        Pill(label, primary = true, tag = "tmStart") { ctl.start(cfg.minutes) }
                        if (running) Pill(stringResource(R.string.tm_cancel), primary = false, tag = "tmCancel") { ctl.cancel() }
                    }
                }
                Label(stringResource(R.string.tm_duration))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (m in PlayTimerConfig.DURATIONS) Choice(stringResource(R.string.tm_minutes, m), cfg.minutes == m, "tmDur_$m") { save(cfg.copy(minutes = m)) }
                    val own = cfg.minutes !in PlayTimerConfig.DURATIONS
                    Choice(if (own) stringResource(R.string.tm_custom_value, cfg.minutes) else stringResource(R.string.tm_custom), own, "tmDur_custom") { asking = TmAsk.DURATION }
                }
                Spacer(Modifier.height(10.dp))
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(GaColors.Tray).testTag("tmWarn")) {
                    SwitchRow(stringResource(R.string.tm_warn), null, cfg.warn) { v -> save(cfg.copy(warn = v)) }
                }
            }
            val right: @Composable ColumnScope.() -> Unit = {
                Label(stringResource(R.string.tm_group_remind))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (m in PlayTimerConfig.REMINDERS) Choice(if (m == 0) stringResource(R.string.tm_remind_off) else stringResource(R.string.tm_minutes, m), cfg.remindMinutes == m, "tmRemind_$m") { save(cfg.copy(remindMinutes = m)) }
                    val own = cfg.remindMinutes !in PlayTimerConfig.REMINDERS
                    Choice(if (own) stringResource(R.string.tm_custom_value, cfg.remindMinutes) else stringResource(R.string.tm_custom), own, "tmRemind_custom") { asking = TmAsk.REMIND }
                }
                Text(stringResource(R.string.tm_remind_desc), fontSize = 12.sp, lineHeight = 18.sp, color = GaColors.Muted, modifier = Modifier.padding(start = 4.dp, top = 8.dp))
            }
            if (land) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f), content = left)
                Column(Modifier.weight(1f), content = right)
            } else { left(); right() }
            Spacer(Modifier.height(24.dp))
        }
        asking?.let { a ->
            val current = if (a == TmAsk.DURATION) cfg.minutes else cfg.remindMinutes.takeIf { it > 0 }
            MinutesDialog(
                title = stringResource(if (a == TmAsk.DURATION) R.string.tm_custom_duration else R.string.tm_custom_remind),
                initial = current?.toString().orEmpty(),
                onSave = { m -> save(if (a == TmAsk.DURATION) cfg.copy(minutes = m) else cfg.copy(remindMinutes = m)); asking = null },
                onDismiss = { asking = null },
            )
        }
    }
}

private enum class TmAsk { DURATION, REMIND }

/** Custom whole minutes (1–120): typed by the player; an invalid entry shows the hint and nothing is saved. */
@Composable
private fun MinutesDialog(title: String, initial: String, onSave: (Int) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    var bad by remember { mutableStateOf(false) }
    val ok = { val m = PlayTimerConfig.parseCustom(text); if (m == null) bad = true else onSave(m) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(60); runCatching { focus.requestFocus() } }
    GaDialogFrame(
        title,
        listOf(
            DialogButton(stringResource(R.string.cancel), tag = "dialogCancel", onClick = onDismiss),
            DialogButton(stringResource(R.string.tm_custom_ok), tag = "dialogConfirm") { ok() },
        ),
        onDismiss, tag = "tmCustomDialog",
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                BasicTextField(
                    value = text, onValueChange = { v -> text = v.filter { it.isDigit() }.take(3); bad = false }, singleLine = true,
                    textStyle = TextStyle(fontSize = 22.sp, color = GaColors.Ink, fontWeight = FontWeight.Bold),
                    cursorBrush = SolidColor(GaColors.Accent),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { ok() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).padding(vertical = 6.dp).testTag("tmCustomField"),
                )
                Box(Modifier.fillMaxWidth().height(1.dp).background(if (bad) GaColors.Danger else GaColors.Accent))
            }
            Text(stringResource(R.string.tm_custom_unit), fontSize = 16.sp, color = GaColors.Muted, modifier = Modifier.padding(start = 10.dp, bottom = 8.dp))
        }
        Text(
            stringResource(R.string.tm_custom_range), fontSize = 13.sp, color = if (bad) GaColors.Danger else GaColors.Muted,
            modifier = Modifier.padding(top = 8.dp).testTag(if (bad) "tmCustomBad" else "tmCustomRange"),
        )
    }
}

@Composable
private fun Label(text: String) {
    Text(text, fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 6.dp))
}

@Composable
private fun Choice(text: String, on: Boolean, tag: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(if (on) GaColors.Accent else GaColors.Surface2)
            .clickable(role = Role.RadioButton, onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp).testTag(tag),
    ) { Text(text, color = if (on) GaColors.OnAccent else GaColors.Ink, fontSize = 13.sp, maxLines = 1) }
}

@Composable
private fun Pill(text: String, primary: Boolean, tag: String, onClick: () -> Unit) {
    Text(
        text, fontSize = 15.sp, color = if (primary) GaColors.OnAccent else GaColors.Ink, fontWeight = if (primary) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier.clip(RoundedCornerShape(24.dp))
            .then(if (primary) Modifier.background(GaColors.Accent) else Modifier.border(1.dp, GaOverlay.Edge, RoundedCornerShape(24.dp)))
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 18.dp, vertical = 10.dp).testTag(tag),
    )
}
