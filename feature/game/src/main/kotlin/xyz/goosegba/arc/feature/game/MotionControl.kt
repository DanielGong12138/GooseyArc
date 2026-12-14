// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.model.GlassBall
import xyz.goosegba.arc.core.model.GyroAim
import xyz.goosegba.arc.core.model.MotionConfig
import xyz.goosegba.arc.core.model.MotionDir
import xyz.goosegba.arc.core.model.MotionInput
import xyz.goosegba.arc.core.model.MotionMode
import xyz.goosegba.arc.core.model.TiltMath
import xyz.goosegba.arc.engine.api.Buttons

/**
 * X-MOTION-01 / X-SENSOR-02: one per game screen. Subscribes to the shared [TiltSource] only while a tilt mode is on,
 * the game is running (not paused) and the app is in the foreground; otherwise the subscription is closed and the tilt
 * directions are released at once. After any pause the old direction is never reused: the source drops its last
 * sample when it restarts, and the input state is reset.
 *
 * Directions go straight from each sample to [GameRuntime.setMotion] (no smoothing delay beyond one 20 ms glitch
 * filter step); the glass ball ([ball]) reads the same relative tilt but runs its own physics in the view.
 */
class MotionController(private val source: TiltSource, private val runtime: GameRuntime, private val gyro: GyroSource? = null) {
    @Volatile var config: MotionConfig = MotionConfig()
        set(v) { field = v.sane(); input.config = field; configState.value = field; release("config") }
    /** The same configuration as Compose state (the pad switches between the D-pad and the glass container). */
    val configState = androidx.compose.runtime.mutableStateOf(MotionConfig())
    private val input = MotionInput(config)
    private val smoother = TiltMath.Smoother(tauMs = 20f)
    private val aim = GyroAim()
    private var gsub: GyroSource.Subscription? = null
    private var aimRotation = -1
    val ball = GlassBall()
    private var sub: TiltSource.Subscription? = null

    /** The last calibrated tilt (null without fresh data). Read by the view and the input display. */
    @Volatile var relative: TiltMath.Tilt? = null; private set
    /** The tilt the last sample gave before calibration (for the calibration page). */
    @Volatile var absolute: TiltMath.Tilt? = null; private set
    @Volatile var bits = 0; private set
    // diagnostics (tests, performance display)
    @Volatile var updates = 0L; private set
    @Volatile var releases = 0L; private set
    @Volatile var lastReleaseWhy = ""; private set
    /** A motion sensor subscription is open (the tilt one, the gyroscope one, or both). */
    val subscribed: Boolean get() = sub?.open == true || gsub?.open == true
    val simulated: Boolean get() = source.simulated

    private var foreground = true

    /** Gyroscope styles need a gyroscope; without one the older tilt is used. */
    val usesGyro: Boolean get() = gyro?.available == true
    private val sensorOk: Boolean get() = if (usesGyro) true else source.kind != TiltSource.Kind.NONE

    val wanted: Boolean get() = config.mode != MotionMode.DPAD && foreground && !runtime.isPaused && sensorOk

    @Synchronized fun setForeground(fg: Boolean) { foreground = fg; source.setForeground(fg); gyro?.setForeground(fg); sync() }

    /** Opens / closes the subscription to match [wanted]; releases the directions whenever it is not wanted. */
    @Synchronized fun sync() {
        if (wanted) {
            // the tilt source also gives the gyroscope its "up" direction (turns about the vertical)
            var started = false
            if (sub?.open != true && source.kind != TiltSource.Kind.NONE) { sub = source.subscribe(TiltSource.Rate.GAME); started = true }
            // 100 samples a second for the gyroscope (latency), the tilt "up" changes slowly: 50 a second
            if (usesGyro) { if (gsub?.open != true) { gsub = gyro!!.subscribe(TiltSource.Rate.FAST); started = true } }
            else if (gsub != null) { gsub?.close(); gsub = null; started = true }
            if (started) release("start")
        } else {
            if (sub != null) { sub?.close(); sub = null }
            if (gsub != null) { gsub?.close(); gsub = null }
            if (bits != 0 || relative != null) release(if (runtime.isPaused) "paused" else "off")
        }
    }

    /** One sensor sample (or null when the source has none). */
    @Synchronized fun onSample(s: TiltSource.Sample?) {
        if (!wanted || s == null || usesGyro) return
        val abs = TiltMath.tiltOf(s.up)
        absolute = abs
        val c = config
        val rel = TiltMath.relative(smoother.update(abs, s.ns), TiltMath.Tilt(c.neutralPitch, c.neutralRoll))
        relative = rel
        bits = input.update(rel)
        runtime.setMotion(toButtons(bits))
        updates++
    }

