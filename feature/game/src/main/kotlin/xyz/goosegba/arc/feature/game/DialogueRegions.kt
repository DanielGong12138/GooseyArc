// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlin.math.abs

/** Finds compact text blocks on flat panels in the raw game frame. Coordinates are local to [AssistImage]. */
internal object DialogueRegions {
    fun detect(image: AssistImage): List<PxRect> {
        val w = image.width
        val h = image.height
        if (w !in 5..1024 || h !in 5..1024 || image.argb.size != w * h) return emptyList()
        return Scan(image).detect()
    }

    private fun luma(p: Int) = (3 * (p shr 16 and 255) + 6 * (p shr 8 and 255) + (p and 255)) / 10

    private class Scan(image: AssistImage) {
        private val w = image.width
        private val pixels = image.argb
        private val seen = BooleanArray(pixels.size)
        private val queue = IntArray(pixels.size)
        private var count = 0
        private val columns = IntArray(w)
        private val blocks = mutableListOf<PxRect>()

        private fun visit(i: Int, paper: Int) {
            if (!seen[i] && pixels[i] == paper) {
                seen[i] = true
                queue[count++] = i
            }
        }

        fun detect(): List<PxRect> {
            // Each connected background can have its own polarity, even within a single menu.
            for (start in pixels.indices) {
                if (seen[start]) continue
                val paper = pixels[start]
                count = 0
                visit(start, paper)
                var head = 0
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
                    if (x > 0) visit(i - 1, paper)
                    if (x + 1 < w) visit(i + 1, paper)
                    if (i >= w) visit(i - w, paper)
                    if (i + w < pixels.size) visit(i + w, paper)
                }
                if (right - left < 5 || bottom - top < 5) continue
                val area = (right - left) * (bottom - top)
                // Requiring 40% coverage bounds the total projected area to 2.5 frames.
                if (count == area || count * 5 < area * 2) continue
                project(PxRect(left, top, right, bottom), luma(paper))
                if (blocks.size >= 64) break
            }
            return blocks.sortedWith(compareBy<PxRect> { it.top }.thenBy { it.left }).take(12)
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
                blocks[i] = PxRect(maxOf(panel.left, b.left - 1), maxOf(panel.top, b.top - 1),
                    minOf(panel.right, b.right + 1), minOf(panel.bottom, b.bottom + 1))
            }
        }

        private fun splitLine(panel: PxRect, firstBlock: Int, top: Int, bottom: Int) {
            val height = bottom - top
            var left = panel.left
            var right = left
            var ink = 0
            var runs = 0
            for (x in panel.left..panel.right) {
                if (x < panel.right && columns[x] == 0) continue
                if (runs > 0 && (x == panel.right || x - right > height * 4 / 3)) {
                    val area = (right - left) * height
                    // Ignore isolated objects, solid bars and sparse noise.
                    if (runs in 2..100 && ink * 100 in area * 6..area * 70) {
                        addLine(firstBlock, PxRect(left, top, right, bottom))
                    }
                    ink = 0
                    runs = 0
                }
                if (x == panel.right) break
                if (runs == 0) left = x
                if (runs == 0 || right < x) runs++
                ink += columns[x]
                right = x + 1
            }
        }

        private fun addLine(firstBlock: Int, line: PxRect) {
            for (i in blocks.lastIndex downTo firstBlock) {
                val b = blocks[i]
                val overlap = minOf(line.right, b.right) - maxOf(line.left, b.left)
                // A compact dialogue often advances by 16 px for a 9 px glyph. Permit the
                // extra gap only on aligned wrapped text, never across separate panels.
                val gap = if (abs(b.left - line.left) <= 2 && b.width >= 6 * line.height)
                    line.height else maxOf(2, line.height * 2 / 3)
                if (line.top - b.bottom !in 1..gap) continue
                if (2 * overlap < minOf(b.width, line.width)) continue
                blocks[i] = PxRect(minOf(b.left, line.left), b.top, maxOf(b.right, line.right), line.bottom)
                return
            }
            if (blocks.size < 64) blocks.add(line)
        }
    }
}
