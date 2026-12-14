// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** E5-C (X-AUDIO-01 / 02, F-AUD-01…04): queue, fast-forward policy and output life cycle, with a fake output. */
class GameAudioTest {

    /** Records everything; takes at most [take] samples per write (a full system buffer = 0). */
    private class FakeSink(override val sampleRate: Int, var take: Int = Int.MAX_VALUE, var dieAfter: Int = -1) : PcmSink {
        override val lowLatency = true
        override val bufferFrames = 480
        val got = ArrayList<Short>()
        var playing = false; var plays = 0; var pauses = 0; var flushes = 0; var released = false; var vol = -1f; var writes = 0
        @Synchronized override fun write(pcm: ShortArray, off: Int, len: Int): Int {
            if (dieAfter >= 0 && writes >= dieAfter) return PcmSink.ERROR_DEAD_OBJECT
            writes++
            val n = minOf(len, take)
            for (i in 0 until n) got += pcm[off + i]
            return n
        }
        override fun play() { playing = true; plays++ }
        override fun pause() { playing = false; pauses++ }
        @Synchronized override fun flush() { flushes++ }
        override fun release() { released = true }
        override fun setVolume(v: Float) { vol = v }
        override fun underruns() = 0
        override fun playedFrames() = synchronized(this) { got.size / 2L }
        @Synchronized fun size() = got.size
    }

    private class Factory(val fail: Boolean = false, val make: (Int) -> FakeSink = { FakeSink(it) }) : PcmSinkFactory {
        val opened = ArrayList<FakeSink>()
        override fun open(sampleRate: Int): PcmSink? = if (fail) null else make(sampleRate).also { opened += it }
        val buffers = ArrayList<AudioBuffer>()
        override fun open(sampleRate: Int, buffer: AudioBuffer): PcmSink? { buffers += buffer; return open(sampleRate) }
    }

