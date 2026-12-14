// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * D-133 RC-01 / RC-02: one ROM check run — cancel stops the read (also a read blocked in a slow source), the stream is
 * always closed, a cancel is never reported as a failure, a real read error still is, and a normal check is unchanged.
 */
class RomCheckRunTest {
    /** A rate-limited source: [chunk] bytes per read, [delayMs] per read; a read blocks until close() when [stallAt] is reached. */
    private class Slow(private val total: Long, private val chunk: Int, private val delayMs: Long, private val stallAt: Long = Long.MAX_VALUE) : InputStream() {
        val read = AtomicLong(); val closed = AtomicBoolean(); val stalled = CountDownLatch(1)
        private val lock = Object()
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (closed.get()) throw IOException("closed")
            if (read.get() >= stallAt) {
                stalled.countDown()
                synchronized(lock) { while (!closed.get()) lock.wait(50) }
                throw IOException("Stream closed") // what a provider pipe does when it is closed under a blocked read
            }
            val left = total - read.get(); if (left <= 0) return -1
            Thread.sleep(delayMs)
            val n = minOf(len.toLong(), chunk.toLong(), left).toInt()
            for (i in 0 until n) b[off + i] = ((read.get() + i) * 31).toByte()
            read.addAndGet(n.toLong()); return n
        }
        override fun close() { closed.set(true); synchronized(lock) { lock.notifyAll() } }
    }

    @Test fun cancel_stopsReading_closesStream_isNotAFailure() {
        val src = Slow(512L shl 20, 1 shl 20, 5)
        val run = RomCheck.Run { src }
        var outcome: RomCheck.Run.Outcome? = null
        val t = Thread { outcome = run.execute("slow.gba") }.apply { start() }
        while (src.read.get() < (8L shl 20)) Thread.sleep(5)
        run.cancel()
        t.join(5_000)
        assertTrue("run did not end after cancel", !t.isAlive)
        assertEquals(RomCheck.Run.Outcome.Cancelled, outcome)
        assertTrue("read on long after cancel: ${src.read.get() shr 20} MiB", src.read.get() < (20L shl 20))
        assertTrue(src.closed.get() && run.closed)
    }

    @Test fun cancel_endsARead_blockedInASlowProvider() {
        val src = Slow(64L shl 20, 1 shl 20, 0, stallAt = 3L shl 20)
        val run = RomCheck.Run { src }
        var outcome: RomCheck.Run.Outcome? = null
        val t = Thread { outcome = run.execute("stall.gba") }.apply { start() }
        assertTrue(src.stalled.await(5, TimeUnit.SECONDS))
        run.cancel() // closing the stream wakes the blocked read; its IOException is the cancel, not a failure
        t.join(5_000)
        assertTrue(!t.isAlive)
        assertEquals(RomCheck.Run.Outcome.Cancelled, outcome)
        assertTrue(run.closed)
    }

    @Test fun realReadError_isReportedAsFailure_andClosed() {
        val closed = AtomicBoolean()
        val broken = object : InputStream() {
            var n = 0
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int { if (++n > 3) throw IOException("EIO"); return minOf(len, 4096) }
            override fun close() { closed.set(true) }
        }
        val o = RomCheck.Run { broken }.execute("bad.gba")
        assertTrue(o is RomCheck.Run.Outcome.Failed && o.error is IOException)
        assertTrue(closed.get())
        // a file that cannot be opened is a failure too
        val o2 = RomCheck.Run { throw java.io.FileNotFoundException("gone") }.execute("gone.gba")
        assertTrue(o2 is RomCheck.Run.Outcome.Failed)
    }

    @Test fun normalCheck_unchanged_andClosed() {
        val data = ByteArray(3 shl 20) { (it * 7).toByte() }
        var closed = false
        val s = object : ByteArrayInputStream(data) { override fun close() { closed = true; super.close() } }
        val o = RomCheck.Run { s }.execute("ok.gba")
        assertTrue(o is RomCheck.Run.Outcome.Done)
        assertEquals(RomCheck.check("ok.gba", ByteArrayInputStream(data)), (o as RomCheck.Run.Outcome.Done).report)
        assertTrue(closed)
        // a slow source that is not cancelled reaches the same complete result (reverse check of the cancel tests)
        val slow = Slow(6L shl 20, 1 shl 19, 2)
        val o3 = RomCheck.Run { slow }.execute("slow-ok.gba")
        assertTrue(o3 is RomCheck.Run.Outcome.Done && o3.report.size == 6L shl 20 && slow.closed.get())
    }

    @Test fun cancelBeforeStart_neverOpens() {
        var opened = false
        val run = RomCheck.Run { opened = true; ByteArrayInputStream(ByteArray(16)) }
        run.cancel()
        assertEquals(RomCheck.Run.Outcome.Cancelled, run.execute("x"))
        assertTrue(!opened && run.closed)
    }

    @Test fun cancelIsChecked_beforeEveryRead() {
        var reads = 0
        val s = object : InputStream() {
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int { reads++; return len }
        }
        var asked = 0
        val thrown = runCatching { RomCheck.check("x", s, cancelled = { ++asked > 2 }) }.exceptionOrNull()
        assertTrue(thrown is RomCheck.Cancelled)
        assertEquals(2, reads) // the third question stops it before a third read (previously up to 4 reads of 1 MiB)
    }
}
