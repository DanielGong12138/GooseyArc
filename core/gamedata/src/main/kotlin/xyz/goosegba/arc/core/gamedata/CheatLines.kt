// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

/**
 * Normalise a whole entry without reordering action codes or their operands. For encoded GBA
 * programs the core must also validate the decoded actions before saving and again on apply.
 */
object CheatLines {
    enum class Kind {
        GBA_RAW, GB_GAMESHARK, NDS_AR, GBA_CB, GBA_GS_V12, GBA_GS_V12_RAW,
        GBA_AR_V3, GBA_AR_V3_RAW, GBA_AUTO, GBA_V12, GBA_V3,
        FC_GAME_GENIE, FC_RAW;

        val fc get() = this == FC_GAME_GENIE || this == FC_RAW
        val gba get() = !fc && this != GB_GAMESHARK && this != NDS_AR
        val needsCoreCheck get() = fc || this == NDS_AR || gba && this != GBA_RAW
    }

    /** Old AUTO entries may contain arbitrary inactive text. Never reinterpret it as an action code. */
    fun storedKind(platform: Kind, cheat: Cheat): Kind? {
        val tag = cheat.format.uppercase()
        if (platform.fc) return Kind.entries.firstOrNull { it.fc && it.name == tag }
        if (tag == "AUTO" || tag == "RAW") {
            if (!platform.gba) return platform
            return Kind.GBA_RAW.takeIf { cheat.code.lineSequence().all { it.isBlank() || ':' in it && '+' !in it } }
        }
        return Kind.entries.firstOrNull { it.name == tag && (it == platform || it.gba && platform.gba) }
    }

    sealed interface Check {
        /** Normalised lines (upper case, trimmed, no empty lines). */
        data class Ok(val kind: Kind, val lines: List<String>) : Check
        /** [line] is 1-based. */
        data class Bad(val line: Int, val text: String) : Check
        data class Ambiguous(val line: Int) : Check
        data object Empty : Check
    }

    private val gbaRaw = Regex("^[0-9A-F]{8}:([0-9A-F]{2}|[0-9A-F]{4}|[0-9A-F]{8})$")
    private val ndsAr = Regex("^[0-9A-F]{8} [0-9A-F]{8}$")
    private val gbGs = Regex("^01[0-9A-F]{6}$")
    private val fcGenie = Regex("[APZLGITYEOXUKSVN]{6}([APZLGITYEOXUKSVN]{2})?")
    private val fcRaw = Regex("[0-9A-F]{4}:([0-9A-F]{2}:)?[0-9A-F]{2}")
    private val spaces = Regex("[ \\t]+")
    private val pair = Regex("([0-9A-F]{8}) ?([0-9A-F]{2}|[0-9A-F]{4}|[0-9A-F]{8})")
    private val groupedPair = Regex("([0-9A-F]{4} ?[0-9A-F]{4})([ :])([0-9A-F]{2}|[0-9A-F]{4}(?: ?[0-9A-F]{4})?)")
    private val groupedGb = Regex("[0-9A-F]{4} [0-9A-F]{4}|[0-9A-F]{2}(?: [0-9A-F]{2}){3}")
    private val groupedGenie = Regex("[A-Z]{3}[ -][A-Z]{3}|[A-Z]{4}[ -][A-Z]{4}")
    private val cb = Regex("[0-9A-F]{8} [0-9A-F]{4}")
    private val slide = Regex("[0-9A-F]{4} [0-9A-F]{4} [0-9A-F]{4}")
    private val colon = Regex(" *: *")
    private val hexPrefix = Regex("(^|[ :])0X(?=[0-9A-F]{1,16}([ :]|$))")
    private fun workRam(address: Long, width: Int) =
        address in 0x02000000L..(0x02040000L - width) || address in 0x03000000L..(0x03008000L - width)

