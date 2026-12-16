// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Locale
import kotlin.math.abs

/** High contrast, separated glyphs only. No bundled font, vocabulary or downloaded model. */
object GlyphReader {
    internal data class Shape(val a: Long, val b: Long, val w: Int, val h: Int, val detail: Int = 0) {
        fun distance(other: Shape, limit: Int = Int.MAX_VALUE): Int {
            val mismatch = java.lang.Long.bitCount(a xor other.a) + java.lang.Long.bitCount(b xor other.b)
            if (mismatch >= limit) return mismatch
            return mismatch + 36 * abs(w * other.h - h * other.w) / maxOf(w * other.h, h * other.w)
        }
    }

    // Atlas preparation can rasterise thousands of glyphs at the same
    // width. Sample the same ten pixel centres without dividing per pixel.
    private val sampleColumns = Array(65) { width -> IntArray(10) { (2 * it + 1) * width / 20 } }

    internal fun shape(ink: BooleanArray, stride: Int, x0: Int, x1: Int, y0: Int, y1: Int, full: Boolean = false): Shape? =
        bounds(stride, x0, x1, y0, y1, full) { ink[it] }

    // ALPHA_8 is unsigned. A signed byte below zero is coverage 128..255.
    internal fun coverageShape(coverage: ByteArray, stride: Int, x0: Int, x1: Int, y0: Int, y1: Int,
        full: Boolean = false): Shape? = bounds(stride, x0, x1, y0, y1, full) { coverage[it] < 0 }

    private inline fun bounds(stride: Int, x0: Int, x1: Int, y0: Int, y1: Int, full: Boolean,
        inkAt: (Int) -> Boolean): Shape? {
        var l = x1
        var r = x0
        var t = y1
        var b = y0
        for (y in y0 until y1) {
            val base = y * stride
            var first = x0
            while (first < x1 && !inkAt(base + first)) first++
            if (first >= x1) continue
            var last = x1 - 1
            while (last > first && !inkAt(base + last)) last--
            l = minOf(l, first)
            r = maxOf(r, last)
            t = minOf(t, y)
            b = y
        }
        if (l >= x1) return null
        return sample(stride, l, r, t, b, full, inkAt)
    }

    internal fun sampleShape(ink: BooleanArray, stride: Int, l: Int, r: Int, t: Int, b: Int, full: Boolean): Shape =
        sample(stride, l, r, t, b, full) { ink[it] }

    private inline fun sample(stride: Int, l: Int, r: Int, t: Int, b: Int, full: Boolean,
        inkAt: (Int) -> Boolean): Shape {
        val width = r - l + 1
        val height = b - t + 1
        val columns = sampleColumns.getOrNull(width) ?: IntArray(10) { (2 * it + 1) * width / 20 }
        var top = 0L
        var bottom = 0L
        for (row in 0 until 12) {
            val base = (t + (2 * row + 1) * height / 24) * stride + l
            var bits = 0
            for (i in columns.indices) if (inkAt(base + columns[i])) bits = bits or (1 shl i)
            if (row < 6) top = top or (bits.toLong() shl (10 * row))
            else bottom = bottom or (bits.toLong() shl (10 * (row - 6)))
        }
        // Wide glyphs can differ only by a stroke between the 10 sampled
        // columns. Retain a fingerprint of every original pixel for exact
        // lookup. Approximate matching still uses the scale-independent bits.
        var detail = 0
        if (full) for (y in t..b) for (x in l..r) {
            detail = detail * 31 + if (inkAt(y * stride + x)) 1 else 0
        }
        return Shape(top, bottom, width, height, detail)
    }

    // Original uppercase grid for low-resolution dialogue. Each row holds five pixels.
    private val capitals by lazy {
        listOf(
            intArrayOf(14, 17, 17, 31, 17, 17, 17),
            intArrayOf(30, 17, 17, 30, 17, 17, 30),
            intArrayOf(15, 16, 16, 16, 16, 16, 15),
            intArrayOf(30, 17, 17, 17, 17, 17, 30),
            intArrayOf(31, 16, 16, 30, 16, 16, 31),
            intArrayOf(31, 16, 16, 30, 16, 16, 16),
            intArrayOf(15, 16, 16, 19, 17, 17, 15),
            intArrayOf(17, 17, 17, 31, 17, 17, 17),
            intArrayOf(31, 4, 4, 4, 4, 4, 31),
            intArrayOf(7, 2, 2, 2, 2, 18, 12),
            intArrayOf(17, 18, 20, 24, 20, 18, 17),
            intArrayOf(16, 16, 16, 16, 16, 16, 31),
            intArrayOf(17, 27, 21, 21, 17, 17, 17),
            intArrayOf(17, 25, 25, 21, 19, 19, 17),
            intArrayOf(14, 17, 17, 17, 17, 17, 14),
            intArrayOf(30, 17, 17, 30, 16, 16, 16),
            intArrayOf(14, 17, 17, 17, 21, 18, 13),
            intArrayOf(30, 17, 17, 30, 20, 18, 17),
            intArrayOf(15, 16, 16, 14, 1, 1, 30),
            intArrayOf(31, 4, 4, 4, 4, 4, 4),
            intArrayOf(17, 17, 17, 17, 17, 17, 14),
            intArrayOf(17, 17, 17, 17, 17, 10, 4),
            intArrayOf(17, 17, 17, 21, 21, 27, 17),
            intArrayOf(17, 17, 10, 4, 10, 17, 17),
            intArrayOf(17, 17, 10, 4, 4, 4, 4),
            intArrayOf(31, 1, 2, 4, 8, 16, 31),
        )
    }

