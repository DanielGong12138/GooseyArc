// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import java.math.BigDecimal

/**
 * E6-E general number matrix: the player names the rows and columns and types every multiplier. Nothing is built
 * in (no game data, no type chart): a new matrix is all 1. A cell can be looked up, or a row combined with
 * several columns (product, as for stacked multipliers).
 */
data class ToolMatrix(val name: String, val rows: List<String>, val cols: List<String>, val cells: List<List<BigDecimal>>) {
    init {
        require(rows.size in 1..MAX && cols.size in 1..MAX) { "size" }
        require(cells.size == rows.size && cells.all { it.size == cols.size }) { "shape" }
    }
    fun at(r: Int, c: Int): BigDecimal = cells[r][c]
    fun set(r: Int, c: Int, v: BigDecimal) = copy(cells = cells.mapIndexed { i, row -> if (i != r) row else row.mapIndexed { j, x -> if (j == c) v else x } })
    /** Product of row [r] with every column in [cs] (cs may repeat). */
    fun combine(r: Int, cs: List<Int>): BigDecimal = cs.fold(BigDecimal.ONE) { acc, c -> acc.multiply(at(r, c), ToolCalc.MC) }

    fun resize(nRows: Int, nCols: Int): ToolMatrix {
        val nr = nRows.coerceIn(1, MAX); val nc = nCols.coerceIn(1, MAX)
        return ToolMatrix(name, List(nr) { rows.getOrNull(it) ?: "R${it + 1}" }, List(nc) { cols.getOrNull(it) ?: "C${it + 1}" },
            List(nr) { r -> List(nc) { c -> cells.getOrNull(r)?.getOrNull(c) ?: BigDecimal.ONE } })
    }
    fun renameRow(i: Int, n: String) = copy(rows = rows.mapIndexed { k, x -> if (k == i) clean(n) else x })
    fun renameCol(i: Int, n: String) = copy(cols = cols.mapIndexed { k, x -> if (k == i) clean(n) else x })

    /** Tab separated text: name, then a header line of columns, then each row label followed by its values. */
    fun toText(): String = buildString {
        append("v1\t").append(clean(name)).append('\n')
        append(cols.joinToString("\t") { clean(it) }).append('\n')
        rows.forEachIndexed { i, r -> append(clean(r)); cells[i].forEach { append('\t').append(it.toPlainString()) }; append('\n') }
    }

    companion object {
        const val MAX = 24
        val LIMIT: BigDecimal = BigDecimal("1e9")
        fun blank(name: String, nRows: Int, nCols: Int): ToolMatrix =
            ToolMatrix(clean(name), List(nRows.coerceIn(1, MAX)) { "R${it + 1}" }, List(nCols.coerceIn(1, MAX)) { "C${it + 1}" },
                List(nRows.coerceIn(1, MAX)) { List(nCols.coerceIn(1, MAX)) { BigDecimal.ONE } })
        fun clean(s: String) = s.replace(Regex("[\\t\\r\\n]"), " ").trim().take(24)

        /** A typed cell value: a plain number within ±1e9, at most 6 decimals; null when not acceptable. */
        fun parseCell(s: String): BigDecimal? = runCatching { BigDecimal(s.trim()) }.getOrNull()
            ?.takeIf { it.abs() <= LIMIT && it.stripTrailingZeros().scale() <= 6 }

        fun fromText(s: String?): ToolMatrix? = runCatching {
            val lines = s!!.trimEnd('\n').split("\n")
            val head = lines[0].split("\t"); require(head[0] == "v1")
            val cols = lines[1].split("\t")
            val body = lines.drop(2).map { it.split("\t") }
            ToolMatrix(head.getOrElse(1) { "" }, body.map { it[0] }, cols, body.map { r -> r.drop(1).map { parseCell(it)!! } })
        }.getOrNull()
    }
}
