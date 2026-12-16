// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/** Compact Latin text. Compare strokes on a five-column grid without discarding
 * baseline and x-height, which distinguish O/o, I/l/i, commas and apostrophes. */
internal object SmallLatin {
    // Independent schematic stroke masks, not a game font. Narrow and dotted
    // strokes are classified geometrically before matching these masks.
    private val lower = mapOf(
        'a' to intArrayOf(14, 1, 15, 17, 17, 15),
        'b' to intArrayOf(16, 16, 30, 17, 17, 17, 30),
        'c' to intArrayOf(14, 17, 16, 16, 17, 14),
        'd' to intArrayOf(1, 1, 15, 17, 17, 17, 15),
        'e' to intArrayOf(14, 17, 31, 16, 16, 15),
        'f' to intArrayOf(2, 4, 4, 31, 4, 4, 4, 4),
        'g' to intArrayOf(15, 17, 17, 15, 1, 14),
        'h' to intArrayOf(16, 16, 22, 25, 17, 17, 17),
        'j' to intArrayOf(2, 0, 2, 2, 2, 2, 2, 2, 18, 12),
        'k' to intArrayOf(16, 16, 17, 18, 28, 18, 17),
        'm' to intArrayOf(26, 21, 21, 21, 21, 21),
        'n' to intArrayOf(22, 25, 17, 17, 17, 17),
        'o' to intArrayOf(14, 17, 17, 17, 17, 14),
        'p' to intArrayOf(30, 17, 17, 30, 16, 16),
        'q' to intArrayOf(15, 17, 17, 15, 1, 1),
        'r' to intArrayOf(22, 25, 16, 16, 16, 16),
        's' to intArrayOf(14, 17, 24, 6, 1, 30),
        't' to intArrayOf(4, 4, 31, 4, 4, 4, 3),
        'u' to intArrayOf(17, 17, 17, 17, 19, 13),
        'v' to intArrayOf(17, 17, 17, 10, 10, 4),
        'w' to intArrayOf(17, 17, 21, 21, 21, 10),
        'x' to intArrayOf(17, 10, 4, 4, 10, 17),
        'y' to intArrayOf(17, 17, 17, 15, 1, 14),
        'z' to intArrayOf(31, 2, 4, 8, 16, 31)
    )
    // Alternative stroke families of 5×7 capitals. Rounded corners can make G
    // closer to O by pixel count, and a thinner diagonal can turn N into M.
    // Never prefer a variant over a tied or exact match in the base alphabet.
    private val alternateCaps = listOf(
        'C' to intArrayOf(14, 17, 16, 16, 16, 17, 14),
        'G' to intArrayOf(14, 17, 16, 23, 17, 17, 14),
        'M' to intArrayOf(17, 27, 21, 17, 17, 17, 17),
        'N' to intArrayOf(17, 25, 21, 19, 17, 17, 17),
        'N' to intArrayOf(17, 25, 21, 21, 19, 17, 17),
        'S' to intArrayOf(14, 17, 16, 14, 1, 17, 14),
    )
    private val question = intArrayOf(14, 17, 1, 2, 4, 0, 4)
    private val digits = listOf(
        intArrayOf(14, 17, 19, 21, 25, 17, 14), intArrayOf(4, 12, 4, 4, 4, 4, 14),
        intArrayOf(14, 17, 1, 2, 4, 8, 31), intArrayOf(14, 17, 1, 6, 1, 17, 14),
        intArrayOf(2, 6, 10, 18, 31, 2, 2), intArrayOf(31, 16, 30, 1, 1, 17, 14),
        intArrayOf(14, 16, 16, 30, 17, 17, 14), intArrayOf(31, 1, 2, 4, 8, 8, 8),
        intArrayOf(14, 17, 17, 14, 17, 17, 14), intArrayOf(14, 17, 17, 15, 1, 1, 14)
    )

