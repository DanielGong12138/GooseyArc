// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.engine.runtime

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import xyz.goosegba.arc.engine.api.CoreRegistry
import xyz.goosegba.arc.engine.api.CoreResult
import xyz.goosegba.arc.engine.api.InputState

/**
 * D-125 diagnosis on the real core (measurements, not acceptance tests). Results go to the instrumentation output as
 * "stream" status lines, because the owner's phone keeps no new logcat entries.
 *
 * - d01: how long one save state takes at the JNI boundary (the rewind recorder switches to one snapshot every 2 s
 *   after five snapshots over 6 ms; on the phone r01 saw 8–20 ms), next to the time of one emulated frame.
 * - d02: REVIEW-P6-12: the core's own nominal frame rate and audio rate, and how many audio frames it really produces
 *   per emulated frame over one minute of game time. A rate that differs from sampleRate / fps by a few ppm would be a
 *   slow picture/sound drift of the kind M7-FIND-01 found (+0.36 ms/min = 6 ppm).
 */
@RunWith(AndroidJUnit4::class)
class MgbaDiagTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().context
    private fun asset(name: String) = ctx.assets.open(name).use { it.readBytes() }

    private fun report(m: String) {
        Log.i("GA-diag", m)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "GA-diag $m\n") })
    }

    private fun stats(us: List<Long>): String {
        val s = us.sorted()
        fun p(q: Double) = s[((s.size - 1) * q).toInt()]
        return "n=${s.size} min=${s.first()} p50=${p(0.5)} p90=${p(0.9)} max=${s.last()} µs"
    }

    @Test fun d01_saveStateCost() {
        NativeCoreSession.open(CoreRegistry.MGBA).use { s ->
            assertEquals(CoreResult.OK, s.loadGame(asset("ga-test-gba.gba")))
            repeat(120) { s.runFrame(InputState()) }
            val save = ArrayList<Long>(); val frame = ArrayList<Long>(); val raw = ArrayList<Long>()
            var size = 0
            repeat(60) {
                var t = SystemClock.elapsedRealtimeNanos()
                s.runFrame(InputState())
                frame += (SystemClock.elapsedRealtimeNanos() - t) / 1000
                t = SystemClock.elapsedRealtimeNanos()
                val st = s.saveState()
                save += (SystemClock.elapsedRealtimeNanos() - t) / 1000
                size = st?.size ?: 0
                // the same copy without the core: allocation and copy of a byte array of this size on the Java side
                t = SystemClock.elapsedRealtimeNanos()
                val c = st!!.copyOf()
                raw += (SystemClock.elapsedRealtimeNanos() - t) / 1000
                assertTrue(c.size == size)
            }
            report("d01 state=$size B saveState ${stats(save)}")
            report("d01 runFrame ${stats(frame)}")
            report("d01 javaCopyOfState ${stats(raw)}")
            report("d01 cpu=${Runtime.getRuntime().availableProcessors()} thread=${Thread.currentThread().name}")
        }
    }

    @Test fun d02_audioFramesPerVideoFrame() {
        val n = 3600 // one minute of game time
        NativeCoreSession.open(CoreRegistry.MGBA).use { s ->
            assertEquals(CoreResult.OK, s.loadGame(asset("ga-test-gba-avsync.gba")))
            val av = s.avInfo()
            repeat(60) { s.runFrame(InputState()) }
            val a0 = s.audioFramesProduced()
            repeat(n) { s.runFrame(InputState()) }
            val produced = s.audioFramesProduced() - a0
            val expected = av.sampleRate.toDouble() * n / av.fps
            val ppm = (produced - expected) / expected * 1e6
            report("d02 fps=${"%.6f".format(av.fps)} sampleRate=${av.sampleRate} frames=$n audioFrames=$produced expected=${"%.1f".format(expected)} diff=${"%.1f".format(produced - expected)} (${"%.2f".format(ppm)} ppm)")
        }
        // one core instance at a time (ga_core): the GB session opens after the GBA one is closed
        NativeCoreSession.open(CoreRegistry.MGBA).use { g ->
            assertEquals(CoreResult.OK, g.loadGame(asset("ga-test-gb.gb")))
            val gav = g.avInfo()
            repeat(60) { g.runFrame(InputState()) }
            val b0 = g.audioFramesProduced()
            repeat(n) { g.runFrame(InputState()) }
            val gp = g.audioFramesProduced() - b0
            val ge = gav.sampleRate.toDouble() * n / gav.fps
            report("d02 GB fps=${"%.6f".format(gav.fps)} sampleRate=${gav.sampleRate} audioFrames=$gp expected=${"%.1f".format(ge)} (${"%.2f".format((gp - ge) / ge * 1e6)} ppm)")
        }
    }
}
