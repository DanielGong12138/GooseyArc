// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** E5-E recording rules (X-PLAY-09): options, layout, colour, bitrate, clock, rate change. */
class RecordModelTest {
    private class Caps(val maxW: Int, val maxH: Int, val maxFps: Int, override val audioRates: Set<Int> = setOf(44100, 48000)) : EncoderCaps {
        override fun supports(width: Int, height: Int, fps: Int) = width <= maxW && height <= maxH && fps <= maxFps && width % 16 == 0 && height % 16 == 0
        override val bitrate = 64_000..20_000_000
    }

    @Test fun gbaPlan_alignedAndCentred() {
        val p = RecLayout.plan(240, 160, 1, NdsRecLayout.STACKED, 2)
        assertEquals(480, p.width); assertEquals(320, p.height)
        val gb = RecLayout.plan(160, 144, 1, NdsRecLayout.STACKED, 3) // 480 × 432: both multiples of 16
        assertEquals(480, gb.width); assertEquals(432, gb.height)
        val gb1 = RecLayout.plan(160, 144, 1, NdsRecLayout.STACKED, 1) // 160 × 144
        assertEquals(160, gb1.width); assertEquals(144, gb1.height)
        val odd = RecLayout.plan(100, 50, 1, NdsRecLayout.STACKED, 1) // 112 × 64, picture centred
        assertEquals(112, odd.width); assertEquals(64, odd.height)
        assertEquals(6, odd.regions[0].dx); assertEquals(7, odd.regions[0].dy)
    }

    @Test fun ndsLayouts() {
        val st = RecLayout.plan(256, 384, 2, NdsRecLayout.STACKED, 1)
        assertEquals(256 to 384, st.width to st.height); assertEquals(2, st.regions.size)
        val side = RecLayout.plan(256, 384, 2, NdsRecLayout.SIDE, 2)
        assertEquals(1024 to 384, side.width to side.height)
        assertEquals(512, side.regions[1].dx); assertEquals(192, side.regions[1].sy)
        val pip = RecLayout.plan(256, 384, 2, NdsRecLayout.PIP, 1)
        assertEquals(256 to 192, pip.width to pip.height)
        val inset = pip.regions[1]
        assertEquals(85, inset.dw); assertEquals(64, inset.dh)
        assertTrue(inset.dx + inset.dw <= 256 && inset.dy + inset.dh <= 192)
        // one-screen games ignore the NDS layout
        assertEquals(RecLayout.plan(240, 160, 1, NdsRecLayout.SIDE, 2), RecLayout.plan(240, 160, 1, NdsRecLayout.STACKED, 2))
    }

    @Test fun compose_nearestPixel_blackBorder() {
        val src = intArrayOf(1, 2, 3, 4) // 2 × 2
        val plan = RecLayout.plan(2, 2, 1, NdsRecLayout.STACKED, 2) // 4 × 4 content in 16 × 16
        val out = IntArray(plan.width * plan.height)
        RecLayout.compose(src, 2, plan, out)
        val r = plan.regions[0]
        assertEquals(1, out[r.dy * 16 + r.dx]); assertEquals(1, out[r.dy * 16 + r.dx + 1]); assertEquals(2, out[r.dy * 16 + r.dx + 2])
        assertEquals(4, out[(r.dy + 3) * 16 + r.dx + 3])
        assertEquals(0xFF000000.toInt(), out[0])
        // NDS inset shows the bottom screen
        val nds = IntArray(4 * 8) { if (it < 16) 7 else 9 } // 4 wide, two 4-tall screens
        val pp = RecLayout.plan(4, 8, 2, NdsRecLayout.STACKED, 1)
        val o2 = IntArray(pp.width * pp.height)
        RecLayout.compose(nds, 4, pp, o2)
        assertEquals(7, o2[pp.regions[0].dy * pp.width + pp.regions[0].dx]); assertEquals(9, o2[pp.regions[1].dy * pp.width + pp.regions[1].dx])
    }

    @Test fun offeredOnlyWhatTheEncoderTakes() {
        val c = Caps(720, 480, 30)
        assertEquals(listOf(1, 2, 3), RecLayout.scales(240, 160, 1, NdsRecLayout.STACKED, 30, c))
        assertEquals(listOf(30), RecLayout.rates(240, 160, 1, NdsRecLayout.STACKED, c))
        // wanted 4× at 60: the nearest the encoder takes
        val r = RecLayout.resolve(RecSettings(scale = 4, fps = 60), 240, 160, 1, c)!!
        assertEquals(3, r.scale); assertEquals(30, r.fps)
        assertNull(RecLayout.resolve(RecSettings(), 240, 160, 1, Caps(100, 100, 30)))
        // no AAC encoder: the video is offered without sound
        assertFalse(RecLayout.resolve(RecSettings(audio = true), 240, 160, 1, Caps(720, 480, 60, emptySet()))!!.audio)
    }

