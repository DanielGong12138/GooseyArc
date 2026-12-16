// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.nio.FloatBuffer
import kotlin.math.roundToInt

/** The line model expects neutral right padding and 48-pixel BGR input.
 * Render a high-contrast mask with a small border to remove colour shadows. */
internal object PixelLines {
    internal data class Stems(val first: Int, val last: Int, val gap: Int)
    data class Line(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        private val border = maxOf(1, (bottom - top + 3) / 6)
        private val paddedWidth = right - left + 2 * (border + 1)
        val scaledWidth = (paddedWidth * 48f / (bottom - top + 2 * border)).roundToInt()

        // Seek a separate ink column group near the centre of the CTC step.
        // A joined word gives no safe evidence for a single letter.
        internal fun cell(mask: BooleanArray, stride: Int, x: Int): IntRange? {
            if (x !in left until right || bottom - top !in 7..36) return null
            fun ink(col: Int) = (top until bottom).any { mask[it * stride + col] }
            if (!ink(x)) return null
            var l = x
            var r = x
            while (l > left && ink(l - 1)) l--
            while (r + 1 < right && ink(r + 1)) r++
            return (l..r).takeIf { it.count() in 2..(bottom - top) }
        }

        // Very thin Latin glyphs can disappear between CTC steps. Require
        // two separate full stems at the same height. A dotted i, border,
        // joined stroke or already-decoded following glyph is not evidence.
        internal fun pairedStems(mask: BooleanArray, stride: Int, from: Int, until: Int): Stems? {
            if (bottom - top !in 7..19 || until - from !in 4..28) return null
            fun ink(x: Int, y: Int) = mask[y * stride + x]
            fun occupied(x: Int) = (top until bottom).any { ink(x, it) }
            val columns = (maxOf(left, from) until minOf(right, until)).filter { occupied(it) }
            if (columns.size != 2) return null
            val (a, b) = columns
            if (a - from > 3 || b - a !in 2..5 || a <= left || b >= right - 1 || occupied(a - 1) || occupied(b + 1))
                return null
            if ((top until bottom).any { ink(a, it) != ink(b, it) }) return null
            val ys = (top until bottom).filter { ink(a, it) }
            if (ys.size < 7 || ys.size * 3 < (bottom - top) * 2 || ys.last() - ys.first() + 1 != ys.size)
                return null
            return Stems(ys.first(), ys.last(), b - a)
        }

        internal fun sourceX(step: Int): Int =
            ((step + .5f) * 8f * paddedWidth / scaledWidth - .5f + left - border - 1).roundToInt()

        // A separate, slanted mark above the body can disambiguate an accent.
        // A flat bar, dot, chevron or connected stroke is not enough.
        internal fun accent(mask: BooleanArray, stride: Int, x: Int): Int {
            val columns = cell(mask, stride, x) ?: return 0
            val height = bottom - top
            var first = -1
            var last = -1
            var n = 0
            var direction = 0
            var priorStart = 0
            var priorEnd = 0
            for (y in top until bottom) {
                val start = columns.firstOrNull { mask[y * stride + it] }
                if (start == null) {
                    if (n == 0) continue
                    if (n < 2 || first == last || kotlin.math.abs(first - last) < 2) return 0
                    val body = (y + 1 until bottom).count { row -> columns.any { mask[row * stride + it] } }
                    return if (body >= maxOf(4, height / 3)) direction else 0
                }
                if (y - top >= height / 2) return 0
                val end = columns.last { mask[y * stride + it] }
                if (end - start + 1 > (columns.count() + 1) / 2 ||
                    (start..end).any { !mask[y * stride + it] }) return 0
                if (n > 0 && (priorEnd + 1 < start || end + 1 < priorStart)) return 0
                priorStart = start
                priorEnd = end
                val mid = start + end
                if (n++ == 0) first = mid
                else if (mid != last) {
                    val slope = last.compareTo(mid)
                    if (direction != 0 && direction != slope) return 0
                    direction = slope
                }
                last = mid
            }
            return 0
        }

        internal fun shape(mask: BooleanArray, stride: Int, x: Int): GlyphReader.Shape? {
            val box = cell(mask, stride, x) ?: return null
            return GlyphReader.shape(mask, stride, box.first, box.last + 1, top, bottom, full = true)
        }

        // A small full-width comma may be classified as a full stop.
        // Require a tall, narrow tail separated from the preceding CJK cell.
        fun punctuation(text: String, mask: BooleanArray, stride: Int): String {
            if (!text.endsWith("。") || text.none { it in '\u3040'..'\u30ff' || it in '\u3400'..'\u9fff' })
                return text
            var x = right
            var y0 = bottom
            var y1 = top
            while (x > left) {
                var occupied = false
                for (y in top until bottom) if (mask[y * stride + x - 1]) {
                    y0 = minOf(y, y0)
                    y1 = maxOf(y, y1)
                    occupied = true
                }
                if (!occupied) break
                x--
                if (right - x > 3) return text
            }
            val height = y1 + 1 - y0
            if (right - x !in 2..3 || height !in 4..6 || y1 < bottom - 2 ||
                y0 - top < (bottom - top) / 2 || x == left) return text
            return text.dropLast(1) + "，"
        }

        fun write(mask: BooleanArray, stride: Int, width: Int, target: FloatBuffer) {
            val begin = target.position()
            // Most console rows are enlarged several times to reach 48px.
            // Interpolate each source row once and copy one output scanline
            // at a time to the direct buffer. The right padding stays neutral.
            val columns = IntArray(scaledWidth)
            val fraction = FloatArray(scaledWidth)
            for (i in columns.indices) {
                val x = (i + .5f) * paddedWidth / scaledWidth - .5f + left - border - 1
                columns[i] = kotlin.math.floor(x).toInt()
                fraction[i] = x - columns[i]
            }
            val pairs = Array(2) { FloatArray(scaledWidth) }
            val cached = IntArray(2) { Int.MIN_VALUE }
            fun horizontal(y: Int): FloatArray {
                val slot = y and 1
                val row = pairs[slot]
                if (cached[slot] == y) return row
                cached[slot] = y
                if (y !in top until bottom) {
                    row.fill(0f)
                } else {
                    val base = y * stride
                    for (i in columns.indices) {
                        val x = columns[i]
                        val a = if (x in left until right && mask[base + x]) 1f - fraction[i] else 0f
                        val b = if (x + 1 in left until right && mask[base + x + 1]) fraction[i] else 0f
                        row[i] = a + b
                    }
                }
                return row
            }
            val out = FloatArray(width)
            for (j in 0 until 48) {
                val y = ((2 * j + 1) * (bottom - top + 2 * border) / 96f) - .5f + top - border
                val y0 = kotlin.math.floor(y).toInt()
                val dy = y - y0
                val a = horizontal(y0)
                val b = horizontal(y0 + 1)
                for (i in columns.indices) out[i] = .945f - 1.765f * (a[i] * (1 - dy) + b[i] * dy)
                target.put(out)
            }
            repeat(2) {
                val copy = target.duplicate()
                copy.position(begin)
                copy.limit(begin + 48 * width)
                target.put(copy)
            }
        }
    }

