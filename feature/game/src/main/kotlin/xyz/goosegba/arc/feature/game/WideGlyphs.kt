// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import java.nio.ByteBuffer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield
import kotlin.math.abs

/** Full-width dialogues often have touching strokes. Partition by advance rather
 * than connected components. References are built from the local system font
 * and pack vocabulary, never the displayed sentence or a game's resources. */
internal object WideGlyphs {
    @Volatile private var alphabet = ""
    internal val hasVocabulary: Boolean get() = alphabet.isNotEmpty()
    private const val COMMON_COUNT = 2048
    private const val MARKS = "、。！？，：；「」『』・"
    internal fun usesVocabulary(source: String): Boolean =
        source == GameLanguage.AUTO || source == "ja" || source == "ko" || source.startsWith("zh")

    private data class Size(val px: Int, val light: Boolean, val common: Boolean)
    // Split dense same-size CJK buckets by six sampled stroke bits. Every
    // combination of uncertain bits is still checked against all 120 bits.
    internal fun bucket(shape: GlyphReader.Shape): Int {
        val bits = ((shape.a ushr 21) and 7L) or ((shape.b ushr 32) and 56L)
        return ((shape.w * 64 + shape.h) shl 6) or bits.toInt()
    }

    internal inline fun visitBuckets(low: GlyphReader.Shape, high: GlyphReader.Shape, visit: (Int) -> Unit) {
        val fixed = bucket(low)
        val variable = (bucket(high) xor fixed) and 63
        var mask = variable
        while (true) {
            visit(fixed or mask)
            if (mask == 0) break
            mask = (mask - 1) and variable
        }
    }

    internal class Index(val step: Int, val bearings: ByteArray) {
        // Keep narrow shapes out of the full-cell and approximate matching tables.
        var proportional: List<Index> = emptyList()
        var space = 0
        val cells = ArrayList<Pair<GlyphReader.Shape, Char>>()
        val stops = mutableMapOf<Char, Int>()
        // Most cells in a flat pixel font are exact. Avoid scanning thousands of
        // unrelated references for every such cell in an eight-line text box.
        val exact = HashMap<GlyphReader.Shape, Char>()
        // Prime the common sizes. Other sizes allocate only on a 15-bit image.
        val sizes by lazy(LazyThreadSafetyMode.NONE) {
            exact.entries.groupBy { bucket(it.key) }
        }
        // The same measured origins checked after recognition can also
        // rule out a whole narrow face before sampling any pixels.
        val origins by lazy(LazyThreadSafetyMode.NONE) {
            val min = exact.values.minOfOrNull { bearings[it.code].toInt() } ?: 0
            val max = exact.values.maxOfOrNull { bearings[it.code].toInt() } ?: -1
            min..max
        }
    }
    // The recognition worker is serial, but rasterisation yields between pages.
    // A cancelled builder wakes its waiters so a surviving request can retry.
    internal class AtlasCache<K : Any, V : Any>(private val limit: Int) : LinkedHashMap<K, V>(4, .75f, true) {
        private val pending = HashMap<K, CompletableDeferred<Unit>>()
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?) = size > limit

