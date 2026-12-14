// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

/**
 * D-124 M-5: the cheat formats open on a real core, checked line by line. Only formats verified on self-made test
 * programs are open; everything else (encrypted GameShark / Action Replay / CodeBreaker, Game Genie, ROM patches,
 * I/O addresses) is refused here and again by the core.
 *
 * - GBA: raw address code "AAAAAAAA:VV" / ":VVVV" / ":VVVVVVVV" (8 hex digits of address, 1 / 2 / 4 bytes of value),
 *   work RAM only (EWRAM 0x02000000–0x0203FFFF, IWRAM 0x03000000–0x03007FFF).
 * - GB / GBC: GameShark "01VVAAAA" (value VV, address AAAA low byte first), work RAM 0xC000–0xDFFF only.
 */
object CheatLines {
    enum class Kind { GBA_RAW, GB_GAMESHARK }

    sealed interface Check {
        /** Normalised lines (upper case, trimmed, no empty lines). */
        data class Ok(val kind: Kind, val lines: List<String>) : Check
        /** [line] is 1-based. */
        data class Bad(val line: Int, val text: String) : Check
        data object Empty : Check
    }

    private val gbaRaw = Regex("^[0-9A-F]{8}:([0-9A-F]{2}|[0-9A-F]{4}|[0-9A-F]{8})$")
    private val gbGs = Regex("^01[0-9A-F]{6}$")

    fun lineOk(kind: Kind, l: String): Boolean = when (kind) {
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
        raw.forEachIndexed { i, t ->
            if (t.isEmpty()) return@forEachIndexed
            val l = t.uppercase()
            if (!lineOk(kind, l)) return Check.Bad(i + 1, t)
            out += l
        }
        return if (out.isEmpty()) Check.Empty else Check.Ok(kind, out)
    }
}
