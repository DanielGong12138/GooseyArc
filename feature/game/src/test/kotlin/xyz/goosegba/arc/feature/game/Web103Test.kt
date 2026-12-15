// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class Web103Test {
    @Test fun ownerReleaseDragAndPause() {
        val hold = BlankHold()
        assertTrue(hold.begin(8, 5f, 5f))
        assertFalse(hold.begin(9, 1f, 1f))
        assertFalse(hold.release(9, 1f, 1f, 2, 8f))
        assertFalse(hold.release(8, 5f, 6f, 1, 8f))
        assertTrue(hold.release(8, 20f, 5f, 1, 8f))
        assertTrue(hold.begin(10, 1f, 1f))
        assertTrue(hold.release(10, 1f, 1f, 2, 8f))
        assertTrue(hold.begin(11, 1f, 1f))
        hold.clear()
        assertTrue(hold.begin(12, 1f, 1f))
    }
    @Test fun stereoPitchAndDuration() {
        for (speed in listOf(2,3,4,5,8,16)) {
            val proc = PitchPreservingAudio()
            var samples = 0
            var crossings = 0
            var last = 0
            repeat(60) { batch ->
                val data = ShortArray(800 * 2 * speed) { i ->
                    val n = batch * 800 * speed + i / 2
                    (sin(n * 2 * PI * 440 / 48000) * (if (i % 2 == 0) 14000 else -14000)).toInt().toShort()
                }
                val (out, count) = proc.process(data, data.size, speed, ShortArray(0))
                samples += count
                for (i in 0 until count step 2) {
                    assertEquals(-out[i].toInt(), out[i + 1].toInt())
                    if (last <= 0 && out[i] > 0) crossings++
                    last = out[i].toInt()
                }
            }
            assertEquals(96000, samples)
            assertTrue("frequency " + crossings, crossings in 435..445)
            proc.reset()
            val (silence, n) = proc.process(ShortArray(3200), 3200, speed, ShortArray(0))
            assertTrue(silence.take(n).all { it.toInt() == 0 })
        }
    }
}