    private fun tone(frames: Int, from: Int = 1): ShortArray = ShortArray(frames * 2) { ((from + it / 2) % 30000).toShort() }
    private fun waitFor(ms: Long = 2_000, ok: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!ok() && System.currentTimeMillis() < end) Thread.sleep(2); assertTrue("condition in $ms ms", ok()) }

    @Test fun t01_fastForwardPolicy_followsFaud02and03() {
        assertEquals(FastAudio.ALL, FastAudio.of(1, true, 4))
        assertEquals(FastAudio.ALL, FastAudio.of(1, false, 2))
        // "倍速保持原音频" on (default): original speed and pitch; the quiet speed never applies (F-AUD-03)
        for (s in listOf(2, 3, 5, 8)) assertEquals(FastAudio.ORIGINAL, FastAudio.of(s, true, 2))
        // off: sliced up to the quiet speed, silent from it; F-AUD-03 acceptance: quiet 3 -> 2× sound, 3× silent
        assertEquals(FastAudio.PITCHED, FastAudio.of(2, false, 3))
        assertEquals(FastAudio.QUIET, FastAudio.of(3, false, 3))
        assertEquals(FastAudio.QUIET, FastAudio.of(8, false, 4))
        // 17 = never silent
        assertEquals(FastAudio.PITCHED, FastAudio.of(16, false, 17))
    }

    @Test fun t02_ring_bounded_inOrder_neverMore() {
        val r = PcmRing(10)
        val a = ShortArray(14) { it.toShort() }
        assertEquals("only what fits, an even count", 10, r.write(a, 0, 14))
        assertEquals(0, r.write(a, 0, 2))
        val out = ShortArray(6)
        assertEquals(6, r.read(out)); assertEquals((0..5).map { it.toShort() }, out.toList())
        assertEquals(6, r.write(ShortArray(6) { (100 + it).toShort() }, 0, 6)) // wraps around
        val all = ShortArray(20)
        val n = r.read(all)
        assertEquals(10, n)
        assertEquals(listOf<Short>(6, 7, 8, 9, 100, 101, 102, 103, 104, 105), all.take(n))
        r.write(a, 0, 4); r.clear(); assertEquals(0, r.size)
    }

    @Test fun t03_oneTimes_everySampleInOrder_volumeMute() {
        val f = Factory(); val au = GameAudio(f)
        au.volumePercent = 80
        au.start(48_000)
        val sink = f.opened.single()
        assertTrue(au.wanted); assertTrue(sink.playing)
        assertEquals(0.8f, sink.vol, 1e-6f)
        val pcm = tone(800)
        au.feed(pcm, pcm.size, 1)
        waitFor { sink.size() == pcm.size }
        assertEquals(pcm.toList(), synchronized(sink) { sink.got.toList() })
        au.muted = true; assertEquals(0f, sink.vol, 1e-6f)
        au.muted = false; au.previewPercent = 30; assertEquals(0.3f, sink.vol, 1e-6f)
        au.previewPercent = null; assertEquals("back to the saved volume", 0.8f, sink.vol, 1e-6f)
        au.volumePercent = 0; assertEquals("0 % = silent (F-AUD-01)", 0f, sink.vol, 1e-6f)
        assertEquals(AudioState.LOW_LATENCY, au.stats().state)
        au.stop()
        assertTrue(sink.released); assertFalse(au.wanted)
    }

    @Test fun t04_pause_emptiesQueue_resumePlays_jumpFlushes() {
        val f = Factory { FakeSink(it, take = 0) } // nothing drains: the queue keeps what was fed
        val au = GameAudio(f); au.start(48_000)
        val sink = f.opened.single()
        au.feed(tone(800), 1600, 1)
        au.pause()
        assertFalse(sink.playing); assertTrue(sink.flushes >= 1)
        waitFor { au.stats().flushes >= 1 }
        assertEquals("the queue is empty after a pause", 0, au.stats().let { (it.latencyMs ?: 0) })
        au.resume(); assertTrue(sink.playing)
        val before = au.stats().flushes
        au.feed(tone(800), 1600, 1)
        au.flush() // reset / state load / rewind
        waitFor { au.stats().flushes > before }
        au.stop()
    }

    @Test fun t05_neverWaits_fullQueueDropsAndCounts() {
        val f = Factory { FakeSink(it, take = 0) }
        val au = GameAudio(f, queueMs = 50, capacityMs = 50); au.start(48_000)
        val big = tone(48_000) // 1 s of sound at once
        val t = System.nanoTime()
        au.feed(big, big.size, 1)
        val ms = (System.nanoTime() - t) / 1e6
        assertTrue("feed took $ms ms", ms < 50)
        assertEquals("50 ms queue: the rest is dropped and counted", 48_000L - 2_400L, au.stats().droppedFrames)
        au.stop()
    }

    /**
     * An output that starts late: the queue's room takes the sound in (nothing refused); once the output plays, the
     * oldest part is dropped down to the latency target and counted apart.
     */
    @Test fun t10_lateOutput_roomTakesItIn_thenTrimmedToTarget() {
        val sink = FakeSink(48_000, take = 0)
        val au = GameAudio(Factory { sink }, queueMs = 50, capacityMs = 300); au.start(48_000)
        au.feed(tone(9_600), 19_200, 1) // 200 ms while the output takes nothing
        assertEquals("nothing refused", 0L, au.stats().droppedFrames)
        sink.take = Int.MAX_VALUE
        waitFor { au.stats().trimmedFrames > 0 && au.stats().queuedFrames == 0 }
        val s = au.stats()
        assertEquals(0L, s.droppedFrames)
        assertTrue("trimmed to at most the 50 ms target: kept ${9_600 - s.trimmedFrames}", 9_600 - s.trimmedFrames <= 2_400 + 256)
        assertEquals("what was kept was played", 9_600L - s.trimmedFrames, sink.size() / 2L)
        assertEquals("the target, not the room: ${s.bufferMs}", 50 + 480 * 1000 / 48_000, s.bufferMs)
        au.stop()
    }

    @Test fun t06_fastForward_pitched_quiet_original_andBackToOneFlushes() {
        val f = Factory { FakeSink(it, take = 0) }
        val au = GameAudio(f, queueMs = 1_000); au.start(48_000)
        au.normalAudio = false; au.quietAt = 4
        au.feed(tone(800 * 2), 3200, 2) // 2×: the run decimated into 800 frames (D-133; was one slice of 800 frames)
        assertEquals(FastAudio.PITCHED, au.stats().fast)
        assertEquals(800L, au.stats().skippedFrames)
        au.feed(tone(800 * 5), 8000, 5) // 5× ≥ quiet 4: silence at real time
        assertEquals(FastAudio.QUIET, au.stats().fast)
        assertEquals(800L + 3200L, au.stats().skippedFrames)
        au.normalAudio = true
        au.feed(tone(800 * 8), 12800, 8)
        assertEquals(FastAudio.ORIGINAL, au.stats().fast)
        val flushes = au.stats().flushes
        au.feed(tone(800), 1600, 1)
        waitFor { au.stats().flushes > flushes } // back to 1×: no backlog of fast-forward sound
        au.stop()
    }

    @Test fun t07_slice_fadesInAndOut_keepsPitch() {
        val pcm = ShortArray(800 * 2) { 10_000 }
        GameAudio.fade(pcm, 800)
        assertEquals(0, pcm[0].toInt()); assertEquals(0, pcm[1].toInt())
        assertEquals(10_000, pcm[2 * GameAudio.FADE].toInt())
        assertEquals("fades out at the end", 0, pcm[2 * 399].toInt())
    }

    @Test fun t08_unavailable_runsSilent_saysSo() {
        val au = GameAudio(Factory(fail = true))
        au.start(48_000)
        assertFalse(au.wanted)
        assertEquals(AudioState.UNAVAILABLE, au.stats().state)
        assertNull(au.stats().underruns)
        au.feed(tone(800), 1600, 1) // ignored, no failure
        au.stop()
        assertEquals(AudioState.UNAVAILABLE, au.stats().state)
    }

    @Test fun t09_deadOutput_reopensOnce() {
        var n = 0
        val f = Factory { FakeSink(it, dieAfter = if (n++ == 0) 0 else -1) }
        val au = GameAudio(f); au.start(48_000)
        au.feed(tone(800), 1600, 1)
        waitFor { au.stats().restarts == 1 }
        assertEquals(2, f.opened.size); assertTrue(f.opened[0].released)
        au.feed(tone(800), 1600, 1)
        waitFor { f.opened[1].size() > 0 }
        au.stop()
    }

    /** P6 (REVIEW-E5C-02): this game's volume over the one for all games; mute over both; a drag over both. */
    @Test fun t11_gameVolume_overAll_muteOverBoth() {
        val f = Factory(); val au = GameAudio(f)
        au.volumePercent = 80; au.start(48_000)
        val sink = f.opened.single()
        assertEquals(80, au.effectivePercent)
        au.gameVolume = 30
        assertEquals(30, au.effectivePercent); assertEquals(0.3f, sink.vol, 1e-6f)
        au.volumePercent = 60
        assertEquals("all-games volume does not change a game with its own", 30, au.effectivePercent)
        au.previewPercent = 55; assertEquals(55, au.effectivePercent)
        au.previewPercent = null
        au.muted = true
        assertEquals(0, au.effectivePercent); assertEquals(0f, sink.vol, 1e-6f)
        assertEquals("both volumes kept while muted", 30, au.gameVolume); assertEquals(60, au.volumePercent)
        au.muted = false; au.gameVolume = null
        assertEquals("follow again", 60, au.effectivePercent)
        au.gameVolume = 150; assertEquals(100, au.gameVolume)
        au.stop()
    }

    /** P6: each buffer step asks the output for its sizes; the queue target follows. */
    @Test fun t12_bufferSteps_sizes() {
        assertEquals(AudioBuffer.BALANCED, AudioBuffer.fromString(null))
        assertEquals(AudioBuffer.BALANCED, AudioBuffer.fromString("nonsense"))
        assertEquals(100, AudioBuffer.BALANCED.queueMs); assertEquals(300, AudioBuffer.BALANCED.capacityMs)
        assertTrue(AudioBuffer.LOW.queueMs < AudioBuffer.BALANCED.queueMs && AudioBuffer.BALANCED.queueMs < AudioBuffer.STABLE.queueMs)
        assertFalse("stability first never asks for the low-latency path", AudioBuffer.STABLE.lowLatency)
        for (b in AudioBuffer.entries) {
            val f = Factory(); val au = GameAudio(f)
            au.buffer = b; au.start(48_000)
            assertEquals(listOf(b), f.buffers)
            assertEquals(b, au.stats().buffer)
            assertEquals(b.queueMs + 480 * 1000 / 48_000, au.stats().bufferMs)
            au.stop()
        }
    }

    /** P6: changing the step while playing drops what waited (no old sound), opens a new output, the core never waits. */
    @Test fun t13_bufferSwitch_whilePlaying_dropsOldSound_newOutput() {
        val f = Factory { FakeSink(it, take = 0) }
        val au = GameAudio(f); au.start(48_000)
        au.feed(tone(4_800), 9_600, 1)
        val old = f.opened.single()
        val t0 = System.nanoTime()
        au.buffer = AudioBuffer.STABLE
        assertTrue("the setter does not wait for the output", System.nanoTime() - t0 < 50_000_000)
        waitFor { f.opened.size == 2 }
        assertTrue(old.released)
        assertEquals(listOf(AudioBuffer.BALANCED, AudioBuffer.STABLE), f.buffers)
        waitFor { au.stats().buffer == AudioBuffer.STABLE }
        assertEquals("nothing from before the change is left", 0, au.stats().queuedFrames)
        assertEquals(1, au.stats().restarts)
        val fresh = f.opened[1]; fresh.take = Int.MAX_VALUE
        au.feed(tone(800, from = 7), 1600, 1)
        waitFor { fresh.size() == 1600 }
        assertEquals("only the new sound reaches the new output", 7.toShort(), synchronized(fresh) { fresh.got[0] })
        au.stop()
    }

    @Test fun bufferSwitchInterruptsFullSinkRetry() {
        val f = Factory { FakeSink(it, take = 0) }
        val au = GameAudio(f)
        au.start(48_000)
        try {
            val old = f.opened.single()
            au.feed(tone(800), 1600, 1)
            waitFor { synchronized(old) { old.writes >= 2 } }
            au.buffer = AudioBuffer.STABLE
            waitFor { au.stats().restarts == 1 }
            assertTrue(old.released)
            assertEquals(listOf(AudioBuffer.BALANCED, AudioBuffer.STABLE), f.buffers)
            assertEquals(0, au.stats().queuedFrames)
        } finally {
            au.stop()
        }
    }

    /** P6 (X-AUDIO-03): function-key vibration follows the game keys unless set on its own. */
    @Test fun t14_funcVibration_followOnOff() {
        assertEquals(4, funcVibeLevel(true, "follow", 4))
        assertEquals(0, funcVibeLevel(false, "follow", 4))
        assertEquals(6, funcVibeLevel(false, "on", 6))
        assertEquals(0, funcVibeLevel(true, "off", 6))
    }

    /** P6 REVIEW-P6-12: the recording tap is at the core feed, time-stamped, real-time density, not via the queue. */
    @Test fun t20_recordTap_atFeed_timeStamped_realTimeDensity() {
        val a = GameAudio(Factory())
        a.start(32_768)
        val got = ArrayList<Pair<Int, Long>>(); var first = ShortArray(0)
        a.tap = { pcm, n, ns -> synchronized(got) { if (got.isEmpty()) first = pcm.copyOf(n); got += n to ns } }
        val before = System.nanoTime()
        a.feed(tone(547), 547 * 2, 1)
        a.feed(tone(547 * 3), 547 * 3 * 2, 3) // ORIGINAL at 3x: one frame's worth for the recording
        a.normalAudio = false; a.quietAt = 3
        a.feed(tone(547 * 3), 547 * 3 * 2, 3) // QUIET: silence, one frame's worth
        synchronized(got) {
            assertEquals(547 * 2, got[0].first)
            assertEquals((547 * 3 * 2 / 3) and 1.inv(), got[1].first)
            assertEquals((547 * 3 * 2 / 3) and 1.inv(), got[2].first)
            assertTrue(got.all { it.second >= before && it.second <= System.nanoTime() })
            assertEquals(tone(547)[100], first[100]) // 1x: the sound itself, not faded or reordered
        }
        a.stop()
    }

    @Test fun t21_timedPcm_marksAndConsumption() {
        val q = TimedPcm(100)
        assertEquals(null, q.mark())
        q.write(ShortArray(20), 20, 1_000)
        q.write(ShortArray(20), 20, 2_000)
        assertEquals(20L, q.mark()!![0]); assertEquals(2_000L, q.mark()!![1])
        val buf = ShortArray(16)
        assertEquals(16, q.read(buf)); assertEquals(8L, q.consumed)
        q.clear(); assertEquals(20L, q.consumed); assertTrue(q.isEmpty)
        q.write(ShortArray(200), 200, 3_000) // more than fits: the rest counted as lost
        assertEquals(50L, q.lost)
    }
}