    private val pixelLetters by lazy {
        capitals.map { glyph ->
            val mask = BooleanArray(35) { glyph[it / 5] and (16 shr (it % 5)) != 0 }
            requireNotNull(shape(mask, 5, 0, 5, 0, 7))
        }
    }

    internal fun spans(length: Int, occupied: (Int) -> Boolean): List<IntRange> {
        val result = mutableListOf<IntRange>()
        var start = -1
        for (i in 0..length) {
            if (i < length && occupied(i)) {
                if (start < 0) start = i
            } else if (start >= 0) {
                result.add(start until i)
                start = -1
            }
        }
        return result
    }

    private data class Letter(val shape: Shape, val space: Boolean, var score: Int = 26, var value: Char = '�')

    // One recognition worker owns the cache. Store only system-font signatures,
    // never the player's pixels or text. A first pass can stop at any page.
    internal data class Page(val source: String, val face: Int, val px: Int, val aa: Boolean, val first: Int, val last: Int)
    internal class TemplateCache(private val capacity: Int) {
        private val entries = LinkedHashMap<Page, Array<Shape?>>(32, .75f, true)

        fun get(page: Page, draw: () -> Array<Shape?>): Array<Shape?> {
            entries[page]?.let { return it }
            val shapes = draw()
            if (entries.size == capacity) entries.remove(entries.keys.first())
            entries[page] = shapes
            return shapes
        }
    }
    // 64 characters per page. One full CJK search at three sizes, with
    // and without antialiasing, fits without retaining every font.
    private val templates = TemplateCache(2304)

    // One bitmap read per 64 glyphs. Keep the old baseline and crop per cell
    // so padding between glyphs never participates in shape matching.
    private class Rasterizer(source: String, maxPx: Int) {
        private val stride = maxPx + 18
        // The fallback compares coverage only. Keep the per-glyph clip and
        // baseline, but avoid four-channel readback and a second mask pass.
        val bitmap = Bitmap.createBitmap(stride * 64, 96, Bitmap.Config.ALPHA_8)
        private val coverage = java.nio.ByteBuffer.allocate(bitmap.byteCount)
        // Typeface and locale determine glyph availability, not the sampled
        // size or antialiasing. Bound these probe results to one search.
        private val supported = HashMap<Pair<Int, Int>, BooleanArray>()
        private val canvas = Canvas(bitmap)
        private val paint = Paint().apply {
            color = Color.WHITE
            textLocale = Locale.forLanguageTag(source)
        }

        fun render(page: Page, face: Typeface): Array<Shape?> {
            paint.typeface = face
            paint.textSize = page.px.toFloat()
            paint.isAntiAlias = page.aa
            val count = page.last - page.first + 1
            val height = minOf(96, page.px + 25)
            val present = supported.getOrPut(page.face to page.first) {
                BooleanArray(count) { paint.hasGlyph((page.first + it).toChar().toString()) }
            }
            bitmap.eraseColor(Color.TRANSPARENT)
            for (i in 0 until count) {
                if (!present[i]) continue
                val text = (page.first + i).toChar().toString()
                val x = i * stride
                canvas.save()
                canvas.clipRect(x, 0, x + page.px + 10, 96)
                canvas.drawText(text, x + 3f, 75f, paint)
                canvas.restore()
            }
            coverage.rewind()
            bitmap.copyPixelsToBuffer(coverage)
            val bytes = coverage.array()
            val pitch = bitmap.rowBytes
            return Array(count) { i ->
                val x = i * stride
                if (present[i]) coverageShape(bytes, pitch, x, x + page.px + 10, 96 - height, 96) else null
            }
        }
    }

    // Exercise the same mask and region readers on the built-in alphabet once
    // off the render thread. No game capture, recognised phrase or cached translation.
    private val compactReaderReady by lazy {
        // Size the thread-local flood-fill queues for a whole handheld frame.
        val width = 240
        val height = 160
        val data = IntArray(width * height) { -1 }
        for ((i, glyph) in capitals.withIndex()) {
            for ((y, row) in glyph.withIndex()) for (x in 0..4) {
                if ((row and (16 shr x)) != 0) data[(y + 4) * width + i * 6 + x + 2] = 0xff000000.toInt()
            }
        }
        val grid = AssistImage(width, height, data)
        DialogueRegions.detect(grid)
        BrailleDots.detect(grid)
        LiveInk.detect(grid, PxRect(0, 0, width, height))
        compact(grid, GameLanguage.AUTO)
        Unit
    }