        suspend fun load(key: K, build: suspend () -> V): V {
            while (true) {
                currentCoroutineContext().ensureActive()
                get(key)?.let { return it }
                val active = pending[key] ?: break
                active.await()
            }
            val done = CompletableDeferred<Unit>()
            pending[key] = done
            try {
                val value = build()
                currentCoroutineContext().ensureActive()
                put(key, value)
                return value
            } finally {
                pending.remove(key)
                done.complete(Unit)
            }
        }
    }

    private val cache = AtlasCache<Size, List<Index>>(8)
    // A decorated page can request several groups of four sizes. Evicting a
    // full primed atlas for a short probe penalizes the next actual dialogue.
    // Keep only three groups of the 2,048-glyph probes, never player data.
    private val commonCache = AtlasCache<Size, List<Index>>(12)
    private var previousSize = 0

    fun useVocabulary(pieces: Array<String>) {
        if (alphabet.isNotEmpty()) return
        val seen = BooleanArray(65536)
        alphabet = buildString {
            append(MARKS)
            for (ch in '\u3041'..'\u30fa') { append(ch); seen[ch.code] = true }
            for (piece in pieces) for (ch in piece) {
                if (!seen[ch.code] && (ch in '\u4e00'..'\u9fff' || ch in '\uac00'..'\ud7a3')) {
                    seen[ch.code] = true
                    append(ch)
                }
            }
        }
    }

    // OCR should not drop a whole paragraph when the translation tokenizer
    // lacks a character. Read standard character sets with the OS decoders.
    // These extra cells are available to exact pixel matching only.
    private fun cells(name: String, last: Int, range: CharRange): String {
        val decoder = try {
            charset(name)
        } catch (_: IllegalArgumentException) {
            return ""
        }
        val pairs = ByteArray((last - 0xb0 + 1) * 94 * 2)
        var at = 0
        for (lead in 0xb0..last) for (trail in 0xa1..0xfe) {
            pairs[at++] = lead.toByte()
            pairs[at++] = trail.toByte()
        }
        return String(pairs, decoder).filter { it in range }
    }

    internal fun hangulCells() = cells("EUC-KR", 0xc8, '\uac00'..'\ud7a3')
    internal fun hanCells() = cells("GB2312", 0xf7, '\u4e00'..'\u9fff') +
        cells("EUC-JP", 0xf4, '\u4e00'..'\u9fff')

    private val extended by lazy {
        val seen = BooleanArray(65536)
        for (ch in alphabet) seen[ch.code] = true
        buildString {
            append(alphabet)
            for (ch in hangulCells()) if (!seen[ch.code]) append(ch)
            for (ch in hanCells()) if (!seen[ch.code]) {
                seen[ch.code] = true
                append(ch)
            }
            if (android.os.Build.VERSION.SDK_INT < 29) return@buildString
            val forms = try {
                android.icu.text.Transliterator.getInstance("Traditional-Simplified").sourceSet
            } catch (_: IllegalArgumentException) {
                return@buildString
            }
            for (range in 0 until forms.rangeCount) {
                val first = maxOf(forms.getRangeStart(range), 0x4e00)
                val last = minOf(forms.getRangeEnd(range), 0x9fff)
                for (code in first..last) if (!seen[code]) append(code.toChar())
            }
        }
    }

    // Run on fontWorker with no frame access. Bitmap references come
    // from the system font only. Reserve room for other sizes and polarities.
    private var primed = false
    suspend fun prepare() {
        if (primed || alphabet.isEmpty()) return
        val sizes = intArrayOf(14, 12, 16)
        for (px in sizes) {
            if (previousSize != 0) break // on-demand matching already found the game's size
            GlyphReader.primeMono(px)
            for (index in atlas(Size(px, light = false, common = false))) index.sizes
        }
        if (previousSize == 0) GlyphReader.prepareProportional(sizes)
        primed = true
    }

    private suspend fun atlas(key: Size): List<Index> {
        if (key.common) cache[key.copy(common = false)]?.let { return it }
        val pool = if (key.common) commonCache else cache
        return pool.load(key) {
            val chars = if (key.common) alphabet.take(COMMON_COUNT) else extended
            raster(key.px, if (key.light) Color.WHITE else Color.BLACK,
                if (key.light) Color.BLACK else Color.WHITE, chars, alphabet.length)
        }
    }

    private fun luma(c: Int) = ((c shr 16 and 255) * 3 + (c shr 8 and 255) * 6 + (c and 255)) / 10

    private suspend fun raster(px: Int, fg: Int, bg: Int, chars: String, vocabularySize: Int,
        variant: Variant? = null, unique: Boolean = false): List<Index> {
        val paint = Paint(if (variant?.smooth == false) 0 else Paint.ANTI_ALIAS_FLAG).apply {
            textSize = px.toFloat()
            color = fg
            if (variant?.bold == true) typeface = Typeface.DEFAULT_BOLD
        }
        val light = luma(fg) > luma(bg)
        val mid = (luma(fg) + luma(bg)) / 2
        val width = 96 * (px + 2)
        val height = px * 2
        val alpha = variant?.smooth == false && vocabularySize == 0
        val image = Bitmap.createBitmap(width, height, if (alpha) Bitmap.Config.ALPHA_8 else Bitmap.Config.ARGB_8888)
        val coverage = if (alpha) ByteBuffer.allocate(image.byteCount) else null
        val stride = image.rowBytes
        val canvas = Canvas(image)
        val pixels = IntArray(if (alpha) 0 else width * height)
        val mask = BooleanArray(pixels.size)
        val refs = mutableMapOf<Int, Index>()
        val ambiguous = if (unique) mutableSetOf<GlyphReader.Shape>() else null
        val bearings = ByteArray(Char.MAX_VALUE.code + 1)
        val widths = FloatArray(96)
        try {
            for (start in chars.indices step 96) {
                if (start % 768 == 0) yield()
                val end = minOf(start + 96, chars.length)
                image.eraseColor(if (alpha) 0 else bg)
                paint.getTextWidths(chars, start, end, widths)
                canvas.drawText(chars, start, end, 0f, px * 1.4f, paint)
                if (coverage != null) {
                    coverage.rewind()
                    image.copyPixelsToBuffer(coverage)
                } else image.getPixels(pixels, 0, width, 0, 0, width, height)
                if (variant == null) {
                    for (i in pixels.indices) mask[i] = (Color.green(pixels[i]) > 127) == light
                } else {
                    for (i in pixels.indices) mask[i] = (luma(pixels[i]) > mid) == light
                }
                var x = 0f
                for (i in start until end) {
                    val left = (x + .5f).toInt()
                    val advance = widths[i - start]
                    x += advance
                    val right = (x + .5f).toInt()
                    if (right > width || right - left !in px * 3 / 4..px + 1) continue
                    val shape = if (coverage != null)
                        GlyphReader.coverageShape(coverage.array(), stride, left, right, 0, height, full = true) ?: continue
                    else GlyphReader.shape(mask, width, left, right, 0, height, full = true) ?: continue
                    val index = refs.getOrPut(right - left) { Index(right - left, bearings) }
                    val ch = chars[i]
                    val was = index.exact.putIfAbsent(shape, ch)
                    if (was != null && was != ch) ambiguous?.add(shape)
                    if (i < vocabularySize) index.cells.add(shape to ch)
                    if (vocabularySize != 0 || ch in '\uac00'..'\ud7a3') {
                        val first = (left until right).first { col -> (0 until height).any {
                            if (coverage != null) coverage.array()[it * stride + col] < 0 else mask[it * width + col]
                        } }
                        bearings[ch.code] = (first - left).toByte()
                    }
                }
            }
            // Adjacent punctuation can use half-width forms or kerning. Build
            // isolated references so that a final stop cannot lose a whole page.
            // ASCII stops after Hangul can have a shorter advance within a line.
            if (vocabularySize != 0) {
                fun addMarks(marks: String, prefix: String, indexes: Collection<Index>) {
                    val advance = paint.measureText(prefix).toInt()
                    val slot = advance + px * 2
                    image.eraseColor(bg)
                    marks.forEachIndexed { i, ch ->
                        canvas.drawText(prefix + ch, (i * slot).toFloat(), px * 1.4f, paint)
                    }
                    val count = slot * marks.length
                    require(count <= width)
                    image.getPixels(pixels, 0, count, 0, 0, count, height)
                    for (i in 0 until count * height) mask[i] = (luma(pixels[i]) > mid) == light
                    marks.forEachIndexed { i, ch ->
                        val shape = GlyphReader.shape(mask, count, i * slot + advance,
                            (i + 1) * slot, 0, height, full = true) ?: return@forEachIndexed
                        for (index in indexes) {
                            index.exact.putIfAbsent(shape, ch)
                            if (prefix.isEmpty()) {
                                val first = (0 until slot).first { x -> (0 until height).any { y -> mask[y * count + i * slot + x] } }
                                index.bearings[ch.code] = first.toByte()
                            }
                            if (prefix.isNotEmpty()) index.stops[ch] = paint.measureText(prefix + ch).toInt() - advance
                        }
                    }
                }
                // U+30FC sits beyond the kana range. Match it as a full-width
                // glyph, never a sentence stop or an approximation of 一.
                addMarks(MARKS + ".?!ー", "", refs.values)
                // Tabular digits, amounts, dates and units can use a
                // proportional fallback face inside a full-width row.
                val latin = "0123456789.,:/%+-~～￥¥€£₩\$ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
                for (i in latin.indices) widths[i] = paint.measureText(latin, i, i + 1)
                val groups = latin.indices.filter { widths[it] >= 1f && widths[it] == widths[it].toInt().toFloat() }
                    .groupBy({ widths[it].toInt() }, { latin[it] })
                val forms = groups.map { (advance, chars) ->
                    Index(advance, bearings).also { index ->
                        for (part in chars.chunked(32)) addMarks(part.joinToString(""), "", listOf(index))
                    }
                }
                for (index in refs.values) {
                    index.proportional = listOf(index) + forms.sortedByDescending { it.step }
                    index.space = paint.measureText(" ").toInt()
                }
                // Script fallback can change a stop's shape after Hangul.
                refs[paint.measureText("가").toInt()]?.let { addMarks(".?!,;:", "가", listOf(it)) }
            }
        } finally { image.recycle() }
        if (ambiguous != null) for (index in refs.values) {
            for (shape in ambiguous) index.exact.remove(shape)
        }
        return refs.values.toList()
    }

    // Ink can start a few pixels inside each Korean cell. Compare the
    // reconstructed origins, not a cropped word's first ink column.
    internal fun koreanSpace(step: Int, previousOrigin: Int, origin: Int): Boolean =
        origin - previousOrigin - step >= maxOf(2, step / 6)

    // Expanding 5 bits to 8 can collapse both sides of an antialiased
    // stroke to the same level. Only an exact match to every unambiguous
    // sample is admissible. Don't apply this to full-colour or flat art.
    internal class Levels(val certain: BooleanArray, val possible: BooleanArray) {
        // A 5-bit edge can fall just below the row detector's threshold.
        // Include at most one uncertain scanline per side. Do not borrow
        // definite ink or join a neighbouring line through a one-pixel gap.
        fun rowWithEdges(w: Int, l: Int, r: Int, row: IntRange): IntRange {
            fun edge(y: Int, step: Int): Int {
                val next = y + step
                if (next !in 0 until certain.size / w) return y
                var hasEdge = false
                for (x in l until r) {
                    val i = next * w + x
                    if (certain[i]) return y
                    if (possible[i]) hasEdge = true
                }
                if (!hasEdge) return y
                val beyond = next + step
                if (beyond in 0 until certain.size / w && (l until r).any { certain[beyond * w + it] }) return y
                return next
            }
            return edge(row.first, -1)..edge(row.last, 1)
        }

        fun fits(ref: GlyphReader.Shape, low: GlyphReader.Shape, high: GlyphReader.Shape) =
            ref.w == low.w && ref.h == low.h && (ref.a and low.a) == low.a && (ref.b and low.b) == low.b &&
                (ref.a and high.a) == ref.a && (ref.b and high.b) == ref.b

        // The 10 x 12 sample can miss a stroke that separates two characters.
        // Resolve ties only when a full-pixel fingerprint is possible. Split
        // uncertain pixels into two sets of at most eight. This needs at most
        // 512 partial sums, not an array of all 65,536 full fingerprints.
        class Details(private val base: Int, private val a: IntArray, private val b: IntArray) {
            init { b.sort() }
            operator fun contains(fingerprint: Int) =
                a.any { b.binarySearch(fingerprint - base - it) >= 0 }
        }

        fun details(w: Int, left: Int, right: Int, top: Int, bottom: Int, changes: Int): Details? {
            if (changes !in 1..16) return null
            val a = IntArray(1 shl (changes / 2))
            val b = IntArray(1 shl ((changes + 1) / 2))
            var aCount = 1
            var bCount = 1
            var weight = 1
            var base = 0
            // Same 32-bit polynomial as GlyphReader.sampleShape, in reverse.
            for (y in bottom downTo top) for (x in right downTo left) {
                val i = y * w + x
                if (certain[i]) base += weight
                else if (possible[i]) {
                    if (aCount < a.size) {
                        for (j in 0 until aCount) a[aCount + j] = a[j] + weight
                        aCount *= 2
                    } else {
                        if (bCount == b.size) return null
                        for (j in 0 until bCount) b[bCount + j] = b[j] + weight
                        bCount *= 2
                    }
                }
                weight *= 31
            }
            return Details(base, a, if (bCount == b.size) b else b.copyOf(bCount))
        }
    }

    internal fun consoleLevels(argb: IntArray, ink: BooleanArray): Levels? {
        if (argb.isEmpty() || argb.size != ink.size) return null
        var low = 255
        var high = 0
        for (i in argb.indices) {
            val c = argb[i]
            if (((c xor (c ushr 5)) and 0x070707) != 0) return null
            val v = luma(c)
            low = minOf(low, v)
            high = maxOf(high, v)
        }
        if (high - low < 96) return null
        val mid = (high + low) / 2
        var count = 0
        val certain = ink.copyOf()
        val possible = ink.copyOf()
        for (i in argb.indices) {
            val delta = luma(argb[i]) - mid
            if (delta in -3..4) {
                count++
                certain[i] = false
                possible[i] = true
            }
        }
        return if (count == 0 || count * 10 > argb.size) null else Levels(certain, possible)
    }

    internal fun Index.quantized(levels: Levels, w: Int, l: Int, r: Int, row: IntRange): Char? {
        // Outside the larger box every pixel is paper. Inside the smaller
        // box every candidate must include all four definite ink extremes.
        var left = r
        var right = l
        var top = row.last
        var bottom = row.first
        var innerLeft = r
        var innerRight = l
        var innerTop = row.last
        var innerBottom = row.first
        var changed = 0
        for (y in levels.rowWithEdges(w, l, r, row)) for (x in l until r) {
            val i = y * w + x
            if (!levels.possible[i]) continue
            left = minOf(left, x)
            right = maxOf(right, x)
            top = minOf(top, y)
            bottom = y
            if (!levels.certain[i]) {
                changed++
                continue
            }
            innerLeft = minOf(innerLeft, x)
            innerRight = maxOf(innerRight, x)
            innerTop = minOf(innerTop, y)
            innerBottom = y
        }
        val innerW = innerRight - innerLeft + 1
        val innerH = innerBottom - innerTop + 1
        // Quantising a horizontal stroke can put its entire antialiased
        // edge on the threshold. Only expand the short-mark budget for a
        // full-width adjacent row. The exact fingerprint must still be unique.
        val barEdge = innerH == 1 && bottom - top == 1 && right - left + 1 == innerW &&
            changed == innerW && innerW in 5..16 && (left..right).all { x ->
                levels.certain[innerTop * w + x] && levels.possible[(top + bottom - innerTop) * w + x]
            }
        val shortMark = barEdge || innerH in 1..2 && innerW >= 4 && changed in 1..4
        if (innerW < 3 || changed == 0 || !shortMark && (innerH < 3 || changed * 4 > innerW * innerH)) return null
        val horizontal = (innerLeft - left + 1) * (right - innerRight + 1)
        val vertical = (innerTop - top + 1) * (bottom - innerBottom + 1)
        if (horizontal * vertical > 8) return null
        var found: Char? = null
        var ambiguous = false
        var detailed: Char? = null
        for (x in left..innerLeft) for (z in innerRight..right)
            for (y in top..innerTop) for (t in innerBottom..bottom) {
                val low = GlyphReader.sampleShape(levels.certain, w, x, z, y, t, false)
                val high = GlyphReader.sampleShape(levels.possible, w, x, z, y, t, false)
                var fingerprints: Levels.Details? = null
                visitBuckets(low, high) { key ->
                    val group = sizes[key] ?: return@visitBuckets
                    for ((ref, ch) in group) {
                        if (!levels.fits(ref, low, high)) continue
                        if (found != null && found != ch) ambiguous = true
                        found = ch
                        if (changed > 16) {
                            if (ambiguous) return null
                            continue
                        }
                        val details = fingerprints ?: levels.details(w, x, z, y, t, changed)?.also {
                            fingerprints = it
                        } ?: continue
                        if (ref.detail !in details) continue
                        if (detailed != null && detailed != ch) return null
                        detailed = ch
                    }
                }
            }
        return if (ambiguous || shortMark) detailed else found
    }

    // Kerning can pull a final stop inside the preceding cell. Split only
    // the last two glyphs, require both exact masks and reject ambiguous cuts.
    // [end] is exclusive and includes every remaining ink column.
    internal inline fun compressedStop(left: Int, end: Int, step: Int, glyph: (Int, Int) -> Char?): String? {
        if (end - left !in (step + 1)..(step + step / 2)) return null
        var pair: String? = null
        for (shift in 1..step / 3) {
            val cut = left + step - shift
            val stop = glyph(cut, end) ?: continue
            if (stop !in MARKS) continue
            val letter = glyph(left, cut) ?: continue
            if (!letter.isLetter()) continue
            if (pair != null && (pair[0] != letter || pair[1] != stop)) return null
            pair = "$letter$stop"
        }
        return pair
    }

    // Recover measured advances only on a failed wide row. Each step must
    // explain all the ink, including the bearing before the next character.
    // The same pen position has the same suffix, so reject it at most once.
    internal fun Index.numberLine(mask: BooleanArray, w: Int, row: IntRange, first: Int, last: Int,
        levels: Levels?): String? {
        if (proportional.isEmpty() || last - first < step || row.count() !in step - 4..step + 1) return null
        fun ink(x: Int) = row.any { mask[it * w + x] }
        val rejected = IntArray(w)
        val text = StringBuilder()
        // Adjacent pen offsets can differ only in blank side bearings. Keep
        // one result (including a miss) per font for this row. Possible ink
        // includes all original ink and the two adjacent scanlines checked
        // by rowWithEdges, so identical bounds also share the full shape.
        val memo = if (levels == null) null else IntArray((proportional.size + 1) * 3)
        val occupied = if (levels == null) null else ByteArray(w)
        fun blank(col: Int): Boolean {
            if (levels == null || occupied == null) return false
            if (occupied[col] == 0.toByte()) {
                val top = maxOf(0, row.first - 2)
                val bottom = minOf(levels.possible.size / w - 1, row.last + 2)
                occupied[col] = if ((top..bottom).any { levels.possible[it * w + col] }) 1 else -1
            }
            return occupied[col] < 0
        }
        fun read(font: Index, x: Int, end: Int, slot: Int = 0): Char? {
            if (levels == null || memo == null) {
                val shape = GlyphReader.shape(mask, w, x, end, row.first, row.last + 1, full = true)
                return shape?.let { font.exact[it] }
            }
            var left = x
            var right = end
            while (left < right && blank(left)) left++
            while (right > left && blank(right - 1)) right--
            if (left == right) return null
            val i = slot * 3
            if (memo[i] == left && memo[i + 1] == right) {
                return if (memo[i + 2] < 0) null else memo[i + 2].toChar()
            }
            val shape = GlyphReader.shape(mask, w, left, right, row.first, row.last + 1, full = true)
            val result = shape?.let { font.exact[it] ?: font.quantized(levels, w, left, right, row) }
            memo[i] = left
            memo[i + 1] = right
            memo[i + 2] = result?.code ?: -1
            return result
        }
        fun advance(pen: Int, start: Int, latin: Boolean, wide: Boolean): Boolean {
            val hangul = text.isNotEmpty() && text.last() in '\uac00'..'\ud7a3'
            val state = 1 shl ((if (latin) 1 else 0) + (if (wide) 2 else 0) + (if (hangul) 4 else 0))
            if (text.length >= 96 || pen >= w || (pen >= 0 && rejected[pen] and state != 0)) return false
            val x = maxOf(0, pen)
            if (hangul) for ((mark, adv) in stops) {
                val end = minOf(w, pen + adv)
                if (end <= start || read(this, x, end) != mark) continue
                val next = (end..last).firstOrNull { ink(it) }
                val size = text.length
                text.append(mark)
                if (next == null) {
                    if (latin && wide) return true
                } else if (space > 0 && next - end >= space) {
                    text.append(' ')
                    if (advance(end + space, next, latin, wide)) return true
                }
                text.setLength(size)
            }
            if (latin) {
                val pair = compressedStop(x, last + 1, step) { a, b -> read(this, a, b) }
                if (pair != null) {
                    text.append(pair)
                    return true
                }
            }
            for ((slot, font) in proportional.withIndex()) {
                val end = minOf(w, pen + font.step)
                if (end <= start) continue
                if (font !== this) {
                    val origins = font.origins
                    val slack = if (levels == null) 0 else 1
                    if (start - pen !in origins.first - slack..origins.last + slack) continue
                }
                val ch = read(font, x, end, slot + 1) ?: continue
                val origin = pen + bearings[ch.code]
                if (origin != start && (levels == null || origin !in x until end ||
                    abs(origin - start) != 1 || row.none { levels.possible[it * w + origin] } ||
                    origin > start && row.any { levels.certain[it * w + start] })) continue
                val hasLatin = latin || ch in '0'..'9' || ch in 'a'..'z' || ch in 'A'..'Z'
                val hasWide = wide || (ch.code >= 0x3040 && ch.isLetter())
                val size = text.length
                text.append(ch)
                val next = (end..last).firstOrNull { ink(it) }
                if (next == null) {
                    if (hasLatin && hasWide) return true
                } else {
                    if (advance(end, next, hasLatin, hasWide)) return true
                    if (space > 0 && next - end >= space) {
                        text.append(' ')
                        if (advance(end + space, next, hasLatin, hasWide)) return true
                    }
                }
                text.setLength(size)
            }
            if (pen >= 0) rejected[pen] = rejected[pen] or state
            return false
        }
        for (offset in 0..step / 2) if (advance(first - offset, first, false, false)) return text.toString()
        return null
    }

    private fun Index.line(mask: BooleanArray, w: Int, row: IntRange, common: Boolean, exactOnly: Boolean,
        levels: Levels? = null): String? {
        fun used(x: Int) = row.any { mask[it * w + x] }
        val first = (0 until w).firstOrNull { used(it) } ?: return null
        val last = (w - 1 downTo first).first { used(it) }
        val margin = maxOf(2, step / 5)
        var best = Int.MAX_VALUE
        var result: String? = null
        offset@ for (offset in 0..maxOf(margin, step / 3)) {
            var x = first - offset
            var start = first
            var previousOrigin: Int? = null
            var gap = false
            val line = StringBuilder()
            var total = 0
            while (x <= last) {
                val l = maxOf(x, 0)
                val r = minOf(x + step, w)
                val shape = GlyphReader.shape(mask, w, l, r, row.first, row.last + 1, full = true) ?: continue@offset
                val hit = exact[shape] ?: levels?.let { quantized(it, w, l, r, row) }
                if (previousOrigin != null && (hit == null || hit in stops)) {
                    // A full cell may contain both a stop and part of the next word.
                    // Use the actual fallback font's advance, then resume at the
                    // first ink of the next syllable. Never guess punctuation.
                    val markStart = previousOrigin + step
                    for ((stop, advance) in stops) {
                        val end = minOf(markStart + advance, w)
                        if (start !in markStart until end) continue
                        val part = GlyphReader.shape(mask, w, markStart, end, row.first, row.last + 1, full = true) ?: continue
                        val recognized = exact[part] ?: levels?.let { quantized(it, w, markStart, end, row) }
                        if (recognized != stop) continue
                        val next = (end..last).firstOrNull { used(it) } ?: (last + 1)
                        if (next <= last && next - end < maxOf(2, step / 6)) continue
                        line.append(stop)
                        start = next
                        x = if (next > last) next else next - offset
                        previousOrigin = null
                        gap = true
                        break
                    }
                    if (previousOrigin == null) continue
                }
                if (hit == null && total == 0 && previousOrigin == null && line.isNotEmpty() && !gap) {
                    val tail = compressedStop(l, last + 1, step) { a, b ->
                        val part = GlyphReader.shape(mask, w, a, b, row.first, row.last + 1, full = true)
                        part?.let { exact[it] ?: levels?.let { v -> quantized(v, w, a, b, row) } }
                    }
                    if (tail != null) return line.append(tail).toString()
                }
                if (hit == null && exactOnly) continue@offset
                // A common reference scoring 5 or more is rejected below.
                val threshold = if (common) 5 else 12
                var score = if (hit == null) threshold else 0
                var glyph = hit ?: ' '
                if (hit == null) for ((ref, ch) in cells) {
                    val size = abs(ref.w - shape.w) + abs(ref.h - shape.h)
                    if (size >= score) continue
                    val distance = ref.distance(shape, score - size) + size
                    if (distance < score) {
                        glyph = ch
                        score = distance
                        if (score == 0) break
                    }
                }
                if (glyph in ".?!,;:" && (previousOrigin == null || r <= last)) continue@offset
                // A poor match to a frequent glyph can be an exact rare glyph.
                if (score >= threshold) continue@offset
                total += score
                if (total >= best) continue@offset
                val origin = if (glyph in '\uac00'..'\ud7a3') start - bearings[glyph.code] else null
                if (origin != null && previousOrigin != null) gap = koreanSpace(step, previousOrigin, origin)
                if (gap && glyph !in ".?!,;:") line.append(' ')
                line.append(glyph)
                previousOrigin = origin
                x += step
                val next = (x..last).firstOrNull { used(it) } ?: break
                // A small kana can have a large blank left bearing. It still
                // consumes a full cell. Korean word spaces are usually narrower.
                val space = if (glyph in '\uac00'..'\ud7a3') margin else step / 2
                gap = next - x > space
                if (gap) x = next - offset
                start = next
            }
            if (line.length >= 2 && total <= line.length * (if (common) 2 else 5) &&
                line.any { it.isLetter() }) {
                if (total == 0) return line.toString()
                best = total
                result = line.toString()
            }
        }
        return numberLine(mask, w, row, first, last, levels) ?: result
    }

    // A flat panel and its antialiased glyphs form a ramp between two
    // colours. A multicolour sprite can resemble a two-character label.
    // After other readers miss, still check the resident and common fonts,
    // but do not build every rare alphabet just to process that fragment.
    internal fun textured(pixels: IntArray): Boolean {
        if (pixels.size < 7) return false
        val palette = IntArray(7)
        var used = 0
        var low = pixels[0]
        var high = low
        fun channel(c: Int, shift: Int) = (c ushr shift) and 255
        fun brightness(c: Int) = channel(c, 16) + 2 * channel(c, 8) + channel(c, 0)
        for (c in pixels) {
            if (used < 7 && (0 until used).none { palette[it] == c }) palette[used++] = c
            if (brightness(c) < brightness(low)) low = c
            if (brightness(c) > brightness(high)) high = c
        }
        if (used < 7) return false
        val span = brightness(high) - brightness(low)
        if (span == 0) return true
        var outliers = 0
        for (c in pixels) {
            if (c == low || c == high) continue
            val t = brightness(c) - brightness(low)
            for (shift in 0..16 step 8) {
                val delta = (channel(c, shift) - channel(low, shift)) * span -
                    (channel(high, shift) - channel(low, shift)) * t
                if (abs(delta) > 18 * span) {
                    if (++outliers * 16 > pixels.size) return true
                    break
                }
            }
        }
        return false
    }

    // Try a small phonetic sample first. A font variant earns its own script
    // references only after an exact hit. Keep the ordinary CJK cache intact.
    private data class Variant(val px: Int, val fg: Int, val bg: Int, val bold: Boolean, val smooth: Boolean = bold)
    private val probes = AtlasCache<Variant, Map<GlyphReader.Shape, Char>>(6)
    private val variants = AtlasCache<Pair<Variant, Boolean>, List<Index>>(2)
    private val frequentKanaFonts = AtlasCache<Variant, List<Index>>(2)
    private val kana = ('\u3041'..'\u3096').joinToString("") + ('\u30a1'..'\u30fa').joinToString("")
    private val probeChars by lazy { kana + alphabet.filter { it in '\uac00'..'\ud7a3' }.take(384) }
    private val japanese by lazy { kana + "ー・、。！？，「」『』" + cells("EUC-JP", 0xcf, '\u4e00'..'\u9fff') }

    // The wordpiece inventory orders many common characters early. Try
    // those alongside kana before constructing the complete Japanese atlas.
    // Only a pixel-exact page may use the short path.
    private val frequentJapanese by lazy {
        val available = BooleanArray(65536)
        for (ch in japanese) if (ch in '\u4e00'..'\u9fff') available[ch.code] = true
        kana + MARKS + "ー" + alphabet.filter { available[it.code] }.take(1024)
    }

    // Once a styled font has matched kana, reuse its exact atlas when a
    // subsequent page introduces a rarer character. Keep both caches immutable
    // during a build so cancellation cannot expose a half-extended atlas.
    internal fun remainingCharacters(all: String, ready: String): String {
        val present = BooleanArray(65536)
        for (ch in ready) present[ch.code] = true
        return all.filterNot { present[it.code] }
    }

    private val rareJapanese by lazy { remainingCharacters(japanese, frequentJapanese) }

    private fun extendedJapanese(first: List<Index>, more: List<Index>): List<Index> {
        val merged = first.associateByTo(linkedMapOf()) { it.step }
        for (entry in more) {
            val frequent = merged[entry.step]
            if (frequent != null) {
                for ((shape, ch) in frequent.exact) entry.exact[shape] = ch
                for (ch in frequent.exact.values) entry.bearings[ch.code] = frequent.bearings[ch.code]
                entry.cells.addAll(0, frequent.cells)
            }
            merged[entry.step] = entry
        }
        return merged.values.toList()
    }

    // Isolated broad glyphs can identify the font even when other glyphs
    // touch. Skip narrow Latin runs before allocating any bitmap.
    internal fun samples(mask: BooleanArray, width: Int, rows: List<IntRange>): List<GlyphReader.Shape> {
        val hits = ArrayList<GlyphReader.Shape>()
        for (row in rows) {
            val h = row.count()
            for (span in GlyphReader.spans(width) { x -> row.any { mask[it * width + x] } }) {
                if (span.count() !in (h * 2 + 2) / 3..h + 3) continue
                val shape = GlyphReader.shape(mask, width, span.first, span.last + 1, row.first, row.last + 1, full = true)
                if (shape != null && shape.h * 3 >= 2 * h) hits.add(shape)
                if (hits.size == 24) return hits
            }
        }
        return if (hits.size >= 2) hits else emptyList()
    }

    /**
     * A dark drop shadow plus the letters can occupy more than half a panel.
     * Luminance thresholding can then select the paper or merge both strokes.
     * Only separate a three-colour panel with a consistent diagonal offset.
     * Do not remove other regions, guess characters or change CTC confidence.
     */
    internal fun shadowInk(pixels: IntArray, width: Int, original: BooleanArray): BooleanArray? {
        if (width !in 12..1024 || pixels.size != original.size || pixels.size % width != 0 ||
            pixels.size / width !in 7..512) return null
        val palette = IntArray(3)
        val count = IntArray(3)
        val edge = IntArray(3)
        var colors = 0
        for (i in pixels.indices) {
            var c = 0
            while (c < colors && palette[c] != pixels[i]) c++
            if (c == colors) {
                if (colors == 3) return null
                palette[colors++] = pixels[i]
            }
            count[c]++
            if (i < width || i >= pixels.size - width || i % width == 0 || i % width == width - 1) edge[c]++
        }
        if (colors != 3) return null
        val paper = edge.indices.maxBy { edge[it] }
        if (edge[paper] * 4 < edge.sum() * 3 || count[paper] * 3 < pixels.size) return null
        val first = (paper + 1) % 3
        val second = (paper + 2) % 3
        if (minOf(count[first], count[second]) * 3 < maxOf(count[first], count[second])) return null
        var forward = 0
        var reverse = 0
        for (i in width + 1 until pixels.size) {
            if (i % width == 0) continue
            val prev = pixels[i - width - 1]
            if (prev == palette[first] && pixels[i] == palette[second]) forward++
            if (prev == palette[second] && pixels[i] == palette[first]) reverse++
        }
        val foreground = when {
            forward >= 8 && forward * 3 >= count[second] * 2 && forward * 2 >= reverse * 3 -> first
            reverse >= 8 && reverse * 3 >= count[first] * 2 && reverse * 2 >= forward * 3 -> second
            else -> return null
        }
        val ink = palette[foreground]
        if (pixels.indices.all { (pixels[it] == ink) == original[it] }) return original
        return BooleanArray(pixels.size) { pixels[it] == ink }
    }

    // Three-colour shadow panels can look bold because both colours cross
    // the usual threshold. Check the foreground grid without smoothing. Only
    // whole, unambiguous lines can take precedence over the neural reader.
    private val bitmapProbe = AtlasCache<Variant, Set<GlyphReader.Shape>>(12)
    private val bitmapFonts = AtlasCache<Variant, List<Index>>(3)

    internal suspend fun bitmap(image: AssistImage, mask: BooleanArray): String? {
        if (alphabet.isEmpty()) return null
        val width = image.width
        val ink = shadowInk(image.argb, width, mask) ?: return null
        val rows = GlyphReader.spans(image.height) { y -> (0 until width).any { ink[y * width + it] } }
        if (rows.size !in 1..12) return null
        val h = rows.maxOf { it.count() }
        if (h !in 8..24 || width < h * 2) return null
        val row = rows.maxBy { it.count() }
        fun used(x: Int) = row.any { ink[it * width + x] }
        val first = (0 until width).first { used(it) }
        val last = (width - 1 downTo first).first { used(it) }
        for (px in h..h + 2) {
            val cells = (last - first + px) / px
            if (cells < 2 || cells * px - (last - first + 1) > maxOf(3, px / 2)) continue
            for (bold in listOf(false, true)) {
                val face = Variant(px, Color.BLACK, Color.WHITE, bold, smooth = false)
                if (face !in bitmapFonts) {
                    val probe = bitmapProbe.load(face) {
                        raster(px, face.fg, face.bg, alphabet.take(768), 0, face)
                            .flatMapTo(hashSetOf()) { it.exact.keys }
                    }
                    var hits = false
                    grid@ for (offset in 0..maxOf(2, px / 4)) {
                        for (j in 0 until minOf(cells, 16)) {
                            val l = first - offset + px * j
                            val shape = GlyphReader.shape(ink, width, maxOf(l, 0), minOf(l + px, width),
                                row.first, row.last + 1, full = true) ?: continue
                            if (shape in probe) { hits = true; break@grid }
                        }
                    }
                    if (!hits) continue
                }
                val fonts = bitmapFonts.load(face) {
                    raster(px, face.fg, face.bg, extended, 0, face, unique = true)
                }
                val text = exactRows(fonts, rows) { font, band ->
                    font.line(ink, width, band, true, true)
                }
                if (text != null) return text
            }
        }
        return null
    }

    private suspend fun styled(image: AssistImage, ink: BooleanArray, rows: List<IntRange>,
        h: Int, exactOnly: Boolean): String? {
        if (h !in 8..26) return null
        val shapes = samples(ink, image.width, rows)
        if (shapes.isEmpty()) return null
        // Before the line model, try only the observed height and only on a
        // dense run of wide cells. Ordinary Latin menus should not pay for it.
        val compact = shapes.size >= 4 && shapes.sumOf { it.w } * 5 >= minOf(image.width * rows.size, 24 * h) * 2
        if ((exactOnly && !compact && variants.isEmpty() && frequentKanaFonts.isEmpty()) || textured(image.argb)) return null
        var min = image.argb[0]
        var max = min
        for (c in image.argb) {
            if (luma(c) < luma(min)) min = c
            if (luma(c) > luma(max)) max = c
        }
        val dark = ink[image.argb.indexOf(min)]
        val bold = image.argb.any { it != min && it != max }
        val fg = if (dark) min else max
        val bg = if (dark) max else min
        for (px in intArrayOf(h, h + 1, h + 2, h - 1)) {
            val face = Variant(px, fg, bg, bold)
            val cold = !exactOnly || compact && px == h
            if (!cold && face !in probes) continue
            val probe = probes.load(face) {
                val map = HashMap<GlyphReader.Shape, Char>()
                for (index in raster(px, fg, bg, probeChars, 0, face)) map.putAll(index.exact)
                map
            }
            val hit = shapes.firstNotNullOfOrNull { probe[it] } ?: continue
            val korean = hit in '\uac00'..'\ud7a3'
            val key = face to korean
            fun match(fonts: List<Index>, exact: Boolean): String? {
                group@ for (index in fonts) {
                    val lines = ArrayList<String>(rows.size)
                    for (row in rows) lines.add(index.line(ink, image.width, row, true, exact) ?: continue@group)
                    return lines.joinToString("\n")
                }
                return null
            }
            val quick = if (!korean && key !in variants && (cold || face in frequentKanaFonts)) {
                frequentKanaFonts.load(face) {
                    raster(px, fg, bg, frequentJapanese, frequentJapanese.length, face)
                }.also { match(it, true)?.let { text -> return text } }
            } else null
            if (!cold && key !in variants) continue
            val fonts = variants.load(key) {
                val chars = when {
                    korean -> hangulCells()
                    quick != null -> rareJapanese
                    else -> japanese
                }
                val additional = raster(px, fg, bg, chars, chars.length, face)
                if (quick != null) extendedJapanese(quick, additional) else additional
            }
            match(fonts, exactOnly)?.let { return it }
        }
        return null
    }

    // Android font fallback may use a narrower advance for Hangul than
    // for Han at the same point size. Require whole exact rows from a
    // single size, retaining the last successful advance as first choice.
    internal inline fun <T> exactRows(fonts: List<T>, rows: List<IntRange>,
        read: (T, IntRange) -> String?): String? {
        if (fonts.isEmpty()) return null
        var preferred = 0
        val lines = ArrayList<String>(rows.size)
        for (row in rows) {
            var text = read(fonts[preferred], row)
            if (text == null) for (i in fonts.indices) {
                if (i == preferred) continue
                text = read(fonts[i], row) ?: continue
                preferred = i
                break
            }
            lines.add(text ?: return null)
        }
        return lines.joinToString("\n")
    }

    // Called on fontWorker only. Use full matches at the native line height,
    // never populate extra atlases or introduce approximate character guesses.
    internal fun residentRows(image: AssistImage, ink: BooleanArray, rows: List<IntRange>): List<String?>? {
        if (cache.isEmpty()) return null
        val on = ink.indexOf(true)
        val off = ink.indexOf(false)
        if (on < 0 || off < 0) return null
        val light = Color.green(image.argb[on]) > Color.green(image.argb[off])
        val levels by lazy(LazyThreadSafetyMode.NONE) { consoleLevels(image.argb, ink) }
        var firstSize = 0
        var uniform = true
        val result = rows.map { row ->
            val h = row.count()
            if (h !in 8..38 || image.width < h * 2) return@map null
            cache.entries.firstNotNullOfOrNull { (size, fonts) ->
                if (size.light != light || size.common || size.px !in h..h + 3) null
                else (fonts.firstNotNullOfOrNull { it.line(ink, image.width, row, false, true) }
                    ?: levels?.let { values ->
                        fonts.firstNotNullOfOrNull { it.line(ink, image.width, row, false, true, values) }
                    })?.also {
                    if (firstSize == 0) firstSize = size.px
                    else if (firstSize != size.px) uniform = false
                }
            }
        }
        if (uniform && firstSize > 0 && null !in result) {
            previousSize = firstSize
            return result
        }
        return result.takeIf { null in it && it.any { line -> line != null } }
    }

    suspend fun read(image: AssistImage, ink: BooleanArray, rows: List<IntRange>, exactOnly: Boolean = false,
        automatic: Boolean = false): String? {
        if (alphabet.isEmpty() || rows.size !in 1..12) return null
        val h = rows.maxOf { it.count() }
        if (h !in 8..38 || image.width < h * 3 / 2) return null
        val on = ink.indexOf(true)
        val off = ink.indexOf(false)
        if (on < 0 || off < 0) return null
        if (image.width < h * 2) return styled(image, ink, rows, h, exactOnly)
        val light = Color.green(image.argb[on]) > Color.green(image.argb[off])
        val candidates = listOf(h + 1, h, h + 2, h + 3)
        // A dialogue font usually survives page turns. When even one rare
        // character is absent, do not rasterise three unrelated sizes first.
        val sizes = buildList {
            if (exactOnly) {
                // Only already resident references. Take a snapshot because
                // looking up an entry changes the order of the LRU.
                addAll(cache.keys.filter { !it.common && it.light == light && it.px in candidates })
                return@buildList
            }
            if (previousSize in candidates) {
                add(Size(previousSize, light, true))
                add(Size(previousSize, light, false))
            }
            for (common in listOf(true, false)) for (px in candidates) {
                if (px != previousSize) add(Size(px, light, common))
            }
        }
        if (!exactOnly) styled(image, ink, rows, h, false)?.let { return it }
        val limitColdFonts = !exactOnly && automatic && (textured(image.argb) || shadowedPanel(image))
        for (size in sizes) {
            currentCoroutineContext().ensureActive()
            if (limitColdFonts && !size.common && !cache.containsKey(size)) continue
            val fonts = atlas(size)
            if (exactOnly) {
                val text = exactRows(fonts, rows) { index, row ->
                    index.line(ink, image.width, row, false, true)
                } ?: continue
                previousSize = size.px
                return text
            }
            group@ for (index in fonts) {
                val lines = ArrayList<String>(rows.size)
                for (row in rows) lines.add(index.line(ink, image.width, row, size.common, exactOnly) ?: continue@group)
                previousSize = size.px
                return lines.joinToString("\n")
            }
        }
        if (exactOnly && sizes.isNotEmpty()) {
            val levels = consoleLevels(image.argb, ink)
            if (levels != null) for (size in sizes) {
                currentCoroutineContext().ensureActive()
                val text = exactRows(atlas(size), rows) { index, row ->
                    index.line(ink, image.width, row, false, true, levels)
                } ?: continue
                previousSize = size.px
                return text
            }
        }
        return if (exactOnly) styled(image, ink, rows, h, true) else null
    }
}
