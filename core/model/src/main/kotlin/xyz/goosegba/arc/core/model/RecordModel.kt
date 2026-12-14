// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

/**
 * E5-E game recording (X-PLAY-09 / F-RUN-08): the plain rules, kept free of Android so the JVM tests cover them —
 * what is offered (only what the device's encoder accepts), picture layout (NDS stacked / side by side / inset),
 * colour conversion, bitrate, the recording clock (pauses are cut out) and the audio rate change.
 *
 * Only GooseyArc's own picture and game sound are recorded (never the screen of other apps, never the microphone), so
 * no permission is needed (E5_PLAN §4.4).
 */
enum class RecSource(val id: String) {
    /** The core picture, every native pixel scale × scale, no overlays. */
    RAW("raw"),
    /** The same picture through the current filter and colour adjustment (as the "应用当前滤镜" screenshot). */
    FILTERED("filtered"),
    /** Prototype only (REVIEW-E5E-01): GooseyArc's own window, keys and menus included. Not offered to players. */
    FULL_UI("full_ui");

    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: RAW }
}

enum class RecQuality(val id: String, val bitsPerPixel: Double) {
    LOW("low", 0.08), STANDARD("standard", 0.15), HIGH("high", 0.3);

    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: STANDARD }
}

/** How two NDS screens are put in one video. A one-screen game ignores it. */
enum class NdsRecLayout(val id: String) {
    /** Top over bottom (as the screenshot). */
    STACKED("stacked"),
    /** Top left of bottom. */
    SIDE("side"),
    /** Top screen full size, bottom screen as an inset (one third) in the lower right corner. */
    PIP("pip");

    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: STACKED }
}

data class RecSettings(
    val source: RecSource = RecSource.RAW,
    val scale: Int = 2,
    val fps: Int = 30,
    val quality: RecQuality = RecQuality.STANDARD,
    val audio: Boolean = true,
    val ndsLayout: NdsRecLayout = NdsRecLayout.STACKED,
)

/** What the device's H.264 / AAC encoders accept (MediaCodecList on a device, a fake in tests). */
interface EncoderCaps {
    fun supports(width: Int, height: Int, fps: Int): Boolean
    val bitrate: IntRange
    /** Sample rates the AAC encoder takes; empty: no AAC encoder (video without sound only). */
    val audioRates: Set<Int>
}

/** One rectangle of the output taken from one rectangle of the source, nearest pixel. */
data class RecRegion(val dx: Int, val dy: Int, val dw: Int, val dh: Int, val sx: Int, val sy: Int, val sw: Int, val sh: Int)

/** Output size ([width] × [height], both multiples of 16; the picture is centred, the rest black) and its regions. */
data class RecPlan(val width: Int, val height: Int, val contentW: Int, val contentH: Int, val regions: List<RecRegion>)

object RecLayout {
    const val ALIGN = 16
    val SCALES = listOf(1, 2, 3, 4)
    val FPS = listOf(30, 60)

    fun align(v: Int) = (v + ALIGN - 1) / ALIGN * ALIGN

    /**
     * Plan for a source picture [sw] × [sh] holding [screens] screens one above the other (the runtime's frame, or the
     * filtered still of it), enlarged [scale] times.
     */
    fun plan(sw: Int, sh: Int, screens: Int, layout: NdsRecLayout, scale: Int): RecPlan {
        val k = scale.coerceAtLeast(1)
        val n = screens.coerceAtLeast(1)
        val regions = ArrayList<RecRegion>()
        val cw: Int
        val ch: Int
        if (n < 2) {
            cw = sw * k; ch = sh * k
            regions += RecRegion(0, 0, cw, ch, 0, 0, sw, sh)
        } else {
            val one = sh / n // one screen's height in the source
            when (layout) {
                NdsRecLayout.STACKED -> {
                    cw = sw * k; ch = one * n * k
                    for (i in 0 until n) regions += RecRegion(0, i * one * k, cw, one * k, 0, i * one, sw, one)
                }
                NdsRecLayout.SIDE -> {
                    cw = sw * n * k; ch = one * k
                    for (i in 0 until n) regions += RecRegion(i * sw * k, 0, sw * k, ch, 0, i * one, sw, one)
                }
                NdsRecLayout.PIP -> {
                    cw = sw * k; ch = one * k
                    regions += RecRegion(0, 0, cw, ch, 0, 0, sw, one)
                    val iw = cw / 3
                    val ih = ch / 3
                    val m = maxOf(2, cw / 64) // margin
                    regions += RecRegion(cw - iw - m, ch - ih - m, iw, ih, 0, one, sw, one)
                }
            }
        }
        val w = align(cw)
        val h = align(ch)
        val ox = (w - cw) / 2
        val oy = (h - ch) / 2
        return RecPlan(w, h, cw, ch, regions.map { it.copy(dx = it.dx + ox, dy = it.dy + oy) })
    }