    @Test fun bitrateAndAudioRate() {
        assertEquals((480 * 320 * 30 * 0.15).toInt(), RecLayout.bitrate(480, 320, 30, RecQuality.STANDARD, 64_000..20_000_000))
        assertEquals(300_000, RecLayout.bitrate(160, 144, 30, RecQuality.LOW, 64_000..20_000_000))
        assertEquals(1_000_000, RecLayout.bitrate(1920, 1088, 60, RecQuality.HIGH, 64_000..1_000_000))
        assertEquals(48_000, RecLayout.audioRate(48_000, setOf(44_100, 48_000)))
        assertEquals(48_000, RecLayout.audioRate(32_768, setOf(44_100, 48_000)))
        assertEquals(44_100, RecLayout.audioRate(32_768, setOf(44_100, 22_050)))
        assertNull(RecLayout.audioRate(32_768, emptySet()))
    }

    @Test fun yuv_knownColours() {
        val w = 2; val h = 2
        val y = ByteArray(4); val u = ByteArray(1); val v = ByteArray(1)
        Yuv.i420(IntArray(4) { 0xFFFFFFFF.toInt() }, w, h, y, u, v)
        assertEquals(235, y[0].toInt() and 0xFF); assertEquals(128, u[0].toInt() and 0xFF); assertEquals(128, v[0].toInt() and 0xFF)
        Yuv.i420(IntArray(4) { 0xFF000000.toInt() }, w, h, y, u, v)
        assertEquals(16, y[0].toInt() and 0xFF)
        Yuv.i420(IntArray(4) { 0xFFFF0000.toInt() }, w, h, y, u, v) // red: V high, U low
        assertEquals(82, y[0].toInt() and 0xFF); assertTrue((v[0].toInt() and 0xFF) > 200); assertTrue((u[0].toInt() and 0xFF) < 110)
    }

    @Test fun clock_cutsPauses_realTime() {
        var now = 0L
        val c = RecClock { now }
        c.start(); now = 2_000_000_000
        assertEquals(2_000_000, c.us())
        c.pause(); now = 7_000_000_000
        assertEquals(2_000_000, c.us()) // frozen while paused
        c.resume(); now = 8_000_000_000
        assertEquals(3_000_000, c.us())
        c.pause(); c.pause(); now = 9_000_000_000; c.resume(); c.resume()
        assertEquals(3_000_000, c.us())
    }

    @Test fun resampler_lengthAndLevel() {
        val rs = StereoResampler(32_768, 48_000)
        val src = ShortArray(2 * 1024) { 1000 }
        var out = 0
        val dst = ShortArray(rs.maxOut(1024) * 2)
        repeat(32) { out += rs.process(src, 1024, dst) } // one second of input
        assertTrue("got $out", out in 47_990..48_010)
        assertTrue(dst.take(20).all { it.toInt() == 1000 })
        val same = StereoResampler(48_000, 48_000)
        assertEquals(10, same.process(ShortArray(20) { it.toShort() }, 10, ShortArray(20)))
    }

    @Test fun space_rules() {
        assertTrue(RecSpace.canStart(null)); assertFalse(RecSpace.canStart(100L shl 20)); assertTrue(RecSpace.canStart(300L shl 20))
        assertTrue(RecSpace.mustStop(10L shl 20)); assertFalse(RecSpace.mustStop(null)); assertFalse(RecSpace.mustStop(100L shl 20))
    }

    // ---- P6 REVIEW-P6-12: sound placed on the recording clock ----

    @Test fun clock_usAt_mapsEarlierMoments() {
        var now = 1_000_000_000L
        val c = RecClock { now }
        assertEquals(0, c.usAt(5)) // not started
        c.start(); now = 3_000_000_000
        assertEquals(1_500_000, c.usAt(2_500_000_000))
        assertEquals(-500_000, c.usAt(500_000_000))
        c.pause(); now = 5_000_000_000; c.resume(); now = 6_000_000_000
        assertEquals(3_000_000, c.us())
        assertEquals(2_500_000, c.usAt(5_500_000_000)) // after the resume: the pause is cut out
    }

    @Test fun resampler_trim_changesTheLengthSlightly() {
        for ((inR, outR) in listOf(32_768 to 48_000, 48_000 to 48_000)) {
            fun run(trim: Double): Int {
                val rs = StereoResampler(inR, outR); rs.trim = trim
                val src = ShortArray(2 * 1024) { 500 }; val dst = ShortArray(rs.maxOut(1024) * 2)
                var out = 0
                repeat(inR / 1024) { out += rs.process(src, 1024, dst) }
                return out
            }
            val plain = run(1.0); val faster = run(1.003); val slower = run(0.997)
            assertTrue("$inR: $plain $faster", plain - faster in (outR * 0.002).toInt()..(outR * 0.004).toInt())
            assertTrue("$inR: $plain $slower", slower - plain in (outR * 0.002).toInt()..(outR * 0.004).toInt())
        }
    }

