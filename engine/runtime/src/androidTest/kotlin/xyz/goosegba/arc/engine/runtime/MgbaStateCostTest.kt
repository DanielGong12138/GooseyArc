// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.engine.runtime

import android.os.Bundle
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import xyz.goosegba.arc.engine.api.CoreRegistry
import xyz.goosegba.arc.engine.api.CoreResult
import xyz.goosegba.arc.engine.api.InputState
import java.io.File

/**
 * D-125 RD-FIND-01 (diagnosis only, no limit asserted): where the 16–18 ms of an app snapshot on the phone goes. The
 * same NativeCoreSession.saveState the rewind recorder calls, timed in wall and thread CPU time, with the CPU the
 * thread ran on (/proc/self/task/<tid>/stat field 39) and a split: the native call vs a plain 400 kB Java copy on
 * the same thread. Cases: right after frames at real-time pace (as in the game), and in a tight loop.
 */
@RunWith(AndroidJUnit4::class)
class MgbaStateCostTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().context
    private fun report(m: String) = InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "GA-statecost $m\n") })
    private fun cpu(): String = runCatching { File("/proc/self/task/${android.os.Process.myTid()}/stat").readText().substringAfterLast(')').trim().split(' ')[36] }.getOrDefault("?")

    @Test fun snapshotCostBreakdown() {
        val s = NativeCoreSession.open(CoreRegistry.MGBA)
        try {
            assertEquals(CoreResult.OK, s.loadGame(ctx.assets.open("ga-test-gba.gba").use { it.readBytes() }))
            repeat(120) { s.runFrame(InputState()) }
            val size = s.saveState()!!.size
            report("state size=$size B")
            fun one(tag: String) {
                val c0 = Debug.threadCpuTimeNanos(); val t0 = System.nanoTime(); val c = cpu()
                val st = s.saveState()!!
                val t1 = System.nanoTime(); val c1 = Debug.threadCpuTimeNanos()
                val copy = st.copyOf()
                val t2 = System.nanoTime()
                report("$tag wall=${(t1 - t0) / 1000}us cpu=${(c1 - c0) / 1000}us javaCopy=${(t2 - t1) / 1000}us onCpu=$c->${cpu()} ${copy.size}")
            }
            // as in the game: one snapshot after a second of frames at real-time pace (16.7 ms apart)
            for (i in 0 until 6) { repeat(60) { s.runFrame(InputState()); Thread.sleep(16) }; one("paced#$i") }
            // tight loop
            for (i in 0 until 6) one("tight#$i")
            // after a burst of unpaced frames (CPU clock up)
            repeat(600) { s.runFrame(InputState()) }
            for (i in 0 until 4) one("afterBurst#$i")
            assertTrue(size > 0)
        } finally { s.close() }
    }
}
