// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

/** High contrast, separated glyphs only. No bundled font, vocabulary or downloaded model. */
object GlyphReader {
    private data class Shape(val a: Long, val b: Long, val w: Int, val h: Int) {
        fun distance(other: Shape): Int {
            val mismatch = java.lang.Long.bitCount(a xor other.a) + java.lang.Long.bitCount(b xor other.b)
            return mismatch + 36 * abs(w * other.h - h * other.w) / maxOf(w * other.h, h * other.w)
        }
    }

    private fun shape(ink: BooleanArray, stride: Int, x0: Int, x1: Int, y0: Int, y1: Int): Shape? {
        var l = x1
        var r = x0
        var t = y1
        var b = y0
        for (y in y0 until y1) for (x in x0 until x1) if (ink[y * stride + x]) {
            l = minOf(l, x)
            r = maxOf(r, x)
            t = minOf(t, y)
            b = maxOf(b, y)
        }
        if (l > r || t > b) return null
        val width = r - l + 1
        val height = b - t + 1
        var top = 0L
        var bottom = 0L
        for (i in 0 until 120) {
            val x = l + (i % 10 * 2 + 1) * width / 20
            val y = t + (i / 10 * 2 + 1) * height / 24
            if (ink[y * stride + x]) {
                if (i < 60) top = top or (1L shl i) else bottom = bottom or (1L shl (i - 60))
            }
        }
        return Shape(top, bottom, width, height)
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

    private fun spans(length: Int, occupied: (Int) -> Boolean): List<IntRange> {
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

    suspend fun read(image: AssistImage, source: String): AssistResult = withContext(translationWorker) {
        val w = image.width
        val h = image.height
        val no = AssistResult.Unavailable
        if (w !in 4..1024 || h !in 6..1024 || w * h != image.argb.size) return@withContext no
        val grey = IntArray(w * h) {
            val p = image.argb[it]
            (Color.red(p) * 3 + Color.green(p) * 6 + Color.blue(p)) / 10
        }
        val low = grey.min()
        val high = grey.max()
        if (high - low < 72) return@withContext no
        val mid = (low + high) / 2
        val light = grey.count { it > mid } < grey.size / 2
        val mask = BooleanArray(grey.size) { (grey[it] > mid) == light }
        val rows = spans(h) { y -> (0 until w).any { mask[y * w + it] } }
        if (rows.size !in 1..12) return@withContext no
        val latin = source in listOf("en", "es", "fr", "de")
        if (latin) SmallLatin.read(mask, w, rows, capitals)?.let { return@withContext AssistResult.Text(it) }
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
                    latin && i > 0 && (cell.first - cells[i - 1].last - 1) * 10 >= height * 5)
            }
        }
        val letters = lines.flatten()
        if (letters.size > 192) return@withContext no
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
            if (letters.all { it.score == 0 }) return@withContext result(lines)
        }
        val size = if (latin) (height * 1.37f).toInt() else height + 1
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val raster = IntArray(96 * 96)
        val flags = BooleanArray(raster.size)
        val canvas = Canvas(bitmap)
        val paint = Paint().apply {
            color = Color.WHITE
            textLocale = Locale.forLanguageTag(source)
        }
        val ranges = if (latin) listOf(33..126, 0x00a1..0x00ff) else listOf(0x3000..0x30ff, 0x4e00..0x9fff, 0xff01..0xff5e)
        try {
            for (face in if (latin) listOf(Typeface.MONOSPACE, Typeface.DEFAULT, Typeface.DEFAULT_BOLD) else listOf(Typeface.DEFAULT)) {
                paint.typeface = face
                val sizes = if (latin) (size - 2..size + 2).toList() else listOf(height + 1, height, height + 2)
                for (px in sizes) for (aa in listOf(false, true)) {
                    if (letters.all { it.score == 0 }) return@withContext result(lines)
                    paint.textSize = px.toFloat()
                    paint.isAntiAlias = aa
                    for (range in ranges) for (code in range) {
                        if (code % 64 == 0) {
                            ensureActive()
                            if (letters.all { it.score == 0 }) return@withContext result(lines)
                        }
                        val text = code.toChar().toString()
                        if (!paint.hasGlyph(text)) continue
                        bitmap.eraseColor(Color.TRANSPARENT)
                        canvas.drawText(text, 3f, 75f, paint)
                        val end = (px + 10).coerceAtMost(96)
                        val start = 75 - px - 4
                        val count = 96 - start
                        bitmap.getPixels(raster, 0, end, 0, start, end, count)
                        for (i in 0 until end * count) flags[i] = Color.alpha(raster[i]) >= 128
                        val ref = shape(flags, end, 0, end, 0, count) ?: continue
                        for (letter in letters) {
                            if (letter.score == 0) continue
                            val score = ref.distance(letter.shape) + abs(ref.h - letter.shape.h) + abs(ref.w - letter.shape.w)
                            if (score < letter.score) {
                                letter.value = code.toChar()
                                letter.score = score
                            }
                        }
                    }
                }
            }
        } finally { bitmap.recycle() }
        if (letters.count { it.score > 21 } * 4 > letters.size) return@withContext no
        result(lines)
    }

    private fun result(lines: List<List<Letter>>) =
        AssistResult.Text(lines.joinToString("\n") { line ->
            line.joinToString("") { (if (it.space) " " else "") + it.value }
        })
}
