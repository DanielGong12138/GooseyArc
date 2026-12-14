// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * X-PERF-01 live performance display (E5-A, D-113). Pure Kotlin: the configuration (per layout family and orientation,
 * stored in the portable settings like the E3-H input display; size and place per mode), the counters the runtime and
 * the picture views feed, the arithmetic of the sliding window and the automatic placement. Every figure has one fixed
 * definition (E5_REPORT §2):
 *
 *  - core frame rate: frames the core really ran per second of real time (`GameRuntime.framesRun`);
 *  - picture submission rate: pictures the runtime handed over for display per second (`GameRuntime.frameNo`; at 2×…8×
 *    several core frames make one picture);
 *  - picture draw rate: new pictures the game views drew per second (`FrameView` / `DualScreenView.onDraw`, the app's
 *    own drawing on the UI thread — not the system composition, not the physical screen), from the draw time stamps;
 *  - speed: core frame rate / the core's own frame rate (100 % = real speed; 8× aims at 800 %);
 *  - core loop time: time of one runtime loop (run the frames + copy the picture + rewind), average and maximum;
 *  - draw interval: time between two drawn new pictures, P50 / P90 / P99; a stutter interval is a draw interval longer
 *    than 1.5 expected picture periods (period of min(core frame rate, display refresh rate)) — a count of long
 *    intervals, not of frames the system dropped;
 *  - CPU: CPU time of the whole app process / real time, one core = 100 % (so it can exceed 100 % on several cores);
 *  - memory: Java heap in use / the heap limit of the app (not the device memory) and the process PSS (every 5 s,
 *    detailed mode only).
 *
 * Rates, speed, intervals and CPU are taken over the last second (sliding window); the simple panel refreshes every
 * 1 s, the detailed one every 0.5 s. GPU figures and audio under-runs are not available (no public API / no audio
 * output yet) and are shown as such.
 */
enum class PerfMode { SIMPLE, DETAIL }

/**
 * Size and place of one mode. [auto] = the display finds a free spot by itself (default); else at [x] / [y].
 * [sized] = the player chose [scale] (size slider); otherwise the size is the default of the platform, orientation and
 * mode ([PerfDisplayConfig.defaultScale], D-114), applied by [PerfDisplayConfig.forScreen].
 */
data class PerfPlace(val auto: Boolean = true, val x: Float = 1f, val y: Float = 0.03f, val scale: Float = 1f, val sized: Boolean = false) {
    internal fun json() = "{\"auto\":$auto,\"x\":$x,\"y\":$y,\"scale\":$scale,\"sized\":$sized}"
}

