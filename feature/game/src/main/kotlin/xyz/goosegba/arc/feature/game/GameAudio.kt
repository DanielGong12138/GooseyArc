// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Process
import java.util.concurrent.locks.LockSupport

/*
 * E5-C (X-AUDIO-01 / 02, F-AUD-01…04): game audio output. The core hands its samples (interleaved stereo int16) to the
 * runtime after each run on the core thread; [GameAudio.feed] only copies them into a bounded ring and never waits. A
 * separate "ga-audio" thread writes the ring to the system AudioTrack (public API: no third-party library, no new
 * permission, no change to the core ABI). Pause / background / reset / state load / rewind empty the queue; a game switch
 * releases the output with the runtime. The test core (MockCore) only makes a 440 Hz test tone while A is held.
 */

/** Where samples go: the system AudioTrack on a device, a fake in JVM tests. */
interface PcmSink {
    val lowLatency: Boolean
    val sampleRate: Int
    /** The sink's own buffer, stereo frames. */
    val bufferFrames: Int
    /** Non-blocking write of interleaved samples; returns how many were taken (0 when full), negative on error. */
    fun write(pcm: ShortArray, off: Int, len: Int): Int
    fun play()
    fun pause()
    /** Drops what the sink holds (only while paused). */
    fun flush()
    fun release()
    fun setVolume(v: Float)
    /** Underruns the system counted; -1 when it cannot tell. */
    fun underruns(): Int
    /** Stereo frames played so far; -1 when it cannot tell. */
    fun playedFrames(): Long
    /**
     * D-129 (NEXT-RD-AV-02, read only): the output's own clock - [frame position, System.nanoTime when that frame was
     * presented] from AudioTrack.getTimestamp; null when the system cannot tell yet. Nothing is changed by reading it.
     */
    fun timestamp(): LongArray? = null

    companion object {
        /** AudioTrack: write returned this when the output died (device change, audio server restart). */
        const val ERROR_DEAD_OBJECT = -6
    }
}

fun interface PcmSinkFactory {
    /** Opens an output; null when none can be opened (then the game runs silent and says so). */
    fun open(sampleRate: Int): PcmSink?
    /** Opens an output sized for [buffer]; a factory that has no sizes ignores it. */
    fun open(sampleRate: Int, buffer: AudioBuffer): PcmSink? = open(sampleRate)
}

/**
 * P6 (REVIEW-E5C-02, D-117): audio buffer setting. [BALANCED] is the E5-C behaviour (D-115 / D-117). Each step sets
 * the system buffer (a multiple of the device minimum AudioTrack reports), whether the low-latency output path is
 * asked for, and the game queue's latency target and room. The resulting latency is measured on the device and shown,
 * never assumed: the step only says what is asked for.
 */
enum class AudioBuffer(val option: String, val sinkMultiple: Int, val lowLatency: Boolean, val queueMs: Int, val capacityMs: Int) {
    LOW("low", 1, true, 50, 200),
    BALANCED("balanced", 2, true, 100, 300),
    STABLE("stable", 4, false, 200, 500);

    companion object {
        val DEFAULT = BALANCED
        fun fromString(s: String?): AudioBuffer = entries.firstOrNull { it.option == s } ?: DEFAULT
    }
}

