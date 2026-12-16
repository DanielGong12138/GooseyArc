// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.view.PixelCopy
import android.view.Window
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import xyz.goosegba.arc.core.data.RecIdentity
import xyz.goosegba.arc.core.data.RecordingsHub
import xyz.goosegba.arc.core.model.EncoderCaps
import xyz.goosegba.arc.core.model.NdsRecLayout
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.RecAudioAligner
import xyz.goosegba.arc.core.model.RecClock
import xyz.goosegba.arc.core.model.RecFailure
import xyz.goosegba.arc.core.model.RecLayout
import xyz.goosegba.arc.core.model.RecResult
import xyz.goosegba.arc.core.model.RecSettings
import xyz.goosegba.arc.core.model.RecSpace
import xyz.goosegba.arc.core.model.RecState
import xyz.goosegba.arc.core.model.StereoResampler
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport

/** Where the pictures of a recording come from. [grab] fills [width] × [height] ARGB holding [screens] screens stacked. */
interface RecFrameSource {
    val width: Int
    val height: Int
    val screens: Int
    /** Extra enlargement the layout applies (raw: the chosen scale; filtered / full window: already at size, 1). */
    val planScale: Int
    fun grab(dst: IntArray): Boolean
}

/** The core picture, as the screenshot's raw choice. */
class RawFrameSource(private val rt: GameRuntime, override val width: Int, override val height: Int, override val screens: Int, override val planScale: Int) : RecFrameSource {
    override fun grab(dst: IntArray) = rt.copyFrame(dst) != null
}

internal fun lowerRecordingFactor(w: Int, h: Int, screens: Int, scale: Int, layout: NdsRecLayout): Float {
    if (screens != 2 || layout != NdsRecLayout.PIP) return scale.toFloat()
    val inset = RecLayout.plan(w, h, screens, layout, scale).regions[1]
    // The inset's width is truncated independently of its height. Use the
    // larger ratio so ScreenPipe's conversion to whole pixels keeps both.
    return maxOf(inset.dw.toFloat() / inset.sw, inset.dh.toFloat() / inset.sh)
}

/** The core picture through the current filter and colour adjustment (as the "应用当前滤镜" screenshot). */
class FilteredFrameSource(
    private val rt: GameRuntime, private val w: Int, private val h: Int, override val screens: Int, private val scale: Int,
    private val filter: DisplayFilter, private val strength: Float, private val adjust: ColorAdjust,
    private var effect: ImportedEffect? = null,
    layout: NdsRecLayout = NdsRecLayout.STACKED,
) : RecFrameSource {
    override val width = w * scale
    override val height = h * scale
    override val planScale = 1
    private val lowerFactor = if (effect?.shader != null) lowerRecordingFactor(w, h, screens, scale, layout) else scale.toFloat()
    private val raw = IntArray(w * h)
    private val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    // A history pass needs isolated previous pictures per NDS screen. Other passes
    // continue to share a single EGL context on the dedicated recorder thread.
    private val pipes = Array(if ((effect?.shader?.history ?: 0) > 0) screens.coerceIn(1, 2) else 1) { ScreenPipe() }
    private val table = FilterMath.colorTable(filter, strength, adjust)
    private val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    private val target = android.graphics.Canvas(out)
    fun close() {
        pipes.forEach { it.release() }
        out.recycle()
        bmp.recycle()
    }
    override fun grab(dst: IntArray): Boolean {
        val timeline = rt.filterTimeline
        if (rt.copyFrame(raw) == null) return false
        val frameNo = rt.frameNo.value
        if (timeline != rt.filterTimeline) return false
        bmp.setPixels(raw, 0, w, 0, 0, w, h)
        // Check once for both screens. Passing null closes the EGL context
        // on this recorder thread and keeps the original colour adjustment.
        effect = effect?.forFrame()
        for (i in 0 until screens.coerceAtLeast(1)) {
            val rect = FilterStage.regionOf(bmp, i, screens.coerceAtLeast(1))
            val area = android.graphics.RectF(rect).apply {
                set(left * scale, top * scale, right * scale, bottom * scale)
            }
            val pipe = pipes.getOrElse(i) { pipes[0] }
            val factor = if (i == 1) lowerFactor else scale.toFloat()
            pipe.process(bmp, rect, frameNo, filter, table, strength, factor, effect = effect, timeline = timeline)
            pipe.draw(target, bmp, rect, area, filter, strength)
        }
        out.getPixels(dst, 0, width, 0, 0, width, height)
        return true
    }
}

