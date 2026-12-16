// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import androidx.compose.ui.graphics.toArgb
import xyz.goosegba.arc.core.designsystem.GaColors

/**
 * NDS dual-screen output (NDS_SPEC §2, F-NDS-01). The core delivers one composite frame of
 * 256 × 384 (top screen rows 0–191, bottom screen rows 192–383, ABI "合成帧再由前端切分"); this view
 * cuts it in two and draws each half into its own rectangle, without smoothing, inside a sunken
 * screen well (dark #0D1116 rim ≈ 2 dp + faint purple edge #3B3D5A, measured on S08-01 / S08-02).
 *
 * Both screens come from the same frame, so they always refresh together. A hidden screen (single
 * layout) is simply not drawn: there is one view for both screens, the core keeps running and no
 * rendering surface is torn down (NDS_SPEC §2 "未显示的那块屏不能销毁渲染表面").
 * Drawn by the core thread's frame callback, like [FrameView] — no Compose state per frame.
 *
 * E4-C (D-105): a filter runs per screen — each half of the frame has its own [ScreenPipe] (keyed by the half, so a
 * swap only moves rectangles), its own scale factor and its own pixel grid / scanlines at 256 × 192. The two screens
 * are never filtered as one 256 × 384 picture. The lower-screen touch mapping does not use this view.
 */
@SuppressLint("ViewConstructor")
class DualScreenView(context: Context, private val runtime: GameRuntime) : View(context) {
    private val pixels = Paint().apply { isFilterBitmap = false; isAntiAlias = false }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0D1116.toInt() }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3B3D5A.toInt(); style = Paint.Style.STROKE }
    private val src = Rect()
    private val dst = RectF()
    private val tmp = RectF()
    private val stage = FilterStage(runtime) { postInvalidateOnAnimation() }

    /** E4-C: the filter and its strength (0…1), the same for both screens. */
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
        invalidate()
    }

    /** Screen rectangles in this view's px; null = hidden. Set from Compose on layout / layout change. */
    @Volatile var top: ScreenRect? = null
    @Volatile var bottom: ScreenRect? = null
    /** E4-E: drawing order, bottom-most first (PIP: main picture, then the floating screen), and each screen's opacity. */
    @Volatile var order: List<NdsScreen> = DEFAULT_ORDER
        private set
    @Volatile var alphaTop = 1f
        private set
    @Volatile var alphaBottom = 1f
        private set
    /** E4-E: the floating screen in PIP, framed by a thin accent line so its edge reads over the main picture. */
    @Volatile var floating: NdsScreen? = null
        private set
    private val frameLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = GaColors.Accent.toArgb() }

    /** Drawn while the core has no frame yet (boot) or the screens are being adjusted. */
    @Volatile var drawFrames = true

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

    fun setScreens(t: ScreenRect?, b: ScreenRect?, order: List<NdsScreen> = DEFAULT_ORDER, aTop: Float = 1f, aBottom: Float = 1f, floating: NdsScreen? = null) {
        if (t == top && b == bottom && order == this.order && aTop == alphaTop && aBottom == alphaBottom && floating == this.floating) return
        top = t; bottom = b; this.order = order; alphaTop = aTop; alphaBottom = aBottom; this.floating = floating
        invalidate()
    }
    private companion object { val DEFAULT_ORDER = listOf(NdsScreen.TOP, NdsScreen.BOTTOM) }

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val frame = if (drawFrames) runtime.frame() else null
        val painter = runtime.livePainter
        painter?.beginFrame(frame)
        if (frame != null && PerfProbe.active) PerfProbe.onDrawn(runtime.frameNo.value, System.nanoTime())
        val filtered = stage.active && frame != null && frame.height >= 2
        if (filtered) {
            for ((i, r) in listOf(top, bottom).withIndex()) stage.factor(i, 2, if (r == null) 0f else r.width / frame!!.width)
            stage.processOnDraw()
        }
        for (scr in order) {
            val i = if (scr == NdsScreen.TOP) 0 else 1
            val r = (if (i == 0) top else bottom) ?: continue
            val a = if (i == 0) alphaTop else alphaBottom
            val a255 = (a * 255f + 0.5f).toInt().coerceIn(0, 255)
            val pad = 3.3f * d
            tmp.set(r.left - pad, r.top - pad, r.right + pad, r.bottom + pad)
            canvas.withScreenOpacity(tmp, a255) {
                tmp.inset(d, d)
                canvas.drawRoundRect(tmp, 3f * d, 3f * d, rim)
                edge.strokeWidth = 1f * d
                tmp.inset(-0.5f * d, -0.5f * d)
                canvas.drawRoundRect(tmp, 3.5f * d, 3.5f * d, edge)
                if (frame == null || frame.height < 2) return@withScreenOpacity
                val half = frame.height / 2
                src.set(0, i * half, frame.width, (i + 1) * half)
                dst.set(r.left, r.top, r.right, r.bottom)
                val mask = if (filtered) {
                    stage.pipe(i, 2).draw(canvas, frame, src, dst, filter, strength)
                } else {
                    canvas.drawBitmap(frame, src, dst, pixels)
                    null
                }
                if (!runtime.isPaused) painter?.draw(canvas, frame, scr, r, mask)
                if (scr == floating) {
                    frameLine.strokeWidth = 2f * d
                    tmp.set(r.left - 1f * d, r.top - 1f * d, r.right + 1f * d, r.bottom + 1f * d)
                    canvas.drawRoundRect(tmp, 3f * d, 3f * d, frameLine)
                }
            }
        }
        painter?.visible?.finishFrame()
    }
}

// Blend a translucent picture-in-picture once. Drawing the rim, filtered frame
// and translated panel with separate alpha values makes overlapping pixels opaque.
internal inline fun Canvas.withScreenOpacity(bounds: RectF, alpha: Int, draw: () -> Unit) {
    if (alpha == 0) return
    if (alpha == 255) return draw()
    val layer = saveLayerAlpha(bounds, alpha)
    try {
        draw()
    } finally {
        restoreToCount(layer)
    }
}
