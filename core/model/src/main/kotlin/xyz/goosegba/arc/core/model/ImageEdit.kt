// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * X-STUDIO-03: the sticker image editor's pixel work on plain ARGB arrays (no Android, no model, no network).
 * The editor always works on a copy: the player's original file is never written. "Colour background removal" is an
 * ordinary flood fill from the picture's edges within a colour tolerance (plus the player's own marks); it is NOT
 * automatic subject recognition and is never presented as AI cut-out (STUDIO_MOTION_PLAN §3.8).
 */

/** An ARGB image (premultiplication not used). */
class Argb(val w: Int, val h: Int, val px: IntArray = IntArray(w * h)) {
    init { require(w > 0 && h > 0 && px.size == w * h) }
    fun copy() = Argb(w, h, px.copyOf())
    operator fun get(x: Int, y: Int) = px[y * w + x]
    fun alpha(x: Int, y: Int) = px[y * w + x] ushr 24
    override fun equals(other: Any?) = other is Argb && other.w == w && other.h == h && other.px.contentEquals(px)
    override fun hashCode() = 31 * (31 * w + h) + px.contentHashCode()
}

object ImageOps {
    fun crop(src: Argb, x: Int, y: Int, w: Int, h: Int): Argb {
        val x0 = x.coerceIn(0, src.w - 1); val y0 = y.coerceIn(0, src.h - 1)
        val cw = w.coerceIn(1, src.w - x0); val ch = h.coerceIn(1, src.h - y0)
        val out = Argb(cw, ch)
        for (j in 0 until ch) System.arraycopy(src.px, (y0 + j) * src.w + x0, out.px, j * cw, cw)
        return out
    }

    /** Quarter turns clockwise (1..3); other angles are applied when the sticker is drawn, not to its pixels. */
    fun rotate(src: Argb, quarters: Int): Argb {
        val q = ((quarters % 4) + 4) % 4
        if (q == 0) return src.copy()
        val (w, h) = if (q == 2) src.w to src.h else src.h to src.w
        val out = Argb(w, h)
        for (y in 0 until src.h) for (x in 0 until src.w) {
            val (nx, ny) = when (q) { 1 -> (src.h - 1 - y) to x; 2 -> (src.w - 1 - x) to (src.h - 1 - y); else -> y to (src.w - 1 - x) }
            out.px[ny * w + nx] = src.px[y * src.w + x]
        }
        return out
    }

    /**
     * A round brush at ([cx], [cy]) of [radius] with a soft edge ([soft] 0..1 of the radius). Erase lowers alpha toward 0;
     * restore brings pixels back toward [original] (same size). Returns the number of pixels changed.
     */
    fun brush(img: Argb, cx: Float, cy: Float, radius: Float, soft: Float, erase: Boolean, original: Argb?): Int {
        var n = 0
        val r = max(0.5f, radius); val inner = r * (1f - soft.coerceIn(0f, 1f))
        for (y in max(0, (cy - r).toInt()) .. min(img.h - 1, (cy + r).toInt())) for (x in max(0, (cx - r).toInt()) .. min(img.w - 1, (cx + r).toInt())) {
            val d = hypot(x + 0.5f - cx, y + 0.5f - cy); if (d > r) continue
            val k = if (d <= inner || r == inner) 1f else (r - d) / (r - inner)
            val i = y * img.w + x; val p = img.px[i]
            val np = if (erase) {
                val a = p ushr 24; val na = (a * (1f - k)).roundToInt().coerceIn(0, 255); (na shl 24) or (p and 0xFFFFFF)
            } else {
                val o = original?.px?.get(i) ?: continue
                val a = p ushr 24; val oa = o ushr 24; val na = (a + (oa - a) * k).roundToInt().coerceIn(0, 255); (na shl 24) or (o and 0xFFFFFF)
            }
            if (np != p) { img.px[i] = np; n++ }
        }
        return n
    }

    /** Softens the alpha edge: each alpha becomes the box mean over ([radius]*2+1)² but never above its own value. */
    fun feather(img: Argb, radius: Int): Argb {
        if (radius <= 0) return img.copy()
        val w = img.w; val h = img.h
        val a = IntArray(w * h) { img.px[it] ushr 24 }
        // summed-area table
        val s = LongArray((w + 1) * (h + 1))
        for (y in 0 until h) { var row = 0L; for (x in 0 until w) { row += a[y * w + x]; s[(y + 1) * (w + 1) + x + 1] = s[y * (w + 1) + x + 1] + row } }
        val out = Argb(w, h)
        for (y in 0 until h) for (x in 0 until w) {
            val x0 = max(0, x - radius); val y0 = max(0, y - radius); val x1 = min(w, x + radius + 1); val y1 = min(h, y + radius + 1)
            val sum = s[y1 * (w + 1) + x1] - s[y0 * (w + 1) + x1] - s[y1 * (w + 1) + x0] + s[y0 * (w + 1) + x0]
            val mean = (sum / ((x1 - x0) * (y1 - y0))).toInt()
            val i = y * w + x; val na = min(a[i], mean)
            out.px[i] = (na shl 24) or (img.px[i] and 0xFFFFFF)
        }
        return out
    }

