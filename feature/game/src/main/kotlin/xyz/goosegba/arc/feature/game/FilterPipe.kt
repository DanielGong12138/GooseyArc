// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * E4-C (X-DISPLAY-03, D-105) formal display-filter path: "CPU colour tables + GPU pattern", the same on every Android
 * version from minSdk 26 (no AGSL, no third-party code, core ABI unchanged).
 *
 * The core's frame is never touched: [GameRuntime.frame] stays the raw picture for screenshots, OCR, recordings,
 * save-state thumbnails and the ambient background. Each visible screen has its own [ScreenPipe] working on its own
 * region of the frame (NDS: top rows 0–191 and bottom rows 192–383, never the two as one picture), so pixel grids and
 * scanlines follow each screen's native resolution.
 *
 * Fixed order per screen:
 *  1. colour  — the native region is read into a reused array, mapped with [ColorTable] (built only when the filter or
 *               its strength changes) and written into a reused native-size bitmap;
 *  2. scaling — the (coloured or raw) native picture is drawn to the screen rectangle with nearest sampling; for the
 *               two sampling filters a smoothed copy (nearest enlargement by k on the CPU, then a linear stretch on the
 *               GPU) is laid over it with opacity = strength;
 *  3. pattern — a tile one native pixel in size is repeated over the rectangle by a GPU BitmapShader (grid / rows).
 * Steps 1 and the k-enlargement run on one display thread per view ([FilterStage]), never on the main thread and never
 * on the core thread; the core only signals "new frame" and never waits. Steps 2 and 3 are GPU draws in onDraw.
 */
class ScreenPipe {
    /** What one finished buffer holds (all set together under [lock]). */
    private class Slot {
        var source: Bitmap? = null
        var generation = 0
        val region = Rect()
        val text = FilterTextMask()
        var nat: Bitmap? = null; var natCanvas: Canvas? = null
        var up: Bitmap? = null; var upCanvas: Canvas? = null
        /** true: [nat] holds this screen's own native picture (coloured, or a plain copy for smoothing) */
        var shaded = false
        var colour = false; var k = 1; var smooth = false; var s = 0f; var frameNo = -1L
    }
    private var gpu: ImportedGl? = null
    private val gpuRect = Rect()
    private val mixPaint = Paint().apply { isFilterBitmap = false }
    internal fun closeGl() { gpu?.close(); gpu = null }
    internal fun resetHistory() { gpu?.resetHistory() }
    private val slots = Array(3) { Slot() }
    private val lock = Any()
    private var ready = -1
    private var inUse = -1
    internal fun shaderApplied() = synchronized(lock) { ready >= 0 && slots[ready].shaded }
    private var px = IntArray(0)
    private var textScratch = IntArray(0)
    private val nearestPaint = Paint().apply { isFilterBitmap = false; isAntiAlias = false }
    private val linear = Paint().apply { isFilterBitmap = true; isAntiAlias = false }
    private val nearest = Paint().apply { isFilterBitmap = false; isAntiAlias = false }
    private val upSrc = Rect(); private val upDst = Rect()
    // pattern (UI thread only)
    private var patCell = -1; private var patStrength = -1f; private var patFilter: DisplayFilter? = null
    private var patShader: BitmapShader? = null
    private val patPaint = Paint().apply { isFilterBitmap = true }
    private val patMatrix = Matrix()
    private val src = Rect()

