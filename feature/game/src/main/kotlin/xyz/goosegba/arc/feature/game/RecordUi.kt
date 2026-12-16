// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import androidx.compose.foundation.background
import kotlin.math.roundToInt
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import xyz.goosegba.arc.core.data.DeviceEncoderCaps
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.NdsRecLayout
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.RecFailure
import xyz.goosegba.arc.core.model.RecLayout
import xyz.goosegba.arc.core.model.RecQuality
import xyz.goosegba.arc.core.model.RecResult
import xyz.goosegba.arc.core.model.RecSettings
import xyz.goosegba.arc.core.model.RecSource
import xyz.goosegba.arc.core.model.RecState
import xyz.goosegba.arc.core.model.SettingKeys

/** The game screen's handle on recording: start / stop from the quick menu, the pause menu or the badge. */
class RecordControl(val recorder: GameRecorder, private val begin: () -> RecFailure?, private val onFail: (RecFailure) -> Unit) {
    val busy get() = recorder.busy
    fun toggle() { if (recorder.busy) recorder.stop() else begin()?.let(onFail) }
    fun startOrReport() { if (!recorder.busy) begin()?.let(onFail) }
    fun stop() = recorder.stop()

    companion object {
        /** The running game screen's control (tests; one game screen at a time). */
        @Volatile var active: RecordControl? = null
    }
}

/**
 * One recorder per game screen (runtime). Reads the recording settings, follows the game's pause (a paused game is not
 * recorded), and ends the recording when the screen goes (exit, switch): the file is still finished and saved.
 */
@Composable
fun rememberRecording(
    settings: SettingsStore, runtime: GameRuntime, audio: GameAudio, contentId: String, title: String, platform: Platform,
    filterNow: () -> Triple<DisplayFilter, Float, ColorAdjust>, imported: ImportedEffect? = null, onHint: (String) -> Unit,
): RecordControl {
    val ctx = LocalContext.current
    val source by settings.string(SettingKeys.recSource).collectAsState(SettingKeys.recSource.default)
    val scale by settings.string(SettingKeys.recScale).collectAsState(SettingKeys.recScale.default)
    val fps by settings.string(SettingKeys.recFps).collectAsState(SettingKeys.recFps.default)
    val quality by settings.string(SettingKeys.recQuality).collectAsState(SettingKeys.recQuality.default)
    val withAudio by settings.bool(SettingKeys.recAudio).collectAsState(SettingKeys.recAudio.default)
    val ndsLayout by settings.string(SettingKeys.recNdsLayout).collectAsState(SettingKeys.recNdsLayout.default)
    val wanted = RecSettings(RecSource.of(source), scale.toIntOrNull() ?: 2, fps.toIntOrNull() ?: 30, RecQuality.of(quality), withAudio, NdsRecLayout.of(ndsLayout))
    val wantedNow by rememberUpdatedState(wanted)
    val hintNow by rememberUpdatedState(onHint)
    val filter by rememberUpdatedState(filterNow)
    val currentEffect by rememberUpdatedState(imported)
    val recorder = remember(runtime) { GameRecorder(DeviceEncoderCaps) }
    val control = remember(recorder) {
        RecordControl(recorder, begin = {
            val size = runtime.frameSize()
            if (size == null) RecFailure.NOT_READY else {
                val (w, h) = size
                val screens = runtime.screens
                val r = RecLayout.resolve(wantedNow, w, h, screens, DeviceEncoderCaps)
                if (r == null) RecFailure.NO_ENCODER else {
                    val src = if (r.source == RecSource.FILTERED) {
                        val (f, s, adj) = filter()
                        FilteredFrameSource(runtime, w, h, screens, r.scale, f, s, adj, currentEffect, r.ndsLayout)
                    } else RawFrameSource(runtime, w, h, screens, r.scale)
                    recorder.start(r, src, audio, runtime.sampleRate, GameRecorder.Meta(contentId, title, platform)) { runtime.isPaused }
                }
            }
        }, onFail = { hintNow(failText(ctx, it)) })
    }
    LaunchedEffect(recorder) {
        recorder.state.collect { s ->
            when (s) {
                is RecState.Recording -> if (!s.paused && recorder.recordedMs == 0L) hintNow(
                    ctx.getString(R.string.rec_started, ctx.getString(if (s.withAudio) R.string.rec_with_audio else R.string.rec_no_audio)),
                )
                is RecState.Done -> hintNow(resultText(ctx, s.result, recorder.lowSpaceStop))
                else -> Unit
            }
        }
    }
    DisposableEffect(control) {
        RecordControl.active = control
        onDispose { if (RecordControl.active === control) RecordControl.active = null; recorder.stop() }
    }
    return control
}

fun failText(ctx: Context, f: RecFailure): String = ctx.getString(when (f) {
    RecFailure.NO_ENCODER -> R.string.rec_fail_no_encoder
    RecFailure.NO_SPACE -> R.string.rec_fail_no_space
    RecFailure.ENCODER_ERROR -> R.string.rec_fail_encoder
    RecFailure.TOO_SHORT -> R.string.rec_fail_short
    RecFailure.CHECK_FAILED -> R.string.rec_fail_check
    RecFailure.NOT_READY -> R.string.rec_fail_not_ready
})

fun resultText(ctx: Context, r: RecResult, lowSpace: Boolean): String = when (r) {
    is RecResult.Failed -> failText(ctx, r.reason)
    is RecResult.Saved -> when {
        r.pendingPublic -> ctx.getString(R.string.rec_saved_pending, clock(r.durationMs))
        lowSpace -> ctx.getString(R.string.rec_saved_lowspace, r.shown)
        else -> ctx.getString(R.string.rec_saved, r.shown, clock(r.durationMs))
    }
}

