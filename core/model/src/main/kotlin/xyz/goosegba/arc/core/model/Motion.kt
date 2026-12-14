// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/*
 * GooseyArc Motion (X-MOTION-01 / 02, STUDIO_MOTION_PLAN §3). Two independent consumers of the same calibrated tilt:
 *  - MotionInput: game directions, computed straight from the tilt with trigger / release hysteresis (no delay);
 *  - GlassBall: the visual ball, its own fixed-step physics. Its position never decides a direction (§10.4).
 * Default angles are CANDIDATES (no real phone data yet).
 */

enum class MotionMode { DPAD, GLASS, MIXED }

/**
 * Motion configuration. The directions come from the gyroscope (the phone's tilt since the start / last re-centre, in
 * screen axes; see [GyroAim]) - the only way offered to players since D-132-A. A phone without a gyroscope falls back
 * to the absolute tilt against the calibrated neutral pose ([neutralPitch], [neutralRoll], [calibrated]); that is a
 * device fallback, not a choice. Texts written by earlier versions carry a `style` field (GYRO_ANGLE / GYRO_RATE /
 * TILT): it is ignored on reading and no longer written, so every stored configuration becomes the gyroscope one with
 * all its other values kept.
 */
data class MotionConfig(
    val mode: MotionMode = MotionMode.DPAD,
    val triggerDeg: Float = 14f,
    val releaseDeg: Float = 10f,
    val deadDeg: Float = 8f,
    val sensitivity: Float = 1f,
    val eightWay: Boolean = true,
    val invertX: Boolean = false,
    val invertY: Boolean = false,
    val neutralPitch: Float = 0f,
    val neutralRoll: Float = 0f,
    val calibrated: Boolean = false,
) {
    /** Release must be below trigger and at or above the dead zone; everything clamped to sane ranges. */
    fun sane(): MotionConfig {
        val dead = deadDeg.coerceIn(0f, 30f)
        val trig = triggerDeg.coerceIn(dead + 1f, 45f)
        return copy(deadDeg = dead, triggerDeg = trig, releaseDeg = releaseDeg.coerceIn(dead, trig - 1f), sensitivity = sensitivity.coerceIn(0.5f, 2f),
            neutralPitch = neutralPitch.coerceIn(-90f, 90f), neutralRoll = neutralRoll.coerceIn(-90f, 90f))
    }

    fun toJson(): String = "{\"v\":1,\"mode\":\"${mode.name}\",\"trigger\":$triggerDeg,\"release\":$releaseDeg,\"dead\":$deadDeg,\"sens\":$sensitivity," +
        "\"eight\":$eightWay,\"invX\":$invertX,\"invY\":$invertY,\"np\":$neutralPitch,\"nr\":$neutralRoll,\"cal\":$calibrated}"

    companion object {
        const val KEY = "motionConfig"
        /** Unreadable or missing text gives the default (never a half-read configuration). */
        fun fromJson(s: String?): MotionConfig {
            if (s.isNullOrBlank() || !s.contains("\"v\":1")) return MotionConfig()
            return runCatching {
                fun num(k: String, d: Float): Float = Regex("\"$k\":(-?[0-9.eE+-]+)").find(s)?.groupValues?.get(1)?.toFloat()?.takeIf { it.isFinite() } ?: d
                fun bool(k: String, d: Boolean): Boolean = Regex("\"$k\":(true|false)").find(s)?.groupValues?.get(1)?.let { it == "true" } ?: d
                val mode = Regex("\"mode\":\"([A-Z]+)\"").find(s)?.groupValues?.get(1)?.let { m -> MotionMode.entries.firstOrNull { it.name == m } } ?: MotionMode.DPAD
                MotionConfig(mode, num("trigger", 14f), num("release", 10f), num("dead", 8f), num("sens", 1f), bool("eight", true), bool("invX", false), bool("invY", false),
                    num("np", 0f), num("nr", 0f), bool("cal", false)).sane()
            }.getOrDefault(MotionConfig())
        }
    }
}

