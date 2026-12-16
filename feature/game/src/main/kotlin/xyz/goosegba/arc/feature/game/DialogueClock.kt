// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/** Repair a single unambiguous 24-hour clock after decoding. Keep the original
 * sentence for inference: replacing a time with noon can also change the verb. */
internal object DialogueClock {
    private val sourceTime = Regex("""(?:[01][0-9]|2[0-3])[:：][0-5][0-9]""")
    private val period = Regex(
        """(?i)(?:\b(?:morning|evening|afternoon|night|matin|soir|nuit|mañana|tarde|noche|morgens|abends|nachmittags|nachts)\b|(?<![a-z])(?:[ap]\.?\s*m\.?|uhr)(?![a-z])|午前|午後|上午|下午|晚上|早上|早晨|凌晨|中午|傍晚|朝|夜|오전|오후|아침|저녁)"""
    )
    private val targetTime = Regex(
        """(上午|下午|午前|午後|早上|晚上|凌晨|오전|오후)?[ 　]*([01]?[0-9]|2[0-3])(?:[:：]([0-5][0-9])|[时時点點시] *([0-5]?[0-9]) *[分분])"""
    )

    fun preserve(input: String, translated: String, dst: String): String {
        if (dst != "ja" && dst != "ko" && !dst.startsWith("zh")) return translated
        if (input.length > 512 || translated.length > 512 || ':' !in input && '：' !in input) return translated
        val clock = sourceTime.find(input) ?: return translated
        if (input.count(Char::isDigit) != 4 || period.containsMatchIn(input)) return translated
        val hour = clock.value.take(2).toInt()
        if (hour in 10..12) return translated // ambiguous without a source day period
        val match = targetTime.find(translated) ?: return translated
        if (translated.count(Char::isDigit) != match.value.count(Char::isDigit)) return translated
        val marker = match.groupValues[1]
        val h = match.groupValues[2].toInt()
        val m = match.groupValues[3].ifEmpty { match.groupValues[4] }.toInt()
        val renderedHour = when (marker) {
            "" -> h
            "下午", "午後", "晚上", "오후" -> h % 12 + 12
            else -> h % 12
        }
        if (renderedHour == hour && m == clock.value.takeLast(2).toInt()) return translated
        val start = match.range.first + match.value.takeWhile(Char::isWhitespace).length
        return translated.replaceRange(start..match.range.last, clock.value)
    }
}