    /** Draws [src] ([sw] wide, ARGB) into [out] ([plan] size) following the plan. Black outside the regions. */
    fun compose(src: IntArray, sw: Int, plan: RecPlan, out: IntArray) {
        java.util.Arrays.fill(out, 0, plan.width * plan.height, 0xFF000000.toInt())
        for (r in plan.regions) {
            if (r.dw <= 0 || r.dh <= 0) continue
            val cols = IntArray(r.dw) { r.sx + it * r.sw / r.dw }
            for (y in 0 until r.dh) {
                val sRow = (r.sy + y * r.sh / r.dh) * sw
                val dRow = (r.dy + y) * plan.width + r.dx
                for (x in 0 until r.dw) out[dRow + x] = src[sRow + cols[x]]
            }
        }
    }

    /** Scales the encoder accepts at [fps] for this source (only these are offered: no option that cannot work). */
    fun scales(sw: Int, sh: Int, screens: Int, layout: NdsRecLayout, fps: Int, caps: EncoderCaps): List<Int> =
        SCALES.filter { val p = plan(sw, sh, screens, layout, it); caps.supports(p.width, p.height, fps) }

    /** Frame rates the encoder accepts at the smallest size. */
    fun rates(sw: Int, sh: Int, screens: Int, layout: NdsRecLayout, caps: EncoderCaps): List<Int> =
        FPS.filter { f -> scales(sw, sh, screens, layout, f, caps).isNotEmpty() }

    /**
     * The settings that will actually be used: the wanted frame rate and scale, or the nearest the encoder accepts
     * (lower first). Null when the encoder takes no size at all (recording is then not offered).
     */
    fun resolve(wanted: RecSettings, sw: Int, sh: Int, screens: Int, caps: EncoderCaps): RecSettings? {
        val fpsList = rates(sw, sh, screens, wanted.ndsLayout, caps)
        if (fpsList.isEmpty()) return null
        val fps = fpsList.filter { it <= wanted.fps }.maxOrNull() ?: fpsList.min()
        val sc = scales(sw, sh, screens, wanted.ndsLayout, fps, caps)
        val scale = sc.filter { it <= wanted.scale }.maxOrNull() ?: sc.min()
        return wanted.copy(fps = fps, scale = scale, audio = wanted.audio && caps.audioRates.isNotEmpty())
    }

    /** Video bitrate: quality × pixels × frame rate, inside what the encoder takes (never below 300 kbit/s). */
    fun bitrate(width: Int, height: Int, fps: Int, q: RecQuality, range: IntRange): Int {
        val want = (width.toLong() * height * fps * q.bitsPerPixel).toLong().coerceAtLeast(300_000L)
        return want.coerceIn(range.first.toLong(), range.last.toLong()).toInt()
    }

    /** Audio rate for the AAC encoder: the game's own when accepted, else 48000, 44100, else the highest offered. */
    fun audioRate(gameRate: Int, accepted: Set<Int>): Int? = when {
        accepted.isEmpty() -> null
        gameRate in accepted -> gameRate
        48_000 in accepted -> 48_000
        44_100 in accepted -> 44_100
        else -> accepted.max()
    }
}