    internal fun prepareCompact() = compactReaderReady

    // Compact bitmap dialogue has a baseline and dot pattern that system fonts
    // do not preserve. Resolve it before spending a frame rasterising menu fonts.
    internal fun compact(image: AssistImage, source: String): String? =
        compactMask(image, source)?.let { compact(it, source) }

    // The wrapper distinguishes low contrast (bits == null) from a skipped pass.
    // Never cache by image identity. A new frame may reuse the same pixel buffer.
    internal class PreparedMask(val image: AssistImage) {
        val bits = mask(image)
    }

    internal fun compactMask(image: AssistImage, source: String): PreparedMask? {
        if (source != GameLanguage.AUTO && source != "ja" && source != "en" && source != "es" && source != "fr" && source != "de") return null
        val w = image.width
        val h = image.height
        if (w !in 4..1024 || h !in 6..1024 || w * h != image.argb.size) return null
        return PreparedMask(image)
    }

    internal fun compact(prepared: PreparedMask, source: String): String? {
        val mask = prepared.bits ?: return null
        val w = prepared.image.width
        val h = prepared.image.height
        val rows = spans(h) { y -> (0 until w).any { mask[y * w + it] } }
        if (rows.size !in 1..12) return null
        val text = SmallLatin.read(mask, w, rows, capitals) ?: return null
        return text.takeIf { source != "ja" || GameEnglish.source(it, source) == "en" }
    }

    internal fun mask(image: AssistImage): BooleanArray? = thresholdMask(image, 0)

    internal fun thresholdMask(image: AssistImage, adjustment: Int): BooleanArray? {
        require(adjustment in -6..6)
        val grey = ByteArray(image.argb.size)
        val histogram = IntArray(256)
        var low = 255
        var high = 0
        for (i in grey.indices) {
            val p = image.argb[i]
            val luma = ((p shr 16 and 255) * 3 + (p shr 8 and 255) * 6 + (p and 255)) / 10
            grey[i] = luma.toByte()
            histogram[luma]++
            low = minOf(low, luma)
            high = maxOf(high, luma)
        }
        if (high - low < 72) return null
        val mid = (low + high) / 2
        var bright = 0
        for (value in mid + 1..high) bright += histogram[value]
        val light = bright < grey.size / 2
        val cutoff = mid + adjustment
        return BooleanArray(grey.size) { ((grey[it].toInt() and 255) > cutoff) == light }
    }

    // An empty column can split a W, and a dot changes meaning at the
    // baseline. Keep the entire cell (including side bearings) and require
    // one advance, one baseline and one scale for the whole line.
    private val monoCharacters = (33..126).map { it.toChar() }.joinToString("") +
        "¡¿ÄÖÜäöüßÀÂÆÇÉÈÊËÎÏÔŒÙÛŸàâæçéèêëîïôœùûÿÁÍÑÓÚáíñóú€£¥¢₩"

    // Letter advances in a proportional UI font vary even within one word.
    // Build only from the device's own font, retaining side bearings and baseline.
    private data class Face(val px: Int, val family: Int, val smooth: Boolean, val light: Boolean)
    // Accents and punctuation tails can fall entirely below the threshold
    // on small hinted text. Compare the coverage at the real baseline rather
    // than summing the ink, which confuses darker stems with extra strokes.
    internal fun coverageError(
        reference: ByteArray, pixels: ByteArray, stride: Int, x: Int, row: IntRange, shift: Int,
    ): Int {
        val top = maxOf(-2, -row.first, -shift)
        val end = minOf(row.count() + 2, pixels.size / stride - row.first, 32 - shift)
        var error = 0
        val width = reference.size / 32
        for (dy in top until end) {
            val a = (row.first + dy) * stride + x
            val b = (shift + dy) * width
            for (dx in 0 until width) {
                error += abs((pixels[a + dx].toInt() and 255) - (reference[b + dx].toInt() and 255))
            }
        }
        return error
    }

