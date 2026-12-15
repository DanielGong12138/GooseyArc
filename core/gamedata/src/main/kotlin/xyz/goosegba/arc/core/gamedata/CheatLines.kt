// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

/**
 * D-124 M-5: the cheat formats open on a real core, checked line by line. Only formats verified on self-made test
 * programs are open; everything else (encrypted GameShark / encrypted Action Replay / CodeBreaker, Game Genie, ROM patches,
 * I/O addresses) is refused here and again by the core.
 *
 * - GBA: raw address code "AAAAAAAA:VV" / ":VVVV" / ":VVVVVVVV" (8 hex digits of address, 1 / 2 / 4 bytes of value),
 *   work RAM only (EWRAM 0x02000000–0x0203FFFF, IWRAM 0x03000000–0x03007FFF).
 * - GB / GBC: GameShark "01VVAAAA" (value VV, address AAAA low byte first), work RAM 0xC000–0xDFFF only.
 */
object CheatLines {
    enum class Kind { GBA_RAW, GB_GAMESHARK, NDS_AR }

    sealed interface Check {
        /** Normalised lines (upper case, trimmed, no empty lines). */
        data class Ok(val kind: Kind, val lines: List<String>) : Check
        /** [line] is 1-based. */
        data class Bad(val line: Int, val text: String) : Check
        data object Empty : Check
    }

    private val gbaRaw = Regex("^[0-9A-F]{8}:([0-9A-F]{2}|[0-9A-F]{4}|[0-9A-F]{8})$")
    private val ndsAr = Regex("^[0-9A-F]{8} [0-9A-F]{8}$")
    private val gbGs = Regex("^01[0-9A-F]{6}$")

    fun lineOk(kind: Kind, l: String): Boolean = when (kind) {
        Kind.NDS_AR -> ndsAr.matches(l) && run {
            val a = l.take(8).toLong(16)
            val b = l.takeLast(8).toLong(16)
            val op = (a ushr 28).toInt()
            val address = a and 0x0fffffff
            val width = when (op) { 2 -> 1; 1, in 7..10 -> 2; else -> 4 }
            when {
                a == 0xd0000000L || a == 0xd2000000L -> b == 0L
                op in 7..10 && (address == 0x04000130L || address == 0x04000136L) -> true
                else -> op <= 10 && address in 0x02000000L..(0x02400000L - width) && address % width == 0L &&
                    (op != 1 || b <= 65535) && (op != 2 || b <= 255)
            }
        }
        Kind.GBA_RAW -> gbaRaw.matches(l) && run {
            val a = l.substring(0, 8).toLong(16)
            val w = (l.length - 9) / 2
            (a >= 0x02000000L && a + w <= 0x02040000L) || (a >= 0x03000000L && a + w <= 0x03008000L)
        }
        Kind.GB_GAMESHARK -> gbGs.matches(l) && run {
            val a = (l.substring(6, 8) + l.substring(4, 6)).toInt(16)
            a in 0xC000..0xDFFF
        }
    }

    fun check(kind: Kind, code: String): Check {
        val raw = code.lines().map { it.trim() }
        val out = ArrayList<String>()
        var depth = 0
        var writes = 0
        raw.forEachIndexed { i, t ->
            if (t.isEmpty()) return@forEachIndexed
            val l = if (kind == Kind.NDS_AR) t.uppercase().replace(Regex("[ \\t]+"), " ") else t.uppercase()
            if (!lineOk(kind, l)) return Check.Bad(i + 1, t)
            if (kind == Kind.NDS_AR) {
                if (out.size >= 128) return Check.Bad(i + 1, t)
                when (l.first()) {
                    in '0'..'2' -> writes++
                    'D' -> if (l[1] == '2') depth = 0 else if (--depth < 0) return Check.Bad(i + 1, t)
                    else -> if (++depth > 16) return Check.Bad(i + 1, t)
                }
            }
            out += l
        }
        if (kind == Kind.NDS_AR && out.isNotEmpty() && (depth != 0 || writes == 0))
            return Check.Bad(raw.indexOfLast { it.isNotEmpty() } + 1, out.last())
        return if (out.isEmpty()) Check.Empty else Check.Ok(kind, out)
    }
}