    fun shadowInk(pixels: IntArray, width: Int, original: BooleanArray): BooleanArray? =
        WideGlyphs.shadowInk(pixels, width, original)?.takeUnless { it === original }

    // A blinking, separately coloured "more" indicator can touch the text
    // baseline. Only try a second pass after recognition failed, and only
    // remove a solid, isolated downward triangle in the final ink band.
    internal fun withoutPrompt(pixels: IntArray, width: Int, mask: BooleanArray): BooleanArray? {
        if (width !in 24..512 || pixels.size != mask.size || mask.size % width != 0 ||
            mask.size / width !in 8..128) return null
        val last = scan(mask, width)?.last() ?: return null
        val x1 = last.right
        var x0 = x1 - 1
        while (x0 >= last.left && (last.top until last.bottom).any { mask[it * width + x0] }) x0--
        x0++
        val size = x1 - x0
        if (size !in 4..12 || x0 - last.left < 2 * (last.bottom - last.top)) return null
        var ink = -1
        for (y in last.top until last.bottom) for (x in last.left until x0) {
            val i = y * width + x
            if (mask[i]) {
                if (ink >= 0 && pixels[i] != pixels[ink]) return null
                ink = i
            }
        }
        if (ink < 0) return null
        val paper = pixels[0]
        var fill = -1
        var first = 0
        var prev = size
        var rows = 0
        var ended = false
        for (y in last.top until last.bottom) {
            var l = x1
            var r = x0
            for (x in x0 until x1) {
                val i = y * width + x
                if (!mask[i] || pixels[i] == pixels[ink]) continue
                if (pixels[i] == paper || fill >= 0 && pixels[i] != pixels[fill]) return null
                fill = i
                l = minOf(l, x)
                r = x + 1
            }
            if (l >= r) {
                if (rows > 0) ended = true
                continue
            }
            if (ended || r - l > prev || kotlin.math.abs(l + r - x0 - x1) > 2 ||
                (l until r).any { pixels[y * width + it] != pixels[fill] }) return null
            if (rows++ == 0) {
                // An outlined prompt may have one more ink column on each
                // side. Refuse a left-only extension touching a previous glyph.
                if (x1 - r > 1 || l - x0 > x1 - r) return null
                first = r - l
            }
            prev = r - l
        }
        if (first < 4 || rows !in 3..first + 2 || prev * 2 >= first || rows + 1 >= last.bottom - last.top)
            return null
        // A full stop or other detached stroke can share the same columns.
        // Ignore only the bevel touching the triangle. Otherwise keep all ink.
        for (y in last.top until last.bottom) for (x in x0 until x1) {
            val i = y * width + x
            if (!mask[i] || pixels[i] == pixels[fill]) continue
            val near = (maxOf(last.top, y - 1)..minOf(last.bottom - 1, y + 1)).any { row ->
                (maxOf(x0, x - 1)..minOf(x1 - 1, x + 1)).any { col ->
                    pixels[row * width + col] == pixels[fill]
                }
            }
            if (!near) return null
        }
        return mask.copyOf().also { bits ->
            for (y in last.top until last.bottom) bits.fill(false, y * width + x0, y * width + x1)
        }
    }