    /**
     * A simulated core and recorder: the core makes sound in pieces of one frame, its clock [drift] off the device's,
     * each piece time-stamped when made; the recorder places them with [RecAudioAligner]. Returns the sound position
     * error (ms) at the end and the aligner.
     */
    private fun simulate(minutes: Int, drift: Double, stallAtSec: Int = -1, stallMs: Int = 0, jitterUs: Long = 0): Pair<Double, RecAudioAligner> {
        val inR = 32_768; val outR = 48_000
        val rs = StereoResampler(inR, outR); val al = RecAudioAligner(outR)
        val rnd = java.util.Random(7)
        var tNs = 0L; var enc = 0L; var made = 0.0
        val dst = ShortArray(4096); val frameNs = 1_000_000_000L / 60
        val pieces = minutes * 60 * 60
        var lastErrMs = 0.0
        for (k in 0 until pieces) {
            if (k == stallAtSec * 60) tNs += stallMs * 1_000_000L
            tNs += frameNs
            val want = inR / 60.0 * (1 + drift); made += want
            val n = made.toInt(); made -= n
            val stamp = tNs + if (jitterUs > 0) (rnd.nextGaussian() * jitterUs * 1000).toLong() else 0L
            val startUs = (stamp - n * 1_000_000_000L / inR) / 1000 // the piece's first frame
            val plan = al.plan(enc, startUs)
            enc += plan.pad
            rs.trim = plan.trim
            val m = rs.process(ShortArray(n * 2), n, dst)
            enc += m - minOf(plan.drop, m.toLong())
            lastErrMs = (enc - (tNs / 1000) * outR / 1_000_000L) * 1000.0 / outR
        }
        return lastErrMs to al
    }

    @Test fun aligner_30minutes_coreClockOff_staysWithinMilliseconds() {
        for (drift in listOf(0.0, 0.002, -0.002, 0.0028)) {
            val (err, al) = simulate(30, drift, jitterUs = 2_000)
            assertTrue("drift $drift: end error $err ms", kotlin.math.abs(err) < 25)
            assertEquals("drift $drift: no silence added", 0, al.pads)
            assertEquals("drift $drift: nothing dropped", 0, al.drops)
            assertTrue("drift $drift: placement ${al.maxSoftErrUs} us", al.maxSoftErrUs < 25_000)
        }
    }

    /** Beyond the rate trim (core clock 0.45 % off): the error is held at the drop limit, every drop counted. */
    @Test fun aligner_driftBeyondTrim_boundedAndCounted() {
        val (err, al) = simulate(10, 0.0045)
        assertTrue("end error $err ms", kotlin.math.abs(err) < 65)
        assertTrue(al.drops > 0); assertEquals(0, al.pads)
    }

    @Test fun aligner_stall_filledOnce_thenLevelAgain() {
        val (err, al) = simulate(2, 0.0, stallAtSec = 30, stallMs = 400)
        assertEquals(1, al.pads)
        assertEquals(0, al.drops)
        assertTrue("end error $err ms", kotlin.math.abs(err) < 25)
    }

    @Test fun aligner_firstPiece_andAfterPause_placedExactly() {
        val al = RecAudioAligner(48_000)
        val a = al.plan(0, 40_000) // the first piece belongs at 40 ms: 40 ms of silence before it
        assertEquals(1_920, a.pad); assertEquals(1, al.snaps); assertEquals(0, al.pads)
        val b = al.plan(1_920 + 800, 56_666) // then the rate only
        assertEquals(0, b.pad); assertEquals(0, b.drop)
        al.resync()
        val c = al.plan(10_000, 100_000) // after a pause: 108 ms of sound already placed, piece at 100 ms
        assertEquals(5_200, c.drop); assertEquals(2, al.snaps); assertEquals(0, al.drops)
    }

    @Test fun aligner_excess_dropped_onlyBeyondTheLimit() {
        val al = RecAudioAligner(48_000)
        al.plan(0, 0) // the first piece
        // 200 ms of sound already placed, piece belongs at 50 ms: 150 ms too late -> dropped, counted
        val p = al.plan(9_600, 50_000)
        assertEquals(7_200, p.drop); assertEquals(1, al.drops)
        // 30 ms late: evened out by the rate only (larger step), nothing cut
        val q = al.plan(48_000 + 1_440, 1_000_000)
        assertEquals(0, q.drop); assertEquals(0, q.pad); assertTrue(q.trim > 1.0 && q.trim <= 1.003)
        val r = al.plan(48_000 - 1_440, 1_000_000)
        assertTrue(r.trim < 1.0 && r.trim >= 0.997)
    }
}
