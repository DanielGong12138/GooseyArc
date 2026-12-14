// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import xyz.goosegba.arc.core.model.TiltMath
import xyz.goosegba.arc.core.model.TiltMath.Vec

/**
 * The rotation of the screen as it is shown now (Surface.ROTATION_*), kept current by a display listener: also catches
 * a 180° turn from one landscape side to the other, which does not change the configuration's orientation. Before
 * this (owner feedback 2026-12-11) the sensor axes used a rotation only the game screen set, and only on an
 * orientation change: the Motion settings page and a flipped landscape mapped the axes wrongly.
 */
object ScreenRotation {
    @Volatile private var rotation = 0
    @Volatile private var dm: DisplayManager? = null

    fun get(context: Context): Int {
        if (dm == null) synchronized(this) {
            if (dm == null) {
                val m = context.applicationContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return rotation
                rotation = m.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 0
                m.registerDisplayListener(object : DisplayManager.DisplayListener {
                    override fun onDisplayAdded(id: Int) {}
                    override fun onDisplayRemoved(id: Int) {}
                    override fun onDisplayChanged(id: Int) { if (id == Display.DEFAULT_DISPLAY) rotation = m.getDisplay(id)?.rotation ?: rotation }
                }, Handler(Looper.getMainLooper()))
                dm = m
            }
        }
        return rotation
    }
}

/**
 * The gyroscope (TYPE_GYROSCOPE), shared like [TiltSource]: registered only while a subscription is open and the app
 * is in the foreground. Each sample is turned into the screen frame with the live screen rotation and published with
 * the running sum of the turn, so a reader that skips samples (the flow keeps only the latest) still gets the whole
 * turn from the difference of two sums. No permission is needed at these rates; nothing is stored or sent.
 */
class GyroSource(private val backend: Backend) {
    interface Backend {
        val available: Boolean
        /** Starts delivering angular rates (rad/s, device frame, as SensorEvent.values) to [sink] at [periodUs]. */
        fun start(periodUs: Int, sink: (FloatArray, Long) -> Unit)
        fun stop()
        /** Surface.ROTATION_* of the screen now. */
        fun rotation(): Int
        fun nowNs(): Long = SystemClock.elapsedRealtimeNanos()
    }

    /** [rate] in °/s and [total] in ° (screen frame at the time of each sample), [rotation] the screen rotation used. */
    data class Sample(val rate: Vec, val total: Vec, val rotation: Int, val ns: Long)

    inner class Subscription internal constructor(val rate: TiltSource.Rate) : AutoCloseable {
        @Volatile var open = true; private set
        override fun close() { if (open) { open = false; changed() } }
    }

    private val subs = ArrayList<Subscription>()
    private var foreground = true
    private var runningPeriod = 0
    private var sum = Vec(0f, 0f, 0f)
    private var lastNs = Long.MIN_VALUE

    var starts = 0; private set
    var stops = 0; private set
    var samples = 0L; private set
    val available: Boolean get() = backend.available
    val listening: Boolean get() = runningPeriod != 0
    val simulated: Boolean get() = backend !is AndroidBackend

    private val _latest = MutableStateFlow<Sample?>(null)
    val latest: StateFlow<Sample?> = _latest.asStateFlow()

    fun valid(): Boolean { val s = _latest.value ?: return false; return listening && !TiltMath.stale(s.ns, backend.nowNs()) }

    @Synchronized fun subscribe(rate: TiltSource.Rate): Subscription { val s = Subscription(rate); subs += s; apply(); return s }

    @Synchronized fun setForeground(fg: Boolean) { if (foreground != fg) { foreground = fg; apply() } }

    @Synchronized private fun changed() { subs.removeAll { !it.open }; apply() }

    private fun apply() {
        val want = if (!foreground || !backend.available) 0 else subs.filter { it.open }.minOfOrNull { it.rate.periodUs } ?: 0
        if (want == runningPeriod) return
        if (runningPeriod != 0) { backend.stop(); stops++ }
        runningPeriod = want
        if (want != 0) {
            _latest.value = null; sum = Vec(0f, 0f, 0f); lastNs = Long.MIN_VALUE
            backend.start(want, ::onValues); starts++
        }
    }

    @Synchronized private fun onValues(v: FloatArray, ns: Long) {
        if (v.size < 3 || !v[0].isFinite() || !v[1].isFinite() || !v[2].isFinite()) return
        val rot = backend.rotation()
        val r = TiltMath.toScreen(Vec(Math.toDegrees(v[0].toDouble()).toFloat(), Math.toDegrees(v[1].toDouble()).toFloat(), Math.toDegrees(v[2].toDouble()).toFloat()), rot)
        val dt = if (lastNs == Long.MIN_VALUE) 0f else ((ns - lastNs) / 1e9f).coerceIn(0f, 0.1f)
        lastNs = ns
        sum = Vec(sum.x + r.x * dt, sum.y + r.y * dt, sum.z + r.z * dt)
        samples++
        _latest.value = Sample(r, sum, rot, ns)
    }

    class AndroidBackend(context: Context) : Backend {
        private val app = context.applicationContext
        private val sm = app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        private val sensor: Sensor? = sm?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        override val available: Boolean = sensor != null
        private var listener: SensorEventListener? = null

        override fun start(periodUs: Int, sink: (FloatArray, Long) -> Unit) {
            val s = sensor ?: return
            val l = object : SensorEventListener {
                override fun onSensorChanged(e: SensorEvent) = sink(e.values.copyOf(), e.timestamp)
                override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}
            }
            listener = l
            sm?.registerListener(l, s, periodUs)
        }

        override fun stop() { listener?.let { sm?.unregisterListener(it) }; listener = null }
        override fun rotation(): Int = ScreenRotation.get(app)
    }

    companion object {
        @Volatile private var shared: GyroSource? = null
        fun get(context: Context): GyroSource = shared ?: synchronized(this) {
            shared ?: GyroSource(AndroidBackend(context.applicationContext)).also { shared = it }
        }
        /** Tests: replace the app-wide instance (null = back to the real sensor on next [get]). */
        fun replaceForTest(s: GyroSource?) { shared = s }
    }
}