/** The system AudioTrack, low-latency mode first, the normal mode if that is refused (F-AUD-04). */
class AudioTrackSink private constructor(private val t: AudioTrack, override val lowLatency: Boolean, override val sampleRate: Int) : PcmSink {
    override val bufferFrames: Int get() = runCatching { t.bufferSizeInFrames }.getOrDefault(0)
    private var writes = 0
    private fun trace(event: String) {
        diagnostic?.let { emit ->
            runCatching { emit("track=${System.identityHashCode(t)} session=${t.audioSessionId} thread=${Thread.currentThread().name} head=${playedFrames()} ns=${System.nanoTime()} $event") }
        }
    }
    override fun write(pcm: ShortArray, off: Int, len: Int): Int {
        if (diagnostic == null) return t.write(pcm, off, len, AudioTrack.WRITE_NON_BLOCKING)
        val start = System.nanoTime()
        val n = t.write(pcm, off, len, AudioTrack.WRITE_NON_BLOCKING)
        val elapsed = System.nanoTime() - start
        if (writes++ % 100 == 0 || elapsed >= 10_000_000 || n < 0) trace("requested=$len written=$n elapsedNs=$elapsed")
        return n
    }
    override fun play() { runCatching { t.play() } }
    override fun pause() { runCatching { t.pause() } }
    override fun flush() { runCatching { t.flush() } }
    override fun release() { if (diagnostic != null) trace("releasing"); runCatching { t.stop() }; runCatching { t.release() } }
    override fun setVolume(v: Float) { runCatching { t.setVolume(v) } }
    override fun underruns(): Int = runCatching { t.underrunCount }.getOrDefault(-1)
    override fun playedFrames(): Long = runCatching { t.playbackHeadPosition.toLong() and 0xFFFF_FFFFL }.getOrDefault(-1L)
    private val ts = android.media.AudioTimestamp()
    override fun timestamp(): LongArray? = runCatching { if (t.getTimestamp(ts)) longArrayOf(ts.framePosition, ts.nanoTime) else null }.getOrNull()

    companion object : PcmSinkFactory {
        /** Optional instrumentation observer. No PCM or file identifiers. */
        @Volatile var diagnostic: ((String) -> Unit)? = null
        override fun open(sampleRate: Int): PcmSink? = open(sampleRate, AudioBuffer.DEFAULT)

        override fun open(sampleRate: Int, buffer: AudioBuffer): PcmSink? {
            if (sampleRate <= 0) return null
            val min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) return null
            fun build(low: Boolean): AudioTrack? = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(sampleRate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                    .setBufferSizeInBytes(min * buffer.sinkMultiple)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .apply { if (low) setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY) }
                    .build()
            }.getOrNull()?.takeIf { it.state == AudioTrack.STATE_INITIALIZED || run { it.release(); false } }
            if (buffer.lowLatency) build(true)?.let { return AudioTrackSink(it, it.performanceMode == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY, sampleRate) }
            build(false)?.let { return AudioTrackSink(it, false, sampleRate) }
            return null
        }
    }
}

/**
 * Single-producer (core thread) single-consumer (audio thread) ring of interleaved samples. The producer never waits:
 * what does not fit is refused. Only the consumer empties it ([clear]).
 */
class PcmRing(val capacity: Int) {
    private val buf = ShortArray(capacity)
    @Volatile private var head = 0L // read
    @Volatile private var tail = 0L // write
    val size: Int get() = (tail - head).toInt()

    /** Producer: copies up to [len] samples (an even count kept); returns how many. */
    fun write(src: ShortArray, off: Int, len: Int): Int {
        val n = minOf(len, capacity - size) and 1.inv()
        if (n <= 0) return 0
        var t = tail; var i = 0
        while (i < n) {
            val at = (t % capacity).toInt(); val run = minOf(n - i, capacity - at)
            System.arraycopy(src, off + i, buf, at, run); i += run; t += run
        }
        tail = t
        return n
    }

    /** Consumer: moves up to [dst].size samples out; returns how many. */
    fun read(dst: ShortArray): Int {
        val n = minOf(dst.size, size) and 1.inv()
        if (n <= 0) return 0
        var h = head; var i = 0
        while (i < n) {
            val at = (h % capacity).toInt(); val run = minOf(n - i, capacity - at)
            System.arraycopy(buf, at, dst, i, run); i += run; h += run
        }
        head = h
        return n
    }

    /** Consumer only. */
    fun clear() { head = tail }

    /** Consumer: drops the oldest [n] samples (even); returns how many. */
    fun skip(n: Int): Int {
        val k = minOf(n, size) and 1.inv()
        if (k > 0) head += k
        return k
    }
}

/**
 * P6 (REVIEW-P6-12): the recording's sound queue. The producer (core thread, [GameAudio.tap]) writes each piece with the
 * moment it was made; the consumer (recorder thread) reads and knows, through [mark], when its next frame was made.
 */
class TimedPcm(capacity: Int) {
    private val ring = PcmRing(capacity)
    private var written = 0L // producer only
    @Volatile private var last: LongArray? = null // [stereo frames written in total, nanoTime of the last one]
    /** Stereo frames taken out so far (read or cleared); consumer only. */
    var consumed = 0L; private set
    var lost = 0L; private set

