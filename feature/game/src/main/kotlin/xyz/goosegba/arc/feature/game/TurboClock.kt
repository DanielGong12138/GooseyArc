// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.model.SettingKeys

/**
 * P6 turbo (REVIEW-E5D-01, D-117): the pulse of a turbo key is driven by the **emulated frame clock**, not by the display.
 * The core thread works out, for every emulated frame, whether the turbo buttons are pressed in that frame:
 *
 *  - [rate] = full press cycles (pressed + released) per second of **emulated** time: 5 / 10 / 15 / 20 / 30;
 *  - a cycle lasts `fps / rate` emulated frames, using the running core's own nominal rate (GBA ≈ 59.73, NDS ≈ 59.83 …),
 *    never a fixed 60; its first half is pressed, its second half released (a fractional half spreads over frames);
 *  - counted from the frame the turbo started, so the first frame is always pressed;
 *  - fast-forward runs more emulated frames per second, the rhythm in emulated time stays the same; the display rate
 *    (60 / 90 / 120 Hz) plays no part.
 *
 * Phase 5 pulsed every 2 display frames (≈ 15 cycles a second at 60 Hz). The new default is 30 (one frame pressed, one
 * released at about 60 fps); 15 can be chosen to get the old feel back. Old layouts keep their turbo keys as they are:
 * only the rhythm comes from here.
 */
object TurboClock {
    val RATES = listOf(5, 10, 15, 20, 30)
    const val DEFAULT_RATE = 30

    fun rateOf(option: String?): Int = option?.toIntOrNull()?.takeIf { it in RATES } ?: DEFAULT_RATE

    /** Whether frame [frame] (0 = the first turbo frame) is in the pressed half of its cycle. */
    fun pressed(frame: Long, rate: Int, fps: Double): Boolean {
        if (frame < 0) return false
        val f = if (fps > 1.0) fps else 60.0
        // at most one frame pressed, one released: 30 on a 59.73 fps core = 29.86 cycles a second ("about 30")
        val r = minOf(rate.coerceAtLeast(1).toDouble(), f / 2)
        // half-cycles elapsed at the start of this frame: floor(frame * 2r / fps)
        val halves = Math.floor(frame * 2.0 * r / f + 1e-9).toLong()
        return halves % 2 == 0L
    }
}

/**
 * Debug / test probe (no effect when [enabled] is false): the buttons the core received in each emulated frame, the
 * newest [SIZE] frames. Used by the device tests to check the rhythm frame by frame on the core thread itself.
 */
object TurboProbe {
    const val SIZE = 1024
    @Volatile @JvmField var enabled = false
    private val ring = IntArray(SIZE)
    @Volatile private var count = 0L

    internal fun record(input: Int) {
        if (!enabled) return
        synchronized(ring) { ring[(count % SIZE).toInt()] = input; count++ }
    }

    fun clear() = synchronized(ring) { count = 0 }

    /** Frames recorded so far (not bounded) and the newest ones, oldest first. */
    fun snapshot(): Pair<Long, IntArray> = synchronized(ring) {
        val n = minOf(count, SIZE.toLong()).toInt()
        val out = IntArray(n) { ring[((count - n + it) % SIZE).toInt()] }
        count to out
    }
}

/** Applies the stored turbo rate to [runtime] as it changes. */
@Composable
fun rememberTurboRate(settings: SettingsStore, runtime: GameRuntime) {
    val opt by settings.string(SettingKeys.turboRate).collectAsState(initial = SettingKeys.turboRate.default)
    LaunchedEffect(runtime, opt) { runtime.turboRate = TurboClock.rateOf(opt) }
}
