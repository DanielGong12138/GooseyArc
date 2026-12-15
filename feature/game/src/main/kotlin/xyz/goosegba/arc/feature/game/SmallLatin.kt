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
            val tall = base - y >= 7
            if (w <= 2) return when {
                bottom < base - 2 && rows.size <= 4 -> '\''
                rows.size <= 4 -> if (descends) ',' else '.'
                rows.first() != 0 && 0 in rows -> if (tall) {
                    if (rows[1] == 0) 'i' else '!'
                } else ':'
                else -> 'l'
            }
            if (rows.size == 1) return '-'
            var score = Int.MAX_VALUE
            var letter = '?'
            fun match(ch: Char, template: IntArray) {
                var diff = 0
                for (i in rows.indices) {
                    val ref = template[(2 * i + 1) * template.size / (2 * rows.size)]
                    diff += Integer.bitCount(ref xor rows[i])
                }
                if (diff < score) { score = diff; letter = ch }
            }
            if (!descends && base - y >= 6) {
                for ((i, glyph) in caps.withIndex()) match('A' + i, glyph)
                for ((i, glyph) in digits.withIndex()) match('0' + i, glyph)
            }
            for ((ch, glyph) in lower) {
                if (descends != (ch in "gpqy")) continue
                if (tall != (ch in "bdfhkt") && base - y != 6) continue
                match(ch, glyph)
            }
            return letter.takeIf { score <= rows.size + 2 }
        }
    }

    fun read(mask: BooleanArray, w: Int, lines: List<IntRange>, caps: List<IntArray>): String? {
        val result = mutableListOf<String>()
        for (line in lines) {
            if (line.count() !in 8..12) return null
            val cells = mutableListOf<Cell>()
            var x = 0
            fun blank(i: Int) = line.none { mask[it * w + i] }
            while (x < w) {
                if (blank(x)) { x++; continue }
                val start = x
                while (x < w && !blank(x)) x++
                val width = x - start
                if (width > 5) return null
                val bits = IntArray(line.count()) { i ->
                    var row = 0
                    for (j in 0 until width) if (mask[(line.first + i) * w + start + j]) row = row or (16 shr j)
                    row
                }
                val top = bits.indexOfFirst { it != 0 }
                cells.add(Cell(start, top, width, bits.copyOfRange(top, bits.indexOfLast { it != 0 } + 1)))
            }
            if (cells.size !in 3..100 || cells.count { it.w == 5 } * 2 < cells.size) return null
            val base = cells.groupingBy { it.bottom }.eachCount().maxBy { it.value }.key
            val text = StringBuilder()
            for ((i, cell) in cells.withIndex()) {
                val c = cell.recognize(base, caps) ?: return null
                val prev = cells.getOrNull(i - 1)
                if (prev != null && cell.x - prev.x - prev.w >= 4) text.append(' ')
                text.append(c)
            }
            result.add(text.toString())
        }
        return result.joinToString("\n")
    }
}