fun clock(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60) }

/**
 * "● 01:23" while recording (Ⅱ when paused, "保存中" while finishing); pause / resume and stop next to it.
 * P6 §7.2: placed by [cfg] (automatic from [obstacles] / [anchor], or the player's place) and stepped aside from the bars
 * and prompts in [avoid]. Only the two buttons take touches, and only while the badge covers no key and no touch screen:
 * elsewhere the badge shows the time alone and every touch reaches the game (stop and pause stay in the menu).
 */
@Composable
fun RecordingBadge(
    control: RecordControl, modifier: Modifier = Modifier, cfg: RecBadgeConfig = RecBadgeConfig(),
    obstacles: () -> List<PerfObstacle> = { emptyList() }, avoid: () -> List<AvoidArea> = { emptyList() },
    anchor: ((w: Float, pw: Float, ph: Float) -> Pair<Float, Float>)? = null,
    protectStylus: Boolean = false,
) {
    val s by control.recorder.state.collectAsState()
    if (s !is RecState.Recording && s !is RecState.Finishing) return
    var ms by remember { mutableLongStateOf(0L) }
    LaunchedEffect(s) { while (true) { ms = control.recorder.recordedMs; delay(250) } }
    val paused = (s as? RecState.Recording)?.paused == true
    val ctx = LocalContext.current
    BoxWithConstraints(modifier.fillMaxSize().testTag("recBadgeLayer")) {
        var size by remember { mutableStateOf(IntSize.Zero) }
        var origin by remember { mutableStateOf<Offset?>(null) }
        var live by remember(protectStylus) { mutableStateOf(!protectStylus) }
        val hit = LocalViewConfiguration.current.minimumTouchTargetSize
        val minimum = maxOf(hit.width, hit.height, 48.dp).value * LocalDensity.current.density
        val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
        val density = LocalDensity.current.density
        val gap = 6f * density
        Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() })
        Row(
            Modifier.offset {
                val o = origin ?: Offset.Zero
                fun AvoidArea.local() = AvoidArea(l - o.x, t - o.y, r - o.x, b - o.y)
                val pw = size.width * cfg.scale; val ph = size.height * cfg.scale
                val obs = obstacles().map { PerfObstacle(it.area.local(), it.weight) }
                val a = anchor?.invoke(w, pw, ph) ?: (w / 2 to ph / 2)
                val (x, y) = RecBadgeMath.place(cfg, w, h, pw, ph, obs, avoid().map { it.local() }, a, 12f * density, gap)
                val l = if (protectStylus) {
                    origin != null && RecBadgeMath.clearOfStylus(x, y, pw, ph, obs, minimum, cfg.scale)
                } else RecBadgeMath.buttonsLive(x, y, pw, ph, obs)
                if (l != live) live = l
                RecBadgeStats.placed = "${x.roundToInt()},${y.roundToInt()},${pw.roundToInt()},${ph.roundToInt()};live=$l"
                if (obs != RecBadgeStats.lastObs) {
                    RecBadgeStats.lastObs = obs
                    RecBadgeStats.keyAreas = obs.filter { it.weight >= PerfAutoPlace.KEY }.joinToString(" ") { k -> "${k.area.l.roundToInt()},${k.area.t.roundToInt()},${k.area.r.roundToInt()},${k.area.b.roundToInt()}" }
                }
                IntOffset(x.roundToInt(), y.roundToInt())
            }.onSizeChanged { size = it }
                .graphicsLayer { scaleX = cfg.scale; scaleY = cfg.scale; alpha = cfg.alpha; transformOrigin = TransformOrigin(0f, 0f) }
                .clip(RoundedCornerShape(14.dp)).background(Color(0xCC000000)).padding(horizontal = 10.dp, vertical = 4.dp)
                .testTag(if (live) "recBadge" else "recBadge_passive"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (s is RecState.Finishing) { Text(ctx.getString(R.string.rec_finishing), color = Color.White, fontSize = 12.sp, modifier = Modifier.testTag("recFinishing")); return@Row }
            Box(Modifier.size(9.dp).clip(CircleShape).background(if (paused) Color(0xFF9E9E9E) else Color(0xFFE53935)))
            Text(clock(ms) + if (paused) " · " + ctx.getString(R.string.rec_paused) else "", color = Color.White, fontSize = 12.sp, modifier = Modifier.testTag("recTime"))
            // the buttons keep their size when passive, so the badge does not change size (and place) with them
            val btn = { tag: String, onClick: () -> Unit -> Modifier.let { if (live) it.clickable(onClick = onClick) else it }.padding(horizontal = 4.dp).testTag(if (live) tag else tag + "_off") }
            Text(if (control.recorder.userPaused) "▶" else "Ⅱ", color = Color.White.copy(alpha = if (live) 1f else 0.35f), fontSize = 14.sp,
                modifier = btn("recPause") { control.recorder.userPaused = !control.recorder.userPaused })
            Text("■", color = Color(0xFFFF8A80).copy(alpha = if (live) 1f else 0.35f), fontSize = 14.sp, modifier = btn("recStop") { control.stop() })
        }
    }
}

/** Test probe (P6 §7.2): where the badge was last placed (layer px) and whether its buttons work. Never read by the app. */
object RecBadgeStats {
    /** "x,y,w,h;live=…" in layer px. */
    @Volatile @JvmField var placed = ""
    /** Keys and touch screens the place kept clear of, "l,t,r,b …" in layer px. */
    @Volatile @JvmField var keyAreas = ""
    @Volatile @JvmField var lastObs: Any? = null
}