    /** One gyroscope sample (gyroscope styles): the turn in screen axes, "up" from the tilt source when it is fresh. */
    @Synchronized fun onGyro(g: GyroSource.Sample?) {
        if (!wanted || g == null || !usesGyro) return
        // the screen turned: the old turn means something else now, start again from here
        if (g.rotation != aimRotation) { if (aimRotation != -1) release("rotation"); aimRotation = g.rotation; aim.reset() }
        val c = config
        val up = source.latest.value?.takeIf { source.valid() }?.up
        // no smoothing step: the gyroscope is already smooth, and every 20 ms of filtering was felt as lag
        val rel = aim.feed(g.rate, g.total, up, g.ns, c)
        relative = rel
        bits = input.update(rel)
        runtime.setMotion(toButtons(bits))
        updates++
    }

    /** Gyroscope angle style: the current pose becomes the centre (the "re-centre" action). */
    @Synchronized fun recenter() { aim.recenter(); smoother.reset() }

    /** Called every 100 ms: keeps the subscription in step with [wanted]; no fresh sample for 500 ms → release (sensor stopped / sleeping). */
    @Synchronized fun checkStale() {
        // pause / resume and similar changes produce no sample while closed: reopen from here
        if (!wanted || sub?.open != true) { sync(); if (!wanted) return }
        val fresh = if (usesGyro) gyro!!.valid() else source.valid()
        if (!fresh && (bits != 0 || relative != null)) release("stale")
    }

    @Synchronized fun release(why: String) {
        input.reset(); smoother.reset(); aim.reset(); relative = null; bits = 0
        runtime.setMotion(0)
        releases++; lastReleaseWhy = why
    }

    @Synchronized fun close() { sub?.close(); sub = null; gsub?.close(); gsub = null; release("closed") }

    companion object {
        fun toButtons(b: Int): Int = (if (b and MotionDir.UP != 0) Buttons.UP else 0) or (if (b and MotionDir.DOWN != 0) Buttons.DOWN else 0) or
            (if (b and MotionDir.LEFT != 0) Buttons.LEFT else 0) or (if (b and MotionDir.RIGHT != 0) Buttons.RIGHT else 0)

        /** The controller of the game on screen (tests, input display). */
        @Volatile var active: MotionController? = null
    }
}

/** X-MOTION-01 merge rule: any touch / controller direction in [buttons] replaces the tilt directions [motion] entirely. */
fun mergeMotion(buttons: Int, motion: Int): Int = if (buttons and GameRuntime.DIRS != 0) buttons else buttons or motion

/** Creates the game's [MotionController] and wires it to settings, lifecycle, the sensor and pause state. */
@Composable
fun rememberMotion(runtime: GameRuntime, settings: SettingsStore): MotionController {
    val ctx: Context = LocalContext.current
    val source = remember { TiltSource.get(ctx) }
    val gyro = remember { GyroSource.get(ctx) }
    val ctl = remember(runtime) { MotionController(source, runtime, gyro) }
    val cfgText by remember(settings) { settings.text(MotionConfig.KEY) }.collectAsState(initial = null)
    LaunchedEffect(cfgText) { ctl.config = MotionConfig.fromJson(cfgText); ctl.sync() }
    // screen rotation: the tilt is taken in screen axes; a turn drops the current direction (new samples needed)
    val view = androidx.compose.ui.platform.LocalView.current
    val orient = androidx.compose.ui.platform.LocalConfiguration.current.orientation
    LaunchedEffect(orient) {
        @Suppress("DEPRECATION") val rot = runCatching { view.display?.rotation }.getOrNull() ?: 0
        if (source.rotation != rot) { source.rotation = rot; ctl.release("rotation") }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, ctl) {
        MotionController.active = ctl
        val obs = LifecycleEventObserver { _, e ->
            when (e) { Lifecycle.Event.ON_START -> ctl.setForeground(true); Lifecycle.Event.ON_STOP -> ctl.setForeground(false); else -> Unit }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs); ctl.close(); if (MotionController.active === ctl) MotionController.active = null }
    }
    // samples (as they come) and a 100 ms real-time check for pause / stale data (not the test clock: Dispatchers.Default)
    LaunchedEffect(ctl) { withContext(Dispatchers.Default) { source.latest.collectLatest { ctl.onSample(it) } } }
    LaunchedEffect(ctl) { withContext(Dispatchers.Default) { gyro.latest.collectLatest { ctl.onGyro(it) } } }
    LaunchedEffect(ctl) { withContext(Dispatchers.Default) { while (isActive) { ctl.checkStale(); delay(100) } } }
    return ctl
}