    /** Display thread (or a still picture): produces the buffers for [frameNo] of [frame]'s [region]. */
    fun process(frame: Bitmap, region: Rect, frameNo: Long, f: DisplayFilter, table: ColorTable, s: Float, factor: Float,
                checks: LiveCropSet? = null, effect: ImportedEffect? = null, timeline: Int = 0) {
        val t0 = SystemClock.elapsedRealtimeNanos()
        val w = region.width(); val h = region.height()
        val activeEffect = effect?.forFrame()?.takeIf { s > 0f }
        val pass = activeEffect?.shader
        if (pass == null) closeGl()
        val lut = activeEffect?.lut
        val colour = !table.identity || lut != null
        val smooth = f.smoothing != Smoothing.NEAREST && s > 0f && FilterMath.visibleAt(f, factor)
        val k = if (smooth) FilterMath.preScale(f.smoothing, factor, w, h) else 1
        if (!colour && !smooth && pass == null) { publish(-1); FilterProbe.noteProcess(SystemClock.elapsedRealtimeNanos() - t0, false); return }
        // slots the UI may be drawing right now (the finished one and the one being drawn) are never touched here
        val busy = synchronized(lock) { ready to inUse }
        val i = (0..2).first { it != busy.first && it != busy.second }
        val sl = slots[i]
        sl.source = frame
        sl.generation = frame.generationId
        sl.region.set(region)
        // A linear stretch straight from the frame could sample across the edge of [region] (NDS: into the other
        // screen), so a smoothed picture always starts from its own native-size copy.
        val own = colour || (smooth && k == 1)
        if (own) {
            if (sl.nat?.let { it.width != w || it.height != h } != false) for (j in free(busy)) slots[j].let { o ->
                if (o.nat?.let { it.width != w || it.height != h } != false) { o.nat = alloc(w, h); o.natCanvas = null }
            }
            if (colour) {
                if (px.size != w * h) px = IntArray(w * h)
                frame.getPixels(px, 0, w, region.left, region.top, w, h)
                FilterMath.apply(table, px, px, w * h)
                lut?.apply(px, s)
                sl.nat!!.setPixels(px, 0, w, 0, 0, w, h)
            } else {
                val c = sl.natCanvas ?: Canvas(sl.nat!!).also { sl.natCanvas = it }
                upDst.set(0, 0, w, h); c.drawBitmap(frame, region, upDst, nearestPaint)
            }
        }
        if (k > 1) {
            if (sl.up?.let { it.width != w * k || it.height != h * k } != false) for (j in free(busy)) slots[j].let { o ->
                if (o.up?.let { it.width != w * k || it.height != h * k } != false) { o.up = alloc(w * k, h * k); o.upCanvas = Canvas(o.up!!) }
            }
            if (colour) upSrc.set(0, 0, w, h) else upSrc.set(region)
            upDst.set(0, 0, w * k, h * k)
            sl.upCanvas!!.drawBitmap(if (colour) sl.nat!! else frame, upSrc, upDst, nearestPaint)
        }
        sl.shaded = false
        if (pass != null) {
            val zoom = pass.zoom(factor)
            val width = (w * zoom).toInt()
            val height = (h * zoom).toInt()
            val renderer = gpu ?: ImportedGl().also { gpu = it }
            val input = if (own) sl.nat!! else frame
            if (own) gpuRect.set(0, 0, w, h) else gpuRect.set(region)
            val shaded = renderer.render(pass, input, gpuRect, width, height, frameNo = frameNo, timeline = timeline)
            if (shaded != null) {
                if (sl.up?.let { it.width != width || it.height != height } != false) {
                    sl.up = alloc(width, height)
                    sl.upCanvas = Canvas(sl.up!!)
                }
                val target = sl.upCanvas!!
                upDst.set(0, 0, width, height)
                // A shader can return transparent pixels. Always reset the
                // destination to this frame before compositing, even at 100%.
                target.drawBitmap(input, gpuRect, upDst, nearestPaint)
                mixPaint.alpha = (s * 255f + 0.5f).toInt().coerceIn(0, 255)
                target.drawBitmap(shaded, null, upDst, mixPaint)
                sl.shaded = true
            }
        }
        sl.colour = own; sl.k = k; sl.smooth = smooth; sl.s = s; sl.frameNo = frameNo
        // A different raw buffer can be current at draw time. Record only the text crops
        // which match the pixels sent to this slot, without retaining a copy of the frame.
        sl.text.reset(checks)
        if (checks != null) {
            if (textScratch.size < checks.size) textScratch = IntArray(checks.size)
            sl.text.check(frame, region, textScratch)
            if (sl.generation != frame.generationId) sl.text.reset(null)
        }
        publish(i)
        FilterProbe.noteProcess(SystemClock.elapsedRealtimeNanos() - t0, true)
    }

    /**
     * The slots a new buffer size is created for: every slot the UI is not using. The third slot is only needed when
     * the display thread runs ahead of drawing, so creating the buffers one slot at a time would allocate in the middle
     * of a running stream (on a slow renderer, long after start); at start all three are free and created together.
     */
    private fun free(busy: Pair<Int, Int>) = (0..2).filter { it != busy.first && it != busy.second }

