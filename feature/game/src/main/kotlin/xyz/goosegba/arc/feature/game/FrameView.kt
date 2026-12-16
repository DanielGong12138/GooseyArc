// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.View

/**
 * Draws the core picture into the machine screen without smoothing (sharp pixels). The core thread calls
 * [GameRuntime.onFrame] after each frame and the view redraws on the next display frame.
 *
 * E4-A: the picture is placed by [DisplayFit] for the current [ScaleMode] — "原始比例" (as large as fits with its
 * aspect, the behaviour before Phase 4) or "整数倍" (output size × n in whole pixels). Only the destination rectangle
 * changes; the core's frame is never modified.
 *
 * E4-C (D-105): with a filter other than "原始像素" the picture goes through [FilterStage] / [ScreenPipe] (colour on the
 * display thread, sampling and pattern as GPU draws here). With "原始像素" nothing else runs: the path below is the one
 * from before E4-C.
 */
@SuppressLint("ViewConstructor")
class FrameView(context: Context, private val runtime: GameRuntime) : View(context) {
    private val paint = Paint().apply { isFilterBitmap = false; isAntiAlias = false }
    private val src = Rect()
    private val dst = Rect()
    private val dstF = RectF()
    private val stage = FilterStage(runtime) { postInvalidateOnAnimation() }

    @Volatile var scaleMode: ScaleMode = ScaleMode.ASPECT
        set(v) { if (field != v) { field = v; invalidate() } }
    @Volatile var maxMultiple: Int = 0
        set(v) { if (field != v) { field = v; invalidate() } }
    /** Last placement (for the settings line and tests); written on the UI thread while drawing. */
    @Volatile var lastFit: PictureFit? = null
        private set

    /** E4-C: the filter and its strength (0…1) for this screen. */
    var filter: DisplayFilter = DisplayFilter.RAW
        private set
    var strength: Float = 1f
        private set
    /** E4-D: the colour adjustment applied before the filter. */
    var adjust: ColorAdjust = ColorAdjust()
        private set
    private var imported: ImportedEffect? = null
    fun setFilter(f: DisplayFilter, s: Float, a: ColorAdjust = ColorAdjust(), effect: ImportedEffect? = null) {
        if (f == filter && s == strength && a == adjust && imported === effect) return
        imported = effect
        filter = f; strength = s; adjust = a
        stage.configure(f, s, a, effect)
        invalidate() // also while paused: the last frame is drawn again with the new choice
    }

    init {
        runtime.onLiveChange = {
            // A matching filtered frame can display the overlay immediately.
            // Still request fresh pixels and masks for a changed frame.
            if (stage.active) stage.onLiveChange()
            invalidate()
        }
        runtime.onFrame = { if (stage.active && FilterProbe.where != FilterProbe.Where.MAIN_THREAD) stage.onNewFrame() else postInvalidateOnAnimation() }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun detach() { runtime.onLiveChange = null; runtime.onFrame = null; stage.release() }

    override fun onDraw(canvas: Canvas) {
        val painter = runtime.livePainter
        val b = runtime.frame() ?: run { painter?.visible?.finishFrame(); return }
        painter?.beginFrame(b)
        if (PerfProbe.active) PerfProbe.onDrawn(runtime.frameNo.value, System.nanoTime())
        val f = lastFit?.takeIf { cacheW == width && cacheH == height && cacheSrcW == b.width && cacheSrcH == b.height && cacheMode == scaleMode && cacheMax == maxMultiple }
            ?: DisplayFit.fit(0f, 0f, width.toFloat(), height.toFloat(), b.width, b.height, scaleMode, maxMultiple).also {
                lastFit = it; cacheW = width; cacheH = height; cacheSrcW = b.width; cacheSrcH = b.height; cacheMode = scaleMode; cacheMax = maxMultiple
            }
        src.set(0, 0, b.width, b.height)
        dst.set(f.left, f.top, f.right, f.bottom)
        val mask = if (!stage.active) {
            canvas.drawBitmap(b, src, dst, paint)
            null
        } else {
            stage.factor(0, 1, if (b.width > 0) dst.width().toFloat() / b.width else 0f)
            stage.processOnDraw()
            dstF.set(dst)
            stage.pipe(0, 1).draw(canvas, b, src, dstF, filter, strength)
        }
        if (!runtime.isPaused) painter?.draw(canvas, b, null, f.toScreenRect(), mask)
        painter?.visible?.finishFrame()
    }

    // The placement only changes with the view size, the core's output size or the choice: no per-frame allocation.
    private var cacheW = -1; private var cacheH = -1; private var cacheSrcW = -1; private var cacheSrcH = -1
    private var cacheMode: ScaleMode? = null; private var cacheMax = -1
}
