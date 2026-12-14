// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * SENSOR-1 (D-119, docs/expansion/SENSOR_PLAN.md): the pure part of the shared tilt sensor. Everything here works on
 * plain numbers, so it is tested on the JVM; the Android listener (TiltSource) only feeds it.
 *
 * Conventions: a gravity vector is in the sensor's device frame (x right, y up along the natural portrait screen,
 * z out of the screen), in m/s² or any unit (only its direction counts). Screen rotation 0 / 1 / 2 / 3 = Surface
 * ROTATION_0 / 90 / 180 / 270. Angles are in degrees: pitch > 0 = top edge tilted away from the player,
 * roll > 0 = right edge tilted down.
 */
object TiltMath {
    data class Vec(val x: Float, val y: Float, val z: Float) {
        val length: Float get() = sqrt(x * x + y * y + z * z)
        fun normalized(): Vec { val l = length; return Vec(x / l, y / l, z / l) }
    }

    data class Tilt(val pitch: Float, val roll: Float)

    /** "Up" direction (as TYPE_GRAVITY reports it: +z when lying face up) from a rotation vector (x, y, z[, w]) as given by TYPE_(GAME_)ROTATION_VECTOR. */
    fun gravityFromRotationVector(rv: FloatArray): Vec {
        val x = rv[0]; val y = rv[1]; val z = rv[2]
        val w = if (rv.size > 3) rv[3] else sqrt(maxOf(0f, 1f - x * x - y * y - z * z))
        // third row of the rotation matrix (device -> world): world up expressed in device coordinates
        val gx = 2f * (x * z - w * y)
        val gy = 2f * (y * z + w * x)
        val gz = 1f - 2f * (x * x + y * y)
        return Vec(gx, gy, gz)
    }

    /** Device-frame vector turned into the screen frame for the current display rotation (as remapCoordinateSystem). */
    fun toScreen(v: Vec, rotation: Int): Vec = when (rotation and 3) {
        0 -> v
        // ROTATION_90 = the device turned 90° counter-clockwise (Display.getRotation): its natural right edge is now
        // the top and its natural top the left side, so screen x = -device y, screen y = device x.
        // (The earlier version used the remapCoordinateSystem(AXIS_Y, AXIS_MINUS_X) pairs, which are for rotation
        // MATRICES; applied to vectors they turned every landscape reading by 180°. Found from the owner's report and
        // the recorded run rd-GyroProbeTest-12111536: the right edge pressed down read as the right edge lifted.)
        1 -> Vec(-v.y, v.x, v.z)
        2 -> Vec(-v.x, -v.y, v.z)
        else -> Vec(v.y, -v.x, v.z)
    }

    /** Pitch / roll of a screen-frame gravity direction (screen facing up: 0 / 0). */
    fun tiltOf(g: Vec): Tilt {
        val n = g.normalized()
        val pitch = Math.toDegrees(atan2(-n.y.toDouble(), n.z.toDouble())).toFloat()
        val roll = Math.toDegrees(atan2(-n.x.toDouble(), sqrt((n.y * n.y + n.z * n.z).toDouble()))).toFloat()
        return Tilt(pitch, roll)
    }

    /** Tilt relative to a neutral pose taken when the player calibrated (their usual grip = 0 / 0). */
    fun relative(t: Tilt, neutral: Tilt): Tilt = Tilt(wrap(t.pitch - neutral.pitch), wrap(t.roll - neutral.roll))

    private fun wrap(a: Float): Float { var x = a; while (x > 180f) x -= 360f; while (x < -180f) x += 360f; return x }

    /** A reading is usable: finite, not zero-length; for gravity / accelerometer readings also near 1 g. */
    fun plausible(v: Vec, expectG: Boolean): Boolean {
        if (!v.x.isFinite() || !v.y.isFinite() || !v.z.isFinite()) return false
        val l = v.length
        if (l < 1e-3f) return false
        return !expectG || l in 4f..16f
    }

    /**
     * Exponential smoothing by time, not by sample count, so a lower sample rate gives the same feel. [tauMs] is the
     * time constant; a jump larger than [maxStepDeg] within one sample is taken as a glitch and ignored once (a second
     * one in a row is accepted: the device really turned).
     */
    class Smoother(private val tauMs: Float = 60f, private val maxStepDeg: Float = 60f) {
        private var last: Tilt? = null
        private var lastNs = 0L
        private var rejected = false
        var glitches = 0; private set

        fun reset() { last = null; rejected = false }

        fun update(t: Tilt, ns: Long): Tilt {
            val prev = last
            if (prev == null) { last = t; lastNs = ns; return t }
            val dt = ((ns - lastNs) / 1e6f).coerceAtLeast(0f)
            if (!rejected && (abs(t.pitch - prev.pitch) > maxStepDeg || abs(t.roll - prev.roll) > maxStepDeg)) {
                rejected = true; glitches++; return prev
            }
            rejected = false
            val a = 1f - exp(-dt / tauMs)
            val out = Tilt(prev.pitch + (t.pitch - prev.pitch) * a, prev.roll + (t.roll - prev.roll) * a)
            last = out; lastNs = ns
            return out
        }
    }

    /** No new sample for longer than [staleMs]: the data is no longer valid (sensor stopped). */
    fun stale(lastSampleNs: Long, nowNs: Long, staleMs: Long = 500): Boolean = lastSampleNs == 0L || nowNs - lastSampleNs > staleMs * 1_000_000

    /** Direction keys from a relative tilt (top edge away = up, right edge down = right) with a dead zone and hysteresis (no flicker at the edge). */
    class Directions(private val deadDeg: Float = 8f, private val hysteresisDeg: Float = 3f) {
        private var up = false; private var down = false; private var left = false; private var right = false

        fun reset() { up = false; down = false; left = false; right = false }

        /** Returns the held directions as (up, down, left, right). */
        fun update(t: Tilt): BooleanArray {
            fun gate(on: Boolean, v: Float) = if (on) v > deadDeg - hysteresisDeg else v > deadDeg
            up = gate(up, t.pitch); down = gate(down, -t.pitch)
            left = gate(left, -t.roll); right = gate(right, t.roll)
            return booleanArrayOf(up, down, left, right)
        }
    }
}