    private fun publish(i: Int) = synchronized(lock) { ready = i }
    private fun alloc(w: Int, h: Int): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { FilterProbe.noteAlloc(w.toLong() * h * 4) }

    /**
     * UI thread (or a still picture's software canvas): draws the last finished buffer — or the raw region when nothing
     * needs CPU work — into [dst], then the pattern of [f] at [s].
     * Null needs no extra crop check. A returned mask belongs to this draw, until the next draw on this pipe.
     */
    fun draw(canvas: Canvas, frame: Bitmap, region: Rect, dst: RectF, f: DisplayFilter, s: Float, alpha: Float = 1f): FilterTextMask? {
        val t0 = SystemClock.elapsedRealtimeNanos()
        // E4-E: a floating NDS screen may be drawn see-through; every layer of the screen takes the same opacity
        val a255 = (alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        nearest.alpha = a255
        val sl = synchronized(lock) { inUse = ready; if (ready >= 0) slots[ready] else null }
        val base: Bitmap = if (sl?.shaded == true) sl.up!! else if (sl != null && sl.colour) sl.nat!! else frame
        if (base === frame) src.set(region) else src.set(0, 0, base.width, base.height)
        canvas.drawBitmap(base, src, dst, nearest)
        if (sl != null && sl.smooth) {
            linear.alpha = (sl.s * a255 + 0.5f).toInt().coerceIn(0, 255)
            val up = if (sl.k > 1) sl.up!! else base
            if (up === frame) src.set(region) else src.set(0, 0, up.width, up.height)
            canvas.drawBitmap(up, src, dst, linear)
        }
        patPaint.alpha = a255
        drawPattern(canvas, dst, region.width(), region.height(), f, s)
        FilterProbe.noteDraw(SystemClock.elapsedRealtimeNanos() - t0)
        if (sl == null || (sl.source === frame && sl.generation == frame.generationId && sl.region == region)) return null
        return sl.text
    }

    private fun drawPattern(canvas: Canvas, dst: RectF, bw: Int, bh: Int, f: DisplayFilter, s: Float) {
        if (f.pattern == Pattern.NONE || s <= 0f) return
        val cellW = dst.width() / bw; val cellH = dst.height() / bh
        val cell = Math.round(minOf(cellW, cellH))
        if (cell != patCell || s != patStrength || f != patFilter) {
            patCell = cell; patStrength = s; patFilter = f; patShader = null
            FilterMath.patternTile(f.pattern, cell, s)?.let { tile ->
                val b = Bitmap.createBitmap(tile, cell, cell, Bitmap.Config.ARGB_8888)
                patShader = BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            }
        }
        val sh = patShader ?: return
        // one tile = one native pixel of this screen on screen, whatever the (possibly non-integer) scale
        patMatrix.setScale(cellW / cell, cellH / cell); patMatrix.postTranslate(dst.left, dst.top)
        sh.setLocalMatrix(patMatrix)
        patPaint.shader = sh
        canvas.drawRect(dst, patPaint)
    }

    /** Drops every buffer (game switch / view gone). The bitmaps are left to the GC, never recycled under the renderer. */
    fun release() = synchronized(lock) {
        closeGl()
        for (sl in slots) { sl.source = null; sl.text.reset(null); sl.nat = null; sl.natCanvas = null; sl.up = null; sl.upCanvas = null }
        ready = -1; inUse = -1; px = IntArray(0); textScratch = IntArray(0); patShader = null; patCell = -1
    }
}

/**
 * One view's filter work: a [ScreenPipe] per screen region and one display thread. The core thread only calls
 * [onNewFrame] (a flag and, at most, one message); when the display thread is still busy the newest frame simply
 * replaces the waiting one — the core, input and audio never wait for a filter. Nothing runs while the filter is RAW,
 * and a paused game is processed again only when the filter, strength or size changes.
 */
class FilterStage(private val runtime: GameRuntime, private val invalidate: () -> Unit) {
    @Volatile private var filter = DisplayFilter.RAW
    @Volatile private var strength = 1f
    @Volatile private var adjust = ColorAdjust()
    @Volatile private var imported: ImportedEffect? = null
    @Volatile private var table = FilterMath.colorTable(DisplayFilter.RAW, 1f)
    @Volatile private var version = 0
    /** Screen pixels per native pixel, one per region (0 = screen hidden). Written by the UI thread. */
    @Volatile private var factors = FloatArray(0)
    private var pipes: Array<ScreenPipe> = emptyArray()
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private val pending = AtomicBoolean(false)
    private var doneFrame = -1L; private var doneVersion = -1
    private val job = Runnable { pending.set(false); processNow(); invalidate() }

