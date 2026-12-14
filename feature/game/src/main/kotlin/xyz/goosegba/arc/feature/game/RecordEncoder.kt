// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import xyz.goosegba.arc.core.data.RecIdentity

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import xyz.goosegba.arc.core.model.RecPlan
import xyz.goosegba.arc.core.model.Yuv
import java.io.File
import java.nio.ByteBuffer

/**
 * E5-E: H.264 (+ AAC) into an MP4 with the system's MediaCodec / MediaMuxer. Used from one thread only (the
 * recorder's); never from the core or input threads. Samples that come before the muxer has every track's format are
 * held back and written in order once it starts.
 */
class RecordEncoder(
    private val file: File,
    private val plan: RecPlan,
    private val fps: Int,
    private val bitrate: Int,
    /** AAC sample rate, or null for a video without sound. */
    private val audioRate: Int?,
    /** P6 §7.1: GooseyArc's identity record ([RecIdentity]), written as a one-sample metadata track; null = none. */
    private val identity: ByteArray? = null,
) {
    private var video: MediaCodec? = null
    private var audio: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var vTrack = -1
    private var aTrack = -1
    private var mTrack = -1
    private var started = false
    private val held = ArrayList<Triple<Int, ByteBuffer, MediaCodec.BufferInfo>>()
    private val info = MediaCodec.BufferInfo()
    private val y = ByteArray(plan.width * plan.height)
    private val u = ByteArray(plan.width * plan.height / 4)
    private val v = ByteArray(plan.width * plan.height / 4)
    private var lastVideoUs = -1L
    // D-129 probe (RecProbe.markers only): recent input timestamps of the video encoder, to compare with its output
    private val probeIn = LongArray(256)
    private var probeN = 0
    private var probeOut = 0
    private var audioFramesIn = 0L
    private var vDone = false
    private var aDone = false

    var videoFrames = 0; private set
    var audioFrames = 0L; private set
    var bytesWritten = 0L; private set
    /** Samples handed to the muxer per track (P6 §6: [check] reads them all back). */
    var videoSamples = 0; private set
    var audioSamples = 0; private set
    private fun counted(track: Int, size: Int) { bytesWritten += size; if (track == vTrack) videoSamples++ else if (track == aTrack) audioSamples++ }

    val withAudio get() = audioRate != null

    fun start() {
        // the muxer first: a track's format may arrive as soon as its encoder gets input (e5e1: the audio format came
        // during the start silence and was lost, so the file never started)
        muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val vf = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, plan.width, plan.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        video = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).also { it.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); it.start() }
        xyz.goosegba.arc.core.data.RecProbe.markers?.let { cb -> cb("vcodec:" + (video?.name ?: "?"), 0, 0) }
        if (audioRate != null) {
            val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, audioRate, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
            }
            audio = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also { it.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); it.start() }
            // a short silence at the start: the audio track gets its format at once, so the video is never held back
            feedAudio(ShortArray(2048), 1024)
        }
    }

    /** One picture ([argb] in the plan's size) at [ptsUs]. Returns false when the encoder had no free input (frame skipped). */
    fun encodeVideo(argb: IntArray, ptsUs: Long): Boolean {
        val c = video ?: return false
        val idx = c.dequeueInputBuffer(10_000)
        if (idx < 0) { drain(); return false }
        val img = c.getInputImage(idx) ?: run { c.queueInputBuffer(idx, 0, 0, 0, 0); return false }
        Yuv.i420(argb, plan.width, plan.height, y, u, v)
        val planes = img.planes
        put(planes[0], y, plan.width, plan.height)
        put(planes[1], u, plan.width / 2, plan.height / 2)
        put(planes[2], v, plan.width / 2, plan.height / 2)
        // D-129 (NEXT-RD-AV-02): the picture time on a 100 µs grid = whole ticks of the MP4 video timescale (90 kHz: 9
        // ticks). With times between ticks the system muxer (MediaMuxer) wrote frame durations ~4 ppm short on the
        // test phone (rd-av-v02-30m-probe-1211194642: pictures -15.5 ms/h against the sound; encoder output = input).
        val pts = gridPts(ptsUs, lastVideoUs)
        lastVideoUs = pts
        if (xyz.goosegba.arc.core.data.RecProbe.markers != null) { probeIn[probeN % probeIn.size] = pts; probeN++ }
        c.queueInputBuffer(idx, 0, plan.width * plan.height * 3 / 2, pts, 0)
        videoFrames++
        drain()
        return true
    }

    private fun put(p: android.media.Image.Plane, src: ByteArray, w: Int, h: Int) {
        val b = p.buffer
        val rs = p.rowStride
        val ps = p.pixelStride
        if (ps == 1 && rs == w) { b.put(src, 0, w * h); return }
        for (row in 0 until h) {
            val base = row * rs
            if (ps == 1) { b.position(base); b.put(src, row * w, w) }
            else for (col in 0 until w) b.put(base + col * ps, src[row * w + col])
        }
    }

    /** [frames] stereo frames at the AAC rate. Time follows the number of frames given. */
    fun feedAudio(pcm: ShortArray, frames: Int) {
        val c = audio ?: return
        var off = 0
        while (off < frames) {
            val idx = c.dequeueInputBuffer(10_000)
            if (idx < 0) { drain(); continue }
            val buf = c.getInputBuffer(idx) ?: return
            buf.clear()
            val n = minOf(frames - off, buf.remaining() / 4)
            val bytes = ByteBuffer.allocate(n * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            bytes.asShortBuffer().put(pcm, off * 2, n * 2)
            buf.put(bytes)
            val pts = audioFramesIn * 1_000_000L / audioRate!!
            c.queueInputBuffer(idx, 0, n * 4, pts, 0)
            audioFramesIn += n; off += n
        }
        audioFrames = audioFramesIn
        drain()
    }

    /** Moves whatever the encoders have finished into the file. */
    fun drain(timeoutUs: Long = 0) {
        video?.let { drainOne(it, true, timeoutUs) }
        audio?.let { drainOne(it, false, timeoutUs) }
    }

    private fun drainOne(c: MediaCodec, isVideo: Boolean, timeoutUs: Long) {
        while (true) {
            val idx = c.dequeueOutputBuffer(info, timeoutUs)
            when {
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val m = muxer ?: return
                    if (isVideo) vTrack = m.addTrack(c.outputFormat) else aTrack = m.addTrack(c.outputFormat)
                    if (vTrack >= 0 && (aTrack >= 0 || audio == null) && !started) {
                        if (identity != null) mTrack = m.addTrack(MediaFormat().apply { setString(MediaFormat.KEY_MIME, RecIdentity.MIME) })
                        m.start(); started = true
                        if (mTrack >= 0) {
                            val mi = MediaCodec.BufferInfo().also { it.set(0, identity!!.size, 0, MediaCodec.BUFFER_FLAG_KEY_FRAME) }
                            m.writeSampleData(mTrack, ByteBuffer.wrap(identity!!), mi); counted(mTrack, identity.size)
                        }
                        fixHeldTracks()
                        for ((t, b, i) in held) { m.writeSampleData(t, b, i); counted(t, i.size) }
                        held.clear()
                    }
                }
                idx >= 0 -> {
                    val out = c.getOutputBuffer(idx)
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (out != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val track = if (isVideo) vTrack else aTrack
                        if (isVideo) xyz.goosegba.arc.core.data.RecProbe.markers?.let { cb ->
                            // every 300th picture: the input timestamp it came from (nearest) and the one the encoder gave back
                            if (probeOut++ % 300 == 0 && probeN > 0) {
                                val o = info.presentationTimeUs
                                var best = probeIn[0]
                                for (k in 0 until minOf(probeN, probeIn.size)) if (kotlin.math.abs(probeIn[k] - o) < kotlin.math.abs(best - o)) best = probeIn[k]
                                cb("venc", best, o)
                            }
                        }
                        out.position(info.offset); out.limit(info.offset + info.size)
                        if (started) { muxer!!.writeSampleData(track, out, info); counted(track, info.size) }
                        else {
                            val copy = ByteBuffer.allocateDirect(info.size).put(out).also { it.flip() }
                            val i = MediaCodec.BufferInfo().also { it.set(0, info.size, info.presentationTimeUs, info.flags) }
                            held += Triple(if (isVideo) -1 else -2, copy, i)
                        }
                    }
                    c.releaseOutputBuffer(idx, false)
                    if (eos) { if (isVideo) vDone = true else aDone = true; return }
                }
                else -> return
            }
        }
    }

    /**
     * Ends both streams and closes the file. True when the muxer started and closed normally (the file is then checked
     * separately by [check]).
     */
    fun finish(): Boolean {
        val vc = video ?: return false
        return try {
            fixHeldTracks()
            val vi = vc.dequeueInputBuffer(100_000)
            if (vi >= 0) vc.queueInputBuffer(vi, 0, 0, lastVideoUs.coerceAtLeast(0) + 1, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            audio?.let { a ->
                val ai = a.dequeueInputBuffer(100_000)
                if (ai >= 0) a.queueInputBuffer(ai, 0, 0, audioFramesIn * 1_000_000L / audioRate!!, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            val until = System.nanoTime() + 3_000_000_000L
            while ((!vDone || (audio != null && !aDone)) && System.nanoTime() < until) { drain(10_000); fixHeldTracks() }
            val ok = started
            release(stopMuxer = started)
            ok
        } catch (e: Exception) {
            android.util.Log.w("GaRec", "finish failed", e)
            release(stopMuxer = false); false
        }
    }

    /** Held samples were stored with a placeholder track (-1 video, -2 audio): give them the real track numbers. */
    private fun fixHeldTracks() {
        if (held.isEmpty()) return
        for (i in held.indices) {
            val (t, b, inf) = held[i]
            if (t == -1 && vTrack >= 0) held[i] = Triple(vTrack, b, inf)
            if (t == -2 && aTrack >= 0) held[i] = Triple(aTrack, b, inf)
        }
    }

    /** Stops everything without keeping the file valid (encoder failure). */
    fun abort() = release(stopMuxer = false)

    private fun release(stopMuxer: Boolean) {
        runCatching { video?.stop() }; runCatching { video?.release() }; video = null
        runCatching { audio?.stop() }; runCatching { audio?.release() }; audio = null
        if (stopMuxer) runCatching { muxer?.stop() }
        runCatching { muxer?.release() }; muxer = null
    }

    companion object {
        /** D-129: picture times are put on this grid (µs): 9 ticks of the 90 kHz MP4 video timescale. */
        const val PTS_GRID_US = 100L

        /**
         * D-129 / D-130 §4.2: [ptsUs] rounded to the nearest [PTS_GRID_US]; when that is not after [lastUs] (the
         * previous picture's grid time, or a negative value before the first), one grid step after it — so the times
         * stay on the grid and strictly increase.
         */
        fun gridPts(ptsUs: Long, lastUs: Long): Long {
            val q = Math.floorDiv(ptsUs + PTS_GRID_US / 2, PTS_GRID_US) * PTS_GRID_US
            return if (q <= lastUs) lastUs + PTS_GRID_US else q
        }
        /** Opens the finished file as a player would: a video track, the expected sound track, a duration. */
        /**
         * The finished file opens, has its tracks and a duration — and (P6 §6, when the written totals are given) every
         * sample the encoder handed to the muxer reads back: the same number per track and the same bytes. A file cut
         * short or damaged after writing does not pass, so it is never reported as saved.
         */
        fun check(file: File, withAudio: Boolean, bytes: Long = -1, videoSamples: Int = -1, audioSamples: Int = -1): Long? {
            val ex = MediaExtractor()
            return try {
                ex.setDataSource(file.absolutePath)
                val mimes = (0 until ex.trackCount).map { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty() }
                if (mimes.none { it.startsWith("video/") }) return null
                if (withAudio && mimes.none { it.startsWith("audio/") }) return null
                if (bytes >= 0) {
                    if (file.length() < bytes) { android.util.Log.w("GaRec", "check: file ${file.length()} < samples $bytes"); return null }
                    for (i in mimes.indices) ex.selectTrack(i)
                    var buf = java.nio.ByteBuffer.allocate(256 * 1024)
                    var total = 0L; var nv = 0; var na = 0
                    while (true) {
                        val want = ex.sampleSize
                        if (want < 0) break
                        if (want > buf.capacity()) buf = java.nio.ByteBuffer.allocate(want.toInt())
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) break
                        total += n
                        val mime = mimes[ex.sampleTrackIndex]
                        if (mime.startsWith("video/")) nv++ else if (mime.startsWith("audio/")) na++
                        ex.advance()
                    }
                    if (total != bytes || nv != videoSamples || (audioSamples >= 0 && na != audioSamples)) {
                        android.util.Log.w("GaRec", "check: read back $nv/$na samples $total bytes, written $videoSamples/$audioSamples $bytes")
                        return null
                    }
                }
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(file.absolutePath)
                    r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }
                } finally { runCatching { r.release() } }
            } catch (_: Exception) { null } finally { runCatching { ex.release() } }
        }
    }
}
