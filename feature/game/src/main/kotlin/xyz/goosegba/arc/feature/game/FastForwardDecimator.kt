// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/**
 * D-133 (AV-CLICK-02, AV_SPEED_AUDIO_STUDY.md plan B): fast-forward sound as one continuous signal instead of slices.
 *
 * Each run of n core frames gives the same number of output frames as before (`(samples / n) and 1.inv()` shorts, so
 * the recording's timing and the D-129 drift fix see the same lengths). The input goes through a third-order cascaded
 * moving average of length n (a CIC low-pass: nulls at every multiple of the output rate, about -40 dB for the first
 * alias band) and is then taken once per output frame, so the sound is the game's sound played n times as fast:
 * higher pitch, no cuts, no periodic gaps, no fades. The filter state carries over between runs so consecutive runs
 * join without a step; [reset] after a flush, a speed change or a return to 1x (the next run primes the filter with
 * its first frame, so a steady signal stays steady).
 *
 * Own code, no third-party algorithm library. Core thread only (not thread safe).
 */
class FastForwardDecimator {
    private var len = 0
    private val bufs = Array(6) { DoubleArray(0) } // 3 stages x 2 channels
    private val sums = DoubleArray(6)
    private var at = 0
    private var primed = false

    fun reset() { primed = false }

    private fun prime(n: Int, l: Double, r: Double) {
        len = n
        for (k in 0 until 6) { val v = if (k % 2 == 0) l else r; bufs[k] = DoubleArray(n) { v }; sums[k] = v * n }
        at = 0; primed = true
    }

    /** One input frame through the three stages; returns the filtered left / right in [o]. */
    private fun push(l: Double, r: Double, o: DoubleArray) {
        var x0 = l; var x1 = r
        for (st in 0 until 3) {
            val bl = bufs[2 * st]; val br = bufs[2 * st + 1]
            sums[2 * st] += x0 - bl[at]; bl[at] = x0; x0 = sums[2 * st] / len
            sums[2 * st + 1] += x1 - br[at]; br[at] = x1; x1 = sums[2 * st + 1] / len
        }
        at = (at + 1) % len
        o[0] = x0; o[1] = x1
    }

    /**
     * Decimates [samples] interleaved stereo shorts of [pcm] into [out] (resized if needed, returned) and gives the
     * number of shorts written, `(samples / speed) and 1.inv()`. [speed] >= 2.
     */
    fun process(pcm: ShortArray, samples: Int, speed: Int, out: ShortArray): Pair<ShortArray, Int> {
        val keep = (samples / speed) and 1.inv()
        val dst = if (out.size < keep) ShortArray(keep) else out
        val inFrames = samples / 2
        val outFrames = keep / 2
        if (outFrames == 0 || inFrames == 0) return dst to 0
        if (!primed || len != speed) prime(speed, pcm[0].toDouble(), pcm[1].toDouble())
        val ratio = inFrames.toDouble() / outFrames
        val y = DoubleArray(2)
        var o = 0
        var next = ratio // input frame count at which output frame o is taken (end of its share)
        for (i in 0 until inFrames) {
            push(pcm[2 * i].toDouble(), pcm[2 * i + 1].toDouble(), y)
            if (o < outFrames && (i + 1 >= next - 1e-9 || i == inFrames - 1)) {
                dst[2 * o] = clamp(y[0]); dst[2 * o + 1] = clamp(y[1])
                o++; next = (o + 1) * ratio
            }
        }
        while (o < outFrames) { dst[2 * o] = clamp(y[0]); dst[2 * o + 1] = clamp(y[1]); o++ }
        return dst to keep
    }

    private fun clamp(v: Double): Short = Math.round(v).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
}
