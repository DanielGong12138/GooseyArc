// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import xyz.goosegba.arc.core.model.TiltMath
import xyz.goosegba.arc.core.model.TiltMath.Vec

/**
 * SENSOR-1 (D-119, docs/expansion/SENSOR_PLAN.md): the one system sensor listener shared by every tilt feature
 * (Holographic / Crystal Core skins, Motion direction input, glass ball). Features [subscribe] with the rate they need;
 * the listener is registered while at least one subscription is open and the app is in the foreground, at the highest
 * rate asked for, and unregistered otherwise. It publishes the raw "up" direction in screen coordinates; neutral pose,
 * sensitivity and smoothing belong to each feature (TiltMath).
 *
 * No permission is needed (rates up to SENSOR_DELAY_GAME); nothing is stored or sent anywhere.
 */
class TiltSource(private val backend: Backend) {
    /** Which sensor kind is used, best first (see SENSOR_PLAN §2). */
    enum class Kind(val expectG: Boolean) { GAME_ROTATION_VECTOR(false), ROTATION_VECTOR(false), GRAVITY(true), ACCELEROMETER(true), NONE(false) }

    /** How often a subscriber wants samples. */
    enum class Rate(val periodUs: Int) { UI(66_000), GAME(20_000), FAST(10_000) }

    /** The Android side, replaceable in tests (and by the labelled "simulated tilt" demo source). */
    interface Backend {
        val kind: Kind
        /** Starts delivering samples to [sink] (values as SensorEvent.values, timestamp in ns) at [periodUs]. */
        fun start(periodUs: Int, sink: (FloatArray, Long) -> Unit)
        fun stop()
        fun nowNs(): Long = SystemClock.elapsedRealtimeNanos()
        /** The live screen rotation (Surface.ROTATION_*); null = use [TiltSource.rotation] as set by the caller (tests). */
        fun rotation(): Int? = null
    }

    data class Sample(val up: Vec, val ns: Long)

    inner class Subscription internal constructor(val rate: Rate) : AutoCloseable {
        @Volatile var open = true; private set
        override fun close() { if (open) { open = false; changed() } }
    }

    private val subs = ArrayList<Subscription>()
    private var foreground = true
    private var runningPeriod = 0
    /** Screen rotation (Surface.ROTATION_*) for backends without a live one (tests); the real sensor reads the display. */
    @Volatile var rotation = 0

    /** Times the system listener was registered / unregistered (tests: no duplicate listeners, released when unused). */
    var starts = 0; private set
    var stops = 0; private set
    var samples = 0L; private set
    var rejected = 0L; private set
    val listening: Boolean get() = runningPeriod != 0
    val kind: Kind get() = backend.kind
    /** Not the real sensor (tests / demo): every picture drawn from it carries the "simulated" mark. */
    val simulated: Boolean get() = backend !is AndroidBackend

    private val _latest = MutableStateFlow<Sample?>(null)
    /** The last plausible sample; check [valid] before using it (a stopped sensor keeps its last value here). */
    val latest: StateFlow<Sample?> = _latest.asStateFlow()

    /** A sample arrived within the last [TiltMath.stale] window and the listener is running. */
    fun valid(): Boolean { val s = _latest.value ?: return false; return listening && !TiltMath.stale(s.ns, backend.nowNs()) }

    @Synchronized fun subscribe(rate: Rate): Subscription {
        val s = Subscription(rate); subs += s; apply(); return s
    }

    /** App to the background / back to the foreground: the listener stops while in the background. */
    @Synchronized fun setForeground(fg: Boolean) { if (foreground != fg) { foreground = fg; apply() } }

    @Synchronized private fun changed() { subs.removeAll { !it.open }; apply() }

    private fun apply() {
        val want = if (!foreground || backend.kind == Kind.NONE) 0 else subs.filter { it.open }.minOfOrNull { it.rate.periodUs } ?: 0
        if (want == runningPeriod) return
        if (runningPeriod != 0) { backend.stop(); stops++ }
        runningPeriod = want
        if (want != 0) {
            _latest.value = null
            backend.start(want, ::onValues); starts++
        }
    }

    private fun onValues(v: FloatArray, ns: Long) {
        val k = backend.kind
        val up = when (k) {
            Kind.GAME_ROTATION_VECTOR, Kind.ROTATION_VECTOR -> TiltMath.gravityFromRotationVector(v)
            else -> Vec(v[0], v[1], v[2])
        }
        if (!TiltMath.plausible(up, k.expectG)) { rejected++; return }
        samples++
        _latest.value = Sample(TiltMath.toScreen(up, backend.rotation() ?: rotation), ns)
    }

    /** The real sensor. Picks the best kind the device has; the listener is the only one in the app. */
    class AndroidBackend(context: Context) : Backend {
        private val app = context.applicationContext
        private val sm = app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        override fun rotation(): Int = ScreenRotation.get(app)
        private val picked: Pair<Kind, Sensor>? = sm?.let { m ->
            listOf(Kind.GAME_ROTATION_VECTOR to Sensor.TYPE_GAME_ROTATION_VECTOR, Kind.ROTATION_VECTOR to Sensor.TYPE_ROTATION_VECTOR,
                Kind.GRAVITY to Sensor.TYPE_GRAVITY, Kind.ACCELEROMETER to Sensor.TYPE_ACCELEROMETER)
                .firstNotNullOfOrNull { (k, t) -> m.getDefaultSensor(t)?.let { k to it } }
        }
        override val kind: Kind = picked?.first ?: Kind.NONE
        private var listener: SensorEventListener? = null

        override fun start(periodUs: Int, sink: (FloatArray, Long) -> Unit) {
            val (_, sensor) = picked ?: return
            val l = object : SensorEventListener {
                override fun onSensorChanged(e: SensorEvent) = sink(e.values.copyOf(), e.timestamp)
                override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}
            }
            listener = l
            sm?.registerListener(l, sensor, periodUs)
        }

        override fun stop() { listener?.let { sm?.unregisterListener(it) }; listener = null }
    }

    companion object {
        @Volatile private var shared: TiltSource? = null
        /** The app-wide instance (one system listener for the whole app). */
        fun get(context: Context): TiltSource = shared ?: synchronized(this) {
            shared ?: TiltSource(AndroidBackend(context.applicationContext)).also { shared = it }
        }
        /** Tests: replace the app-wide instance (null = back to the real sensor on next [get]). */
        fun replaceForTest(s: TiltSource?) { shared = s }
    }
}