    fun scan(mask: BooleanArray, width: Int): List<Line>? {
        if (width !in 12..1024 || mask.size % width != 0 || mask.size / width !in 7..512) return null
        val bands = GlyphReader.spans(mask.size / width) { y ->
            (0 until width).any { mask[y * width + it] }
        }
        val rows = GlyphReader.joinDots(bands)
        if (rows.size !in 1..12) return null
        return rows.map { band ->
            val h = band.count()
            if (h !in 7..36) return null
            var left = width
            var right = 0
            var ink = 0
            for (y in band) for (x in 0 until width) if (mask[y * width + x]) {
                left = minOf(x, left)
                right = maxOf(x + 1, right)
                ink++
            }
            val area = h * (right - left)
            if (right - left < h * 3 / 2 || ink * 100 !in area * 6..area * 65) return null
            Line(left, band.first, right, band.last + 1).also { if (it.scaledWidth > 1280) return null }
        }
    }

    // Very small bitmap lettering has few samples per stroke. The 48 px
    // recognizer may see different neighbours depending on the resampling
    // grid. Only recover a whole line when two independent grids agree.
    suspend fun recover(pixels: IntArray, width: Int, original: BooleanArray,
        read: suspend (Int, BooleanArray) -> String?): String? {
        if (width !in 12..256 || pixels.size != original.size || pixels.size % width != 0) return null
        val height = pixels.size / width
        if (height !in 7..24) return null
        val ink = shadowInk(pixels, width, original) ?: original
        val line = scan(ink, width)?.singleOrNull() ?: return null
        val h = line.bottom - line.top
        if (h > 18) return null
        // Require a margin around the ink and flat paper. A character or
        // HUD sprite on a textured background must not gain a guessed label.
        if (line.left == 0 || line.top == 0 || line.right == width || line.bottom == height) return null
        val paper = pixels[0]
        var edge = 0
        var solid = 0
        for (i in pixels.indices) if (i < width || i >= pixels.size - width ||
            i % width == 0 || i % width == width - 1) {
            edge++
            if (pixels[i] == paper) solid++
        }
        if (solid * 10 < edge * 9) return null
        var accepted: String? = null
        for (scale in 1..3) {
            if (scale == 3 && (accepted == null || h * scale > 36)) break
            val w = if (scale == 1) width * 5 / 4 else width * scale
            val scaled = BooleanArray(w * height * scale)
            for (y in 0 until height * scale) {
                val row = y / scale * width
                for (x in 0 until w) {
                    val column = if (scale == 1) (2 * x + 1) * width / (2 * w) else x / scale
                    scaled[y * w + x] = ink[row + column]
                }
            }
            val text = read(w, scaled) ?: continue
            // Do not accept short fragments, isolated punctuation or numbers.
            if (text.none(Char::isLetter) || text.count(Char::isLetterOrDigit) < 2 ||
                text.length * h * 3 < 2 * (line.right - line.left)) continue
            // A tightly set full-width line is close to one square per glyph.
            // Allow up to a quarter cell for bearings and spacing. With more unaccounted ink,
            // repeated readings may have dropped the same narrow kana.
            if (text.all { it in '\u3040'..'\u30ff' || it in '\u3400'..'\u9fff' || it in '\uac00'..'\ud7a3' } &&
                text.length * h * 5 <= 4 * (line.right - line.left)) return null
            if (accepted != null) return text.takeIf { it == accepted }
            accepted = text
        }
        return null
    }

