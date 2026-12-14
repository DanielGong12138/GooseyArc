// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import kotlin.math.max

/**
 * E6-C (X-INPUT-05, owner B-4): left-stick calibration for controllers — centre offset, dead zone, sensitivity and
 * axis inversion. Only the analogue-to-direction step uses it; digital keys and the hat are untouched.
 *
 * The default changes nothing: dead zone null = the rule of INPUT_SPEC §6.1, `max(device flat, 0.32)`, no centre
 * offset, sensitivity 1, no inversion (tested against the old rule over a grid of inputs).
 */
data class StickCalibration(
    val centerX: Float = 0f, val centerY: Float = 0f,
    /** Dead zone 0.05..0.9; null = max(device flat, 0.32). A set value is never below the device's own flat. */
    val dead: Float? = null,
    /** Multiplies the offset from the centre before the dead zone is applied (0.5..2). */
    val sensitivity: Float = 1f,
    val invertX: Boolean = false, val invertY: Boolean = false,
) {
    val isDefault: Boolean get() = this == StickCalibration()

    fun threshold(flat: Float): Float = dead?.let { max(flat, it.coerceIn(0.05f, 0.9f)) } ?: max(flat, 0.32f)

    /** Calibrated stick position (before the dead zone). */
    fun apply(x: Float, y: Float): Pair<Float, Float> {
        val s = sensitivity.coerceIn(0.5f, 2f)
        var cx = (x - centerX) * s; var cy = (y - centerY) * s
        if (invertX) cx = -cx
        if (invertY) cy = -cy
        return cx.coerceIn(-1f, 1f) to cy.coerceIn(-1f, 1f)
    }

    /** (left, right, up, down) from the stick only. */
    fun directions(x: Float, y: Float, flat: Float): BooleanArray {
        val (cx, cy) = apply(x, y); val t = threshold(flat)
        return booleanArrayOf(cx < -t, cx > t, cy < -t, cy > t)
    }

    fun toJson(): String = "{\"v\":1,\"cx\":$centerX,\"cy\":$centerY,\"dead\":${dead ?: "null"},\"sens\":$sensitivity,\"ix\":$invertX,\"iy\":$invertY}"

    companion object {
        /** Settings key (text, [toJson]); global for all controllers (E6-C). */
        const val KEY = "stickCalibration"

        /** Unreadable or missing text gives the default (never a half-read calibration). */
        fun fromJson(s: String?): StickCalibration {
            if (s.isNullOrBlank()) return StickCalibration()
            return runCatching {
                fun num(k: String): Float? = Regex("\"$k\":(null|-?[0-9.eE+-]+)").find(s)?.groupValues?.get(1)?.let { if (it == "null") null else it.toFloat() }
                fun bool(k: String): Boolean = Regex("\"$k\":(true|false)").find(s)?.groupValues?.get(1) == "true"
                if (!s.contains("\"v\":1")) return StickCalibration()
                StickCalibration(
                    centerX = (num("cx") ?: 0f).coerceIn(-0.5f, 0.5f), centerY = (num("cy") ?: 0f).coerceIn(-0.5f, 0.5f),
                    dead = num("dead")?.coerceIn(0.05f, 0.9f), sensitivity = (num("sens") ?: 1f).coerceIn(0.5f, 2f),
                    invertX = bool("ix"), invertY = bool("iy"),
                )
            }.getOrDefault(StickCalibration())
        }

        /** Centre from samples taken while the stick is left alone (median per axis; refused when the stick moved). */
        fun centerFrom(samples: List<Pair<Float, Float>>): Pair<Float, Float>? {
            if (samples.size < 10) return null
            val xs = samples.map { it.first }.sorted(); val ys = samples.map { it.second }.sorted()
            if (xs.last() - xs.first() > 0.15f || ys.last() - ys.first() > 0.15f) return null
            val mx = xs[xs.size / 2]; val my = ys[ys.size / 2]
            if (kotlin.math.abs(mx) > 0.5f || kotlin.math.abs(my) > 0.5f) return null
            return mx to my
        }
    }
}
