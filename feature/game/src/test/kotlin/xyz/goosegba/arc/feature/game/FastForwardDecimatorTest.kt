// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/** D-133 (AV-CLICK-02): continuous fast-forward sound. */
class FastForwardDecimatorTest {
    private fun tone(frames: Int, hz: Double, rate: Double, amp: Double = 12_000.0, phase0: Int = 0) =
        ShortArray(frames * 2) { i -> (amp * sin(2 * PI * hz * ((i / 2) + phase0) / rate)).toInt().toShort() }

    private fun rms(a: ShortArray, n: Int, from: Int = 0): Double {
        var s = 0.0; var k = 0
        for (i in from until n step 2) { s += a[i].toDouble() * a[i]; k++ }
        return sqrt(s / k)
    }

    @Test fun lengthIsTheSameAsBefore_forEverySpeed() {
        val d = FastForwardDecimator()
        for (speed in 2..16) for (samples in listOf(1096, 1600, 3200, 8000, 17_534)) {
            val (_, n) = d.process(ShortArray(samples), samples, speed, ShortArray(0))
            assertEquals("speed $speed samples $samples", (samples / speed) and 1.inv(), n)
        }
    }

    @Test fun constantSignal_staysConstant_noFadesNoGaps() {
        val d = FastForwardDecimator()
        var buf = ShortArray(0)
        repeat(5) {
            val (b, n) = d.process(ShortArray(3200) { 10_000 }, 3200, 3, buf); buf = b
            for (i in 0 until n) assertEquals("run $it short $i", 10_000, buf[i].toInt())
        }
    }

    @Test fun toneIsPlayedFaster_pitchRaisedNTimes() {
        val rate = 48_000.0; val speed = 3
        val d = FastForwardDecimator()
        val run = 2400 // frames per run
        val out = ArrayList<Short>()
        var buf = ShortArray(0)
        for (k in 0 until 10) {
            val (b, n) = d.process(tone(run, 440.0, rate, phase0 = k * run), run * 2, speed, buf); buf = b
            for (i in 0 until n step 2) out.add(buf[i])
        }
        // zero crossings of the left channel over the output (48 kHz playback): 440 Hz * 3 = 1320 Hz
        var zc = 0
        for (i in 1 until out.size) if ((out[i - 1] < 0) != (out[i] < 0)) zc++
        val seconds = out.size / rate
        val hz = zc / 2.0 / seconds
        assertTrue("pitch ${"%.0f".format(hz)} Hz, want ~1320", abs(hz - 1320) < 30)
    }

    @Test fun runsJoinWithoutAStep() {
        val rate = 48_000.0; val speed = 2; val run = 1600
        val d = FastForwardDecimator()
        var buf = ShortArray(0)
        var last: Int? = null
        var maxJump = 0
        for (k in 0 until 20) {
            val (b, n) = d.process(tone(run, 200.0, rate, phase0 = k * run), run * 2, speed, buf); buf = b
            if (last != null) maxJump = maxOf(maxJump, abs(buf[0] - last))
            for (i in 2 until n step 2) maxJump = maxOf(maxJump, abs(buf[i] - buf[i - 2]))
            last = buf[n - 2].toInt()
        }
        // 400 Hz output at 48 kHz, amplitude 12000: the largest sample step of a smooth sine is ~630; a cut would be thousands
        assertTrue("largest step $maxJump", maxJump < 900)
    }

    @Test fun contentAboveTheNewNyquist_isAttenuated() {
        // At 4x from 48 kHz the output keeps 6 kHz of the original band; a 15 kHz tone would alias. Must be clearly reduced.
        val rate = 48_000.0; val speed = 4; val run = 4000
        val d = FastForwardDecimator()
        var buf = ShortArray(0)
        var acc = 0.0; var cnt = 0
        for (k in 0 until 8) {
            val (b, n) = d.process(tone(run, 15_000.0, rate, phase0 = k * run), run * 2, speed, buf); buf = b
            if (k > 0) { acc += rms(buf, n); cnt++ }
        }
        val inRms = 12_000 / sqrt(2.0)
        val att = acc / cnt / inRms
        assertTrue("alias level ${"%.3f".format(att)} of the input", att < 0.12)
    }
}