/**
 * Prototype (REVIEW-E5E-01, not offered to players): GooseyArc's own window — keys, menus and overlays included —
 * through PixelCopy. Only this app's window; never other apps, no screen-capture permission.
 */
class WindowFrameSource(private val window: Window, override val width: Int, override val height: Int) : RecFrameSource {
    override val screens = 1
    override val planScale = 1
    private val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    private val thread = HandlerThread("ga-rec-copy").apply { start() }
    private val handler = Handler(thread.looper)
    override fun grab(dst: IntArray): Boolean {
        val done = CountDownLatch(1)
        var ok = false
        runCatching { PixelCopy.request(window, bmp, { r -> ok = r == PixelCopy.SUCCESS; done.countDown() }, handler) }.onFailure { return false }
        if (!done.await(200, TimeUnit.MILLISECONDS) || !ok) return false
        bmp.getPixels(dst, 0, width, 0, 0, width, height)
        return true
    }
    fun close() { thread.quitSafely() }
}

/** Numbers of one recording (log, tests, E5-F). */
data class RecStats(
    val encoded: Int, val dropped: Int, val avgEncodeMs: Double, val maxEncodeMs: Double, val audioFrames: Long, val bytes: Long,
    val width: Int, val height: Int, val fps: Int, val bitrate: Int, val audioRate: Int?,
)

/**
 * E5-E: one recording at a time for one game screen. Pictures are taken on the recorder's own thread at the chosen
 * frame rate from the latest complete frame — the core and input threads never wait for it; when encoding cannot keep
 * up, pictures are skipped (counted) and the game is unaffected. Sound comes from the core, time-stamped ([GameAudio.tap]).
 * The file is encoded privately, checked, then copied to `Recordings/` ([RecordingsHub.publish]); a recording that
 * failed or did not pass the check is deleted and never reported as saved.
 */
class GameRecorder(private val caps: EncoderCaps) {
    private val _state = MutableStateFlow<RecState>(RecState.Idle)
    val state: StateFlow<RecState> = _state

    @Volatile var userPaused = false
    /**
     * The game is paused (menu, background, automatic pause): the recording pauses with it. Read on the recorder's own
     * thread from [start]'s `gamePaused` — P6 (found by P6AvSyncEventsTest, p6av-ev12b): it used to be copied from the
     * game screen every 100 ms by a UI loop; after the quick save from the menu that copy stayed "paused" while the game
     * ran on (p6av-ev12a: to the end of the recording, 46 s; p6av-ev12b: 15 s), so footage was lost. Why the loop stopped
     * updating was not pinned down; the copy is gone.
     */
    val autoPaused: Boolean get() = gamePausedNow?.invoke() ?: false
    @Volatile private var gamePausedNow: (() -> Boolean)? = null
    @Volatile private var stopWanted = false
    @Volatile private var thread: Thread? = null
    @Volatile var lastStats: RecStats? = null; private set
    @Volatile var lowSpaceStop = false; private set
    /** Recorded time so far (ms), for the badge. */
    @Volatile var recordedMs = 0L; private set
    /** Pictures encoded and sound frames written so far in this recording (P6 §6 tests: does it keep going). */
    @Volatile var encodedSoFar = 0; private set
    @Volatile var audioFramesSoFar = 0L; private set

    data class Meta(val contentId: String, val title: String, val platform: Platform)

