// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import android.content.ContextWrapper
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaOverlay
import xyz.goosegba.arc.core.designsystem.LocalGaReduceMotion
import xyz.goosegba.arc.core.designsystem.SwitchRow
import xyz.goosegba.arc.core.i18n.R

/** The activity (or other lifecycle owner) behind a Compose context: its lifecycle is the app's foreground / background. */
internal fun Context.lifecycleOwner(): LifecycleOwner? {
    var c: Context? = this
    while (c != null) {
        if (c is LifecycleOwner) return c
        c = (c as? ContextWrapper)?.baseContext
    }
    return null
}

/**
 * E3-D audio focus of the game (USAGE_GAME): requested while the game screen is open and the setting is on. A call, an
 * alarm, navigation or another app's sound takes it away ([onChange] true); a transient loss gives it back by itself
 * ([onChange] false). No permission is involved (no phone-state permission: a call is seen only as a focus loss).
 * Ducking is left to the system (the game keeps running quieter).
 */
class GameAudioFocus(ctx: Context) {
    private val am = ctx.getSystemService(AudioManager::class.java)
    /** Called on the main thread: true = lost, false = back. */
    var onChange: ((Boolean) -> Unit)? = null
    private val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        .setWillPauseWhenDucked(false)
        .setOnAudioFocusChangeListener({ f ->
            when (f) {
                AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> onChange?.invoke(true)
                AudioManager.AUDIOFOCUS_GAIN -> onChange?.invoke(false)
                else -> Unit
            }
        }, Handler(Looper.getMainLooper()))
        .build()

    /** True when the game holds the focus now (also when there is no audio service at all). */
    fun request(): Boolean = am == null || am.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    fun abandon() { am?.abandonAudioFocusRequest(req) }
}

/** Texts of the auto pause (resolved once per composition of the game screen). */
class PauseTexts(
    private val names: Map<PauseReason, String>,
    val paused: String,
    val autoPaused: String,
    val tapContinue: String,
    private val needs: Map<PauseReason, String>,
    private val resumedFmt: String,
) {
    fun name(r: PauseReason) = names[r] ?: r.id
    /** What the player must do before "继续" works. */
    fun blocked(r: PauseReason) = needs[r] ?: name(r)
    fun resumed(r: PauseReason) = resumedFmt.format(name(r))
}

@Composable
fun rememberPauseTexts(): PauseTexts {
    val names = mapOf(
        PauseReason.PLAYER to stringResource(R.string.ap_r_player),
        PauseReason.BACKGROUND to stringResource(R.string.ap_r_background),
        PauseReason.SCREEN_LOCK to stringResource(R.string.ap_r_screen_lock),
        PauseReason.AUDIO_FOCUS to stringResource(R.string.ap_r_audio_focus),
        PauseReason.GAMEPAD to stringResource(R.string.ap_r_gamepad),
        PauseReason.PAGE to stringResource(R.string.ap_r_page),
        PauseReason.TIMER to stringResource(R.string.ap_r_timer),
        PauseReason.EXIT to stringResource(R.string.ap_r_exit),
        PauseReason.CORE_ERROR to stringResource(R.string.ap_r_core_error),
    )
    val needs = mapOf(
        PauseReason.GAMEPAD to stringResource(R.string.ap_need_gamepad),
        PauseReason.SCREEN_LOCK to stringResource(R.string.ap_need_unlock),
        PauseReason.AUDIO_FOCUS to stringResource(R.string.ap_need_audio),
        PauseReason.TIMER to stringResource(R.string.ap_need_timer),
    )
    val paused = stringResource(R.string.qm_paused); val auto = stringResource(R.string.ap_auto_paused)
    val tap = stringResource(R.string.ap_tap_continue); val resumed = stringResource(R.string.ap_hint_resumed)
    return remember(names, needs, paused, auto, tap, resumed) { PauseTexts(names, paused, auto, tap, needs, resumed) }
}

/**
 * The paused note over the game. The player's own pause keeps the E3-A look ("已暂停 · 轻触继续", tag playerPaused); an
 * automatic pause names its reason and what is still needed (tag autoPaused). A tap is the player's "继续"; it does
 * nothing while a blocking reason is left (the caller then shows what is needed).
 */