    private val accents = arrayOf("áàâāäã", "éèêēë", "íìîīï", "óòôōöõ", "úùûūü",
        "ÁÀÂĀÄÃ", "ÉÈÊĒË", "ÍÌÎĪÏ", "ÓÒÔŌÖÕ", "ÚÙÛŪÜ")

    // Keep the whole-line confidence test and the winner's score. Only
    // pool the base vowel for the per-character threshold when the image
    // resolves its mark and the matching accent is a plausible contender.
    private fun accentWinner(ch: Char, probs: FloatArray, letters: String, slope: Int): Char? {
        if (slope == 0) return null
        val family = accents.firstOrNull { ch in it } ?: return null
        val chosen = family[if (slope > 0) 0 else 1]
        fun probability(c: Char): Float {
            val index = letters.indexOf(c)
            return if (index < 0) 0f else probs[index + 1]
        }
        val score = probability(chosen)
        if (score !in .16f..1f || score < .35f * probability(ch)) return null
        var combined = 0f
        for (vowel in family) combined += probability(vowel)
        return chosen.takeIf { combined in .65f..1.001f }
    }

    // Never store game text. Only a zero in a numeric field can veto a
    // shape for the session. A word still being typed can end in a false 0.
    internal class RoundHistory {
        private val samples = mutableMapOf<GlyphReader.Shape, Int>()
        fun record(shape: GlyphReader.Shape, digit: Boolean) {
            val n = samples[shape] ?: if (samples.size < 32) 0 else return
            if (n >= 0) samples[shape] = if (digit) -1 else (n + 1).coerceAtMost(3)
        }
        fun isDigit(shape: GlyphReader.Shape) = samples[shape] == -1
        fun known(shape: GlyphReader.Shape) = samples[shape] == 3
        fun clear() = samples.clear()
    }

    private val prose = Regex("""\b[A-Za-z]*[a-z]{2,}\b""")
    private val codeHint = Regex("""(?i)\b(?:code|id|pin|password|passcode|serial|sku|slot|key|number|no|token|ref)\b""")
    internal class RoundLetters(private val history: RoundHistory? = null) {
        val letters = mutableMapOf<Int, GlyphReader.Shape>()
        val digits = mutableMapOf<Int, GlyphReader.Shape>()
        val exemplars = mutableMapOf<Int, GlyphReader.Shape>()
        val uncertain = mutableMapOf<Int, GlyphReader.Shape>()

        fun shiftAfter(at: Int) {
            for (map in listOf(exemplars, uncertain, letters, digits))
                for (i in map.keys.filter { it >= at }.sortedDescending())
                    map[i + 2] = map.getValue(i).also { map.remove(i) }
        }