/** Direction bits of the motion input (mapped to the core's buttons by the game module). */
object MotionDir { const val UP = 1; const val DOWN = 2; const val LEFT = 4; const val RIGHT = 8 }

/**
 * Directions from a tilt relative to the neutral one. An axis switches on above [MotionConfig.triggerDeg] and off below
 * [MotionConfig.releaseDeg] (hysteresis), after [MotionConfig.sensitivity]. Four-way keeps only the dominant axis and
 * changes axis only when the other one leads by [AXIS_MARGIN]. No valid data ([update] with null) releases everything.
 */
class MotionInput(config: MotionConfig) {
    var config: MotionConfig = config.sane()
        set(v) { field = v.sane(); reset() }
    private var x = 0 // -1 left, 1 right
    private var y = 0 // -1 down, 1 up
    private var fourAxisX: Boolean? = null
    var bits = 0; private set

    fun reset() { x = 0; y = 0; fourAxisX = null; bits = 0 }

    /** [tilt] relative to the neutral pose (TiltMath.relative); null = no valid / fresh sensor data. */
    fun update(tilt: TiltMath.Tilt?): Int {
        if (tilt == null) { reset(); return 0 }
        val c = config
        val ax = tilt.roll * c.sensitivity * (if (c.invertX) -1 else 1)
        val ay = tilt.pitch * c.sensitivity * (if (c.invertY) -1 else 1)
        x = axis(x, ax, c); y = axis(y, ay, c)
        var ox = x; var oy = y
        if (!c.eightWay && ox != 0 && oy != 0) {
            val keepX = when (fourAxisX) {
                true -> abs(ay) < abs(ax) + AXIS_MARGIN
                false -> abs(ax) >= abs(ay) + AXIS_MARGIN
                null -> abs(ax) >= abs(ay)
            }
            fourAxisX = keepX
            if (keepX) oy = 0 else ox = 0
        } else fourAxisX = when { ox != 0 && oy == 0 -> true; oy != 0 && ox == 0 -> false; else -> fourAxisX.takeIf { ox != 0 || oy != 0 } }
        bits = (if (oy > 0) MotionDir.UP else 0) or (if (oy < 0) MotionDir.DOWN else 0) or (if (ox < 0) MotionDir.LEFT else 0) or (if (ox > 0) MotionDir.RIGHT else 0)
        return bits
    }

    private fun axis(cur: Int, v: Float, c: MotionConfig): Int = when {
        cur > 0 && v > c.releaseDeg -> 1
        cur < 0 && v < -c.releaseDeg -> -1
        v > c.triggerDeg -> 1
        v < -c.triggerDeg -> -1
        else -> 0
    }

    companion object { const val AXIS_MARGIN = 4f }
}

/**
 * Neutral pose: the mean of the tilts seen while the phone stayed within [maxDevDeg] of each other for [holdMs].
 * Any larger movement starts the wait again (moving during calibration never fixes a wrong pose).
 */
class NeutralCalibrator(private val holdMs: Long = 600, private val maxDevDeg: Float = 2f) {
    private val pitches = ArrayList<Float>(); private val rolls = ArrayList<Float>()
    private var startNs = 0L
    var result: TiltMath.Tilt? = null; private set
    var restarts = 0; private set

    fun reset() { pitches.clear(); rolls.clear(); startNs = 0; result = null; restarts = 0 }

    /** Feeds one absolute tilt; returns the neutral pose once found. */
    fun feed(t: TiltMath.Tilt, ns: Long): TiltMath.Tilt? {
        result?.let { return it }
        if (pitches.isEmpty()) startNs = ns
        else if (abs(t.pitch - pitches.average().toFloat()) > maxDevDeg || abs(t.roll - rolls.average().toFloat()) > maxDevDeg) {
            pitches.clear(); rolls.clear(); startNs = ns; restarts++
        }
        pitches += t.pitch; rolls += t.roll
        if (ns - startNs >= holdMs * 1_000_000 && pitches.size >= 3) result = TiltMath.Tilt(pitches.average().toFloat(), rolls.average().toFloat())
        return result
    }
}