    private class ProportionalFont(face: Face) {
        private class Cell(val token: String, val bearing: Int, val advance: Int, val ink: IntArray, val tones: ByteArray)
        private val letters = ArrayList<Cell>()
        private val space: Int
        init {
            val paint = Paint().apply {
                isAntiAlias = face.smooth
                textSize = face.px.toFloat()
                typeface = when (face.family) {
                    0 -> Typeface.DEFAULT
                    1 -> Typeface.DEFAULT_BOLD
                    else -> Typeface.SERIF
                }
                color = if (face.light) Color.WHITE else Color.BLACK
            }
            space = paint.measureText(" ").toInt().coerceAtLeast(2)
            // Android may shape these sequences as a single ligature.
            val chars = (monoCharacters + "’‘“”…–—").map(Char::toString) + listOf("fi", "fl", "ff", "ffi", "ffl")
            val step = face.px + face.px / 2 + 8
            val width = chars.size * step
            val b = Bitmap.createBitmap(width, 32, Bitmap.Config.ARGB_8888)
            try {
                b.eraseColor(if (face.light) Color.BLACK else Color.WHITE)
                val canvas = Canvas(b)
                for (i in chars.indices) canvas.drawText(chars[i], i * step + 3f, 24f, paint)
                val argb = IntArray(width * 32)
                b.getPixels(argb, 0, width, 0, 0, width, 32)
                for (i in chars.indices) {
                    val ink = IntArray(step)
                    for (dx in ink.indices) {
                        var col = 0
                        for (y in 0..31) {
                            val tone = argb[y * width + i * step + dx] shr 8 and 255
                            if ((tone >= 128) == face.light) col = col or (1 shl y)
                        }
                        ink[dx] = col
                    }
                    val left = ink.indexOfFirst { it != 0 }
                    if (left < 0) continue
                    val right = ink.indexOfLast { it != 0 } + 1
                    val adv = paint.measureText(chars[i]).toInt()
                    val tones = ByteArray(32 * (right - left))
                    var k = 0
                    for (y in 0..31) for (dx in left until right) {
                        val tone = argb[y * width + i * step + dx] shr 8 and 255
                        tones[k++] = (if (face.light) tone else 255 - tone).toByte()
                    }
                    letters.add(Cell(chars[i], left - 3, adv, ink.copyOfRange(left, right), tones))
                }
            } finally { b.recycle() }
        }

        // A stroke may be the start of a wider glyph. Carry the cheapest
        // path to every ink boundary instead of committing to the first match.
        fun line(cols: IntArray, row: IntRange, tones: ByteArray): String? {
            val h = row.count()
            val start = cols.indexOfFirst { it != 0 }
            val end = cols.indexOfLast { it != 0 } + 1
            if (start < 0 || end - start < 5) return null
            var best = Int.MAX_VALUE
            var result: String? = null
            val score = IntArray(end + 1)
            val prev = IntArray(end + 1)
            val pen = IntArray(end + 1)
            val toneError = IntArray(end + 1)
            val chars = Array(end + 1) { "" }
            val spaced = BooleanArray(end + 1)
            for (shift in maxOf(0, 23 - h)..30 - h) {
                score.fill(Int.MAX_VALUE)
                score[start] = 0
                for (x in start until end) {
                    if (score[x] >= best) continue
                    cell@ for (glyph in letters) {
                        val stop = x + glyph.ink.size
                        if (stop > end) continue
                        val origin = x - glyph.bearing
                        val gap = if (x == start) 0 else origin - pen[x]
                        val blank = gap * 2 > space
                        val spacing = abs(gap - if (blank) space else 0)
                        if (spacing > 1) continue
                        var errors = 0
                        for (i in glyph.ink.indices) {
                            errors += Integer.bitCount((cols[x + i] shl shift) xor glyph.ink[i])
                            if (errors > 2) continue@cell
                        }
                        var next = stop
                        while (next < end && cols[next] == 0) next++
                        val cost = score[x] + errors * 4 + spacing
                        if (cost > score[next] || cost >= best) continue
                        // Thin stems such as capital I and lowercase l can
                        // have equal binary masks. Prefer the measured coverage.
                        val mismatch = toneError[x] + coverageError(glyph.tones, tones, cols.size, x, row, shift)
                        if (cost == score[next]) {
                            if (mismatch > toneError[next]) continue
                            if (mismatch == toneError[next] &&
                                !(glyph.token == "l" && chars[next] == "I" && x > start && chars[x].last().isLowerCase())) continue
                        }
                        toneError[next] = mismatch
                        score[next] = cost
                        prev[next] = x
                        chars[next] = glyph.token
                        spaced[next] = blank
                        pen[next] = origin + glyph.advance
                    }
                }
                if (score[end] >= best) continue
                val reversed = StringBuilder()
                var pos = end
                while (pos > start) {
                    val token = chars[pos]
                    for (i in token.lastIndex downTo 0) reversed.append(token[i])
                    if (spaced[pos]) reversed.append(' ')
                    pos = prev[pos]
                }
                if (reversed.count(Char::isLetter) < 2 || score[end] > reversed.length * 3) continue
                result = reversed.reverse().toString()
                best = score[end]
                if (best == 0) break
            }
            return result
        }
    }

    private val proportionalFonts = LinkedHashMap<Face, ProportionalFont>(16, .75f, true)
    private fun fontFor(key: Face): ProportionalFont = proportionalFonts.getOrPut(key) {
        if (proportionalFonts.size >= 24) proportionalFonts.remove(proportionalFonts.keys.first())
        ProportionalFont(key)
    }