/** ARGB → I420 (BT.601, limited range), the format every H.264 encoder takes through a flexible YUV image. */
object Yuv {
    /** [y] w×h, [u] and [v] (w/2)×(h/2); [w] and [h] even. */
    fun i420(argb: IntArray, w: Int, h: Int, y: ByteArray, u: ByteArray, v: ByteArray) {
        val cw = w / 2
        for (j in 0 until h) {
            val row = j * w
            for (i in 0 until w) {
                val c = argb[row + i]
                val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
                y[row + i] = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte()
            }
        }
        for (j in 0 until h / 2) {
            for (i in 0 until cw) {
                var r = 0; var g = 0; var b = 0
                for (dy in 0..1) for (dx in 0..1) {
                    val c = argb[(2 * j + dy) * w + 2 * i + dx]
                    r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF
                }
                r /= 4; g /= 4; b /= 4
                u[j * cw + i] = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).toByte()
                v[j * cw + i] = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).toByte()
            }
        }
    }
}

/**
 * Presentation time of the recording: real (monotonic) time since start, with paused stretches cut out. Real time,
 * not emulated time: at 8× the video shows the game eight times as fast, as the player saw it.
 */
class RecClock(private val nowNs: () -> Long) {
    private var startNs = -1L
    private var pausedAt = -1L
    private var pausedTotal = 0L

    val started get() = startNs >= 0
    val paused get() = pausedAt >= 0

    fun start() { startNs = nowNs(); pausedAt = -1; pausedTotal = 0 }
    fun pause() { if (started && !paused) pausedAt = nowNs() }
    fun resume() { if (paused) { pausedTotal += nowNs() - pausedAt; pausedAt = -1 } }

    /** Microseconds of recorded time (frozen while paused). */
    fun us(): Long {
        if (!started) return 0
        val end = if (paused) pausedAt else nowNs()
        return ((end - startNs - pausedTotal) / 1000).coerceAtLeast(0)
    }

    /**
     * P6 (REVIEW-P6-12): the recorded time of an earlier moment [ns] (same time base as [nowNs]), with the pauses so far
     * cut out; may be negative (before the start). Meant for moments since the last resume.
     */
    fun usAt(ns: Long): Long = if (!started) 0 else (ns - startNs - pausedTotal) / 1000
}

/**
 * P6 (REVIEW-P6-12): keeps a recording's sound on the recording clock ([RecClock]), the same clock the pictures use.
 * The sound is taken at the core, each piece with the moment it was made; [plan] is given where the next piece would
 * land in the encoder ([encoderFrames]) and where it belongs ([dueUs], recorded time of its first frame).
 * - Small differences (clocks of the core and the device differ slightly) are evened out by a slight change of the
 *   resampling rate ([Plan.trim], at most [maxTrim], 0.3 % = about 5 cents of pitch), never by cutting or adding sound.
 * - Only a real gap or excess beyond [hardUs] (the core stood still, a pause began or ended between two pieces) is
 *   filled with silence ([Plan.pad]) or dropped ([Plan.drop]), and counted.
 * - The first piece after the start and after each [resync] (the recording was paused) is placed exactly where it
 *   belongs: up to a frame or two of silence before it, or as much of it dropped ([snaps], [snapUs]).
 */
class RecAudioAligner(private val outRate: Int, private val hardUs: Long = 60_000, private val gainPerSec: Double = 0.2, private val maxTrim: Double = 0.003) {
    data class Plan(val pad: Long, val drop: Long, val trim: Double, val errUs: Long)

    var pads = 0; private set
    var snaps = 0; private set
    /** Total of the first-piece placements (µs, silence + / dropped −). */
    var snapUs = 0L; private set
    private var placed = false

    /** After a pause: the next piece is placed exactly again. */
    fun resync() { placed = false }
    var drops = 0; private set
    /** Largest difference seen while it was evened out by the rate alone (µs; the accuracy of the sound placement). */
    var maxSoftErrUs = 0L; private set