/**
 * The glass ball inside a round container of radius 1 (ball radius [ballR]). Units: container radii and seconds.
 * Fixed 1/120 s steps from the caller's monotonic time (never the game's speed), at most [MAX_STEPS] per call and at
 * most 100 ms of real time per call (no catching up after a pause). [resting] tells the view it can stop redrawing.
 */
class GlassBall(
    val ballR: Float = 0.30f,
    private val accel: Float = 9.0f,          // container radii / s² at 90° tilt (sensitivity 1)
    private val rollResist: Float = 0.6f,     // r/s² against the motion
    private val damping: Float = 0.8f,        // 1/s
    private val maxSpeed: Float = 6f,         // r/s
    private val restitution: Float = 0.55f,
    private val tangentKeep: Float = 0.9f,
) {
    data class Hit(val speed: Float, val angle: Float)

    var x = 0f; private set
    var y = 0f; private set
    var vx = 0f; private set
    var vy = 0f; private set
    var resting = true; private set
    private var lastNs = 0L
    private var acc = 0.0
    private var stillSince = 0L
    private var lastTilt: TiltMath.Tilt? = null
    private var touching = false
    var steps = 0L; private set

    val limit: Float get() = 1f - ballR

    fun reset() { x = 0f; y = 0f; vx = 0f; vy = 0f; lastNs = 0; acc = 0.0; resting = true; stillSince = 0; lastTilt = null; touching = false }

    /**
     * Advances to [ns] under [tilt] (relative, degrees; null = level). Returns the wall hits of this call (strongest
     * first). Screen axes: +x right, +y up (pitch > 0 = top edge away = ball rolls up).
     */
    fun advance(tilt: TiltMath.Tilt?, ns: Long, sensitivity: Float = 1f): List<Hit> {
        if (lastNs == 0L) { lastNs = ns; return emptyList() }
        val real = ((ns - lastNs) / 1e9).coerceIn(0.0, 0.1)
        lastNs = ns
        acc += real
        val t = tilt ?: TiltMath.Tilt(0f, 0f)
        val ax = (accel * sensitivity * sin(Math.toRadians(t.roll.toDouble().coerceIn(-90.0, 90.0)))).toFloat()
        val ay = (accel * sensitivity * sin(Math.toRadians(t.pitch.toDouble().coerceIn(-90.0, 90.0)))).toFloat()
        val hits = ArrayList<Hit>()
        var n = 0
        while (acc >= STEP && n < MAX_STEPS) { step(ax, ay, hits); acc -= STEP; n++ }
        if (n == MAX_STEPS) acc = 0.0
        val moved = lastTilt?.let { abs(it.pitch - t.pitch) > 0.5f || abs(it.roll - t.roll) > 0.5f } ?: true
        lastTilt = t
        val slow = hypot(vx, vy) < REST_SPEED
        if (!slow || moved) { stillSince = ns; resting = false } else if (ns - stillSince > REST_NS) { resting = true; vx = 0f; vy = 0f }
        return hits.sortedByDescending { it.speed }
    }

    /**
     * Gyroscope styles (owner feedback 2026-12-11: "the ball lags"): no rolling physics; the ball goes where the reading
     * points, [rangeDeg] (trigger + range) at the wall, catching up with time constant [tauMs]. Arriving at the wall
     * faster than [HIT_FOLLOW] gives one hit (sound / flash), as a roll into the wall does.
     */
    fun follow(tilt: TiltMath.Tilt?, ns: Long, rangeDeg: Float, sensitivity: Float = 1f, tauMs: Float = 30f): List<Hit> {
        if (lastNs == 0L) { lastNs = ns; return emptyList() }
        val dt = ((ns - lastNs) / 1e9f).coerceIn(0f, 0.1f)
        lastNs = ns
        if (dt <= 0f) return emptyList()
        val t = tilt ?: TiltMath.Tilt(0f, 0f)
        val lim = limit
        val k = lim / rangeDeg.coerceAtLeast(1f) * sensitivity
        var tx = t.roll * k; var ty = t.pitch * k
        val td = hypot(tx, ty); if (td > lim) { tx *= lim / td; ty *= lim / td }
        val a = 1f - exp(-dt * 1000f / tauMs)
        val nx = x + (tx - x) * a; val ny = y + (ty - y) * a
        vx = (nx - x) / dt; vy = (ny - y) * 1f / dt
        x = nx; y = ny
        val hits = ArrayList<Hit>(1)
        val d = hypot(x, y); val sp = hypot(vx, vy)
        // the follow slows down as it arrives, so the hit is taken on the way in (outer 8 % of the travel)
        if (d >= lim * 0.92f) { if (!touching && sp > HIT_FOLLOW && hypot(tx, ty) >= lim * 0.99f) hits += Hit(sp, atan2(y, x)); touching = true }
        else if (d < lim * 0.8f) touching = false
        val settled = hypot(tx - x, ty - y) < 0.002f
        resting = settled
        if (settled) { vx = 0f; vy = 0f }
        lastTilt = t
        return hits
    }

    private fun step(ax: Float, ay: Float, hits: MutableList<Hit>) {
        val dt = STEP.toFloat()
        var nvx = vx + ax * dt; var nvy = vy + ay * dt
        val sp = hypot(nvx, nvy)
        if (sp > 0f) {
            val slow = (rollResist * dt + damping * sp * dt).coerceAtMost(sp)
            nvx -= nvx / sp * slow; nvy -= nvy / sp * slow
        }
        val sp2 = hypot(nvx, nvy)
        if (sp2 > maxSpeed) { nvx *= maxSpeed / sp2; nvy *= maxSpeed / sp2 }
        var nx = x + nvx * dt; var ny = y + nvy * dt
        val d = hypot(nx, ny); val lim = limit
        if (d > lim) {
            val nxu = nx / d; val nyu = ny / d
            val vn = nvx * nxu + nvy * nyu
            if (vn > 0f) {
                val tx = nvx - vn * nxu; val ty = nvy - vn * nyu
                // a slow arrival is resting contact: no bounce, the push into the wall is taken by the wall. Without this a
                // ball held against the wall by the tilt jittered there for ever and never came to rest (run p6mo-a16-12100053).
                // tangentKeep is the loss of a real impact only; in resting contact the ball rolls along the wall
                // (applied every 1/120 s step it glued the ball to the wall)
                val bounce = vn >= CONTACT_SPEED
                val keep = if (bounce) tangentKeep else 1f
                val back = if (bounce) restitution else 0f
                nvx = tx * keep - vn * back * nxu; nvy = ty * keep - vn * back * nyu
                if (!touching || vn > HIT_MIN * 2) hits += Hit(vn, atan2(nyu, nxu))
            }
            nx = nxu * lim; ny = nyu * lim
            touching = true
        } else if (d < lim - 0.01f) touching = false
        x = nx; y = ny; vx = nvx; vy = nvy
        steps++
    }

    /** Kinetic energy per unit mass (for tests: never grows without a tilt). */
    val energy: Float get() = 0.5f * (vx * vx + vy * vy)

    companion object {
        const val STEP = 1.0 / 120.0
        const val MAX_STEPS = 12
        const val REST_SPEED = 0.002f
        const val HIT_FOLLOW = 0.8f
        const val REST_NS = 500_000_000L
        const val HIT_MIN = 0.15f
        /** Below this speed into the wall the ball does not bounce (resting contact). */
        const val CONTACT_SPEED = 0.08f
    }
}

/** Glass ball materials (MOTION-3; drawn by the game module). Ice blue is the first default candidate. */
enum class BallMaterial { ICE, EMERALD, AMBER, AMETHYST, LIQUID_SILVER, OBSIDIAN }

