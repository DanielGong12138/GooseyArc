// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.content.pm.ActivityInfo
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * S-5 (docs/dev-log/ISSUE_S5_STABILITY.md): what the app asks of the window manager and what the screen really does.
 * Counts only; logcat tag `GA-orient` (one line per request, rotation and first frame). Release builds log nothing.
 *
 *  - request: one `Activity.setRequestedOrientation` call (a synchronous binder call on the main thread) and its time;
 *  - skipped: a request not sent because the Activity already asked for that value, or was finishing;
 *  - rotation: a configuration change that turned the Activity between portrait and landscape;
 *  - first frame: time from `onCreate` to the first pre-draw of the window.
 */
object OrientationStats {
    val requests = AtomicInteger()
    val skipped = AtomicInteger()
    val rotations = AtomicInteger()
    private val requestNanos = AtomicLong()
    @Volatile var maxRequestMs = 0L; private set
    @Volatile var lastFirstFrameMs = -1L; private set
    @Volatile var log = false

    fun reset() { requests.set(0); skipped.set(0); rotations.set(0); requestNanos.set(0); maxRequestMs = 0; lastFirstFrameMs = -1 }

    /** Times one request; [send] is the real `setRequestedOrientation` call. */
    fun request(value: Int, why: String, send: () -> Unit) {
        val t0 = SystemClock.elapsedRealtimeNanos()
        send()
        val ns = SystemClock.elapsedRealtimeNanos() - t0
        val n = requests.incrementAndGet(); requestNanos.addAndGet(ns)
        val ms = ns / 1_000_000; if (ms > maxRequestMs) maxRequestMs = ms
        if (log) android.util.Log.i("GA-orient", "request #$n ${name(value)} ($why) ${"%.1f".format(ns / 1e6)} ms")
    }
    fun skip(value: Int, why: String) {
        skipped.incrementAndGet()
        if (log) android.util.Log.i("GA-orient", "skip ${name(value)} ($why)")
    }
    fun rotated(landscape: Boolean) {
        val n = rotations.incrementAndGet()
        if (log) android.util.Log.i("GA-orient", "rotation #$n -> ${if (landscape) "landscape" else "portrait"}")
    }
    fun firstFrame(ms: Long) {
        lastFirstFrameMs = ms
        if (log) android.util.Log.i("GA-orient", "first frame ${ms} ms after onCreate")
    }
    fun snapshot() = "requests=${requests.get()} skipped=${skipped.get()} rotations=${rotations.get()} " +
        "requestTotalMs=${requestNanos.get() / 1_000_000} requestMaxMs=$maxRequestMs firstFrameMs=$lastFirstFrameMs"

    fun name(v: Int) = when (v) {
        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE -> "LANDSCAPE"
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT -> "PORTRAIT"
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE -> "SENSOR_LANDSCAPE"
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT -> "SENSOR_PORTRAIT"
        ActivityInfo.SCREEN_ORIENTATION_FULL_USER -> "FULL_USER"
        ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED -> "UNSPECIFIED"
        else -> v.toString()
    }
}