        fun resolve(text: String, learn: Boolean = true): String {
            if (learn && history != null) for ((at, shape) in digits) {
                if (text.getOrNull(at) != '0') continue
                var left = at
                var right = at + 1
                while (left > 0 && text[left - 1].isDigit()) left--
                while (right < text.length && text[right].isDigit()) right++
                if (right - left >= 2 && text.getOrNull(left - 1)?.isLetter() != true &&
                    text.getOrNull(right)?.isLetter() != true && (left until right).any { text[it] != '0' })
                    history.record(shape, digit = true)
            }
            // Count only letters next to other letters in prose, never the
            // inferred corrections themselves or a standalone round icon.
            if (text.none { it in 'a'..'z' } || codeHint.containsMatchIn(text)) return text
            if (learn) for ((at, shape) in exemplars) {
                if (text.getOrNull(at) == 'O' && (text.getOrNull(at - 1)?.isLetter() == true ||
                    text.getOrNull(at + 1)?.isLetter() == true)) history?.record(shape, digit = false)
            }
            if (uncertain.isEmpty()) return text
            val chars = text.toCharArray()
            for ((at, shape) in uncertain) {
                if (text.getOrNull(at) != '0') continue
                var l = at
                var r = at + 1
                while (l > 0 && text[l - 1].isLetterOrDigit()) l--
                while (r < text.length && text[r].isLetterOrDigit()) r++
                if (r - l < 6 || text[l] !in 'A'..'Z' || text[r - 1] !in 'A'..'Z') continue
                if (digits.containsValue(shape) || history?.isDigit(shape) == true) continue
                val count = (l until r).count { text[it] == '0' }
                if (count !in 1..2) continue
                fun same(i: Int) = i in l until r && (uncertain[i] == shape ||
                    letters[i] == shape || exemplars[i] == shape)
                // Require a pair, never an isolated zero or three round
                // characters in a row. A weak pair needs independent evidence.
                val before = same(at - 1)
                if (before == same(at + 1)) continue
                val partner = if (before) at - 1 else at + 1
                if (same(if (before) at - 2 else at + 2)) continue
                if (count == 2 && text[partner] != '0') continue
                if (exemplars[partner] != shape && history?.known(shape) != true) {
                    // A cold font can still present a mixed O/0 pair in a
                    // long word. Require the same ink and prose around it.
                    if (count != 1 || letters[partner] != shape || r - l < 8 ||
                        prose.findAll(text).take(2).count() < 2 || text.count(Char::isDigit) > 1) continue
                }
                if ((l until r).any { text[it] !in 'A'..'Z' && (text[it] != '0' || uncertain[it] != shape) }) continue
                val start = text.lastIndexOf('\n', l) + 1
                val stop = text.indexOf('\n', r).let { if (it < 0) text.length else it }
                if ((start until stop).none { text[it] in 'a'..'z' }) continue
                if (l > 0 && text[l - 1] in "#-_/=" || r < text.length && text[r] in "#-_/=") continue
                chars[at] = 'O'
            }
            return chars.concatToString()
        }
    }

    private val pronoun = Regex("""(?i)\b(?:I|you|he|she|it|we|they|who|that|there)['’]$""")