    fun plan(encoderFrames: Long, dueUs: Long): Plan {
        val dueFrames = Math.floorDiv(dueUs * outRate, 1_000_000L).coerceAtLeast(0)
        val err = encoderFrames - dueFrames // > 0: the sound would land late
        val errUs = err * 1_000_000L / outRate
        if (!placed) {
            placed = true; snaps++; snapUs -= errUs
            return if (err > 0) Plan(0, err, 1.0, errUs) else Plan(-err, 0, 1.0, errUs)
        }
        if (errUs > hardUs) { drops++; return Plan(0, err, 1.0, errUs) }
        if (errUs < -hardUs) { pads++; return Plan(-err, 0, 1.0, errUs) }
        if (kotlin.math.abs(errUs) > maxSoftErrUs) maxSoftErrUs = kotlin.math.abs(errUs)
        // late sound: a larger step makes fewer output frames; the correction fades out as the difference closes
        val trim = 1.0 + (errUs / 1e6 * gainPerSec).coerceIn(-maxTrim, maxTrim)
        return Plan(0, 0, trim, errUs)
    }
}

/** Linear rate change for interleaved stereo 16-bit sound (game rate → encoder rate). Keeps its position between calls. */
class StereoResampler(val inRate: Int, val outRate: Int) {
    private var pos = 0.0 // in input frames, relative to the first frame of the next call (may be negative: last frame)
    private var lastL = 0
    private var lastR = 0
    private val step = inRate.toDouble() / outRate
    /** P6 (REVIEW-P6-12): a slight change of the rate, 1.0 = none (see [RecAudioAligner]). */
    var trim = 1.0

    /** Converts [frames] stereo frames of [src]; returns the number of stereo frames written to [dst] (grown if needed). */
    fun process(src: ShortArray, frames: Int, dst: ShortArray): Int {
        if (inRate == outRate && trim == 1.0) { System.arraycopy(src, 0, dst, 0, frames * 2); return frames }
        val step = this.step * trim
        var n = 0
        while (pos < frames - 1 || (frames == 1 && pos < 0)) {
            val i = kotlin.math.floor(pos).toInt()
            val f = pos - i
            val l0 = if (i < 0) lastL else src[2 * i].toInt()
            val r0 = if (i < 0) lastR else src[2 * i + 1].toInt()
            val l1 = src[2 * (i + 1)].toInt()
            val r1 = src[2 * (i + 1) + 1].toInt()
            if (2 * n + 1 >= dst.size) break
            dst[2 * n] = (l0 + (l1 - l0) * f).toInt().toShort()
            dst[2 * n + 1] = (r0 + (r1 - r0) * f).toInt().toShort()
            n++
            pos += step
        }
        if (frames > 0) { lastL = src[2 * (frames - 1)].toInt(); lastR = src[2 * (frames - 1) + 1].toInt() }
        pos -= frames
        return n
    }

    /** Output frames needed at most for [frames] input frames. */
    fun maxOut(frames: Int) = (frames.toLong() * outRate / inRate * 101 / 100 + 2).toInt()
}

/** Recording state the game screen shows. */
sealed interface RecState {
    data object Idle : RecState
    data class Recording(val startedAtMs: Long, val paused: Boolean, val settings: RecSettings, val width: Int, val height: Int, val withAudio: Boolean) : RecState
    /** Encoding stopped, the file is being checked and copied into Recordings/. */
    data object Finishing : RecState
    data class Done(val result: RecResult) : RecState
}

sealed interface RecResult {
    /** [shown]: where the player finds it; [pendingPublic]: kept inside the app because the public folder was not writable. */
    data class Saved(val shown: String, val durationMs: Long, val sizeBytes: Long, val pendingPublic: Boolean) : RecResult
    data class Failed(val reason: RecFailure) : RecResult
}

enum class RecFailure { NO_ENCODER, NO_SPACE, ENCODER_ERROR, TOO_SHORT, CHECK_FAILED, NOT_READY }

/** Free space needed to start, and the floor at which a running recording is ended (and kept). */
object RecSpace {
    const val START_BYTES = 200L * 1024 * 1024
    const val STOP_BYTES = 64L * 1024 * 1024
    fun canStart(free: Long?) = free == null || free >= START_BYTES
    fun mustStop(free: Long?) = free != null && free < STOP_BYTES
}