    /** Something to do: a filter, or (E4-D) a colour adjustment on 原始像素. */
    val active get() = filter != DisplayFilter.RAW || !adjust.neutral || imported != null && strength > 0f

    /** UI thread: filter, strength and (E4-D) colour adjustment; the tables are rebuilt only when one of them changes. */
    fun configure(f: DisplayFilter, s: Float, a: ColorAdjust = ColorAdjust(), effect: ImportedEffect? = null) {
        if (f == filter && s == strength && a == adjust && imported === effect) return
        if (imported?.shader != null && (effect?.shader == null || f != DisplayFilter.RAW || s <= 0f))
            handler?.post { pipes.forEach { it.closeGl() } }
        imported = effect
        filter = f; strength = s; adjust = a; table = FilterMath.colorTable(f, s, a); version++
        if (!active) return
        ensureThread(); request()
    }

    /** UI thread: the size of screen [i] changed. */
    fun factor(i: Int, regions: Int, v: Float) {
        pipe(i, regions)
        if (factors.size != regions) factors = FloatArray(regions)
        if (factors[i] != v) { factors[i] = v; version++; if (active) request() }
    }

    fun pipe(i: Int, regions: Int): ScreenPipe {
        if (pipes.size != regions) {
            val previous = pipes
            if (previous.isNotEmpty()) handler?.post { previous.forEach { it.release() } }
            pipes = Array(regions) { ScreenPipe() }
        }
        return pipes[i]
    }

    /** New OCR mask on the UI thread. The pixels can still have the same frame number. */
    internal fun onLiveChange() {
        version++
        onNewFrame()
    }

    /** Core thread, after each frame. Never blocks. */
    fun onNewFrame() {
        if (!active) return
        when (FilterProbe.where) {
            FilterProbe.Where.DISPLAY_THREAD -> request()
            FilterProbe.Where.CORE_THREAD -> { processNow(); invalidate() } // comparison only
            FilterProbe.Where.MAIN_THREAD -> invalidate() // comparison only: onDraw does the work
        }
    }

    /** The display thread runs the newest frame next (one message at most). */
    fun request() {
        val h = handler ?: return
        if (pending.compareAndSet(false, true)) h.post(job)
    }

    /** Main-thread comparison mode only (see [FilterProbe.Where.MAIN_THREAD]). */
    fun processOnDraw() { if (active && FilterProbe.where == FilterProbe.Where.MAIN_THREAD) processNow() }

    @Synchronized private fun processNow() {
        if (!active) return
        val f = filter
        val timeline = runtime.filterTimeline
        val frame = runtime.frame() ?: return
        val no = runtime.frameNo.value; val v = version
        if (timeline != runtime.filterTimeline) { request(); return }
        if (no == doneFrame && v == doneVersion) return // paused: the same frame is not processed again
        val current = pipes
        val fs = factors; val n = current.size
        if (n == 0 || fs.size != n) return
        val t = table; val s = strength
        FilterProbe.mark()
        val checks = runtime.liveCrops
        val effect = imported.takeIf { f == DisplayFilter.RAW }
        for (i in 0 until n) {
            if (fs[i] <= 0f) {
                current[i].resetHistory()
                continue
            }
            current[i].process(frame, regionOf(frame, i, n, rect), no, f, t, s, fs[i], checks, effect, timeline)
        }
        doneFrame = no; doneVersion = v
    }
    private val rect = Rect()

    private fun ensureThread() {
        if (thread != null) return
        val t = HandlerThread("ga-display", Process.THREAD_PRIORITY_DISPLAY).also { it.start() }
        thread = t; handler = Handler(t.looper)
        FilterProbe.threads++
    }