    val busy: Boolean get() = _state.value is RecState.Recording || _state.value is RecState.Finishing

    /**
     * Starts recording; checks first (encoder, size, free space) and returns the reason when it cannot start.
     * [gameRate] 0 or [audio] null: a video without sound.
     */
    fun start(settings: RecSettings, src: RecFrameSource, audio: GameAudio?, gameRate: Int, meta: Meta, gamePaused: () -> Boolean = { false }): RecFailure? {
        if (busy) return null
        gamePausedNow = gamePaused
        val plan = RecLayout.plan(src.width, src.height, src.screens, settings.ndsLayout, src.planScale)
        if (!caps.supports(plan.width, plan.height, settings.fps)) return RecFailure.NO_ENCODER
        if (!RecSpace.canStart(RecordingsHub.privateFree())) return RecFailure.NO_SPACE
        val aRate = if (settings.audio && audio != null && audio.wanted && gameRate > 0) RecLayout.audioRate(gameRate, caps.audioRates) else null
        val bitrate = RecLayout.bitrate(plan.width, plan.height, settings.fps, settings.quality, caps.bitrate)
        val file = RecordingsHub.newTemp()
        stopWanted = false; userPaused = false; lowSpaceStop = false; recordedMs = 0; encodedSoFar = 0; audioFramesSoFar = 0
        val clock = RecClock(System::nanoTime)
        val queue = TimedPcm(maxOf(8192, gameRate * 2)) // 1 s of stereo sound
        val capturing = java.util.concurrent.atomic.AtomicBoolean(true)
        val tap: (ShortArray, Int, Long) -> Unit = { pcm, n, ns -> if (capturing.get() && !(userPaused || autoPaused)) queue.write(pcm, n, ns) }
        val started = System.currentTimeMillis()
        _state.value = RecState.Recording(started, false, settings, plan.width, plan.height, aRate != null)
        thread = Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT) }
            val recId = java.util.UUID.randomUUID().toString()
            val ident = if (xyz.goosegba.arc.core.data.RecProbe.noIdentity) null
                else RecIdentity(recId, meta.contentId, meta.platform.name, started).encode()
            val enc = RecordEncoder(file, plan, settings.fps, bitrate, aRate, ident)
            var encoded = 0; var dropped = 0; var encNs = 0L; var maxNs = 0L
            var audioPadded = 0L; var audioDropped = 0L
            val aligner = aRate?.let { RecAudioAligner(it) }
            val failure: RecFailure? = try {
                enc.start()
                clock.start() // before the tap: every piece of sound is placed on this clock
                if (aRate != null) audio!!.tap = tap
                val resampler = aRate?.let { StereoResampler(gameRate, it) }
                val chunk = ShortArray(4096)
                var resampled = ShortArray(resampler?.maxOut(2048)?.times(2) ?: 2)
                val silence = ShortArray(2048 * 2)
                fun padSilence(frames: Long) {
                    var gap = frames
                    while (gap > 0) { val k = minOf(gap, 2048L).toInt(); enc.feedAudio(silence, k); audioPadded += k; gap -= k }
                }
                /**
                 * P6 (REVIEW-P6-12): every piece of sound carries the moment the core made it; it goes where that moment
                 * is on the recording clock, the clock of the pictures ([RecAudioAligner]). Speed changes, flushes or
                 * buffer changes of the playback do not touch it (the sound no longer comes through the playback queue).
                 * When the core gives no sound for more than 100 ms (it stood still: a turn of the screen, a slow
                 * device), silence keeps the sound track level with the pictures.
                 */
                // D-129 probe state (RecProbe.markers): sound marker detector across chunks
                var sndQuiet = 0; var sndAcc = 0.0; var sndN = 0; var picOn = false
                fun pumpAudio() {
                    val rs = resampler ?: return
                    val al = aligner!!
                    val rate = aRate!!.toLong()
                    while (true) {
                        val mark = queue.mark() ?: break
                        val c0 = queue.consumed
                        val n = queue.read(chunk)
                        if (n <= 0) break
                        val madeNs = mark[1] - (mark[0] - c0) * 1_000_000_000L / gameRate
                        val before = enc.audioFrames
                        val snaps = al.snaps
                        val plan = al.plan(before, clock.usAt(madeNs))
                        if (plan.pad > 0) padSilence(plan.pad)
                        rs.trim = plan.trim
                        val need = rs.maxOut(n / 2) * 2
                        if (resampled.size < need) resampled = ShortArray(need)
                        val m = rs.process(chunk, n / 2, resampled)
                        if (m <= 0) continue
                        xyz.goosegba.arc.core.data.RecProbe.markers?.let { cb ->
                            val base = before + plan.pad - minOf(plan.drop, m.toLong())
                            for (i in 0 until n / 2) {
                                val v = (chunk[2 * i] + chunk[2 * i + 1]) / 2.0
                                sndAcc += v * v; sndN++
                                if (sndN == 48) {
                                    val loud = kotlin.math.sqrt(sndAcc / 48) > 1500
                                    if (loud) {
                                        if (sndQuiet >= 30) {
                                            val at = i - 47
                                            cb("snd", clock.usAt(madeNs + at * 1_000_000_000L / gameRate), (base + at) * 1_000_000L / rate)
                                        }
                                        sndQuiet = 0
                                    } else sndQuiet++
                                    sndAcc = 0.0; sndN = 0
                                }
                            }
                        }
                        val skip = minOf(plan.drop, m.toLong()).toInt()
                        if (skip > 0 && (audioDropped == 0L || al.snaps != snaps || al.drops <= 3)) {
                            val cause = if (al.snaps == snaps) "hard" else if (snaps == 0) "start" else "resume"
                            var peak = 0
                            for (i in 0 until skip * 2) peak = maxOf(peak, kotlin.math.abs(resampled[i].toInt()))
                            Log.i(RecordingsHub.TAG, "audioCut cause=$cause dueUs=${clock.usAt(madeNs)} before=$before rate=$rate requested=${plan.drop} available=$m skipped=$skip peak=$peak")
                        }
                        audioDropped += skip
                        if (skip < m) enc.feedAudio(if (skip == 0) resampled else resampled.copyOfRange(skip * 2, m * 2), m - skip)
                    }
                    if (queue.isEmpty) {
                        val due = clock.us() * rate / 1_000_000L
                        if (due - enc.audioFrames > rate / 10) padSilence(due - enc.audioFrames - rate / 50)
                    }
                    audioFramesSoFar = enc.audioFrames
                }
                val period = 1_000_000_000L / settings.fps
                val buf = IntArray(src.width * src.height)
                val out = IntArray(plan.width * plan.height)
                var next = System.nanoTime()
                var spaceAt = 0L
                var wasPaused = false
                while (!stopWanted) {
                    val p = userPaused || autoPaused
                    if (p != wasPaused) {
                        wasPaused = p
                        if (p) clock.pause() else { clock.resume(); aligner?.resync(); next = System.nanoTime() }
                        _state.value = RecState.Recording(started, p, settings, plan.width, plan.height, aRate != null)
                    }
                    if (p) { queue.clear(); LockSupport.parkNanos(20_000_000); continue }
                    pumpAudio()
                    val now = System.nanoTime()
                    if (now < next) { LockSupport.parkNanos(minOf(next - now, 4_000_000)); continue }
                    val late = ((now - next) / period).toInt()
                    if (late > 0) { dropped += late; next += late * period }
                    next += period
                    val t0 = System.nanoTime()
                    if (src.grab(buf)) {
                        RecLayout.compose(buf, src.width, plan, out)
                        val failAt = xyz.goosegba.arc.core.data.RecProbe.encoderFailAfter
                        if (failAt in 0..encoded) throw IllegalStateException("RecProbe: encoder failure after $encoded pictures")
                        val ptsUs = clock.us()
                        xyz.goosegba.arc.core.data.RecProbe.markers?.let { cb ->
                            var sum = 0L; var k = 0; var j = 0
                            while (j < buf.size) { val c = buf[j]; sum += ((c shr 16 and 0xFF) + (c shr 8 and 0xFF) + (c and 0xFF)) / 3; k++; j += 61 }
                            val bright = k > 0 && sum / k > 128
                            if (bright && !picOn) cb("pic", ptsUs, -1)
                            picOn = bright
                        }
                        if (enc.encodeVideo(out, ptsUs)) encoded++ else dropped++
                        encodedSoFar = encoded
                    } else dropped++
                    val dt = System.nanoTime() - t0
                    encNs += dt; if (dt > maxNs) maxNs = dt
                    recordedMs = clock.us() / 1000
                    if (now - spaceAt > 2_000_000_000L) {
                        spaceAt = now
                        if (RecSpace.mustStop(RecordingsHub.privateFree())) { lowSpaceStop = true; break }
                    }
                }
                capturing.set(false)
                pumpAudio()
                null
            } catch (e: Exception) {
                Log.w(RecordingsHub.TAG, "encoder failed", e)
                RecFailure.ENCODER_ERROR
            } finally {
                capturing.set(false)
                if (audio != null && audio.tap === tap) audio.tap = null
                (src as? WindowFrameSource)?.close()
                (src as? FilteredFrameSource)?.close()
            }
            _state.value = RecState.Finishing
            val stats = RecStats(encoded, dropped, if (encoded > 0) encNs / 1e6 / encoded else 0.0, maxNs / 1e6, enc.audioFrames, enc.bytesWritten,
                plan.width, plan.height, settings.fps, bitrate, aRate)
            lastStats = stats
            val result: RecResult = if (failure != null) {
                enc.abort(); file.delete(); RecordingsHub.release(file); RecResult.Failed(failure)
            } else {
                xyz.goosegba.arc.core.data.RecProbe.finishDelayMs.takeIf { it > 0 }?.let { Thread.sleep(it) }
                val closed = enc.finish()
                if (closed && xyz.goosegba.arc.core.data.RecProbe.corruptBeforeCheck) java.io.RandomAccessFile(file, "rw").use { it.setLength(it.length() / 2) }
                val dur = if (closed && encoded > 0) RecordEncoder.check(file, aRate != null, enc.bytesWritten, enc.videoSamples, if (aRate != null) enc.audioSamples else -1) else null
                when {
                    encoded == 0 -> { file.delete(); RecordingsHub.release(file); RecResult.Failed(RecFailure.TOO_SHORT) }
                    !closed || dur == null -> { file.delete(); RecordingsHub.release(file); RecResult.Failed(RecFailure.CHECK_FAILED) }
                    else -> {
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(started))
                        val (entry, shown) = runBlocking { RecordingsHub.publish(file, meta.contentId, meta.title, meta.platform, stamp, dur, plan.width, plan.height, aRate != null, if (ident != null) recId else "", started) }
                        RecResult.Saved(shown, dur, entry.sizeBytes, entry.source == "private")
                    }
                }
            }
            Log.i(RecordingsHub.TAG, "done result=$result stats=$stats lowSpace=$lowSpaceStop audioPadded=$audioPadded audioDropped=$audioDropped" +
                (aligner?.let { " align: snaps=${it.snaps} snapMs=${it.snapUs / 1000.0} pads=${it.pads} drops=${it.drops} maxSoftErrMs=${it.maxSoftErrUs / 1000.0} lost=${queue.lost}" } ?: ""))
            _state.value = RecState.Done(result)
            thread = null
        }, "ga-rec").apply { start() }
        return null
    }

    /** Ends the recording; the file is finished, checked and saved on the recorder's thread (also after the screen left). */
    fun stop() { stopWanted = true; thread?.let { LockSupport.unpark(it) } }

    /** Tests: waits until the recording has ended (saved or failed). */
    fun join(ms: Long) { thread?.join(ms) }
}
