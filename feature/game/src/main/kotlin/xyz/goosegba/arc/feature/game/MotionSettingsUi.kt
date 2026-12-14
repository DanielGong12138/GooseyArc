// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.SliderRow
import xyz.goosegba.arc.core.designsystem.SwitchRow
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.GlassBall
import xyz.goosegba.arc.core.model.GyroAim
import xyz.goosegba.arc.core.model.MotionConfig
import xyz.goosegba.arc.core.model.MotionDir
import xyz.goosegba.arc.core.model.MotionInput
import xyz.goosegba.arc.core.model.MotionMode
import xyz.goosegba.arc.core.model.NeutralCalibrator
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.SettingKeys
import xyz.goosegba.arc.core.model.TiltMath
import kotlin.math.roundToInt

/** Arrows for a direction set (live feedback, the input display). */
fun motionArrows(b: Int): String = when (b) {
    0 -> "·"
    MotionDir.UP -> "↑"; MotionDir.DOWN -> "↓"; MotionDir.LEFT -> "←"; MotionDir.RIGHT -> "→"
    MotionDir.UP or MotionDir.LEFT -> "↖"; MotionDir.UP or MotionDir.RIGHT -> "↗"
    MotionDir.DOWN or MotionDir.LEFT -> "↙"; MotionDir.DOWN or MotionDir.RIGHT -> "↘"
    else -> "?"
}

/**
 * X-MOTION-01 / 05 settings page ("体感操控"): mode, sensor support, calibration with live tilt and direction feedback,
 * angles, four / eight directions, inversion, ball material, collision sound and vibration, reset. While the page is
 * open the game is paused, so the page takes its own UI-rate subscription to the same shared sensor source (no second
 * system listener). Default angles are candidates until real phones are measured.
 */
/** What the settings page shows of the live tilt (rounded, so identical readings do not recompose). */
private data class LiveTilt(val rel: TiltMath.Tilt?, val dirs: Int)
private fun round1(v: Float) = Math.round(v * 10f) / 10f