    fun write(pcm: ShortArray, samples: Int, ns: Long) {
        val w = ring.write(pcm, 0, samples)
        if (w < samples) lost += (samples - w) / 2
        written += w / 2
        last = longArrayOf(written, ns)
    }

    fun mark(): LongArray? = last
    fun read(dst: ShortArray): Int { val n = ring.read(dst); consumed += n / 2; return n }
    fun clear() { consumed += ring.skip(ring.size) / 2 }
    val isEmpty: Boolean get() = ring.size == 0
}

/** What the audio does at the current speed (F-AUD-02 / 03). */
enum class FastAudio {
    /** 1×: every sample. */
    ALL,
    /** Original pitch with overlapping grains at the current game speed. */
    ORIGINAL,
    /**
     * Off: the accelerated sound, continuous, pitch raised n times (D-133, AV-CLICK-02: [FastForwardDecimator]; was
     * short faded slices at the original pitch, which clicked and gapped periodically).
     */
    PITCHED,
    /** Off and at / over the quiet speed: silence. */
    QUIET;

    companion object {
        /** [quietAt] 2..17, 17 = never quiet. The quiet speed applies only when [normalAudio] is off (F-AUD-03). */
        fun of(speed: Int, normalAudio: Boolean, quietAt: Int): FastAudio = when {
            speed <= 1 -> ALL
            normalAudio -> ORIGINAL
            quietAt in 2..16 && speed >= quietAt -> QUIET
            else -> PITCHED
        }
    }
}

/** Output state for the settings line and the performance display. */
enum class AudioState { NONE, LOW_LATENCY, NORMAL, UNAVAILABLE }

data class AudioStats(
    val state: AudioState,
    val sampleRate: Int,
    /** System buffer + the queue length the game keeps to (its latency target), in ms. */
    val bufferMs: Int,
    /** Estimated time from a sample handed over to it being played, ms; null when it cannot be measured. */
    val latencyMs: Int?,
    val underruns: Int?,
    /** Stereo frames refused because the queue was full at 1× (not counted: fast-forward skipping). */
    val droppedFrames: Long,
    val skippedFrames: Long,
    val flushes: Int,
    val restarts: Int,
    val fast: FastAudio,
    /** Stereo frames handed to the queue / given to the system output since the output opened. */
    val fedFrames: Long = 0,
    val outFrames: Long = 0,
    /** Frames waiting in the game's own queue now. */
    val queuedFrames: Int = 0,
    /**
     * Oldest queued frames dropped by the output thread to bring the queue back to its latency target (output slow to
     * start, output and core clocks drifting apart). Not counted in [droppedFrames].
     */
    val trimmedFrames: Long = 0,
    /** P6: the buffer setting in use and the system buffer alone (ms). */
    val buffer: AudioBuffer = AudioBuffer.DEFAULT,
    val sinkMs: Int = 0,
)

/**
 * The game's audio output. Settings ([volumePercent], [muted], [normalAudio], [quietAt]) are read at once; a volume
 * being dragged is shown through [previewPercent] without saving. One instance per runtime: a new game gets a new one.
 */
/**
 * [queueMs] is the latency target of the game's queue: when more is waiting, the output thread drops the oldest part
 * (down to half the target) so the sound stays close to the picture. [capacityMs] is the room the queue has to take in
 * an output that starts late or stalls, so new sound is not refused meanwhile.
 */