data class PerfDisplayConfig(
    val enabled: Boolean = false,
    val mode: PerfMode = PerfMode.SIMPLE,
    /** Detailed mode: draw the draw-interval trend. */
    val graph: Boolean = true,
    val alpha: Float = 0.85f,
    val simple: PerfPlace = PerfPlace(scale = 1f),
    val detail: PerfPlace = PerfPlace(scale = 0.85f),
) {
    fun toJson(): String = "{\"v\":3,\"on\":$enabled,\"mode\":\"${mode.name}\",\"graph\":$graph,\"alpha\":$alpha,\"simple\":${simple.json()},\"detail\":${detail.json()}}"

    /** The sizes the player did not choose replaced by the defaults of [family] / [landscape] (D-114). */
    fun forScreen(family: LayoutFamily, landscape: Boolean): PerfDisplayConfig = copy(
        simple = if (simple.sized) simple else simple.copy(scale = defaultScale(PerfMode.SIMPLE, family, landscape)),
        detail = if (detail.sized) detail else detail.copy(scale = defaultScale(PerfMode.DETAIL, family, landscape)),
    )

    /** Size and place of the mode shown now. */
    val place: PerfPlace get() = if (mode == PerfMode.SIMPLE) simple else detail
    val scale: Float get() = place.scale
    fun withPlace(p: PerfPlace) = if (mode == PerfMode.SIMPLE) copy(simple = p) else copy(detail = p)

    /** As the input display's config, for the shared placement and avoidance rules (manual place). */
    fun placement(): InputDisplayConfig = InputDisplayConfig(enabled, place.x, place.y, place.scale, alpha)

    /** Refresh period: simple 1 s, detailed 0.5 s (E5-B may lengthen it, never shorten it below these). */
    val periodMillis: Long get() = if (mode == PerfMode.SIMPLE) 1_000 else 500

    companion object {
        val SCALES = InputDisplayConfig.SCALES
        val ALPHAS = InputDisplayConfig.ALPHAS

        /**
         * Default size (D-114): simple 100 % everywhere; detailed 85 %, but 80 % in NDS portrait, where an 85 % panel is
         * taller than the room above the lower (touch) screen of the default layout (a08).
         */
        fun defaultScale(mode: PerfMode, family: LayoutFamily, landscape: Boolean): Float = when {
            mode == PerfMode.SIMPLE -> 1f
            family == LayoutFamily.NDS && !landscape -> 0.80f
            else -> 0.85f
        }

        /** Portable settings key (Settings/settings.json: sync, full backup and moving devices keep it). */
        fun key(family: LayoutFamily, landscape: Boolean) = "perfDisplay.${family.name}.${if (landscape) "land" else "port"}"

        /** Never fails: anything missing, unknown or out of range falls back to the default. */
        fun fromJson(s: String?): PerfDisplayConfig {
            val d = PerfDisplayConfig()
            if (s.isNullOrBlank()) return d
            fun b(src: String, k: String, def: Boolean) = Regex(""""$k"\s*:\s*(true|false)""").find(src)?.groupValues?.get(1)?.toBoolean() ?: def
            fun f(src: String, k: String, def: Float, r: ClosedFloatingPointRange<Float>) =
                Regex(""""$k"\s*:\s*(-?[0-9.eE+-]+)""").find(src)?.groupValues?.get(1)?.toFloatOrNull()?.takeUnless { it.isNaN() }?.coerceIn(r) ?: def
            fun obj(k: String) = Regex(""""$k"\s*:\s*\{([^}]*)\}""").find(s)?.groupValues?.get(1)
            // v3 says whether the player chose the size; a v2 place (369d775, no flag) counts as chosen only when its
            // size differs from the default of that time (simple 100 %, detailed 85 %), so a chosen size is never changed
            fun place(src: String?, def: PerfPlace) = if (src == null) def else {
                val sc = f(src, "scale", def.scale, SCALES)
                PerfPlace(b(src, "auto", def.auto), f(src, "x", def.x, 0f..1f), f(src, "y", def.y, 0f..1f), sc,
                    b(src, "sized", kotlin.math.abs(sc - def.scale) > 0.001f))
            }
            val mode = Regex(""""mode"\s*:\s*"([A-Z]+)"""").find(s)?.groupValues?.get(1)?.let { m -> PerfMode.entries.firstOrNull { it.name == m } } ?: d.mode
            // the top level only (no "x" of a nested place)
            val top = s.trim().removePrefix("{").removeSuffix("}").replace(Regex("""\{[^{}]*\}"""), "")
            var simple = place(obj("simple"), d.simple)
            var detail = place(obj("detail"), d.detail)
            // v1 (E5-A preview, 7f4a794): one place for both modes, always manual
            if (obj("simple") == null && obj("detail") == null && Regex(""""x"\s*:""").containsMatchIn(top)) {
                val p = PerfPlace(false, f(top, "x", 1f, 0f..1f), f(top, "y", 0.03f, 0f..1f), f(top, "scale", 1f, SCALES), sized = true)
                simple = p; detail = p
            }
            return PerfDisplayConfig(
                enabled = b(top, "on", d.enabled), mode = mode, graph = b(top, "graph", d.graph),
                alpha = f(top, "alpha", d.alpha, ALPHAS), simple = simple, detail = detail,
            )
        }
    }
}

/**
 * Counters fed by the core thread (loop time) and the UI thread (presented pictures). Nothing is recorded unless
 * [active] is on — it is on only while a performance display samples, so the game pays nothing when it is off.
 */
object PerfProbe {
    @Volatile @JvmField var active = false

    private val loops = AtomicLong()
    private val loopNanos = AtomicLong()
    private val loopMax = AtomicLong()

    /** Core thread: one runtime loop took [nanos]. */
    fun onCoreLoop(nanos: Long) {
        if (!active) return
        loops.incrementAndGet(); loopNanos.addAndGet(nanos)
        var m = loopMax.get(); while (nanos > m && !loopMax.compareAndSet(m, nanos)) m = loopMax.get()
    }

    // presentation: UI thread only writes, the sampler reads under the lock
    private val lock = Any()
    private var lastFrame = -1L
    private var lastAt = 0L
    private var presented = 0L
    private val ring = LongArray(RING)
    private var ringN = 0

    /**
     * A view drew picture [frameNo] at [nowNanos]. Several views (NDS screens, picture-in-picture) drawing the same
     * picture count once; a picture drawn again (pause, rotation, a filter change) is not a new presentation.
     */
    fun onDrawn(frameNo: Long, nowNanos: Long) {
        if (!active) return
        synchronized(lock) {
            if (frameNo == lastFrame) return
            if (lastFrame >= 0 && lastAt > 0) { ring[ringN % RING] = nowNanos - lastAt; ringN++ }
            lastFrame = frameNo; lastAt = nowNanos; presented++
        }
    }

    data class Drain(val presented: Long, val intervalsNanos: LongArray, val loops: Long, val loopNanos: Long, val loopMaxNanos: Long)

    /** Takes and resets everything counted since the previous call. */
    fun drain(): Drain {
        val l = loops.getAndSet(0); val ln = loopNanos.getAndSet(0); val lm = loopMax.getAndSet(0)
        synchronized(lock) {
            val n = minOf(ringN, RING)
            val start = if (ringN > RING) ringN % RING else 0
            val iv = LongArray(n) { ring[(start + it) % RING] }
            val p = presented
            presented = 0; ringN = 0
            return Drain(p, iv, l, ln, lm)
        }
    }

    /** Forgets the previous picture (start, resume, game switch) so the pause itself is not counted as one long interval. */
    fun restart() { synchronized(lock) { lastFrame = -1; lastAt = 0; presented = 0; ringN = 0 }; loops.set(0); loopNanos.set(0); loopMax.set(0) }

    const val RING = 1024
}

/** Raw readings of one moment; null = could not be read. */
data class PerfReading(
    val atNanos: Long,
    val coreFrames: Long,
    val pictures: Long,
    val cpuMillis: Long?,
    val heapBytes: Long?,
    val heapMaxBytes: Long?,
)

/** One sampling window, ready to show. null fields are shown as "—" (not measured yet) or "unavailable". */
data class PerfSample(
    val coreFps: Double,
    val updateFps: Double,
    val presentFps: Double,
    val nominalFps: Double,
    /** Speed in percent of real speed; [targetPercent] is what the speed switch asks for (100 × speed). */
    val speedPercent: Int,
    val targetPercent: Int,
    val loopAvgMs: Double?,
    val loopMaxMs: Double?,
    val p50Ms: Double?,
    val p90Ms: Double?,
    val p99Ms: Double?,
    val maxMs: Double?,
    val stutters: Int,
    /** CPU of the app process, one core = 100 %. */
    val cpuPercent: Int?,
    val cores: Int,
    val heapMb: Double?,
    val heapMaxMb: Double?,
    val pssMb: Double? = null,
    val rewindMb: Double? = null,
    val rewindBudgetMb: Double? = null,
    val batteryC: Double? = null,
    val coreName: String = "",
    val testCore: Boolean = false,
    /** Display refresh rate used for the expected picture period (0 = unknown). */
    val refreshHz: Double = 0.0,
    /** Presentation intervals of the window (ms), for the trend. */
    val intervalsMs: List<Float> = emptyList(),
    /** E5-C: audio underruns the system counted since the output opened (null: no output / cannot tell). */
    val audioUnderruns: Int? = null,
    /** E5-C: estimated audio latency, ms (null: not measurable). */
    val audioLatencyMs: Int? = null,
)

object PerfMath {
    /** Nearest-rank percentile ([p] in 0…100) of [sorted]; null when empty. */
    fun percentile(sorted: DoubleArray, p: Double): Double? {
        if (sorted.isEmpty()) return null
        val rank = ceil(p / 100.0 * sorted.size).toInt().coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    /**
     * The picture period the draws should keep: one picture per core frame period, but never faster than the display
     * refreshes ([refreshHz] 0 = unknown). The core frame rate and the display refresh rate are not mixed up.
     */
    fun expectedPeriodMs(nominalFps: Double, refreshHz: Double = 0.0): Double {
        val rate = if (refreshHz > 1) minOf(nominalFps, refreshHz) else nominalFps
        return if (rate > 0) 1000.0 / rate else 0.0
    }

    /** A draw interval counts as a stutter interval when longer than 1.5 expected picture periods (not a dropped-frame count). */
    fun stutters(intervalsMs: DoubleArray, nominalFps: Double, refreshHz: Double = 0.0): Int {
        val period = expectedPeriodMs(nominalFps, refreshHz)
        if (period <= 0) return 0
        return intervalsMs.count { it > 1.5 * period }
    }

    /** Colour class of the speed: measured against the speed asked for now (8× aims at 800 %), not against 100 %. */
    fun speedLevel(speedPercent: Int, targetPercent: Int): Int {
        if (targetPercent <= 0) return 0
        val off = kotlin.math.abs(speedPercent.toDouble() / targetPercent - 1.0)
        return when { off <= 0.05 -> 0; off <= 0.15 -> 1; else -> 2 }
    }

    /**
     * The window between [a] and [b]. [speed] = the speed switch (1…16), [nominalFps] = the core's own frame rate,
     * [cores] = processors (for the note only: CPU stays "one core = 100 %").
     */
    fun window(a: PerfReading, b: PerfReading, d: PerfProbe.Drain, nominalFps: Double, speed: Int, cores: Int, refreshHz: Double = 0.0): PerfSample? {
        val dt = (b.atNanos - a.atNanos) / 1e9
        if (dt <= 0.05) return null
        val core = (b.coreFrames - a.coreFrames).coerceAtLeast(0) / dt
        val upd = (b.pictures - a.pictures).coerceAtLeast(0) / dt
        val iv = DoubleArray(d.intervalsNanos.size) { d.intervalsNanos[it] / 1e6 }
        val sorted = iv.sortedArray()
        val cpu = if (a.cpuMillis != null && b.cpuMillis != null) ((b.cpuMillis - a.cpuMillis) / (dt * 1000.0) * 100.0).roundToInt().coerceAtLeast(0) else null
        return PerfSample(
            coreFps = core, updateFps = upd, presentFps = presentRate(d, dt), nominalFps = nominalFps,
            speedPercent = if (nominalFps > 0) (core / nominalFps * 100.0).roundToInt() else 0,
            targetPercent = 100 * speed.coerceAtLeast(1),
            loopAvgMs = if (d.loops > 0) d.loopNanos / d.loops / 1e6 else null,
            loopMaxMs = if (d.loops > 0) d.loopMaxNanos / 1e6 else null,
            p50Ms = percentile(sorted, 50.0), p90Ms = percentile(sorted, 90.0), p99Ms = percentile(sorted, 99.0), maxMs = sorted.lastOrNull(),
            stutters = stutters(iv, nominalFps, refreshHz),
            cpuPercent = cpu, cores = cores,
            heapMb = b.heapBytes?.let { it / MB }, heapMaxMb = b.heapMaxBytes?.let { it / MB },
            intervalsMs = iv.map { it.toFloat() }, refreshHz = refreshHz,
        )
    }

    /**
     * Presented pictures per second from their own time stamps (intervals ÷ their total time), so a picture drawn just
     * across a window edge does not add or drop one (±2 FPS at 0.5 s). Without two presentations: count ÷ window.
     */
    fun presentRate(d: PerfProbe.Drain, dt: Double): Double {
        val sum = d.intervalsNanos.sum()
        return if (d.intervalsNanos.size >= 2 && sum > 0) d.intervalsNanos.size / (sum / 1e9) else d.presented / dt
    }

    const val MB = 1024.0 * 1024.0
}

/**
 * The sliding window: every refresh (1 s simple, 0.5 s detailed) shows the last second, so the edge of a short window
 * no longer adds or drops one frame (±2 FPS at 0.5 s). Nothing is clamped or rounded to the nominal rate. [start] begins
 * a new window (start, resume, mode change): the pause is never inside it.
 */
class PerfWindow(private val spanNanos: Long = 1_000_000_000L) {
    private class Entry(val reading: PerfReading, val drain: PerfProbe.Drain)
    private val entries = ArrayDeque<Entry>()

    fun start(r: PerfReading) { entries.clear(); entries.addLast(Entry(r, EMPTY)) }

    /** Adds the reading at the end of one refresh period with what was counted in it; the sample of the last second. */
    fun push(r: PerfReading, d: PerfProbe.Drain, nominalFps: Double, speed: Int, cores: Int, refreshHz: Double = 0.0): PerfSample? {
        if (entries.isEmpty()) { start(r); return null }
        entries.addLast(Entry(r, d))
        // the oldest start that still leaves about one second (a few ms of timer jitter allowed)
        while (entries.size > 2 && r.atNanos - entries[1].reading.atNanos >= spanNanos * 95 / 100) entries.removeFirst()
        val a = entries.first().reading
        val parts = entries.drop(1).map { it.drain }
        val iv = parts.flatMap { it.intervalsNanos.asList() }.takeLast(PerfProbe.RING).toLongArray()
        val merged = PerfProbe.Drain(parts.sumOf { it.presented }, iv, parts.sumOf { it.loops }, parts.sumOf { it.loopNanos }, parts.maxOf { it.loopMaxNanos })
        return PerfMath.window(a, r, merged, nominalFps, speed, cores, refreshHz)
    }

    /** Real time the next sample covers (for the tests). */
    val spanCoveredNanos: Long get() = if (entries.size < 2) 0 else entries.last().reading.atNanos - entries.first().reading.atNanos

    private companion object { val EMPTY = PerfProbe.Drain(0, LongArray(0), 0, 0, 0) }
}

/** Text of a figure: one decimal for rates below 100, none above; "—" when not measured. The panel gives each figure a fixed width. */
fun fpsText(v: Double): String = if (v < 99.95) String.format(java.util.Locale.ROOT, "%.1f", v) else v.roundToInt().toString()
fun msText(v: Double?): String = v?.let { if (it < 9.95) String.format(java.util.Locale.ROOT, "%.1f", it) else it.roundToInt().toString() } ?: "—"
fun mbText(v: Double?): String = v?.let { if (it < 99.5) String.format(java.util.Locale.ROOT, "%.1f", it) else it.roundToInt().toString() } ?: "—"

/** A rectangle (px) the automatic place keeps clear of, with what covering one px² of it costs. */
data class PerfObstacle(val area: AvoidArea, val weight: Float)

/**
 * "自动避让": the default place of the panel, found from the layout really shown — never by moving the game picture or a
 * key. Every candidate place is scored by how much it covers (keys, the NDS touch screen and floating screen, the
 * input display, notes: [KEY]; the test-core note: [NOTE]; the game picture: [PICTURE]); the lowest score wins, and
 * among equal scores the one nearest the preferred spot ([anchorX], [anchorY] = where the panel's centre would best
 * be: portrait GBA / GB just under the picture, NDS portrait at the top, landscape at the top centre). With no free
 * spot the panel takes the place that covers least. The result depends on the layout only, so it does not move
 * between samples; the panel's own width is fixed (figures have fixed widths).
 */
object PerfAutoPlace {
    // a key outweighs any amount of picture the panel could cover (e5a6: at 100 a detailed NDS panel took a corner of a
    // pill to cover less of the top screen)
    const val KEY = 10_000f
    const val NOTE = 400f
    const val PICTURE = 2f
    /** Extra weight of the middle of a game picture (half its width and height): an edge of the picture is preferred. */
    const val PICTURE_CENTRE = 6f
    /** Smallest size the automatic fallback may use (the slider's minimum). */
    const val MIN_SCALE = 0.70f

    /** A game picture as obstacles: the whole picture lightly, its middle more (D-114). */
    fun picture(a: AvoidArea): List<PerfObstacle> {
        val dx = (a.r - a.l) / 4f; val dy = (a.b - a.t) / 4f
        return listOf(PerfObstacle(a, PICTURE), PerfObstacle(AvoidArea(a.l + dx, a.t + dy, a.r - dx, a.b - dy), PICTURE_CENTRE))
    }

    /** Area of keys / touch screen / floating screen / input display ([KEY] weight) a panel at [x] / [y] covers. */
    fun keyOverlap(x: Float, y: Float, pw: Float, ph: Float, obstacles: List<PerfObstacle>): Double = obstacles.filter { it.weight >= KEY }.sumOf { o ->
        val ox = minOf(x + pw, o.area.r) - maxOf(x, o.area.l); val oy = minOf(y + ph, o.area.b) - maxOf(y, o.area.t)
        if (ox > 0f && oy > 0f) (ox * oy).toDouble() else 0.0
    }

    data class Placed(val x: Float, val y: Float, val scale: Float, val keyOverlap: Double)

    /**
     * Automatic place with the size fallback (D-114). [uw] / [uh] = the panel at 100 %. At [scale] first; when that
     * covers a key or the touch screen and the size is the default ([mayShrink]), smaller in 5 % steps down to
     * [MIN_SCALE], taking the first size that covers none; when none fits, the size and place covering the least
     * (the larger size on a tie). Deterministic: the same layout gives the same result.
     */
    fun placeScaled(
        w: Float, h: Float, uw: Float, uh: Float, scale: Float, mayShrink: Boolean, obstacles: List<PerfObstacle>,
        anchor: (pw: Float, ph: Float) -> Pair<Float, Float>, step: Float, gap: Float,
    ): Placed {
        val sizes = if (!mayShrink) listOf(scale) else buildList {
            add(scale); var s = scale - 0.05f
            while (s >= MIN_SCALE - 0.001f) { add(kotlin.math.round(s * 100f) / 100f); s -= 0.05f }
        }
        var best: Placed? = null
        for (s in sizes) {
            val pw = uw * s; val ph = uh * s
            val (ax, ay) = anchor(pw, ph)
            val (x, y) = place(w, h, pw, ph, obstacles, ax, ay, step, gap)
            val p = Placed(x, y, s, keyOverlap(x, y, pw, ph, obstacles))
            if (p.keyOverlap < 0.5) return p
            if (best == null || p.keyOverlap < best.keyOverlap - 0.5) best = p
        }
        return best!!
    }

    fun place(w: Float, h: Float, pw: Float, ph: Float, obstacles: List<PerfObstacle>, anchorX: Float, anchorY: Float, step: Float, gap: Float): Pair<Float, Float> {
        val maxX = maxOf(0f, w - pw); val maxY = maxOf(0f, h - ph)
        val st = maxOf(step, 1f)
        val xs = java.util.TreeSet<Float>(); val ys = java.util.TreeSet<Float>()
        var v = 0f; while (v < maxX) { xs += v; v += st }; xs += maxX
        v = 0f; while (v < maxY) { ys += v; v += st }; ys += maxY
        for (o in obstacles) { // snug against each obstacle, and aligned with its edges
            xs += (o.area.r + gap).coerceIn(0f, maxX); xs += (o.area.l - gap - pw).coerceIn(0f, maxX)
            ys += (o.area.b + gap).coerceIn(0f, maxY); ys += (o.area.t - gap - ph).coerceIn(0f, maxY)
            xs += o.area.l.coerceIn(0f, maxX); xs += (o.area.r - pw).coerceIn(0f, maxX)
        }
        fun cost(x: Float, y: Float): Double {
            var c = 0.0
            for (o in obstacles) {
                val a = o.area
                val ox = minOf(x + pw, a.r + gap) - maxOf(x, a.l - gap); if (ox <= 0f) continue
                val oy = minOf(y + ph, a.b + gap) - maxOf(y, a.t - gap); if (oy <= 0f) continue
                c += ox.toDouble() * oy * o.weight
            }
            return c
        }
        val scored = ArrayList<Triple<Float, Float, Double>>(xs.size * ys.size)
        for (x in xs) for (y in ys) scored += Triple(x, y, cost(x, y))
        val least = scored.minOf { it.third }
        // equal within 1 % of the panel at picture weight: the one nearest the preferred spot
        val tol = pw.toDouble() * ph * 0.01 * PICTURE
        val best = scored.filter { it.third <= least + tol }.minBy { (x, y, _) ->
            val dx = (x + pw / 2 - anchorX).toDouble(); val dy = (y + ph / 2 - anchorY).toDouble(); dx * dx + dy * dy
        }.let { it.first to it.second }
        return best
    }

    /** The preferred centre of the panel for this layout (see [place]). [picture] = the game picture, if known. */
    fun anchor(family: LayoutFamily, landscape: Boolean, w: Float, pw: Float, ph: Float, picture: AvoidArea?, gap: Float): Pair<Float, Float> = when {
        landscape -> w / 2 to ph / 2
        family == LayoutFamily.NDS -> w - pw / 2 to ph / 2
        picture != null -> picture.r - pw / 2 to picture.b + gap + ph / 2
        else -> w - pw / 2 to ph / 2
    }
}
