// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlin.math.abs

/** Finds compact text blocks on flat or dithered panels in the raw game frame. Coordinates are local to [AssistImage]. */
internal object DialogueRegions {
    private const val MAX_BLOCKS = 64
    private const val MAX_ROWS = 12
    private const val MAX_CHARS = 490

    private class Scratch(size: Int) {
        val seen = BooleanArray(size)
        val queue = IntArray(size)
    }

    // Live and one-shot scans run on separate workers. Retain only visited
    // flags and offsets, never a reference to a frame or its pixel values.
    private val scratch = ThreadLocal<Scratch>()

    fun detect(image: AssistImage): List<PxRect> {
        val w = image.width
        val h = image.height
        if (w !in 5..1024 || h !in 5..1024 || image.argb.size != w * h) return emptyList()
        val size = image.argb.size
        val work = scratch.get()?.takeIf { it.seen.size >= size }
            ?.also { it.seen.fill(false, 0, size) }
            ?: Scratch(size).also { scratch.set(it) }
        return Scan(image, work).detect()
    }

    private fun luma(p: Int) = (3 * (p shr 16 and 255) + 6 * (p shr 8 and 255) + (p and 255)) / 10

    private class Scan(image: AssistImage, work: Scratch) {
        private val w = image.width
        private val pixels = image.argb
        private val seen = work.seen
        private val queue = work.queue
        private var count = 0
        private val columns = IntArray(w)
        private val blocks = mutableListOf<PxRect>()
        private val rows = IntArray(MAX_BLOCKS)
        private val chars = IntArray(MAX_BLOCKS)

        private var tail = 0
        private var tolerance = 4
        private var textured = false
        private var fragmented = 0
        private var originalCount = 0

        private fun accepts(i: Int, paper: Int): Boolean {
            if (seen[i]) return false
            val c = pixels[i]
            // Compare to the original seed, so a gradient cannot bridge panels.
            return c == paper || (abs((c and 255) - (paper and 255)) <= tolerance &&
                abs((c shr 8 and 255) - (paper shr 8 and 255)) <= tolerance &&
                abs((c shr 16 and 255) - (paper shr 16 and 255)) <= tolerance)
        }

        // A 1024 x 1024 frame needs at most 20 bits for the first pixel and
        // 10 bits for run length minus one. Each run is queued exactly once.
        private fun consume(i: Int, paper: Int): Int {
            val row = i - i % w
            var a = i
            var b = i + 1
            while (a > row && accepts(a - 1, paper)) a--
            while (b < row + w && accepts(b, paper)) b++
            seen.fill(true, a, b)
            count += b - a
            queue[tail++] = a or ((b - a - 1) shl 20)
            return b
        }

        private fun adjacent(start: Int, end: Int, paper: Int) {
            var i = start
            while (i < end) i = if (accepts(i, paper)) consume(i, paper) else i + 1
        }

        fun detect(): List<PxRect> {
            scanPanels()
            // Dithered backgrounds break up into tiny islands. A flat footer can
            // still match on the first pass, suppressing the full-frame fallback.
            // Keep the precise pass intact and search only outside its results.
            if (textured && fragmented >= 128 && blocks.size < MAX_BLOCKS) {
                originalCount = blocks.size
                seen.fill(false, 0, pixels.size)
                for (b in blocks) for (y in b.top until b.bottom) {
                    seen.fill(true, y * w + b.left, y * w + b.right)
                }
                tolerance = 32
                scanPanels()
            }
            return blocks.distinct().sortedWith(compareBy<PxRect> { it.top }.thenBy { it.left })
        }

        private fun scanPanels() {
            // Each connected background can have its own polarity, even within a single menu.
            for (start in pixels.indices) {
                if (seen[start]) continue
                val paper = pixels[start]
                count = 0
                tail = 0
                consume(start, paper)
                var head = 0
                var left = w
                var right = 0
                val top = start / w
                var bottom = top
                while (head < tail) {
                    val run = queue[head++]
                    val i = run and 0xfffff
                    val end = i + (run ushr 20) + 1
                    val x = i % w
                    left = minOf(left, x)
                    right = maxOf(right, x + end - i)
                    bottom = maxOf(bottom, i / w + 1)
                    if (i >= w) adjacent(i - w, end - w, paper)
                    if (i + w < pixels.size) adjacent(i + w, end + w, paper)
                }
                if (count <= 64) {
                    fragmented += count
                    // A solid background with small contrasting glyphs doesn't
                    // need a second flood. Look for adjoining mid-tone shades.
                    if (!textured) {
                        val grey = luma(paper)
                        textured = (start % w != 0 && abs(grey - luma(pixels[start - 1])) in 5..32) ||
                            (start >= w && abs(grey - luma(pixels[start - w])) in 5..32)
                    }
                }
                if (right - left < 5 || bottom - top < 5) continue
                if (tolerance > 4 && right - left < 24) continue
                val area = (right - left) * (bottom - top)
                // Requiring 40% coverage bounds the total projected area to 2.5 frames.
                if (count == area || count * 5 < area * 2) continue
                // A stroke inside an already detected line can itself look like
                // a narrow panel with two bright/dark gaps. OCR the line once.
                val width = right - left
                val height = bottom - top
                if (blocks.any {
                        (width <= height || (height <= 10 && (width <= 10 || width <= 14 && it.width >= 3 * width))) &&
                            it.left < left && it.right > right && it.top < top && it.bottom > bottom
                    }) continue
                project(PxRect(left, top, right, bottom), luma(paper))
                if (blocks.size >= MAX_BLOCKS) break
            }
        }

