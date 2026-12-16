// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/** Greedy models sometimes emit the entire Chinese clause again, separated
 * by a token boundary. Never trim a prefix, a suffix or a neighbouring row. */
internal object TranslationEcho {
    // A decoded private-use symbol has no agreed meaning in the overlay font.
    // Reject the whole candidate so that another model can translate the input.
    fun usable(text: String): Boolean {
        if (text.isBlank() || "<unk>" in text) return false
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            if (cp == 0xfffd || cp in 0xd800..0xdfff || cp in 0xe000..0xf8ff ||
                cp in 0xf0000..0x10ffff || cp < 32 && cp != 9 && cp != 10 && cp != 13) return false
            i += Character.charCount(cp)
        }
        return true
    }

    // Retrying once with clause punctuation removed can rescue a symbol-only
    // decode. Keep every letter, accent, word boundary, quote and apostrophe.
    private val stops = Regex("""[.,!?;:，。！？、；：¿¡]+""")
    private val blanks = Regex("""[ \t]+""")

    suspend fun recover(source: String, result: String, retry: suspend (String) -> String?): String? {
        if (result.any(Char::isLetterOrDigit) || source.count(Char::isLetter) < 2 ||
            source.any(Char::isDigit) || '\n' in source) return result
        val text = blanks.replace(stops.replace(source, " "), " ").trim()
        if (text == source || text.isEmpty()) return null
        return retry(text)?.takeIf { usable(it) && it.any(Char::isLetter) }
    }

    private val copies = Regex("""([一-鿿]{4,})(?:[ \t　]+\1)+([。.]?)""")
    private val spaces = Regex("[ \t]+")

    // Protect an explicit amount when the decoder changes only the
    // currency or the decimal separator. Never turn a count into a price.
    internal object Price {
        private val price = Regex("""([0-9]+(?:[.,][0-9]+)*)[ 　]*(ユーロ|ドル|ウォン|日元|日圓|韩元|韓元|欧元|歐元|美元|元|円|원)""")
        private val amount = Regex("""(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)(?:\.[0-9]{1,2})?""")
        private val koreanEnding = Regex("""^(?:이|입|에|을|으|만|짜|씩|과|보|도|부|까|은|인)""")
        private val yuanEnding = Regex("""^(?:起|以上|以下|以内|以內|每|一|免|可|合|包|或|整)""")

        private fun one(text: String): MatchResult? {
            val match = price.findAll(text).singleOrNull() ?: return null
            val prefix = text.getOrNull(match.range.first - 1)
            if (prefix != null && prefix in ".,+-−:/~%¥￥₩$€£") return null
            return match
        }

        fun preserve(input: String, output: String, src: String, dst: String): String {
            if (input.length > 512 || output.length > 512) return output
            val japanese = dst == "ja" && src.startsWith("zh")
            if (!japanese && !(dst.startsWith("zh") && (src == "ko" || src == "ja"))) return output
            val original = one(input) ?: return output
            val suffix = input.substring(original.range.last + 1)
            val attached = suffix.firstOrNull()?.isLetter() == true
            val unit = when (original.groupValues[2]) {
                "元" -> {
                    // Keep the printed unit. Its country is unspecified.
                    if (!japanese || attached && !yuanEnding.containsMatchIn(suffix)) return output
                    "元"
                }
                "円" -> if (src != "ja") return output else if (dst == "zh-TW") "日圓" else "日元"
                "원" -> {
                    if (src != "ko" || attached && !koreanEnding.containsMatchIn(suffix)) return output
                    if (dst == "zh-TW") "韓元" else "韩元"
                }
                else -> return output
            }
            val value = original.groupValues[1]
            if (!amount.matches(value)) return output
            val rendered = one(output) ?: return output
            if (value.filter(Char::isDigit) != rendered.groupValues[1].filter(Char::isDigit)) return output
            return output.replaceRange(rendered.range, value + unit)
        }
    }

    private const val marks = "?？!！"
    // Some models keep decoding isolated punctuation after an already
    // complete question or exclamation. Respect emphasis in the game text.
    private val trailingMarks = Regex("""[?？!！](?:[ \t　]+[?？!！]){2,}$""")

    fun clean(source: String, translated: String): String {
        if (translated.isNotEmpty() && source.isNotEmpty() && translated.last() in marks && source.last() in marks &&
            source.count { it in marks } == 1 && translated.any { it in '一'..'鿿' }) {
            val tail = trailingMarks.find(translated)
            if (tail != null && tail.range.first > 0 &&
                (source.last() in "?？") == (tail.value.first() in "?？") &&
                translated.substring(0, tail.range.first).none { it in marks || it == '\n' }) {
                return translated.take(tail.range.first + 1)
            }
        }
        if (translated.length < 9 || translated.none { it == ' ' || it == '\t' || it == '　' }) return translated
        val match = copies.matchEntire(translated) ?: return translated
        val phrase = match.groupValues[1]
        // Preserve reduplication, rhythmic words and sound effects.
        if (phrase.toSet().size != phrase.length) return translated
        // Require one plain, word-delimited source clause. Punctuation, numbers,
        // protected names, repeated words and unsegmented scripts are ambiguous.
        val words = source.trim().removeSuffix(".").lowercase().split(spaces)
        if (words.size < 3 || words.toSet().size != words.size || words.any { word ->
                word.any { !it.isLetter() || Character.UnicodeScript.of(it.code) != Character.UnicodeScript.LATIN }
            }) return translated
        return phrase + match.groupValues[2]
    }
}