class GameAudio(private val factory: PcmSinkFactory = AudioTrackSink, queueMs: Int = 100, capacityMs: Int = 300) : AudioOutput {
    @Volatile private var queueMs = queueMs
    @Volatile private var capacityMs = capacityMs
    /**
     * P6: the buffer setting. Changing it while the output plays is done by the output thread (old sound dropped, a
     * new output opened with the new sizes); the core thread never waits for it.
     */
    @Volatile var buffer: AudioBuffer = AudioBuffer.DEFAULT
        set(v) {
            if (v == field) return
            field = v
            bufferChosen = true
            if (sink == null) { queueMs = v.queueMs; capacityMs = v.capacityMs } else { bufferWanted = true; thread?.let { LockSupport.unpark(it) } }
        }
    @Volatile private var bufferWanted = false
    /** Until a buffer setting is chosen, the sizes given to the constructor are used (they equal [AudioBuffer.BALANCED] by default). */
    @Volatile private var bufferChosen = false
    /** P6 (REVIEW-E5C-02): this game's own volume; null = the volume for all games ([volumePercent]). */
    @Volatile var gameVolume: Int? = null; set(v) { field = v?.coerceIn(0, 100); applyVolume() }
    @Volatile var volumePercent = 80; set(v) { field = v.coerceIn(0, 100); applyVolume() }
    @Volatile var muted = false; set(v) { field = v; applyVolume() }
    /** While the volume slider is dragged: heard at once, not saved. null = the saved volume. */
    @Volatile var previewPercent: Int? = null; set(v) { field = v?.coerceIn(0, 100); applyVolume() }
    @Volatile var normalAudio = true
    @Volatile var gbaMusic = false
    @Volatile var quietAt = 4
    /**
     * E5-E / P6 (REVIEW-P6-12): receives the game sound for a recording — interleaved stereo, before the volume (a
     * recording keeps the game sound whatever the player's volume or mute), with [System.nanoTime] of the moment it was
     * made. Taken from the core, before the playback queue: flushes, trims and buffer changes of the output no longer
     * move it against the pictures. Fast-forward sound at real-time density (one frame of sound per run of [speed]
     * frames): the whole run decimated into it, continuous with raised pitch (D-133, AV-CLICK-02; also when 倍速保持原音频
     * is on, since original-speed sound cannot fit a real-time recording), or silence when fast-forward is quiet. Core
     * thread; must not wait.
     */
    @Volatile var tap: ((ShortArray, Int, Long) -> Unit)? = null
    private var recScratch = ShortArray(0)
    private val decimator = FastForwardDecimator()
    private val originalPitch = PitchPreservingAudio()
    @Volatile private var resetPitch = false
    private var fastBuf = ShortArray(0)
    private var fastLen = -1 // shorts of [fastBuf] made for the current feed, -1 = none

    @Volatile private var sink: PcmSink? = null
    @Volatile private var ring: PcmRing? = null
    @Volatile private var thread: Thread? = null
    @Volatile private var stopping = false
    @Volatile private var paused = false
    @Volatile private var flushWanted = false
    @Volatile private var state = AudioState.NONE
    @Volatile private var rate = 0
    @Volatile private var lastSpeed = 1
    @Volatile private var fast = FastAudio.ALL
    @Volatile private var dropped = 0L
    @Volatile private var skipped = 0L
    @Volatile private var flushes = 0
    @Volatile private var trimmed = 0L
    @Volatile private var restarts = 0
    @Volatile private var written = 0L // stereo frames given to the sink since it was opened / last flushed
    @Volatile private var playedBase = 0L
    @Volatile private var fed = 0L
    @Volatile private var out = 0L
    private var scratch = ShortArray(0)

    override val wanted: Boolean get() = sink != null && !stopping

    /** The volume actually applied: 0 when muted, else the one being dragged, else this game's, else the one for all games. */
    val effectivePercent: Int get() = if (muted) 0 else (previewPercent ?: gameVolume ?: volumePercent)

    override fun start(sampleRate: Int) {
        if (sink != null || stopping) return
        rate = sampleRate
        if (bufferChosen) { queueMs = buffer.queueMs; capacityMs = buffer.capacityMs }
        val s = runCatching { factory.open(sampleRate, buffer) }.getOrNull()
        if (s == null) { state = AudioState.UNAVAILABLE; return }
        sink = s
        state = if (s.lowLatency) AudioState.LOW_LATENCY else AudioState.NORMAL
        ring = PcmRing(maxOf(1024, sampleRate * maxOf(capacityMs, queueMs) / 1000 * 2))
        applyVolume()
        if (!paused) s.play()
        thread = Thread({ pump() }, "ga-audio").apply { isDaemon = true; start() }
    }

    override fun pause() { paused = true; resetPitch = true; flushWanted = true; sink?.let { it.pause(); it.flush() } }

    override fun resume() { paused = false; sink?.play() }

