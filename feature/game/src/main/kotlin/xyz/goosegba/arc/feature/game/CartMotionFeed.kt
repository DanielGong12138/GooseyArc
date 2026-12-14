// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import xyz.goosegba.arc.core.model.TiltMath
import xyz.goosegba.arc.engine.api.AvInfo
import xyz.goosegba.arc.engine.api.MotionInput
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import kotlin.math.roundToInt
import kotlinx.coroutines.isActive

/**
 * D-126: the phone's accelerometer and gyroscope for a cartridge that has its own motion sensor (GBA tilt / gyro
 * cartridges, GB MBC7; GameRuntime.cartSensors). Separate from [TiltSource] on purpose: a cartridge accelerometer feels
 * real acceleration (shakes and flicks, not only the tilt), and a gyro cartridge feels the turning rate, so the raw
 * accelerometer and gyroscope are read here, not the fused orientation TiltSource gives the skins and Motion input.
 *
 * Listens only while such a game is shown and the app is in the foreground, only to the sensors the cartridge has, at
 * SENSOR_DELAY_GAME (no permission). The readings go to [GameRuntime.cartMotion] in the game picture's screen frame; nothing
 * is stored or sent anywhere. A reading older than [STALE_NS] is dropped (the core then sees a resting cartridge).
 */
class CartMotionFeed(context: Context, private val runtime: GameRuntime, private val sensors: Int) : SensorEventListener {
    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelSensor = if (sensors and AvInfo.SENSOR_ACCEL != 0) sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) else null
    private val gyroSensor = if (sensors and AvInfo.SENSOR_GYRO != 0) sm?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) else null
    /** Screen rotation (Surface.ROTATION_*), set by the game screen. */
    @Volatile var rotation = 0
    @Volatile private var accel: FloatArray? = null
    @Volatile private var gyro: FloatArray? = null
    @Volatile private var accelNs = 0L
    @Volatile private var gyroNs = 0L
    var running = false; private set
    /** Sensor events received (tests: real data arrived). */
    @Volatile var events = 0L; private set
    /** The phone lacks a sensor the cartridge has (shown to the player once). */
    val missing: Boolean get() = (sensors and AvInfo.SENSOR_ACCEL != 0 && accelSensor == null) || (sensors and AvInfo.SENSOR_GYRO != 0 && gyroSensor == null)

    fun start() {
        if (running || sm == null) return
        running = true
        active = this
        accelSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        gyroSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun stop() {
        if (!running) return
        running = false
        sm?.unregisterListener(this)
        if (active === this) active = null
        accel = null; gyro = null
        runtime.cartMotion = null
    }

    override fun onSensorChanged(e: SensorEvent) {
        events++
        when (e.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> { accel = e.values.copyOf(3); accelNs = e.timestamp }
            Sensor.TYPE_GYROSCOPE -> { gyro = e.values.copyOf(3); gyroNs = e.timestamp }
            else -> return
        }
        val now = SystemClock.elapsedRealtimeNanos()
        runtime.cartMotion = toInput(
            accel?.takeIf { now - accelNs < STALE_NS }, gyro?.takeIf { now - gyroNs < STALE_NS }, rotation,
        )
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    companion object {
        /** The feed listening now (tests: lifecycle checks), null when none. */
        @Volatile var active: CartMotionFeed? = null; private set
        const val STALE_NS = 500_000_000L
        private const val G = 9.80665f

        /**
         * Device-frame readings (SensorEvent values: m/s², rad/s) into [MotionInput]: screen frame for [rotation],
         * milli-g and milli-degrees per second. Null when neither reading is there or a value is not finite.
         */
        fun toInput(accel: FloatArray?, gyro: FloatArray?, rotation: Int): MotionInput? {
            if (accel == null && gyro == null) return null
            val a = accel?.let { TiltMath.toScreen(TiltMath.Vec(it[0], it[1], it[2]), rotation) }
            val w = gyro?.let { TiltMath.toScreen(TiltMath.Vec(it[0], it[1], it[2]), rotation) }
            fun mg(v: Float) = (v / G * 1000f)
            fun mdps(v: Float) = Math.toDegrees(v.toDouble()).toFloat() * 1000f
            val vals = floatArrayOf(
                a?.let { mg(it.x) } ?: 0f, a?.let { mg(it.y) } ?: 0f, a?.let { mg(it.z) } ?: 0f,
                w?.let { mdps(it.x) } ?: 0f, w?.let { mdps(it.y) } ?: 0f, w?.let { mdps(it.z) } ?: 0f,
            )
            if (vals.any { !it.isFinite() }) return null
            val r = vals.map { it.roundToInt() }
            return MotionInput(r[0].coerceIn(-32767, 32767), r[1].coerceIn(-32767, 32767), r[2].coerceIn(-32767, 32767), r[3], r[4], r[5])
        }
    }
}

/**
 * D-126: runs a [CartMotionFeed] while this game screen is in the foreground, the game is running (not paused) and the
 * loaded game's cartridge has a motion sensor; stopped when the game pauses, the app goes to the background, the screen
 * leaves or another game is loaded.
 */
@androidx.compose.runtime.Composable
internal fun CartMotion(runtime: GameRuntime) {
    val sensors by runtime.cartSensors.collectAsState()
    if (sensors == 0) return
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val feed = remember(runtime, sensors) { CartMotionFeed(ctx.applicationContext, runtime, sensors) }
    val view = androidx.compose.ui.platform.LocalView.current
    val orient = androidx.compose.ui.platform.LocalConfiguration.current.orientation
    // live screen rotation (also a 180° landscape flip, which does not change [orient]); cheap cached read, 4 times a second
    LaunchedEffect(feed) { while (kotlinx.coroutines.currentCoroutineContext().isActive) { feed.rotation = ScreenRotation.get(ctx); kotlinx.coroutines.delay(250) } }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var started by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) }
    DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> started = true
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> started = false
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val state by runtime.state.collectAsState()
    val want = started && state == RuntimeState.Running
    DisposableEffect(feed, want) {
        if (want) feed.start() else feed.stop()
        onDispose { feed.stop() }
    }
}