    // Greedy CTC. Ignore consecutive duplicates unless separated by blank ID 0.
    fun decode(scores: FloatBuffer, steps: Int, letters: String, line: Line? = null,
        mask: BooleanArray? = null, stride: Int = 0, round: RoundLetters? = null, offset: Int = 0): String? {
        val text = StringBuilder()
        var previous = -1
        var priorCorrection = false
        var possibleL = -1
        var quoteEnd = -1
        var previousL = -1
        var confirmedPair: Stems? = null
        var thinEdits: MutableList<Int>? = null
        var sum = 0f
        var scored = 0
        // One bulk read per time step. Per-label direct-buffer access dominates
        // decoding on ART for the 6.9k-class vocabulary.
        val step = FloatArray(letters.length + 1)
        repeat(steps) { tick ->
            // This model emits softmax probabilities. A class above .51
            // necessarily wins, including the many blank or padded positions.
            if (scores.remaining() < step.size) throw java.nio.BufferUnderflowException()
            val start = scores.position()
            if (scores.get(start) > .51f) {
                scores.position(start + step.size)
                previous = 0
                return@repeat
            }
            scores.get(step)
            var best = step[0]
            var id = 0
            for (k in 1..letters.length) {
                val v = step[k]
                if (v > best) {
                    best = v
                    id = k
                    if (v > .51f) break
                }
            }
            if (id != 0 && id != previous) {
                var ch = letters[id - 1]
                var confirmed = false
                if (line != null && mask != null) {
                    if (best in 0.30f..0.75f && ch.code >= 192 && accents.any { ch in it }) {
                        val slope = line.accent(mask, stride, line.sourceX(tick))
                        accentWinner(ch, step, letters, slope)?.let { ch = it; confirmed = true }
                    }
                    if (possibleL >= 0) {
                        if (ch == 'l' && best >= .80f && text.length >= 2 &&
                            text[text.length - 2] in 'A'..'Z' &&
                            (text.length == 2 || !text[text.length - 3].isLetterOrDigit()) &&
                            line.pairedStems(mask, stride, possibleL - 1, line.sourceX(tick) + 1) != null) {
                            if (thinEdits == null) thinEdits = mutableListOf()
                            thinEdits?.add(text.lastIndex)
                        }
                        possibleL = -1
                    }
                    if (ch == 'I' && best <= .80f && letters.indexOf('l').let { it >= 0 && step[it + 1] >= .16f })
                        possibleL = line.sourceX(tick)
                    // Recover a lost contraction ending only when an earlier
                    // decoded "ll" on this same line confirms the stroke style.
                    if (ch == 'l' && best >= .90f) {
                        val x = line.sourceX(tick)
                        if (previousL >= 0)
                            confirmedPair = line.pairedStems(mask, stride, previousL - 1, x + 1)
                        previousL = x
                    } else previousL = -1
                    if (quoteEnd >= 0) {
                        if (ch == ' ' && pronoun.containsMatchIn(text) &&
                            confirmedPair != null &&
                            line.pairedStems(mask, stride, quoteEnd + 1, line.sourceX(tick) + 1) == confirmedPair) {
                            if (thinEdits == null) thinEdits = mutableListOf()
                            thinEdits?.add(text.length)
                        }
                        quoteEnd = -1
                    }
                    if (confirmedPair != null && ch in "'’" && best >= .85f)
                        quoteEnd = line.cell(mask, stride, line.sourceX(tick))?.last ?: -1
                    if (round != null && (ch == 'O' || ch == '0')) {
                        val shape = line.shape(mask, stride, line.sourceX(tick))
                        val at = offset + text.length - text.takeWhile { it.isWhitespace() }.length
                        if (shape != null && ch == 'O') {
                            round.letters[at] = shape
                            if (best >= .90f) round.exemplars[at] = shape
                        }
                        if (shape != null && ch == '0' && best >= .96f) round.digits[at] = shape
                        if (shape != null && ch == '0' && best <= .92f) {
                            val other = letters.indexOf('O')
                            if (other >= 0 && step[other + 1] >= .075f) {
                                round.uncertain[at] = shape
                            }
                        }
                    }
                }
                if (!confirmed && best !in .4f..1.001f) return null
                // Two adjacent raw classes can become one accent after
                // disambiguation. Collapse only in the very same ink cell.
                val changed = ch != letters[id - 1]
                if (previous > 0 && (priorCorrection || changed) && text.lastOrNull() == ch &&
                    line != null && mask != null &&
                    line.cell(mask, stride, line.sourceX(tick))?.contains(line.sourceX(tick - 1)) == true) {
                    previous = id
                    priorCorrection = true
                    return@repeat
                }
                priorCorrection = changed
                text.append(ch)
                sum += best
                scored++
            }
            previous = id
        }
        if (sum < .91f * scored) return null
        thinEdits?.let { edits ->
            if (text.none { it.isDigit() || it in "#_/=" } && !codeHint.containsMatchIn(text) &&
                text.count { it in 'a'..'z' } >= 3) {
                for (i in edits.asReversed()) {
                    if (text[i] == 'I') {
                        if (text.getOrNull(i + 2)?.isUpperCase() != true) text.setCharAt(i, 'l')
                    } else if (text.getOrNull(i + 1)?.isLowerCase() == true) {
                        // Adjust later character offsets for this line only.
                        text.insert(i, "ll")
                        round?.shiftAfter(offset + i - text.takeWhile { it.isWhitespace() }.length)
                    }
                }
            }
        }
        return text.toString().trim().takeIf { it.count(Char::isLetterOrDigit) >= 2 }
    }
}