    override fun stop() {
        stopping = true
        thread?.let { LockSupport.unpark(it); it.join(500) }
        thread = null
        sink?.release(); sink = null; ring = null
        if (state != AudioState.UNAVAILABLE) state = AudioState.NONE
    }

    override fun setVolume(percent: Int) { volumePercent = percent }

    override fun flush() { resetPitch = true; flushWanted = true; thread?.let { LockSupport.unpark(it) } }

    /** Core thread, after each run of [speed] core frames: never waits. */
    override fun feed(pcm: ShortArray, samples: Int, speed: Int) {
        val r = ring ?: return
        val f = FastAudio.of(speed, normalAudio, quietAt)
        if (resetPitch || lastSpeed != speed || fast != f) {
            resetPitch = false
            originalPitch.reset()
            decimator.reset()
        }
        fast = f
        if (lastSpeed > 1 && speed <= 1) flushWanted = true // back to 1×: no backlog of fast-forward sound
        lastSpeed = speed
        fastLen = -1
        if (f == FastAudio.ORIGINAL) {
            val (b, n) = originalPitch.process(pcm, samples, speed, fastBuf); fastBuf = b; fastLen = n
        } else if (f == FastAudio.PITCHED) {
            val (b, n) = decimator.process(pcm, samples, speed, fastBuf); fastBuf = b; fastLen = n
        }
        tap?.let { t -> runCatching { recordTap(t, pcm, samples, speed, f) } }
        when (f) {
            FastAudio.ALL -> { val n = r.write(pcm, 0, samples); fed += n / 2; if (n < samples) dropped += (samples - n) / 2 }
            FastAudio.QUIET -> {
                val keep = (samples / speed) and 1.inv()
                if (scratch.size < keep) scratch = ShortArray(keep)
                java.util.Arrays.fill(scratch, 0, keep, 0)
                fed += r.write(scratch, 0, keep) / 2; skipped += (samples - keep) / 2
            }
            FastAudio.ORIGINAL, FastAudio.PITCHED -> {
                val keep = fastLen.coerceAtLeast(0)
                fed += r.write(fastBuf, 0, keep) / 2; skipped += (samples - keep) / 2
            }
        }
    }

    /**
     * The recording's part of one run (see [tap]); core thread. At n× the run is n core frames and the screen shows the
     * LAST of them, so the recording keeps the last 1/n of the samples (REVIEW-P6-12, run p6av-phase-a12-12102053: taking
     * the first 1/n put the sound one run behind the picture in two of the three batch phases, about 17 ms at 3×).
     * D-133: the piece now holds the whole run decimated (it still ends with the last frame's sound and has the same
     * length), so that rule still holds; the AV-FIX-02 baseline at n× must be measured again.
     */
    private fun recordTap(t: (ShortArray, Int, Long) -> Unit, pcm: ShortArray, samples: Int, speed: Int, f: FastAudio) {
        val now = System.nanoTime()
        if (f == FastAudio.ALL || speed <= 1) { t(pcm, samples, now); return }
        val keep = (samples / speed) and 1.inv()
        if (recScratch.size < keep) recScratch = ShortArray(keep)
        if (f == FastAudio.QUIET) { java.util.Arrays.fill(recScratch, 0, keep, 0); t(recScratch, keep, now); return }
        // The tap gets the same pitch treatment and sample count as playback.
        t(fastBuf, fastLen.coerceAtLeast(0), now)
    }

    override fun stats(): AudioStats {
        val s = sink
        val r = rate
        val queued = (ring?.size ?: 0) / 2
        val sinkFrames = s?.bufferFrames ?: 0
        val played = s?.playedFrames() ?: -1L
        val latency = if (s != null && r > 0 && played >= 0) {
            val inSink = (written - (played - playedBase)).coerceIn(0L, sinkFrames.toLong().coerceAtLeast(0L) * 2)
            ((inSink + queued) * 1000 / r).toInt()
        } else null
        return AudioStats(
            state, r, if (r > 0) (sinkFrames * 1000L / r).toInt() + queueMs else 0, latency,
            s?.underruns()?.takeIf { it >= 0 }, dropped, skipped, flushes, restarts, fast, fed, out, queued, trimmed,
            buffer, if (r > 0) (sinkFrames * 1000L / r).toInt() else 0,
        )
    }