    private fun proportional(
        sizes: List<Int>, rows: List<IntRange>, cols: List<IntArray>, light: Boolean, image: AssistImage,
        residentOnly: Boolean = false,
    ): String? {
        // Two-tone bitmaps and antialiased UI text are common. Leave multitone
        // console shadows to the masked line recognizer.
        val colors = IntArray(8)
        var n = 0
        for (c in image.argb) {
            if ((0 until n).none { colors[it] == c }) colors[n++] = c
            if (n == colors.size) break
        }
        if (n in 3..7) return null
        val low = image.argb.minOf { it shr 8 and 255 }
        val high = image.argb.maxOf { it shr 8 and 255 }
        val scale = (high - low).coerceAtLeast(1)
        val tones = ByteArray(image.argb.size) { i ->
            val value = image.argb[i] shr 8 and 255
            (((if (light) value - low else high - value) * 255) / scale).toByte()
        }
        val tallest = rows.maxOf { it.count() }
        // A line of lowercase text can occupy only the font's x-height.
        val ordered = sizes.sortedBy { minOf(abs(3 * it - 4 * tallest),
            abs(3 * it - 6 * tallest) + 2, abs(3 * it - 3 * tallest - 3) + 1) }
        for (px in ordered.take(7)) candidate@ for (family in 0..2) {
            val key = Face(px, family, n > 2, light)
            val font = if (residentOnly) proportionalFonts[key] ?: continue@candidate else fontFor(key)
            val lines = mutableListOf<String>()
            for (i in rows.indices) lines.add(font.line(cols[i], rows[i], tones) ?: continue@candidate)
            return lines.joinToString("\n")
        }
        return null
    }

    private class MonoFont(px: Int, lightInk: Boolean) {
        private val advance: Int
        private val glyphs: Array<IntArray>
        private val tones: Array<ByteArray>
        private val byInk: Array<IntArray>

        init {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.MONOSPACE
                color = if (lightInk) Color.WHITE else Color.BLACK
                textSize = px.toFloat()
            }
            advance = paint.measureText("M").toInt()
            glyphs = Array(monoCharacters.length) { IntArray(advance) }
            tones = Array(monoCharacters.length) { ByteArray(32 * advance) }
            val width = glyphs.size * advance * 2
            val bitmap = Bitmap.createBitmap(width, 32, Bitmap.Config.ARGB_8888)
            try {
                // Android applies polarity-dependent coverage to hinted strokes.
                bitmap.eraseColor(if (lightInk) Color.BLACK else Color.WHITE)
                // Even the system monospace face can hint a punctuation mark
                // one pixel narrower at small sizes. Never shift the rest of the atlas.
                val canvas = Canvas(bitmap)
                for (i in monoCharacters.indices) {
                    canvas.drawText(monoCharacters, i, i + 1, (i * advance * 2).toFloat(), 24f, paint)
                }
                val pixels = IntArray(width * 32)
                bitmap.getPixels(pixels, 0, width, 0, 0, width, 32)
                for (i in pixels.indices) {
                    val x = i % width
                    if (x / advance % 2 != 0) continue
                    val index = x / advance / 2
                    val value = Color.green(pixels[i])
                    tones[index][(i / width) * advance + x % advance] = value.toByte()
                    if ((value >= 128) != lightInk) continue
                    val cell = glyphs[index]
                    cell[x % advance] = cell[x % advance] or (1 shl (i / width))
                }
            } finally { bitmap.recycle() }
            // The XOR distance is at least the difference in ink counts.
            // Keep every possible winner and the original tie-breaking order.
            val buckets = Array(advance * 32 + 1) { mutableListOf<Int>() }
            for (i in glyphs.indices) {
                val ink = glyphs[i].sumOf { Integer.bitCount(it) }
                for (n in maxOf(ink - 2, 0)..minOf(ink + 2, buckets.lastIndex)) buckets[n].add(i)
            }
            byInk = Array(buckets.size) { buckets[it].toIntArray() }
        }

        // Distinct hinted glyphs can have identical binary masks. Resolve
        // ties from antialias coverage, independent of the word or language.
        private fun distance(i: Int, x: Int, shift: Int, row: IntRange, image: AssistImage): Int {
            val tone = tones[i]
            var error = 0
            for (y in row) for (dx in 0 until advance) {
                if (x + dx !in 0 until image.width) continue
                val c = image.argb[y * image.width + x + dx]
                val actual = (3 * Color.red(c) + 6 * Color.green(c) + Color.blue(c)) / 10
                val expected = tone[(y - row.first + shift) * advance + dx].toInt() and 255
                val delta = actual - expected
                error += delta * delta
            }
            return error
        }