@Composable
fun PausedNote(active: Set<PauseReason>, waiting: Boolean, cause: PauseReason?, t: PauseTexts, onTap: () -> Unit, extra: (@Composable () -> Unit)? = null) {
    val blockers = active - PauseReason.PLAYER - PauseReason.PAGE
    val playerOnly = PauseReason.PLAYER in active && blockers.isEmpty()
    Box(
        Modifier.fillMaxSize().background(Color(0x66000000)).pointerInput(Unit) { detectTapGestures { onTap() } }.testTag(if (playerOnly) "playerPaused" else "autoPaused"),
        contentAlignment = Alignment.Center,
    ) {
        if (playerOnly) {
            Text(t.paused, fontSize = 16.sp, color = GaColors.Ink, modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(Color(0xCC000000)).padding(horizontal = 20.dp, vertical = 12.dp))
        } else {
            val why = blockers.firstOrNull() ?: cause ?: PauseReason.PLAYER
            Column(
                Modifier.widthIn(max = 320.dp).clip(RoundedCornerShape(20.dp)).background(Color(0xCC000000)).padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    if (PauseReason.PLAYER in active) t.paused.substringBefore(" · ") + " · " + t.name(why) else t.autoPaused.format(t.name(why)),
                    fontSize = 16.sp, color = GaColors.Ink, textAlign = TextAlign.Center, modifier = Modifier.testTag("apNoteTitle"),
                )
                Text(
                    blockers.firstOrNull()?.let { t.blocked(it) } ?: t.tapContinue,
                    fontSize = 13.sp, color = if (blockers.isEmpty()) GaColors.Accent else GaColors.Muted, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 4.dp).testTag(if (blockers.isEmpty()) "apNoteContinue" else "apNoteBlocked"),
                )
                extra?.invoke()
            }
        }
    }
}

/** What the settings page shows as "当前暂停原因" (a snapshot of the running game's controller). */
data class PauseNow(val active: Set<PauseReason>, val waiting: Boolean, val pages: Set<String>)

/**
 * E3-D auto-pause settings (in the in-game settings): the conditions that can be switched off, the ones that always
 * pause (lifecycle / resources), the resume mode, in-app hints and the current pause reasons. Stored at once in the
 * portable settings ([AutoPauseConfig.KEY]: settings.json, E0-S sync, full backup) — configuration only.
 */