@Composable
fun MotionSettingsScreen(settings: SettingsStore, platform: Platform, autoCalibrate: Boolean = false, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val source = remember { TiltSource.get(ctx) }
    val stored by remember { settings.text(MotionConfig.KEY) }.collectAsState(initial = null)
    val cfg = MotionConfig.fromJson(stored)
    fun save(c: MotionConfig) { scope.launch { settings.setText(MotionConfig.KEY, c.sane().toJson()) } }
    val gyro = remember { GyroSource.get(ctx) }
    // a phone without a gyroscope falls back to the calibrated tilt (as the game does)
    val gyroOn = gyro.available
    val supported = gyroOn || source.kind != TiltSource.Kind.NONE
    // live preview: own subscriptions while the page is shown (the tilt source also gives the gyroscope its "up")
    DisposableEffect(source) { val s = source.subscribe(TiltSource.Rate.UI); onDispose { s.close() } }
    DisposableEffect(gyroOn) { val s = if (gyroOn) gyro.subscribe(TiltSource.Rate.FAST) else null; onDispose { s?.close() } }
    val aim = remember { GyroAim() }
    val gyroOnNow by rememberUpdatedState(gyroOn)
    // Live reading: polled 20 times a second (cheap arithmetic); the page only recomposes when what it shows changes
    // (tilt rounded to 0.1°, directions, data present). Reading the sample flow directly recomposed the whole page on
    // every sensor sample (found by MotionDeviceTest m05, run p6mo-a16-12092357).
    val input = remember { MotionInput(cfg) }
    LaunchedEffect(stored) { input.config = cfg }
    var calibrating by remember { mutableStateOf(autoCalibrate && source.kind != TiltSource.Kind.NONE) }
    var calDone by remember { mutableStateOf(false) }
    val calibrator = remember { NeutralCalibrator() }
    val cfgNow by rememberUpdatedState(cfg)
    var live by remember { mutableStateOf(LiveTilt(null, 0)) }
    LaunchedEffect(source) {
        var lastNs = Long.MIN_VALUE
        var aimRot = -1
        while (isActive) {
            val s = source.latest.value
            val c = cfgNow
            if (gyroOnNow) {
                val g = gyro.latest.value?.takeIf { gyro.valid() }
                if (g != null && g.rotation != aimRot) { aim.reset(); aimRot = g.rotation }
                val rel = g?.let { aim.feed(it.rate, it.total, s?.takeIf { source.valid() }?.up, it.ns, c) }
                val d = input.update(rel)
                val next = LiveTilt(rel?.let { TiltMath.Tilt(round1(it.pitch), round1(it.roll)) }, d)
                if (next != live) live = next
                delay(20); continue
            }
            aimRot = -1
            val abs = if (s != null && source.valid()) TiltMath.tiltOf(s.up) else null
            if (abs != null && s!!.ns != lastNs) {
                lastNs = s.ns
                if (calibrating) calibrator.feed(abs, s.ns)?.let { n ->
                    save(c.copy(neutralPitch = n.pitch, neutralRoll = n.roll, calibrated = true)); calibrating = false; calDone = true
                }
            }
            val rel = abs?.let { TiltMath.relative(it, TiltMath.Tilt(c.neutralPitch, c.neutralRoll)) }
            val d = input.update(rel)
            val next = LiveTilt(rel?.let { TiltMath.Tilt(round1(it.pitch), round1(it.roll)) }, d)
            if (next != live) live = next
            delay(50)
        }
    }
    val rel = live.rel
    val dirs = live.dirs
    // preview ball (own physics, same tilt)
    val matName by settings.string(SettingKeys.ballMaterial).collectAsState(initial = SettingKeys.ballMaterial.default)
    val view = remember(matName) { GlassView(ballMaterialOf(matName)).also { it.simulated = source.simulated } }
    val ball = remember { GlassBall() }
    val relNow by rememberUpdatedState(rel); val dirsNow by rememberUpdatedState(dirs); val sensNow by rememberUpdatedState(cfg.sensitivity)
    LaunchedEffect(view) {
        while (isActive) {
            // at rest: check 20 times a second instead of every frame (power; lets the page go idle)
            fun step() { if (gyroOnNow) ball.follow(relNow, SystemClock.elapsedRealtimeNanos(), cfgNow.triggerDeg + GyroAim.RANGE_DEG, sensNow) else ball.advance(relNow, SystemClock.elapsedRealtimeNanos(), sensNow) }
            if (ball.resting) { view.dirs = dirsNow; delay(if (gyroOnNow) 16 else 50); step(); if (ball.resting) continue }
            withFrameNanos { }
            step()
            view.x = ball.x; view.y = ball.y; view.dirs = dirsNow
        }
    }
    val soundOn by settings.bool(SettingKeys.motionSound).collectAsState(initial = true)
    val soundVol by settings.int(SettingKeys.motionSoundVolume).collectAsState(initial = SettingKeys.motionSoundVolume.default)
    val vibOn by settings.bool(SettingKeys.motionVibrate).collectAsState(initial = false)
    var sens by remember(cfg.sensitivity) { mutableFloatStateOf(cfg.sensitivity) }
    var dead by remember(cfg.deadDeg) { mutableFloatStateOf(cfg.deadDeg) }
    var trig by remember(cfg.triggerDeg) { mutableFloatStateOf(cfg.triggerDeg) }
    var rls by remember(cfg.releaseDeg) { mutableFloatStateOf(cfg.releaseDeg) }
    var vol by remember(soundVol) { mutableFloatStateOf(soundVol.toFloat()) }
    BackHandler { onBack() }
    Box(Modifier.fillMaxSize().background(GaColors.Bg).pointerInput(Unit) { detectTapGestures { } }.testTag("motionSettings")) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("‹", fontSize = 26.sp, color = GaColors.Ink, modifier = Modifier.clip(CircleShape).clickable(onClick = onBack).padding(horizontal = 8.dp).testTag("mtBack"))
                Text(stringResource(R.string.mt_entry), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink, modifier = Modifier.weight(1f))
            }
            // D-132-A: only when it matters - no gyroscope (tilt is used instead) or no attitude sensor at all
            if (!gyroOn) Text(stringResource(if (supported) R.string.mt_gyro_missing else R.string.mt_unsupported), fontSize = 12.sp,
                color = if (supported) GaColors.Muted else GaColors.Accent, modifier = Modifier.padding(top = 6.dp).testTag("mtSupport"))
            Spacer(Modifier.height(8.dp))
            IdSeg(listOf(stringResource(R.string.mt_mode_dpad), stringResource(R.string.mt_mode_glass), stringResource(R.string.mt_mode_mixed)), cfg.mode.ordinal, "mtMode") { i ->
                val m = MotionMode.entries[i]
                if (m == MotionMode.DPAD || supported) { save(cfg.copy(mode = m)); if (m != MotionMode.DPAD && !gyroOn && !cfg.calibrated) { calibrator.reset(); calibrating = true; calDone = false } }
            }
            if (gyroOn) Text(stringResource(R.string.mt_gyro), fontSize = 15.sp, color = GaColors.Ink, modifier = Modifier.padding(start = 12.dp, top = 12.dp).testTag("mtGyroTitle"))
            // live feedback + preview container
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
                Canvas(Modifier.size(120.dp).testTag("mtPreview")) { drawGlassContainer(center, size.minDimension / 2f * 0.92f, view, platform, 1f) }
                Spacer(Modifier.width(16.dp))
                Column {
                    Text(when {
                            rel == null -> stringResource(R.string.mt_no_data)
                            gyroOn -> stringResource(R.string.mt_turn, rel!!.pitch.roundToInt(), rel.roll.roundToInt())
                            else -> stringResource(R.string.mt_tilt, rel!!.pitch.roundToInt(), rel.roll.roundToInt()) },
                        fontSize = 13.sp, color = GaColors.Ink, modifier = Modifier.testTag("mtTilt"))
                    // D-133 UI-D16: without motion data there is no direction to show (the "·" read like missing data); display only, D-128 untouched
                    if (rel != null) Text(stringResource(R.string.mt_dirs, motionArrows(dirs)), fontSize = 22.sp, color = GaColors.Accent, modifier = Modifier.padding(top = 4.dp).testTag("mtDirs"))
                    if (!gyroOn) Text(when { calibrating -> stringResource(R.string.mt_cal_hold); calDone -> stringResource(R.string.mt_cal_done); cfg.calibrated -> stringResource(R.string.mt_cal_ok); else -> stringResource(R.string.mt_cal_none) },
                        fontSize = 12.sp, color = if (calibrating) GaColors.Accent else GaColors.Muted, modifier = Modifier.padding(top = 4.dp).testTag("mtCalState"))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (gyroOn) Text(stringResource(R.string.mt_recenter), fontSize = 14.sp, color = GaColors.Accent,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { aim.recenter() }.padding(8.dp).testTag("mtRecenter"))
                else Text(stringResource(if (calibrating) R.string.mt_cal_cancel else R.string.mt_calibrate), fontSize = 14.sp, color = if (supported) GaColors.Accent else GaColors.Faint,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = supported) { if (calibrating) calibrating = false else { calibrator.reset(); calDone = false; calibrating = true } }.padding(8.dp).testTag("mtCalibrate"))
            }
            SliderRow(stringResource(R.string.mt_sens), "${(sens * 100).roundToInt()}%", sens, 0.5f..2f, 14, { sens = (it * 10).roundToInt() / 10f }) { save(cfg.copy(sensitivity = sens)) }
            SliderRow(stringResource(R.string.mt_dead), "${dead.roundToInt()}°", dead, 0f..20f, 19, { dead = it.roundToInt().toFloat() }) { save(cfg.copy(deadDeg = dead)) }
            SliderRow(stringResource(R.string.mt_trigger), "${trig.roundToInt()}°", trig, 5f..40f, 34, { trig = it.roundToInt().toFloat() }) { save(cfg.copy(triggerDeg = trig)) }
            SliderRow(stringResource(R.string.mt_release), "${rls.roundToInt()}°", rls, 2f..38f, 35, { rls = it.roundToInt().toFloat() }) { save(cfg.copy(releaseDeg = rls)) }
            Box(Modifier.testTag("mtEight")) { SwitchRow(stringResource(R.string.mt_eight), null, cfg.eightWay) { save(cfg.copy(eightWay = it)) } }
            Box(Modifier.testTag("mtInvX")) { SwitchRow(stringResource(R.string.mt_inv_x), null, cfg.invertX) { save(cfg.copy(invertX = it)) } }
            Box(Modifier.testTag("mtInvY")) { SwitchRow(stringResource(R.string.mt_inv_y), null, cfg.invertY) { save(cfg.copy(invertY = it)) } }
            Text(stringResource(R.string.mt_material), fontSize = 15.sp, color = GaColors.Ink, modifier = Modifier.padding(start = 12.dp, top = 10.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val names = listOf("ice" to R.string.mt_mat_ice, "emerald" to R.string.mt_mat_emerald, "amber" to R.string.mt_mat_amber,
                    "amethyst" to R.string.mt_mat_amethyst, "silver" to R.string.mt_mat_silver, "obsidian" to R.string.mt_mat_obsidian)
                for ((key, res) in names) {
                    val on = key == matName
                    Text(stringResource(res), fontSize = 13.sp, color = if (on) Color.Black else GaColors.Ink,
                        modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(if (on) GaColors.Accent else Color(0xFF2A3038)).clickable { scope.launch { settings.setString(SettingKeys.ballMaterial, key) } }
                            .padding(horizontal = 12.dp, vertical = 6.dp).testTag("mtMat_$key"))
                }
            }
            Box(Modifier.testTag("mtSound")) { SwitchRow(stringResource(R.string.mt_sound), null, soundOn) { v -> scope.launch { settings.setBool(SettingKeys.motionSound, v) } } }
            SliderRow(stringResource(R.string.mt_sound_vol), "${vol.roundToInt()}%", vol, 0f..100f, 19, { vol = it }) { scope.launch { settings.setInt(SettingKeys.motionSoundVolume, vol.roundToInt()) } }
            Box(Modifier.testTag("mtVib")) { SwitchRow(stringResource(R.string.mt_vibrate), null, vibOn) { v -> scope.launch { settings.setBool(SettingKeys.motionVibrate, v) } } }
            Text(stringResource(R.string.id_reset), fontSize = 14.sp, color = GaColors.Accent, modifier = Modifier.padding(vertical = 6.dp).clip(RoundedCornerShape(8.dp)).clickable {
                scope.launch {
                    settings.setText(MotionConfig.KEY, null); settings.setString(SettingKeys.ballMaterial, SettingKeys.ballMaterial.default)
                    settings.setBool(SettingKeys.motionSound, true); settings.setInt(SettingKeys.motionSoundVolume, SettingKeys.motionSoundVolume.default); settings.setBool(SettingKeys.motionVibrate, false)
                }
            }.padding(8.dp).testTag("mtReset"))
            Spacer(Modifier.height(120.dp))
        }
    }
}