    private fun dist(p: Int, q: Int): Int = max(abs((p shr 16 and 255) - (q shr 16 and 255)), max(abs((p shr 8 and 255) - (q shr 8 and 255)), abs((p and 255) - (q and 255))))

    /**
     * Colour background removal: flood fill from every edge pixel (and from [seeds], the player's "this is background"
     * marks) through pixels within [tolerance] (0..255, max channel difference) of the pixel it came from AND of the
     * seed colour it started from; [keep] marks are never removed. The filled area becomes transparent. Returns the
     * result and the share of pixels removed (0..1). This is a colour method only.
     */
    fun removeBackground(src: Argb, tolerance: Int, seeds: List<Pair<Int, Int>> = emptyList(), keep: Set<Int> = emptySet()): Pair<Argb, Float> {
        val w = src.w; val h = src.h; val tol = tolerance.coerceIn(0, 255)
        val mark = BooleanArray(w * h); val origin = IntArray(w * h)
        val q = IntArray(w * h); var qh = 0; var qt = 0
        fun push(i: Int, from: Int) { if (!mark[i] && i !in keep && (src.px[i] ushr 24) > 0) { mark[i] = true; origin[i] = from; q[qt++] = i } else if ((src.px[i] ushr 24) == 0) mark[i] = true }
        for (x in 0 until w) { push(x, src.px[x]); push((h - 1) * w + x, src.px[(h - 1) * w + x]) }
        for (y in 0 until h) { push(y * w, src.px[y * w]); push(y * w + w - 1, src.px[y * w + w - 1]) }
        for ((sx, sy) in seeds) if (sx in 0 until w && sy in 0 until h) { val i = sy * w + sx; push(i, src.px[i]) }
        while (qh < qt) {
            val i = q[qh++]; val x = i % w; val y = i / w; val p = src.px[i]
            fun visit(j: Int) { if (!mark[j] && j !in keep) { val c = src.px[j]; if ((c ushr 24) == 0) { mark[j] = true } else if (dist(c, p) <= tol && dist(c, origin[i]) <= tol * 2) { mark[j] = true; origin[j] = origin[i]; q[qt++] = j } } }
            if (x > 0) visit(i - 1); if (x < w - 1) visit(i + 1); if (y > 0) visit(i - w); if (y < h - 1) visit(i + w)
        }
        val out = src.copy(); var removed = 0
        for (i in 0 until w * h) if (mark[i] && (src.px[i] ushr 24) > 0) { out.px[i] = out.px[i] and 0xFFFFFF; removed++ }
        return out to removed.toFloat() / (w * h)
    }
}

/** Undo / redo of whole-image states (bounded; each entry is one finished stroke or operation). */
class EditHistory(start: Argb, private val limit: Int = 20, private val maxBytes: Long = DEFAULT_MAX_BYTES) {
    private val undo = ArrayDeque<Argb>(); private val redo = ArrayDeque<Argb>()
    var current: Argb = start.copy(); private set
    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()
    /** Pixels held by the history (current + undo + redo), 4 bytes each (X-GPQ-07 memory budget). */
    val bytes: Long get() = bytesOf(current) + undo.sumOf { bytesOf(it) } + redo.sumOf { bytesOf(it) }
    val undoSteps get() = undo.size
    fun push(next: Argb) {
        undo.addLast(current); current = next; redo.clear()
        // bounded by steps AND bytes: full-size copies of a 2048 × 2048 picture are 16 MB each; one undo step is always kept
        while (undo.size > limit || (bytes > maxBytes && undo.size > 1)) undo.removeFirst()
    }
    companion object {
        const val DEFAULT_MAX_BYTES = 64L * 1024 * 1024
        private fun bytesOf(a: Argb) = a.w.toLong() * a.h * 4
    }
    fun undo(): Boolean { val p = undo.removeLastOrNull() ?: return false; redo.addLast(current); current = p; return true }
    fun redo(): Boolean { val n = redo.removeLastOrNull() ?: return false; undo.addLast(current); current = n; return true }
}