    fun lineOk(kind: Kind, l: String): Boolean = when (kind) {
        Kind.FC_GAME_GENIE -> fcGenie.matches(l)
        Kind.FC_RAW -> fcRaw.matches(l) && l.take(4).toInt(16) !in 0x2000..0x5fff
        Kind.GBA_CB -> cb.matches(l)
        Kind.GBA_GS_V12, Kind.GBA_GS_V12_RAW, Kind.GBA_AR_V3, Kind.GBA_AR_V3_RAW,
        Kind.GBA_AUTO, Kind.GBA_V12, Kind.GBA_V3 -> ndsAr.matches(l)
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
            workRam(a, w)
        }
        Kind.GB_GAMESHARK -> gbGs.matches(l) && run {
            val a = (l.substring(6, 8) + l.substring(4, 6)).toInt(16)
            a in 0xC000..0xDFFF
        }
    }

    private fun joinGroups(line: String): String =
        groupedPair.matchEntire(line)?.destructured?.let { (a, separator, b) ->
            a.replace(" ", "") + separator + b.replace(" ", "")
        } ?: line

    // A run of four-digit groups may be CB triples or GS/AR quadruples. A dozen
    // groups supports both, so require a selected dialect or a prior CB action.
    private fun groupsPerAction(format: Kind, groups: Int): Int {
        val cb = (format == Kind.GBA_AUTO || format == Kind.GBA_CB) && groups % 3 == 0
        val long = format != Kind.GBA_CB && format != Kind.GBA_RAW && groups % 4 == 0
        return when {
            cb == long -> 0
            cb -> 3
            else -> 4
        }
    }

    // Chat and PDF clipboard text can replace line breaks with spaces. Only split at
    // token boundaries, never guess widths in a continuous stream of hex digits.
    private fun gbaActions(line: String, pasted: Boolean, format: () -> Kind) = sequence {
        for (part in line.splitToSequence('+')) {
            val text = part.trim()
            val normalized = text.uppercase().replace(spaces, " ").replace('：', ':').replace(colon, ":")
            // Only strip explicit field prefixes on fresh input. Keep leading zeroes
            // for width detection and never splice two adjacent literals together.
            val code = if (pasted && "0X" in normalized) normalized.replace(hexPrefix, "$1") else normalized
            // Two shortest actions (8 + 2 each) and their separator need 21 characters.
            if (!pasted || code.length < 21 || ' ' !in code) {
                yield(text to if (pasted) joinGroups(code) else code)
                continue
            }
            val words = code.split(' ')
            var index = 0
            while (index < words.size) {
                val word = words[index++]
                if (word.length != 4) {
                    yield(text to if (word.length == 8 && index < words.size) "$word ${words[index++]}" else word)
                } else if (words.getOrNull(index)?.getOrNull(4) == ':') {
                    yield(text to word + words[index++])
                } else {
                    var start = index - 1
                    while (index < words.size && words[index].length == 4) index++
                    val width = groupsPerAction(format(), index - start)
                    if (width == 0) {
                        yield(text to word) // incomplete or ambiguous, fail on this physical line
                        break
                    }
                    while (start < index) {
                        yield(text to joinGroups(words.subList(start, start + width).joinToString(" ")))
                        start += width
                    }
                }
            }
        }
    }

    private fun checkGba(kind: Kind, code: String, pasted: Boolean): Check {
        val out = ArrayList<String>()
        var format = kind
        var pendingPlus = 0
        code.lineSequence().forEachIndexed { i, line ->
            if (line.isBlank()) return@forEachIndexed
            var input = line
            // A copied '+' may wrap onto either adjacent line or its own line.
            // Keep physical line numbers and require an action on both sides.
            if (pasted) {
                input = line.trim()
                if (input.startsWith('+') && (out.isEmpty() || pendingPlus != 0))
                    return Check.Bad(i + 1, "")
                pendingPlus = if (input.endsWith('+')) i + 1 else 0
                if (input == "+") return@forEachIndexed
                input = input.removePrefix("+").removeSuffix("+")
            }
            for ((t, action) in gbaActions(input, pasted) { format }) {
                var l = action
                val fields = pair.matchEntire(l.replace(':', ' '))?.destructured
                val addressForm = ':' in l
                if (out.isEmpty() && kind == Kind.GBA_AUTO) {
                    format = when {
                        fields == null -> return Check.Bad(i + 1, t)
                        addressForm && fields.component2().length == 8 -> Kind.GBA_RAW
                        // A GS byte write can also look like a raw 32-bit write. Require user intent.
                        fields.component2().length == 8 -> {
                            if (workRam(fields.component1().toLong(16), 1)) return Check.Ambiguous(i + 1)
                            Kind.GBA_AUTO
                        }
                        l.startsWith("02") || l.startsWith("03") -> Kind.GBA_RAW
                        else -> Kind.GBA_CB
                    }
                }
                if (fields != null) {
                    val (a, b) = fields
                    // A space-separated 8+8 pair may be an encoded instruction, even inside a RAW list.
                    if (kind == Kind.GBA_AUTO && b.length == 8 && addressForm != (format == Kind.GBA_RAW))
                        return Check.Bad(i + 1, t)
                    l = when {
                        format == Kind.GBA_RAW -> "$a:$b"
                        // Accept zero-padded values only with an explicit CB selection.
                        kind == Kind.GBA_CB && b.length == 8 && b.startsWith("0000") -> "$a ${b.takeLast(4)}"
                        else -> "$a $b"
                    }
                } else if (format == Kind.GBA_CB && slide.matches(l)) {
                    l = l.replaceFirst(" ", "")
                }
                if (format.needsCoreCheck && out.size >= 128) return Check.Bad(i + 1, t)
                if (!lineOk(format, l)) return Check.Bad(i + 1, t)
                out += l
            }
        }
        if (pendingPlus != 0) return Check.Bad(pendingPlus, "")
        return if (out.isEmpty()) Check.Empty else Check.Ok(format, out)
    }

    /** Fold only known typography from pasted codes. Stored legacy text must not silently become active. */
    private fun normalizedInput(code: String) =
        if (code.all { it.code < 128 }) code else buildString(code.length) {
            for (ch in code.removePrefix("\uFEFF")) append(when (ch) {
                in '０'..'９', in 'Ａ'..'Ｚ', in 'ａ'..'ｚ', '＋', '－', '：' -> ch - 0xFEE0
                '\u2028', '\u2029' -> '\n'
                else -> if (Character.isSpaceChar(ch)) ' ' else ch
            })
        }

    fun checkInput(kind: Kind, code: String): Check = check(kind, normalizedInput(code), pasted = true)

    /** Paste may append a complete line in an NDS condition before the terminator is entered.
     * This is a line-break decision only. Saving and running still require the entire program. */
    fun canSeparateInput(kind: Kind, code: String): Boolean =
        check(kind, normalizedInput(code), pasted = true, allowOpenNds = true) is Check.Ok

    fun check(kind: Kind, code: String): Check = check(kind, code, pasted = false)

    private fun check(kind: Kind, code: String, pasted: Boolean, allowOpenNds: Boolean = false): Check {
        if (kind.gba) return checkGba(kind, code, pasted)
        val raw = code.lines().map { it.trim() }
        val out = ArrayList<String>()
        var depth = 0
        var writes = 0
        raw.forEachIndexed { i, t ->
            if (t.isEmpty()) return@forEachIndexed
            val cleaned = t.uppercase().replace(spaces, " ")
            val l = when (kind) {
                Kind.FC_GAME_GENIE -> when {
                    !pasted -> cleaned.replace("-", "")
                    groupedGenie.matches(cleaned) -> cleaned.removeRange(cleaned.length / 2, cleaned.length / 2 + 1)
                    else -> cleaned
                }
                Kind.GB_GAMESHARK -> if (pasted && groupedGb.matches(cleaned)) cleaned.replace(" ", "")
                    else cleaned
                Kind.FC_RAW -> cleaned.replace('：', ':').replace(colon, ":").replace(' ', ':')
                Kind.NDS_AR -> cleaned.replace('：', ':').replace(colon, " ").let {
                    val pair = if (pasted) joinGroups(it) else it
                    if (pair.length == 16) pair.take(8) + " " + pair.drop(8) else pair
                }
                else -> cleaned
            }
            if (kind.needsCoreCheck && out.size >= 128) return Check.Bad(i + 1, t)
            if (!lineOk(kind, l)) return Check.Bad(i + 1, t)
            if (kind == Kind.NDS_AR) {
                when (l.first()) {
                    in '0'..'2' -> writes++
                    'D' -> if (l[1] == '2') depth = 0 else if (--depth < 0) return Check.Bad(i + 1, t)
                    else -> if (++depth > 16) return Check.Bad(i + 1, t)
                }
            }
            out += l
        }
        if (!allowOpenNds && kind == Kind.NDS_AR && out.isNotEmpty() && (depth != 0 || writes == 0))
            return Check.Bad(raw.indexOfLast { it.isNotEmpty() } + 1, out.last())
        return if (out.isEmpty()) Check.Empty else Check.Ok(kind, out)
    }
}