    /** View gone (game switch, exit, rotation): stops the thread and drops every buffer. */
    fun release() {
        val t = thread; val h = handler
        thread = null; handler = null
        if (t != null && h != null) { h.removeCallbacksAndMessages(null); h.post { for (p in pipes) p.release() }; t.quitSafely(); FilterProbe.threads-- }
        else for (p in pipes) p.release()
    }

    companion object {
        /** Region [i] of [n] equal screens stacked in [frame] (NDS: the core's composite frame, top over bottom). */
        fun regionOf(frame: Bitmap, i: Int, n: Int, out: Rect = Rect()): Rect {
            val h = frame.height / n
            return out.apply { set(0, i * h, frame.width, (i + 1) * h) }
        }

        /**
         * A still picture of [frame] through [f] at strength [s], every screen enlarged [scale] times and stacked like
         * the core frame (the existing screenshot organisation, NDS top over bottom): the same colour tables, sampling
         * and pattern as on screen, drawn on a software canvas. Size: frame width × scale by frame height × scale.
         */
        fun still(frame: Bitmap, screens: Int, f: DisplayFilter, s: Float, scale: Int, adjust: ColorAdjust = ColorAdjust(),
                  effect: ImportedEffect? = null, requireShader: Boolean = false,
                  shaderFactors: Map<Int, Float> = emptyMap()): Bitmap {
            val n = screens.coerceAtLeast(1)
            val out = Bitmap.createBitmap(frame.width * scale, frame.height * scale, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            val table = FilterMath.colorTable(f, s, adjust)
            for (i in 0 until n) {
                val r = regionOf(frame, i, n)
                val dst = RectF(r.left * scale.toFloat(), r.top * scale.toFloat(), r.right * scale.toFloat(), r.bottom * scale.toFloat())
                val p = ScreenPipe()
                try {
                    // A preview can stack two different-sized NDS displays on one canvas.
                    // Feed the shader each screen's real scale, independent of canvas size.
                    val factor = shaderFactors[i] ?: scale.toFloat()
                    p.process(frame, r, 0, f, table, s, factor, effect = effect)
                    // A failed GL pass may fall back during gameplay. A preview must report it.
                    if (requireShader) require(p.shaderApplied())
                    p.draw(c, frame, r, dst, f, s)
                } finally { p.release() }
            }
            return out
        }
    }
}

/**
 * Internal measurement and comparison switches for the E4-C tests (not reachable from the player's UI). [where] stays
 * DISPLAY_THREAD in the app; the performance test sets the other two only to compare where the colour work costs least.
 */
object FilterProbe {
    enum class Where { DISPLAY_THREAD, CORE_THREAD, MAIN_THREAD }
    @Volatile var where = Where.DISPLAY_THREAD
    @Volatile var threads = 0
    @Volatile var processed = 0L; @Volatile var skipped = 0L
    @Volatile var sumProcMs = 0.0; @Volatile var maxProcMs = 0.0
    @Volatile var draws = 0L; @Volatile var sumDrawMs = 0.0; @Volatile var maxDrawMs = 0.0
    @Volatile var allocs = 0L; @Volatile var allocBytes = 0L
    fun reset() { processed = 0; skipped = 0; sumProcMs = 0.0; maxProcMs = 0.0; draws = 0; sumDrawMs = 0.0; maxDrawMs = 0.0; allocs = 0; allocBytes = 0 }
    internal fun noteProcess(ns: Long, did: Boolean) {
        if (!did) { skipped++; return }
        val ms = ns / 1e6; processed++; sumProcMs += ms; if (ms > maxProcMs) maxProcMs = ms
    }
    internal fun noteDraw(ns: Long) { val ms = ns / 1e6; draws++; sumDrawMs += ms; if (ms > maxDrawMs) maxDrawMs = ms }
    internal fun noteAlloc(bytes: Long) { allocs++; allocBytes += bytes }
    /** The thread the filter work runs on is not the main looper (checked by the tests). */
    @Volatile var lastProcessOnMain = false
    internal fun mark() { lastProcessOnMain = Looper.myLooper() == Looper.getMainLooper() }
}
