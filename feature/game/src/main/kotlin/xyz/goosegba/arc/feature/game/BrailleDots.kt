// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import java.nio.ByteBuffer
import kotlin.math.abs

/** Pixel-grid six-dot Braille. Dot numbers run down the left column, then down the right.
 * Bounds are local to the unscaled input. Language and contractions belong to the decoder. */
internal object BrailleDots {
    data class Line(val text: String, val bounds: PxRect)

    private data class Dot(val x: Int, val y: Int, val size: Int, val strength: Int)
    private data class Match(
        val line: Line, val score: Int, val dx: Int, val dy: Int, val step: Int, val size: Int,
        val paper: Int, val peak: Int, val placeholders: Boolean,
    )

    private var model: ByteBuffer? = null
    private val cache = linkedMapOf<ByteBuffer, Int>()
    private external fun classify(model: ByteBuffer, cells: ByteArray): IntArray?

    @Synchronized private fun infer(context: Context, tiles: List<ByteBuffer>): List<Int> {
        val weights = model ?: run {
            System.loadLibrary("ga_runtime")
            val bytes = context.assets.open("translation/braille.gam").use { it.readBytes() }
            require(bytes.size == 966228)
            ByteBuffer.allocateDirect(bytes.size).also { it.put(bytes); it.rewind(); model = it }
        }
        val missing = tiles.distinct().filterNot { cache.containsKey(it) }.take(16)
        if (missing.isNotEmpty()) {
            val input = ByteArray(1024 * missing.size)
            missing.forEachIndexed { i, t -> t.array().copyInto(input, i * 1024) }
            val scores = classify(weights, input) ?: return emptyList()
            if (cache.size + missing.size > 128) cache.clear()
            missing.forEachIndexed { i, t -> cache[t] = scores[i] }
        }
        return tiles.map { cache[it] ?: -1 }
    }

    /** Sample the source dot interiors on a fixed light canvas, independently of the predicted bits. */
    private fun tile(image: AssistImage, m: Match, i: Int): ByteBuffer {
        val out = ByteArray(1024) { 232.toByte() }
        for (column in 0..1) for (row in 0..2) {
            val x = m.line.bounds.left + i * m.step + column * m.dx
            val y = m.line.bounds.top + row * m.dy
            for (v in 0..2) for (u in 0..2) {
                val sx = x + (u + 1) * m.size / 4
                val sy = y + (v + 1) * m.size / 4
                if (sx >= image.width || sy >= image.height) continue
                val p = image.argb[sy * image.width + sx]
                val grey = (3 * (p shr 16 and 255) + 6 * (p shr 8 and 255) + (p and 255)) / 10
                val ink = (abs(grey - m.paper) * 209 / m.peak).coerceAtMost(209)
                out[(4 + row * 10 + v) * 32 + 7 + column * 15 + u] = (232 - ink).toByte()
            }
        }
        return ByteBuffer.wrap(out)
    }

    fun detect(image: AssistImage, context: Context): List<Line> {
        val matches = locate(image)
        val tiles = mutableListOf<ByteBuffer>()
        for (m in matches) if (!m.placeholders) {
            for ((i, c) in m.line.text.withIndex()) if (c.code != 0x2800) tiles += tile(image, m, i)
        }
        val results = if (tiles.isEmpty()) emptyList() else try {
            infer(context, tiles)
        } catch (_: Exception) {
            emptyList()
        } catch (_: UnsatisfiedLinkError) {
            emptyList()
        }
        var pos = 0
        return matches.mapNotNull { m ->
            var ok = true
            if (!m.placeholders) for (c in m.line.text) {
                if (c.code != 0x2800 && results.getOrNull(pos++) != c.code - 0x2800) ok = false
            }
            m.line.takeIf { ok }
        }
    }

    fun detect(image: AssistImage): List<Line> = locate(image).map { it.line }

    private fun locate(image: AssistImage): List<Match> {
        val w = image.width
        val h = image.height
        if (w !in 5..1024 || h !in 3..1024 || image.argb.size != w * h) return emptyList()
        val histogram = IntArray(256)
        val grey = ByteArray(image.argb.size) { i ->
            val p = image.argb[i]
            val v = (3 * (p shr 16 and 255) + 6 * (p shr 8 and 255) + (p and 255)) / 10
            histogram[v]++
            v.toByte()
        }
        val mask = BooleanArray(grey.size)
        val queue = IntArray(grey.size)
        val candidates = mutableListOf<Match>()
        // Try the most frequent flat backgrounds independently (light and dark panels can coexist).
        repeat(4) {
            val paper = histogram.indices.maxBy { histogram[it] }
            if (histogram[paper] * 100 < grey.size) return@repeat
            histogram.fill(0, maxOf(0, paper - 20), minOf(256, paper + 21))
            for (i in grey.indices) mask[i] = abs((grey[i].toInt() and 255) - paper) >= 36
            val dots = components(w, grey, paper, mask, queue)
            if (dots.size >= 4) rows(w, h, dots, paper, candidates)
        }
        val result = mutableListOf<Match>()
        for (m in candidates.sortedByDescending { it.score }) {
            val b = m.line.bounds
            if (result.none { it.line.bounds.intersects(b) }) result += m
            if (result.size == 12) break
        }
        return result.sortedWith(compareBy<Match> { it.line.bounds.top }.thenBy { it.line.bounds.left })
    }

