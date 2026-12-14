// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/**
 * Phonetic reading of one mainland six-dot line. Dot assignments and spelling checked against
 * GF 0019—2018 §§5–9 (the symbols retained from 现行盲文) and GB/T 15720—2008 examples:
 * https://www.moe.gov.cn/jyb_sjzl/ziliao/A19/201807/W020180725666187054299.pdf
 * https://ghzrzyw.beijing.gov.cn/biaozhunguanli/bzgj/tytj/202106/P020210616619609916442.pdf#page=16
 *
 * Keeps omitted tones unmarked, including possible neutral tones. Greedy syllable boundaries,
 * no Hanzi guesses, no automatic distinction between er and erhua, no foreign-letter mode.
 */
internal object ChineseBraille {
    private const val SPACE = '\u2800'
    private const val DIGITS = "⠚⠁⠃⠉⠙⠑⠋⠛⠓⠊"
    private const val TONES = "⠁⠂⠄⠆"
    private val initials = mapOf(
        '⠃' to "b", '⠏' to "p", '⠍' to "m", '⠋' to "f", '⠙' to "d", '⠞' to "t",
        '⠝' to "n", '⠇' to "l", '⠛' to "g", '⠅' to "k", '⠓' to "h",
        '⠌' to "zh", '⠟' to "ch", '⠱' to "sh", '⠚' to "r", '⠵' to "z", '⠉' to "c", '⠎' to "s",
    )
    private val finals = mapOf(
        '⠔' to "a", '⠢' to "e", '⠗' to "er", '⠪' to "ai", '⠖' to "ao", '⠮' to "ei",
        '⠷' to "ou", '⠧' to "an", '⠦' to "ang", '⠴' to "en", '⠼' to "eng",
        '⠊' to "i", '⠫' to "ia", '⠜' to "iao", '⠑' to "ie", '⠳' to "iu", '⠩' to "ian",
        '⠭' to "iang", '⠣' to "in", '⠡' to "ing", '⠹' to "iong",
        '⠥' to "u", '⠿' to "ua", '⠽' to "uai", '⠺' to "ui", '⠕' to "uo", '⠻' to "uan",
        '⠶' to "uang", '⠒' to "un", '⠲' to "ong",
        '⠬' to "ü", '⠾' to "üe", '⠯' to "üan", '⠸' to "ün",
    )
    private val apical = setOf("zh", "ch", "sh", "r", "z", "c", "s")
    private val palatals = mapOf("g" to "j", "k" to "q", "h" to "x")
    private val accents = mapOf(
        'a' to "āáǎà", 'e' to "ēéěè", 'i' to "īíǐì",
        'o' to "ōóǒò", 'u' to "ūúǔù", 'ü' to "ǖǘǚǜ",
    )
    private val punctuation = mapOf(
        "⠐⠐⠐" to "……", "⠐⠆" to "。", "⠐⠄" to "？", "⠰⠂" to "！",
        "⠰⠄" to "（", "⠠⠆" to "）", "⠠⠤" to "—", "⠠⠄" to "·",
        "⠐⠤" to "《", "⠤⠂" to "》",
        "⠐" to "，", "⠈" to "、", "⠰" to "；", "⠤" to "：",
    )

    private fun zeroInitial(rime: String): String = when (rime) {
        "i", "in", "ing" -> "y$rime"
        "iu" -> "you"
        "u" -> "wu"
        "ui" -> "wei"
        "un" -> "wen"
        "ong" -> "weng"
        "e" -> "e/o"
        else -> when (rime.first()) {
            'i' -> "y" + rime.drop(1)
            'u' -> "w" + rime.drop(1)
            'ü' -> "yu" + rime.drop(1)
            else -> rime
        }
    }

    private fun spell(onset: String?, rime: String?): String? {
        if (onset == null) return rime?.let(::zeroInitial)
        if (rime == null) return when (onset) {
            in apical -> onset + "i"
            "d" -> "de"
            "m" -> "me"
            "n" -> "ni"
            "t" -> "ta"
            else -> null
        }
        if (rime.startsWith('i') || rime.startsWith('ü')) {
            palatals[onset]?.let { return it + rime.replace('ü', 'u') }
            if (rime.startsWith('ü') && onset != "n" && onset != "l") return null
        }
        if (rime == "e") return when (onset) {
            "b", "p", "f" -> onset + "o"
            "m" -> "me/mo"
            else -> onset + "e"
        }
        return onset + rime
    }

    private fun accent(text: String, tone: Int): String {
        if (tone < 0) return text
        if ('/' in text) return text.split('/').joinToString("/") { accent(it, tone) }
        val pos = text.indexOfFirst { it == 'a' || it == 'e' || it == 'o' }
            .takeIf { it >= 0 } ?: text.indexOfLast { it in accents }
        return text.replaceRange(pos, pos + 1, accents.getValue(text[pos])[tone].toString())
    }

    fun decode(cells: String): String? {
        if (cells.any { it !in SPACE..'\u283f' }) return null
        val out = StringBuilder()
        val open = mutableSetOf<String>()
        var i = 0
        while (i < cells.length) {
            val cell = cells[i]
            if (cell == SPACE) {
                i++
                continue
            }
            // Opening and closing quotes share the same dot pattern.
            val pair = when {
                cells.startsWith("⠘⠘", i) -> "‘’"
                cell == '⠘' -> "“”"
                cells.startsWith("⠰⠆", i) -> "[]"
                else -> null
            }
            if (pair != null) {
                out.append(if (open.remove(pair)) pair.last() else { open.add(pair); pair.first() })
                i += if (pair == "“”") 1 else 2
                continue
            }
            val mark = punctuation.entries.firstOrNull { cells.startsWith(it.key, i) }
            if (mark != null) {
                out.append(mark.value)
                i += mark.key.length
                continue
            }
            if (out.isNotEmpty() && out.last() !in "（《“‘[") out.append(' ')
            // Dots 3456 are also the final eng. After an onset they belong to that syllable.
            if (cell == '⠼' && i + 1 < cells.length && cells[i + 1] in DIGITS) {
                i++
                while (i < cells.length && cells[i] in DIGITS) out.append(DIGITS.indexOf(cells[i++]))
                continue
            }
            val onset = initials[cell]
            if (onset != null) i++
            val following = cells.getOrNull(i)?.let { finals[it] }
            val rime = following?.takeUnless {
                onset in apical && (it.startsWith('i') || it.startsWith('ü') || it == "er")
            }
            val sound = spell(onset, rime) ?: return null
            if (rime != null) i++
            val tone = cells.getOrNull(i)?.let { TONES.indexOf(it) } ?: -1
            if (tone >= 0) i++
            out.append(accent(sound, tone))
        }
        return out.toString().ifEmpty { null }
    }
}