        fun read(columns: IntArray, row: IntRange, image: AssistImage): String? {
            val height = row.count()
            val left = columns.indexOfFirst { it != 0 }
            val right = columns.indexOfLast { it != 0 }
            if (right - left < 2 * advance || right - left > 100 * advance) return null
            val cell = IntArray(advance)
            var best = Int.MAX_VALUE
            var result: String? = null
            // Keep every shifted sample inside the 32-bit cell (baseline 24).
            for (descender in maxOf(0, height - 24)..minOf(7, advance / 2)) {
                val shift = 24 - height + descender
                candidate@ for (start in left downTo left - advance + 1) {
                    val text = StringBuilder()
                    var cost = 0
                    for (x in start..right step advance) {
                        var ink = 0
                        for (dx in cell.indices) {
                            val column = columns.getOrElse(x + dx) { 0 }
                            cell[dx] = column shl shift
                            ink += Integer.bitCount(cell[dx])
                        }
                        if (ink == 0) {
                            text.append(' ')
                            continue
                        }
                        var least = 3
                        var index = -1
                        glyph@ for (i in byInk[ink]) {
                            val glyph = glyphs[i]
                            var error = 0
                            for (j in cell.indices) {
                                error += Integer.bitCount(cell[j] xor glyph[j])
                                if (error > least || error >= 3) continue@glyph
                            }
                            if (error == least && distance(i, x, shift, row, image) >=
                                distance(index, x, shift, row, image)) continue
                            least = error
                            index = i
                        }
                        // Only tolerate threshold rounding along antialiased edges.
                        cost += least
                        if (index < 0 || cost >= best) continue@candidate
                        text.append(monoCharacters[index])
                    }
                    if (cost > text.length || text.count { it.isLetter() } < 2) continue
                    if (cost == 0) return text.toString()
                    best = cost
                    result = text.toString()
                }
            }
            return result
        }
    }

    // Hinting can leave a single empty scanline above the base of a
    // descender or just under a dot. Never join two complete text rows.
    internal fun joinDots(bands: List<IntRange>): List<IntRange> {
        val lines = mutableListOf<IntRange>()
        for (band in bands) {
            val last = lines.lastOrNull()
            if (last != null && band.first == last.last + 2 && (band.count() <= 2 || last.count() <= 2)) {
                lines[lines.lastIndex] = last.first..band.last
            } else lines.add(band)
        }
        return lines
    }

    // A capital accent at the top and a descender elsewhere can make a row
    // taller than its font size. Use the lower median to try body text first,
    // while keeping enough headroom for those marks even on a single row.
    internal fun monoSizes(rows: List<IntRange>): List<Int> {
        if (rows.size !in 1..12) return emptyList()
        val heights = rows.map { it.count() }.sorted()
        val tallest = heights.last()
        if (heights.first() < 5 || tallest > 30) return emptyList()
        val body = heights[(heights.size - 1) / 2]
        return (maxOf(9, tallest * 4 / 5)..minOf(24, tallest * 2 + 1))
            .sortedBy { abs(it * 4 - body * 5) }
    }

    private val monoFonts = mutableMapOf<Int, MonoFont>()
    // A dense grid of stacked strokes is not typical of the supported
    // Latin faces. Only skip their search after trying exact wide glyphs.
    // A few accents, serif stems or punctuation must not trip this shortcut.
    internal fun denseStrokes(columns: List<IntArray>): Boolean {
        var ink = 0
        var complex = 0
        var dense = 0
        for (line in columns) for (col in line) {
            if (col == 0) continue
            ink++
            val runs = Integer.bitCount(col and (col ushr 1).inv())
            if (runs >= 4) complex++
            if (runs >= 5) dense++
        }
        return ink >= 40 && dense >= 4 && dense * 32 >= ink && complex * 8 >= ink
    }

    internal fun primeMono(px: Int) {
        monoFonts.getOrPut(-px) { MonoFont(px, lightInk = false) }
    }

    // Share the existing font worker and bounded cache. No game pixels, OCR
    // results or translations are needed to rasterize Android's local faces.
    internal suspend fun prepareProportional(sizes: IntArray) {
        for (px in sizes) for (smooth in listOf(true, false)) for (family in 0..2) {
            yield()
            fontFor(Face(px, family, smooth, light = false))
        }
    }

    internal suspend fun monospace(image: AssistImage, source: String): String? =
        withContext(fontWorker) { mask(image)?.let { monospace(image, source, it) } }

    internal suspend fun monospace(
        image: AssistImage, source: String, mask: BooleanArray,
    ): String? = withContext(fontWorker) {
        val w = image.width
        val h = image.height
        if (w !in 12..1024 || h !in 7..1024 || w * h != image.argb.size) return@withContext null
        val raw = spans(h) { y -> (0 until w).any { mask[y * w + it] } }
        val rows = joinDots(raw)
        // A Latin label and East Asian body text can share one panel. Try
        // resident exact matches before drawing Latin fonts for the whole page.
        if (source == GameLanguage.AUTO && rows.size in 2..12) {
            val wide = WideGlyphs.residentRows(image, mask, rows)
            if (wide != null) {
                // A uniform, entirely exact page has already been read on
                // the font worker. No second pass or new atlas is needed.
                if (null !in wide) return@withContext wide.joinToString("\n")
                val remaining = rows.filterIndexed { i, _ -> wide[i] == null }
                val latin = latinRows(image, source, mask, remaining)
                if (latin != null) mergeScripts(wide, latin)?.let { return@withContext it }
            }
        }
        if (WideGlyphs.usesVocabulary(source)) {
            WideGlyphs.read(image, mask, raw, exactOnly = true)?.let { return@withContext it }
        }
        if (source !in listOf(GameLanguage.AUTO, "en", "ja", "es", "de", "fr")) return@withContext null
        latinRows(image, source, mask, rows)
    }

    // Retain line order and never cover unread rows with a partial translation.
    internal fun mergeScripts(wide: List<String?>, latin: String): String? {
        val lines = latin.lines()
        if (lines.size != wide.count { it == null } || lines.size == wide.size ||
            lines.any { line -> line.none(Char::isLetter) } || wide.any { it != null && it.isBlank() }) return null
        var index = 0
        return wide.joinToString("\n") { it ?: lines[index++] }
    }

    private suspend fun latinRows(
        image: AssistImage, source: String, mask: BooleanArray, rows: List<IntRange>,
    ): String? {
        val w = image.width
        val sizes = monoSizes(rows)
        if (sizes.isEmpty()) return null
        fun scan(bits: BooleanArray, row: IntRange) = IntArray(w) { x ->
            var column = 0
            for (y in row) if (bits[y * w + x]) column = column or (1 shl (y - row.first))
            column
        }
        val columns = rows.map { scan(mask, it) }
        if (source == GameLanguage.AUTO && denseStrokes(columns)) return null
        fun luma(i: Int): Int {
            val c = image.argb[i]
            return 3 * Color.red(c) + 6 * Color.green(c) + Color.blue(c)
        }
        val lightInk = luma(mask.indexOf(true)) > luma(mask.indexOf(false))
        // A 5-bit colour channel can move several antialiased pixels across
        // the midpoint at once. Retry the failed row at the two neighbouring
        // thresholds, keeping its geometry and the same strict glyph score.
        val alternatives = arrayOfNulls<List<IntArray>>(rows.size)
        val bright by lazy(LazyThreadSafetyMode.NONE) { thresholdMask(image, 5) }
        val dark by lazy(LazyThreadSafetyMode.NONE) { thresholdMask(image, -5) }
        var checkedResident = rows.size < 2 || proportionalFonts.isEmpty()
        candidate@ for (px in sizes) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val key = if (lightInk) px else -px
            if (!checkedResident && key !in monoFonts) {
                // Prefer complete multi-line matches before cold font searches.
                checkedResident = true
                proportional(sizes, rows, columns, lightInk, image, residentOnly = true)?.let { return it }
            }
            val font = monoFonts.getOrPut(key) { MonoFont(px, lightInk) }
            val lines = mutableListOf<String>()
            for (i in rows.indices) {
                val row = rows[i]
                val primary = font.read(columns[i], row, image)
                if (primary != null) {
                    lines.add(primary)
                    continue
                }
                // Do not multiply the cost of searching unlikely font sizes.
                if (i == 0 && kotlin.math.abs(px * 4 - row.count() * 5) > 12) continue@candidate
                val other = alternatives[i] ?: listOfNotNull(bright, dark).map { scan(it, row) }
                    .filterNot { it.contentEquals(columns[i]) }.also { alternatives[i] = it }
                lines.add(other.firstNotNullOfOrNull { font.read(it, row, image) } ?: continue@candidate)
            }
            val text = lines.joinToString("\n")
            if (source != "ja" || GameEnglish.source(text, source) == "en") return text
        }
        return proportional(sizes, rows, columns, lightInk, image)
    }

    suspend fun read(image: AssistImage, source: String): AssistResult =
        (compact(image, source) ?: monospace(image, source))?.let { AssistResult.Text(it) } ?: system(image, source)

    // A long search yields between pages. Bound the number of live bitmap buffers
    // when many text boxes from both screens need a cold font search at once.
    private val rasterSlots = Semaphore(2)
    // This search owns a separate mutable template cache. Do not put a
    // page of last-resort comparisons ahead of a new line's exact match.
    private val fallbackWorker by lazy { translationDispatcher("GaGlyphFallback") }
    internal suspend fun wide(image: AssistImage, source: String, ink: BooleanArray): String? {
        if (!WideGlyphs.usesVocabulary(source)) return null
        if (image.width !in 4..1024 || image.height !in 6..1024 || image.width * image.height != image.argb.size) return null
        return withContext(fontWorker) {
            val rows = spans(image.height) { y -> (0 until image.width).any { ink[y * image.width + it] } }
            WideGlyphs.read(image, ink, rows, automatic = source == GameLanguage.AUTO)
        }
    }

    internal suspend fun system(image: AssistImage, source: String, tryWide: Boolean = true,
        prepared: BooleanArray? = null): AssistResult =
        rasterSlots.withPermit {
            val ink = prepared ?: withContext(fontWorker) { mask(image) }
                ?: return@withPermit AssistResult.Unavailable
            if (tryWide) wide(image, source, ink)?.let { return@withPermit AssistResult.Text(it) }
            if (source != GameLanguage.AUTO) return@withPermit search(image, source, ink)
            // Only accept a high-confidence Latin result before trying full-width fonts.
            // Wide cells have already been checked. Avoid a second exhaustive
            // CJK font search on a moving frame. Manual script modes retain it.
            search(image, "en", ink, strict = true)
        }

    private suspend fun search(image: AssistImage, source: String, mask: BooleanArray, strict: Boolean = false): AssistResult = withContext(fallbackWorker) {
        val w = image.width
        val h = image.height
        val no = AssistResult.Unavailable
        if (w !in 4..1024 || h !in 6..1024 || w * h != image.argb.size) return@withContext no
        val rows = spans(h) { y -> (0 until w).any { mask[y * w + it] } }
        if (rows.size !in 1..12) return@withContext no
        val latin = source in listOf("en", "es", "fr", "de")
        val lines = rows.map { row ->
            val height = row.last - row.first + 1
            if (height !in 6..54) return@withContext no
            val pieces = spans(w) { x -> row.any { y -> mask[y * w + x] } }
            if (pieces.size !in 1..100) return@withContext no
            val cells = mutableListOf<IntRange>()
            for (part in pieces) {
                // Consecutive full-width glyphs (e.g. AV) can meet at the edge
                // of a monospace cell, leaving no empty column between them.
                val span = part.last + 1 - part.first
                if (latin && span * 4 >= height * 5 && pieces.size >= 3) {
                    val count = ((span * 10 + height * 4) / (height * 8)).coerceIn(2, 8)
                    for (j in 0 until count) cells.add(
                        (part.first + j * span / count) until (part.first + (j + 1) * span / count)
                    )
                    continue
                }
                val last = cells.lastOrNull()
                if (!latin && last != null && part.last - last.first < height && part.first - last.last <= 3) {
                    cells[cells.lastIndex] = last.first..part.last
                } else cells.add(part)
            }
            cells.mapIndexed { i, cell ->
                Letter(shape(mask, w, cell.first, cell.last + 1, row.first, row.last + 1) ?: return@withContext no,
                    (latin || source == "ko") && i > 0 && (cell.first - cells[i - 1].last - 1) * 10 >= height * 5)
            }
        }
        val all = lines.flatten()
        if (all.size > 512) return@withContext no
        // Equal masks of the same size always receive identical scores. Match
        // them once, but keep spacing and the rejection threshold per occurrence.
        val unique = all.associateBy { it.shape }
        if (unique.size > 192) return@withContext no
        val letters = unique.values
        // Strict auto recognition rejects any distance > 9. Tighter bounds
        // skip only template comparisons that cannot yield accepted text.
        if (strict) letters.forEach { it.score = 10 }
        fun recognized(): AssistResult {
            for (cell in all) cell.value = unique.getValue(cell.shape).value
            return result(lines)
        }
        val height = letters.maxOf { it.shape.h }
        if (latin && height <= 21) {
            for (letter in letters) {
                for ((index, template) in pixelLetters.withIndex()) {
                    val score = template.distance(letter.shape)
                    if (score < letter.score) {
                        letter.score = score
                        letter.value = 'A' + index
                    }
                }
            }
            if (letters.all { it.score == 0 }) return@withContext recognized()
        }
        val size = if (latin) (height * 1.37f).toInt() else height + 1
        var rasterizer: Rasterizer? = null
        var scanned = 0
        val ranges = when {
            latin -> listOf(33..126, 0x00a1..0x00ff)
            source == "ko" -> listOf(0xac00..0xd7a3, 0x3131..0x318e, 0x4e00..0x9fff, 33..126)
            else -> listOf(0x3000..0x30ff, 0x4e00..0x9fff, 0xff01..0xff5e)
        }
        val faces = if (latin) listOf(Typeface.MONOSPACE, Typeface.DEFAULT, Typeface.DEFAULT_BOLD) else listOf(Typeface.DEFAULT)
        val sizes = if (latin) (size - 2..size + 2).toList() else listOf(height + 1, height, height + 2)
        try {
            for ((faceIndex, face) in faces.withIndex()) {
                for (px in sizes) for (aa in listOf(false, true)) {
                    for (range in ranges) for (first in range step 64) {
                        // Return the worker to short requests during a long CJK search.
                        if (++scanned % 8 == 0) yield() else ensureActive()
                        if (letters.all { it.score == 0 }) return@withContext recognized()
                        val page = Page(source, faceIndex, px, aa, first, minOf(first + 63, range.last))
                        val refs = templates.get(page) {
                            val drawer = rasterizer ?: Rasterizer(source, sizes.max()).also { rasterizer = it }
                            drawer.render(page, face)
                        }
                        for (letter in letters) {
                            if (letter.score == 0) continue
                            for (i in refs.indices) {
                                val ref = refs[i] ?: continue
                                val sizeError = abs(ref.h - letter.shape.h) + abs(ref.w - letter.shape.w)
                                if (sizeError >= letter.score) continue
                                val score = ref.distance(letter.shape, letter.score - sizeError) + sizeError
                                if (score < letter.score) {
                                    letter.value = (first + i).toChar()
                                    letter.score = score
                                    if (score == 0) break
                                }
                            }
                        }
                    }
                }
            }
        } finally { rasterizer?.bitmap?.recycle() }
        if (strict && all.any { unique.getValue(it.shape).score > 9 }) return@withContext no
        if (all.count { unique.getValue(it.shape).score > 21 } * 4 > all.size) return@withContext no
        recognized()
    }

    private fun result(lines: List<List<Letter>>) =
        AssistResult.Text(lines.joinToString("\n") { line ->
            line.joinToString("") { (if (it.space) " " else "") + it.value }
        })
}