@Composable
fun AutoPauseSettingsScreen(settings: SettingsStore, now: PauseNow?, t: PauseTexts, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val cfg by remember { settings.text(AutoPauseConfig.KEY).map { AutoPauseConfig.fromJson(it) } }.collectAsState(initial = AutoPauseConfig())
    fun save(c: AutoPauseConfig) { scope.launch { settings.setText(AutoPauseConfig.KEY, c.toJson()) } }
    val conf = LocalConfiguration.current
    val land = conf.screenWidthDp > conf.screenHeightDp
    BackHandler { onBack() }

    Box(Modifier.fillMaxSize().background(GaColors.Bg).pointerInput(Unit) { detectTapGestures { } }.testTag("autoPauseSettings")) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("‹", fontSize = 26.sp, color = GaColors.Ink, modifier = Modifier.clip(CircleShape).clickable(onClick = onBack).padding(horizontal = 8.dp).testTag("apBack"))
                Text(stringResource(R.string.ap_title), fontSize = 22.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink, modifier = Modifier.weight(1f))
            }
            val left: @Composable ColumnScope.() -> Unit = {
                Section(stringResource(R.string.ap_group_conditions))
                Card("apAudio") { SwitchRow(stringResource(R.string.ap_audio), stringResource(R.string.ap_audio_desc), cfg.audioFocus) { v -> save(cfg.copy(audioFocus = v)) } }
                Spacer(Modifier.height(8.dp))
                Card("apGamepad") { SwitchRow(stringResource(R.string.ap_gamepad), stringResource(R.string.ap_gamepad_desc), cfg.gamepad) { v -> save(cfg.copy(gamepad = v)) } }
                Section(stringResource(R.string.ap_group_forced))
                for ((r, d) in listOf(
                    PauseReason.BACKGROUND to R.string.ap_forced_background, PauseReason.SCREEN_LOCK to R.string.ap_forced_lock, PauseReason.PAGE to R.string.ap_forced_pages,
                )) ForcedRow(t.name(r), stringResource(d), "apForced_${r.id}")
            }
            val right: @Composable ColumnScope.() -> Unit = {
                Section(stringResource(R.string.ap_group_resume))
                ModeCard(stringResource(R.string.ap_resume_manual), null, cfg.resume == ResumeMode.MANUAL, "apResumeManual") { save(cfg.copy(resume = ResumeMode.MANUAL)) }
                Spacer(Modifier.height(8.dp))
                ModeCard(stringResource(R.string.ap_resume_auto), null, cfg.resume == ResumeMode.AUTO, "apResumeAuto") { save(cfg.copy(resume = ResumeMode.AUTO)) }
                Spacer(Modifier.height(8.dp))
                Card("apHints") { SwitchRow(stringResource(R.string.ap_hints), stringResource(R.string.ap_hints_desc), cfg.hints) { v -> save(cfg.copy(hints = v)) } }
                if (now != null) {
                    Section(stringResource(R.string.ap_now))
                    val shown = now.active - PauseReason.PAGE
                    val lines = shown.map { t.name(it) } + (if (now.waiting) listOf(stringResource(R.string.ap_now_waiting)) else emptyList())
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(GaColors.Tray).padding(horizontal = 14.dp, vertical = 10.dp).testTag("apNow")) {
                        if (lines.isEmpty()) Text(stringResource(R.string.ap_now_page), fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.testTag("apNowNone"))
                        for (l in lines) Row(Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(6.dp).clip(CircleShape).background(GaColors.Accent))
                            Text(l, fontSize = 14.sp, color = GaColors.Ink, modifier = Modifier.padding(start = 8.dp).testTag("apNowItem"))
                        }
                    }
                }
            }
            if (land) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f), content = left)
                Column(Modifier.weight(1f), content = right)
            } else { left(); right() }
            Column(Modifier.padding(top = 16.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(GaColors.Surface).padding(14.dp).testTag("apNotes")) {
                Text(stringResource(R.string.ap_note_title), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink, modifier = Modifier.padding(bottom = 6.dp))
                for (r in listOf(R.string.ap_note_2, R.string.ap_note_3, R.string.ap_note_4)) Row(Modifier.padding(vertical = 3.dp)) {
                    Text("•", fontSize = 13.sp, color = GaColors.Accent, modifier = Modifier.padding(end = 8.dp))
                    Text(stringResource(r), fontSize = 13.sp, lineHeight = 19.sp, color = GaColors.Muted)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Section(text: String) {
    Text(text, fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 6.dp))
}

@Composable
private fun Card(tag: String, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(GaColors.Tray).testTag(tag)) { content() }
}

/** A condition that cannot be switched off (lifecycle / resources): shown, with "始终". */
@Composable
private fun ForcedRow(name: String, desc: String, tag: String) {
    Row(
        Modifier.padding(bottom = 8.dp).fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp)).background(GaColors.Surface).padding(horizontal = 14.dp, vertical = 8.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(name, fontSize = 15.sp, color = GaColors.Ink, maxLines = 1)
            Text(desc, fontSize = 12.sp, color = GaColors.Muted)
        }
        Text(stringResource(R.string.ap_always), fontSize = 12.sp, color = GaColors.Faint, modifier = Modifier.padding(start = 8.dp))
    }
}

/** One resume mode: the selected one has the gold edge and a filled dot. */
@Composable
private fun ModeCard(name: String, desc: String?, on: Boolean, tag: String, onClick: () -> Unit) {
    val reduce = LocalGaReduceMotion.current
    val edge by animateColorAsState(if (on) GaColors.Accent.copy(alpha = 0.75f) else Color.Transparent, if (reduce) snap() else tween(180), label = "apEdge")
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(12.dp)).background(GaColors.Tray).border(1.dp, edge, RoundedCornerShape(12.dp))
            .clickable(role = Role.RadioButton, onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(18.dp).clip(CircleShape).border(1.6.dp, if (on) GaColors.Accent else GaOverlay.Edge, CircleShape), contentAlignment = Alignment.Center) {
            if (on) Box(Modifier.size(9.dp).clip(CircleShape).background(GaColors.Accent).testTag("${tag}On"))
        }
        Column(Modifier.padding(start = 12.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(name, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink, maxLines = 1)
            if (!desc.isNullOrEmpty()) Text(desc, fontSize = 12.sp, color = GaColors.Muted)
        }
    }
}
