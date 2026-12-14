// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import xyz.goosegba.arc.core.model.TiltMath.Tilt
import xyz.goosegba.arc.core.model.TiltMath.Vec
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Gyroscope steering (owner feedback 2026-12-11): directions from how the phone is TILTED, measured with the gyroscope so
 * they follow the hand at once: "the side pressed down is the direction", like a ball on a tray. The same gesture gives
 * the same direction in landscape and portrait, held upright, leaning back or lying flat.
 * (The first version took left / right from turning about the vertical, as a shooter's gyro aim; the owner's recorded
 * gestures, run rd-GyroProbeTest-12111536, were tilts: right edge pressed down while flat, which that version ignored.)
 *
 * Input: the gyroscope's angular rate in the screen frame (x right, y up along the screen as shown now, z out of the
 * screen; TiltMath.toScreen with the live display rotation) in °/s, the running sum of it (°), and the world "up" in
 * the same frame from the tilt sensor when it has one.
 *
 * Axes, both horizontal in the world: f = the horizontal direction "away from the player" in the plane of the screen's
 * up axis (up × screen x), r = the horizontal direction to the player's right (f × up).
 *  - right: turning about f = the right edge going down (lying flat: about the screen's y axis; held upright: like a
 *    steering wheel, about the axis into the screen);
 *  - up: turning about r the other way = the top edge going away from the player / down.
 * Without an "up" the phone is taken as leaning back 45°.
 *
 * Output: a [Tilt] in the degrees MotionInput / GlassBall use (pitch = up, roll = right), so hysteresis, sensitivity,
 * eight / four ways, inversion and the ball work unchanged:
 * the tilt since the last [reset] (start, resume, screen turned, "re-centre"), limited to [MotionConfig.triggerDeg] +
 * [RANGE_DEG] so tilting back always releases quickly. Inside the release zone, while the phone is still, the reading
 * is pulled back to 0 at [RECENTER_DPS] (removes drift, never a held direction).
 */
class GyroAim {
    var right = 0f; private set
    var up = 0f; private set
    private var last: Vec? = null
    private var lastNs = Long.MIN_VALUE

    fun reset() { right = 0f; up = 0f; last = null; lastNs = Long.MIN_VALUE }

    /** Re-centre without losing the reference: the current pose becomes the centre. */
    fun recenter() { right = 0f; up = 0f }

    fun feed(rateDps: Vec, totalDeg: Vec, worldUp: Vec?, ns: Long, cfg: MotionConfig): Tilt {
        val (f, r) = axes(worldUp)
        // physical degrees times GAIN (and the wrist's shorter forward / back reach: PITCH_GAIN more for up / down)
        fun turnRight(v: Vec): Float = (v.x * f.x + v.y * f.y + v.z * f.z) * GAIN
        fun turnUp(v: Vec): Float = -(v.x * r.x + v.y * r.y + v.z * r.z) * GAIN * PITCH_GAIN
        val p = last
        val dt = if (lastNs == Long.MIN_VALUE) 0f else ((ns - lastNs) / 1e9f).coerceIn(0f, 0.1f)
        last = totalDeg; lastNs = ns
        if (p != null) {
            val d = Vec(totalDeg.x - p.x, totalDeg.y - p.y, totalDeg.z - p.z)
            // a jump larger than anyone can turn between two readings is a sensor restart, not a turn
            if (abs(d.x) < MAX_STEP_DEG && abs(d.y) < MAX_STEP_DEG && abs(d.z) < MAX_STEP_DEG) { right += turnRight(d); up += turnUp(d) }
        }
        val lim = cfg.triggerDeg + RANGE_DEG
        right = right.coerceIn(-lim, lim); up = up.coerceIn(-lim, lim)
        val still = sqrt(rateDps.x * rateDps.x + rateDps.y * rateDps.y + rateDps.z * rateDps.z) < STILL_DPS
        if (still && dt > 0f) {
            val step = RECENTER_DPS * dt
            if (abs(right) < cfg.releaseDeg) right = toward0(right, step)
            if (abs(up) < cfg.releaseDeg) up = toward0(up, step)
        }
        return Tilt(up, right)
    }

    /** World-horizontal "away" and "right" axes in screen coordinates for this "up" (see the class comment). */
    private fun axes(worldUp: Vec?): Pair<Vec, Vec> {
        val u = worldUp?.takeIf { it.x.isFinite() && it.y.isFinite() && it.z.isFinite() && it.length > 1e-3f }?.normalized() ?: DEFAULT_UP
        // f = up × screen x = (0, u.z, -u.y); a phone standing on its side (up along screen x) has no such axis: screen y
        val fl = sqrt(u.z * u.z + u.y * u.y)
        val f = if (fl > 0.2f) Vec(0f, u.z / fl, -u.y / fl) else Vec(0f, 1f, 0f)
        // r = f × up
        val r = Vec(f.y * u.z - f.z * u.y, f.z * u.x - f.x * u.z, f.x * u.y - f.y * u.x).normalized()
        return f to r
    }

    private fun toward0(v: Float, step: Float) = if (v > 0f) maxOf(0f, v - step) else minOf(0f, v + step)

    companion object {
        /**
         * Owner feedback 2026-12-11 (2nd): "no direct change from up to down / left to right, the ball lags, up / down is
         * hardest". Physical degrees are counted 1.6 times: the default 14° trigger / 10° release are 8.75° / 6.25° of
         * real tilt; up / down another 1.25 times (7° / 5°).
         */
        const val GAIN = 1.6f
        const val PITCH_GAIN = 1.25f
        /**
         * How far past the trigger angle the tilt is still counted (was 20: going from a held direction to the opposite
         * one then took about 48° of reading; now 14 + 4 + 14 = 32 = 20° of real tilt left / right, 16° up / down).
         */
        const val RANGE_DEG = 4f
        /** Below this turning speed (°/s) the phone counts as still. */
        const val STILL_DPS = 3f
        /** Drift removal speed (°/s) inside the release zone while still. */
        const val RECENTER_DPS = 1f
        const val MAX_STEP_DEG = 45f
        private val DEFAULT_UP = Vec(0f, 0.7071f, 0.7071f)
    }
}