    private fun PxRect.intersects(r: PxRect) =
        left < r.right && top < r.bottom && right > r.left && bottom > r.top

    // Eight-connected ink keeps the diagonal corners of a pixel circle in one component.
    private fun components(w: Int, grey: ByteArray, paper: Int, mask: BooleanArray, queue: IntArray): List<Dot> {
        val result = mutableListOf<Dot>()
        for (start in mask.indices) {
            if (!mask[start]) continue
            mask[start] = false
            queue[0] = start
            var head = 0
            var count = 1
            var left = w
            var right = 0
            val top = start / w
            var bottom = top
            while (head < count) {
                val i = queue[head++]
                val x = i % w
                left = minOf(left, x)
                right = maxOf(right, x + 1)
                bottom = maxOf(bottom, i / w + 1)
                for (row in i - w..i + w step w) {
                    if (row !in mask.indices) continue
                    for (j in row - minOf(x, 1)..row + minOf(w - 1 - x, 1)) {
                        if (mask[j]) {
                            mask[j] = false
                            queue[count++] = j
                        }
                    }
                }
            }
            val dx = right - left
            val dy = bottom - top
            val d = maxOf(dx, dy)
            if (d > 16 || abs(dx - dy) > d / 4 || count * 5 < dx * dy) continue
            val x = left + dx / 2
            val y = top + dy / 2
            // A hollow outline locates a possible dot, but its paper-coloured centre is inactive.
            val strength = abs((grey[y * w + x].toInt() and 255) - paper)
            result += Dot(x, y, d, strength)
            if (result.size > 1024) return emptyList()
        }
        return result
    }

    private fun rows(w: Int, h: Int, dots: List<Dot>, paper: Int, out: MutableList<Match>) {
        val groups = dots.groupBy { it.y }.toSortedMap().values.toList()
        for (i in 0 until groups.lastIndex) {
            val top = groups[i].first().y
            val dy = groups[i + 1].first().y - top
            if (dy !in 2..32) continue
            // Some lines use only dots 1, 2, 4 and 5. Demand more horizontal evidence then.
            val third = groups.getOrNull(i + 2)?.takeIf { it.first().y == top + 2 * dy }
            val line = (groups[i] + groups[i + 1] + third.orEmpty()).sortedBy { it.x }
            var begin = 0
            for (end in 1..line.size) {
                if (end < line.size && line[end].x - line[end - 1].x <= 10 * dy) continue
                if (end - begin >= 4) {
                    fit(w, h, line.subList(begin, end), top, dy, third != null, paper)?.let(out::add)
                }
                begin = end
            }
        }
    }

    private fun fit(w: Int, h: Int, dots: List<Dot>, top: Int, dy: Int, threeRows: Boolean, paper: Int): Match? {
        val d = dots.maxOf { it.size }
        val peak = dots.maxOf { it.strength }
        if (dy <= d || dy > 5 * d || peak < 60) return null
        val xs = dots.map { it.x }.distinct()
        if (xs.size < 3 || !threeRows && xs.size < 4) return null
        val dx = xs.zipWithNext { a, b -> b - a }.min()
        if (dx <= d || dx * 2 < dy || dx * 2 > 3 * dy) return null
        // On an integer pixel grid a complete pair gives the smallest column gap. All other
        // columns must agree on one advance, including when a word space has no ink at all.
        var best: Match? = null
        for (step in 2 * dx..4 * dx) {
            for (offset in intArrayOf(0, dx)) {
                val origin = xs.first() - offset
                val last = (xs.last() - origin) / step
                if (last !in 1..95 || !threeRows && last < 2) continue
                if (xs.any { val r = (it - origin) % step; r != 0 && r != dx }) continue
                val bits = IntArray(last + 1)
                var active = 0
                for (dot in dots) {
                    if (dot.strength * 2 < peak || dot.size * 2 <= d) continue
                    val x = dot.x - origin
                    val bit = (dot.y - top) / dy + if (x % step == 0) 0 else 3
                    bits[x / step] = bits[x / step] or (1 shl bit)
                    active++
                }
                val first = bits.indexOfFirst { it != 0 }
                val end = bits.indexOfLast { it != 0 }
                if (first < 0 || end <= first || active < 3) continue
                if (bits.none { it and 7 != 0 && it and 56 != 0 }) continue
                if (bits.all { it == 0 || it == bits[first] }) continue
                val left = origin + first * step - d / 2
                val right = origin + end * step + dx - d / 2 + d
                if (left < 0) continue
                val bounds = PxRect(left, maxOf(0, top - d / 2), minOf(w, right),
                    minOf(h, top + 2 * dy - d / 2 + d))
                val text = buildString {
                    for (j in first..end) append((0x2800 + bits[j]).toChar())
                }
                // A shorter pitch may also fit when inter-cell space is a multiple of dx.
                // Prefer complete pairs and fewer invented cells over a phase-shifted split.
                val score = dots.size * 10 + active + xs.size - bits.size * 2 -
                    bits.count { it == 0 } - (if (offset == 0) 0 else 1)
                val markers = active < dots.size
                if (markers && dots.size != bits.size * 6) continue
                if (best == null || score > best.score) {
                    best = Match(Line(text, bounds), score, dx, dy, step, d, paper, peak, markers)
                }
            }
        }
        return best
    }
}