    private data class Cell(val x: Int, val y: Int, val w: Int, val rows: IntArray) {
        val bottom get() = y + rows.size - 1
        fun recognize(base: Int, caps: List<IntArray>): Char? {
            val descends = bottom > base
            // In a seven-pixel font, a full-height round capital and a
            // rescaled lowercase letter can have identical outline scores.
            val sevenPixelCap = base == 6 && y == 0
            val tall = base - y >= 7
            if (w <= 2) return when {
                bottom < base - 2 && rows.size <= 4 -> '\''
                rows.size <= 4 -> if (descends) ',' else '.'
                0 in rows -> when {
                    rows.indexOf(0) >= 3 -> '!'
                    rows.size - rows.lastIndexOf(0) >= 4 -> 'i'
                    else -> ':'
                }
                else -> 'l'
            }
            if (rows.size == 1) return '-'
            if (rows.size < 5) return null
            var score = Int.MAX_VALUE
            var letter = '?'
            fun match(ch: Char, template: IntArray) {
                var diff = 0
                for (i in rows.indices) {
                    val ref = template[(2 * i + 1) * template.size / (2 * rows.size)]
                    diff += Integer.bitCount(ref xor rows[i])
                    if (diff >= score) return
                }
                if (diff < score) { score = diff; letter = ch }
            }
            if (!descends && base - y >= 6) {
                if (0 in rows) match('?', question)
                for ((i, glyph) in caps.withIndex()) {
                    match('A' + i, glyph)
                    if (score == 0) return letter
                }
                for ((i, glyph) in digits.withIndex()) match('0' + i, glyph)
                if (score > 0 && rows.size == 7 && w == 5 && bottom == base) {
                    for ((ch, variant) in alternateCaps) match(ch, variant)
                }
            }
            for ((ch, glyph) in lower) {
                if (descends != (ch in "gjpqy")) continue
                if (tall != (ch in "bdfhjkt") && base - y != 6) continue
                val sameOutline = ch in "cosuvwxz"
                match(if (sevenPixelCap && sameOutline) ch.uppercaseChar() else ch, glyph)
            }
            return letter.takeIf { score <= if (w == 4) rows.size else rows.size + 2 }
        }
    }

    // Integer-sized bitmap text sometimes appears alongside unscaled labels.
    // Infer the scale per line and only collapse *identical* pixel replicas.
    private fun cells(mask: BooleanArray, w: Int, line: IntRange): List<Cell>? {
        val length = line.last - line.first + 1
        if (length !in 6..48) return null
        val runs = mutableListOf<IntRange>()
        var widest = 0
        var x = 0
        fun blank(i: Int) = line.none { mask[it * w + i] }
        while (x < w) {
            if (blank(x)) { x++; continue }
            val start = x
            while (x < w && !blank(x)) x++
            widest = maxOf(widest, x - start)
            if (widest > 20 || runs.size == 100) return null
            runs.add(start until x)
        }
        if (runs.size < 2) return null
        val scale = when {
            widest % 5 == 0 -> widest / 5
            widest % 4 == 0 -> widest / 4
            else -> return null
        }
        if (length % scale != 0 || length / scale !in 6..12) return null
        return runs.map { run ->
            val width = run.last - run.first + 1
            if (width % scale != 0) return null
            val bits = IntArray(length / scale)
            for (dy in 0 until length) {
                val offset = (line.first + dy) * w + run.first
                var row = 0
                for (j in 0 until width) {
                    if (scale > 1 && j % scale != 0 && mask[offset + j] != mask[offset + j - 1]) return null
                    if (mask[offset + j]) row = row or (16 shr (j / scale))
                }
                if (dy % scale != 0 && row != bits[dy / scale]) return null
                bits[dy / scale] = row
            }
            // A four-column font keeps the outline but omits one interior
            // column. Expand the right inner stroke before matching the grid.
            if (width / scale == 4) for (i in bits.indices) {
                val row = bits[i]
                bits[i] = (row and 28) or ((row and 6) shr 1)
            }
            val top = bits.indexOfFirst { it != 0 }
            Cell(run.first / scale, top, width / scale, bits.copyOfRange(top, bits.indexOfLast { it != 0 } + 1))
        }
    }

    fun read(mask: BooleanArray, w: Int, lines: List<IntRange>, caps: List<IntArray>): String? {
        val result = mutableListOf<String>()
        for (line in lines) {
            val cells = cells(mask, w, line) ?: return null
            val letters = cells.count { it.rows.size >= 5 && !(it.w <= 2 && it.rows.indexOf(0) >= 3) }
            if (letters < 2 || cells.count { it.w >= 4 && it.rows.size >= 5 } * 2 < letters) return null
            // A full stop or a run of quotes does not establish the baseline.
            val bottoms = IntArray(12)
            for (cell in cells) if (cell.rows.size >= 5) bottoms[cell.bottom]++
            val base = bottoms.indices.maxBy { bottoms[it] }
            if (base < 5) return null
            if (cells.size == 2) {
                // Avoid accepting two icons as a short label on an approximate match.
                if (cells.any { cell -> caps.none { it.contentEquals(cell.rows) } }) return null
            }
            val text = StringBuilder()
            for ((i, cell) in cells.withIndex()) {
                val c = cell.recognize(base, caps) ?: return null
                val prev = cells.getOrNull(i - 1)
                if (prev != null) {
                    val gap = cell.x - prev.x - prev.w
                    // A narrow i/l has a three-column side bearing. A full-width
                    // glyph does not. Preserve a short gap between wide letters.
                    val narrowPair = prev.w <= 2 && cell.w <= 2 && cell.x - prev.x <= 6
                    if (!narrowPair && (gap >= 4 || gap == 3 && prev.w == 5 && cell.w >= 3)) text.append(' ')
                }
                text.append(c)
            }
            result.add(text.toString())
        }
        return result.joinToString("\n")
    }
}