        private fun project(panel: PxRect, grey: Int) {
            val firstBlock = blocks.size
            var top = panel.top
            columns.fill(0, panel.left, panel.right)
            for (y in panel.top..panel.bottom) {
                var occupied = false
                if (y < panel.bottom) {
                    for (x in panel.left until panel.right) {
                        if (abs(luma(pixels[y * w + x]) - grey) >= 72) {
                            columns[x]++
                            occupied = true
                        }
                    }
                }
                if (occupied) continue
                if (y - top in 5..54) splitLine(panel, firstBlock, top, y)
                if (y > top) columns.fill(0, panel.left, panel.right)
                top = y + 1
            }
            // Leave a one-pixel margin for the recognizer, without including an adjacent border.
            for (i in firstBlock until blocks.size) {
                val b = blocks[i]
                val bottom = includeTail(b, panel, grey)
                blocks[i] = PxRect(maxOf(panel.left, b.left - 1), maxOf(panel.top, b.top - 1),
                    minOf(panel.right, b.right + 1), minOf(panel.bottom, bottom + 1))
            }
        }

        // Hinting can leave a faint scanline between a glyph and its last
        // two rows. Keep the actual pixels for joinDots and the font matcher
        // only if both rows continue the same stroke, with no adjoining line.
        private fun includeTail(b: PxRect, panel: PxRect, grey: Int): Int {
            val y = b.bottom
            if (y + 3 > panel.bottom) return y
            fun delta(x: Int, dy: Int) = luma(pixels[(y + dy) * w + x]) - grey
            fun connected(x: Int, dy: Int, sign: Int): Boolean =
                (maxOf(b.left, x - 1)..minOf(b.right - 1, x + 1)).any { sign * delta(it, dy) >= 72 }
            var tail = false
            for (x in b.left until b.right) {
                val stroke = delta(x, 1)
                if (abs(stroke) < 72) continue
                val sign = if (stroke < 0) -1 else 1
                if (sign * delta(x, 0) <= tolerance || sign * delta(x, -1) < 72 ||
                    !connected(x, 2, sign)) return y
                tail = true
            }
            if (!tail) return y
            for (x in b.left until b.right) {
                if (y + 3 < panel.bottom && abs(delta(x, 3)) >= 72) return y
                val stroke = delta(x, 2)
                if (abs(stroke) >= 72 && !connected(x, 1, if (stroke < 0) -1 else 1)) return y
            }
            return y + 3
        }

        private fun splitLine(panel: PxRect, firstBlock: Int, top: Int, bottom: Int) {
            val height = bottom - top
            var left = panel.left
            var right = left
            var ink = 0
            var runs = 0
            var spaces = 0
            // Two narrow glyphs on either side of a space leave both of
            // their side bearings empty, even in a fixed-pitch dialogue.
            fun narrowGap(x: Int): Boolean {
                if (x - right > height * 5 / 3) return false
                val look = 1..(height / 3)
                return look.any { right - 1 - it < left || columns[right - 1 - it] == 0 } &&
                    look.any { x + it >= panel.right || columns[x + it] == 0 }
            }
            for (x in panel.left..panel.right) {
                if (x < panel.right && columns[x] == 0) continue
                if (runs > 0 && (x == panel.right || (x - right > height * 4 / 3 && !narrowGap(x)))) {
                    val area = (right - left) * height
                    // Ignore isolated objects, solid bars and sparse noise.
                    val plausible = tolerance == 4 || (runs >= 3 && right - left >= height * 2)
                    if (plausible && runs in 2..100 && ink * 100 in area * 6..area * 70) {
                        addLine(firstBlock, PxRect(left, top, right, bottom), runs + spaces)
                    }
                    ink = 0
                    runs = 0
                    spaces = 0
                }
                if (x == panel.right) break
                // A single detached speck above and to the left of an otherwise
                // substantial word can join its first row. Keep aligned dots,
                // final punctuation and small fonts intact.
                if (tolerance > 4 && runs == 1 && ink == 1 && height >= 10 &&
                    x - right >= 3 && abs(luma(pixels[top * w + left]) - luma(pixels[top * w + x])) >= 72) {
                    runs = 0
                    ink = 0
                }
                if (runs == 0) left = x
                else if ((x - right) * 2 >= height) spaces++
                if (runs == 0 || right < x) runs++
                ink += columns[x]
                right = x + 1
            }
        }

        private fun addLine(firstBlock: Int, line: PxRect, length: Int) {
            // Projection reads the rectangular extent, including holes in the flood.
            for (i in 0 until originalCount) {
                val b = blocks[i]
                if (line.left < b.right && line.right > b.left && line.top < b.bottom && line.bottom > b.top) return
            }
            for (i in blocks.lastIndex downTo firstBlock) {
                val b = blocks[i]
                val overlap = minOf(line.right, b.right) - maxOf(line.left, b.left)
                // A compact dialogue often advances by 16 px for a 9 px glyph. Permit the
                // extra gap only on aligned wrapped text, never across separate panels.
                val gap = if (abs(b.left - line.left) <= 2 && b.width >= 6 * line.height)
                    line.height else maxOf(2, line.height * 2 / 3)
                if (line.top - b.bottom !in 1..gap) continue
                if (2 * overlap < minOf(b.width, line.width)) continue
                // Split only between rows. Ink runs and word gaps estimate the
                // text length before OCR, with some room for touching letters.
                if (rows[i] >= MAX_ROWS || chars[i] + 1 + length > MAX_CHARS) break
                rows[i]++
                chars[i] += 1 + length
                blocks[i] = PxRect(minOf(b.left, line.left), b.top, maxOf(b.right, line.right), line.bottom)
                return
            }
            if (blocks.size == MAX_BLOCKS) return
            rows[blocks.size] = 1
            chars[blocks.size] = length
            blocks.add(line)
        }
    }
}