    /**
     * D-129 (NEXT-RD-AV-02, read only, for the A/V drift measurement): [output frame position, its System.nanoTime,
     * frames given to the output since it opened, frames trimmed, frames fed by the core]; null without an output clock.
     */
    fun outputClock(): LongArray? = sink?.timestamp()?.let { longArrayOf(it[0], it[1], out, trimmed, fed) }

    private fun applyVolume() { sink?.setVolume(effectivePercent / 100f) }

    private fun pump() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
        val chunk = ShortArray(512) // 256 stereo frames: a flush is taken within a few ms
        while (!stopping) {
            if (bufferWanted) { bufferWanted = false; if (!switchBuffer()) return }
            val s = sink ?: break
            val r = ring ?: break
            if (flushWanted) {
                flushWanted = false
                s.pause(); s.flush(); r.clear()
                playedBase = s.playedFrames().coerceAtLeast(0L); written = 0
                flushes++
                if (!paused) s.play()
            }
            if (paused) { LockSupport.parkNanos(5_000_000); continue }
            val target = rate * queueMs / 1000 * 2
            if (r.size > target) trimmed += r.skip(r.size - target / 2) / 2
            val n = r.read(chunk)
            if (n == 0) { LockSupport.parkNanos(2_000_000); continue }
            var off = 0
            while (off < n && !stopping && !flushWanted && !bufferWanted && !paused) {
                val w = s.write(chunk, off, n - off)
                if (w < 0) {
                    if (w == PcmSink.ERROR_DEAD_OBJECT && reopen()) break
                    state = AudioState.UNAVAILABLE; sink = null; s.release(); return
                }
                if (w == 0) { LockSupport.parkNanos(1_000_000); continue } // the system buffer is full: it plays meanwhile
                off += w; written += w / 2; out += w / 2
            }
        }
    }

    /**
     * P6: a new buffer setting while playing (output thread only): the old output and everything queued are dropped
     * (no old sound after the change), a new output and queue are opened with the new sizes. False: no output could be
     * opened (the game goes on silent, state UNAVAILABLE).
     */
    private fun switchBuffer(): Boolean {
        val b = buffer
        sink?.let { it.pause(); it.flush(); it.release() }
        queueMs = b.queueMs; capacityMs = b.capacityMs
        ring = PcmRing(maxOf(1024, rate * maxOf(capacityMs, queueMs) / 1000 * 2))
        val s = runCatching { factory.open(rate, b) }.getOrNull()
        if (s == null) { sink = null; state = AudioState.UNAVAILABLE; return false }
        sink = s; restarts++
        state = if (s.lowLatency) AudioState.LOW_LATENCY else AudioState.NORMAL
        playedBase = 0L; written = 0
        applyVolume()
        if (!paused) s.play()
        return true
    }

    /** The output died (device change, audio server restart): open a new one once per failure. */
    private fun reopen(): Boolean {
        val old = sink ?: return false
        old.release()
        val s = runCatching { factory.open(rate, buffer) }.getOrNull() ?: return false
        sink = s; restarts++
        state = if (s.lowLatency) AudioState.LOW_LATENCY else AudioState.NORMAL
        playedBase = 0L; written = 0
        applyVolume()
        if (!paused) s.play()
        return true
    }

    companion object {
        const val FADE = 64

        /** Linear fade in over the first [FADE] frames and out over the last ones (in place). */
        fun fade(pcm: ShortArray, samples: Int) {
            val frames = samples / 2
            val f = minOf(FADE, frames / 2)
            for (i in 0 until f) {
                val k = i.toFloat() / f
                pcm[2 * i] = (pcm[2 * i] * k).toInt().toShort(); pcm[2 * i + 1] = (pcm[2 * i + 1] * k).toInt().toShort()
                val j = frames - 1 - i
                pcm[2 * j] = (pcm[2 * j] * k).toInt().toShort(); pcm[2 * j + 1] = (pcm[2 * j + 1] * k).toInt().toShort()
            }
        }

        /** Whether this device's system can tell underruns (Android 7+; always true with minSdk 26). */
        val underrunsKnown: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
    }
}
