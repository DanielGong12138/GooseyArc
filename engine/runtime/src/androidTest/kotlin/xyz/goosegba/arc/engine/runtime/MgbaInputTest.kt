// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.engine.runtime

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import xyz.goosegba.arc.engine.api.Buttons
import xyz.goosegba.arc.engine.api.CoreRegistry
import xyz.goosegba.arc.engine.api.CoreResult
import xyz.goosegba.arc.engine.api.InputState
import xyz.goosegba.arc.engine.api.MemoryRegion
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * M-3 (D-124 §三) on the REAL mGBA core, core level: the self-made input programs count frames and key edges inside the
 * emulated game; the counts must match exactly what the host sent. Also the sound data itself: the self-made tone
 * programs play a 512 Hz square wave (GBA PSG / GB channel 2, frequency register 0x700), checked by the autocorrelation period.
 */
@RunWith(AndroidJUnit4::class)
class MgbaInputTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().context
    private fun asset(name: String) = ctx.assets.open(name).use { it.readBytes() }

    class Layout(val wide: Boolean, val keys: Map<Int, Int>)
    private val gba = Layout(true, mapOf(Buttons.A to 0, Buttons.B to 1, Buttons.SELECT to 2, Buttons.START to 3,
        Buttons.RIGHT to 4, Buttons.LEFT to 5, Buttons.UP to 6, Buttons.DOWN to 7, Buttons.R to 8, Buttons.L to 9))
    private val gb = Layout(false, mapOf(Buttons.RIGHT to 0, Buttons.LEFT to 1, Buttons.UP to 2, Buttons.DOWN to 3,
        Buttons.A to 4, Buttons.B to 5, Buttons.SELECT to 6, Buttons.START to 7))

    private fun word(s: NativeCoreSession, l: Layout, off: Int): Long {
        val n = if (l.wide) 4 else 2
        val b = s.readMemory(MemoryRegion.WORK_RAM, off, n) ?: error("memory read")
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        return if (l.wide) bb.int.toLong() and 0xFFFF_FFFFL else (bb.short.toInt() and 0xFFFF).toLong()
    }
    private fun frames(s: NativeCoreSession, l: Layout) = word(s, l, 0)
    private fun presses(s: NativeCoreSession, l: Layout, button: Int) = word(s, l, 0x10 + l.keys.getValue(button) * (if (l.wide) 4 else 2))
    private fun releases(s: NativeCoreSession, l: Layout, button: Int) = word(s, l, (if (l.wide) 0x40 else 0x30) + l.keys.getValue(button) * (if (l.wide) 4 else 2))

    private fun check(rom: String, l: Layout) {
        NativeCoreSession.open(CoreRegistry.MGBA).use { s ->
            assertEquals(CoreResult.OK, s.loadGame(asset(rom)))
            repeat(10) { s.runFrame(InputState()) }
            val f0 = frames(s, l)
            // every key: 7 presses of 3 frames held / 3 frames released
            for (key in l.keys.keys) {
                repeat(7) { repeat(3) { s.runFrame(InputState(buttons = key)) }; repeat(3) { s.runFrame(InputState()) } }
                assertEquals("$rom key $key presses", 7L, presses(s, l, key))
                assertEquals("$rom key $key releases", 7L, releases(s, l, key))
            }
            val ran = l.keys.size * 42L
            assertEquals("$rom counts one per emulated frame", ran, frames(s, l) - f0)
            // one frame on, one off = the fastest possible input (30 per second at 60 Hz)
            val pa = presses(s, l, Buttons.A)
            repeat(60) { s.runFrame(InputState(buttons = if (it % 2 == 0) Buttons.A else 0)) }
            assertEquals("$rom single-frame edges", 30L, presses(s, l, Buttons.A) - pa)
            // A + B together: both edges in the same frame
            val pb = presses(s, l, Buttons.B); val pa2 = presses(s, l, Buttons.A)
            repeat(5) { s.runFrame(InputState(buttons = Buttons.A or Buttons.B)); s.runFrame(InputState()) }
            assertEquals(5L, presses(s, l, Buttons.A) - pa2); assertEquals(5L, presses(s, l, Buttons.B) - pb)
            Log.i("GA-m3", "$rom input counter ok: frames=${frames(s, l)}")
        }
    }

    @Test fun i01_gbaInputProgramCountsEveryEdge() = check("ga-test-gba-input.gba", gba)
    @Test fun i02_gbInputProgramCountsEveryEdge() = check("ga-test-gb-input.gb", gb)
    @Test fun i03_gbcInputProgramCountsEveryEdge() = check("ga-test-gbc-input.gbc", gb)

    /** Frequency of the left channel by rising zero crossings, after a settle time. */
    private fun toneHz(rom: String): Double {
        NativeCoreSession.open(CoreRegistry.MGBA).use { s ->
            assertEquals(CoreResult.OK, s.loadGame(asset(rom)))
            s.audioCapture(true, 200_000)
            repeat(30) { s.runFrame(InputState()) }
            val buf = ShortArray(16384); while (s.readAudio(buf) > 0) { /* drop the start */ }
            val p0 = s.audioFramesProduced()
            repeat(120) { s.runFrame(InputState()) }
            val perFrame = (s.audioFramesProduced() - p0) / 120.0
            val fps = s.avInfo().fps
            val all = ArrayList<Short>()
            while (true) { val n = s.readAudio(buf); if (n <= 0) break; for (i in 0 until n step 2) all += buf[i] }
            val rate = s.avInfo().sampleRate
            // period by autocorrelation (the GB output has a DC-blocking filter, so mean crossings miss cycles)
            val x = DoubleArray(minOf(all.size, 16384)) { all[it].toDouble() }.let { a -> val m = a.average(); DoubleArray(a.size) { a[it] - m } }
            fun ac(lag: Int): Double { var sum = 0.0; for (i in 0 until x.size - lag) sum += x[i] * x[i + lag]; return sum }
            val lags = (rate / 800)..(rate / 300)
            val best = lags.maxBy { ac(it) }
            val y0 = ac(best - 1); val y1 = ac(best); val y2 = ac(best + 1)
            val shift = (y0 - y2) / (2 * (y0 - 2 * y1 + y2))
            val hz = rate / (best + shift)
            Log.i("GA-m3", "$rom tone ${"%.1f".format(hz)} Hz from ${all.size} samples at $rate Hz, peak ${all.maxOf { kotlin.math.abs(it.toInt()) }}, ${"%.1f".format(perFrame)} audio frames per video frame (expected ${"%.1f".format(rate / fps)} at ${"%.4f".format(fps)} fps)")
            return hz
        }
    }

    @Test fun i04_gbaToneIs512Hz() { val hz = toneHz("ga-test-gba.gba"); assertTrue("GBA tone $hz", hz in 507.0..517.0) }
    @Test fun i05_gbToneIs512Hz() { val hz = toneHz("ga-test-gb.gb"); assertTrue("GB tone $hz", hz in 507.0..517.0) }
}
