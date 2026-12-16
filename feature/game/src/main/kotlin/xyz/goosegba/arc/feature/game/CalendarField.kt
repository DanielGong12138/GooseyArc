// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/** Translate the label, never regenerate a calendar value from token predictions.
 * Only a complete year-first date on a single structured row is eligible. */
internal object CalendarField {
    private val date = Regex("""(\p{L}[\p{L} '’\-]{0,39}?)\s*[:：]\s*([0-9]{4})([-/])([0-9]{1,2})\3([0-9]{1,2})""")
    private val german = Regex("""[a-zäöüß]*datum""")
    private val kana = Regex("""[ぁ-ヺ録発売締払済帰]""")
    private val datedLabel = Regex("""(.{1,80}?)\s*[:：]\s*[0-9]{4}[-/][0-9]{1,2}[-/][0-9]{1,2}""")
    private val period = Regex("""[。.]$""")

    private fun label(row: String): String? {
        if (row.length !in 10..92 || ':' !in row && '：' !in row) return null
        val found = date.matchEntire(row) ?: return null
        val (_, year, _, month, day) = found.destructured
        val m = month.toInt()
        if (m !in 1..12 || day.toInt() !in 1..java.time.YearMonth.of(year.toInt(), m).lengthOfMonth()) return null
        return found.groupValues[1].trimEnd()
    }

    fun language(row: String): String? {
        val key = label(row)?.lowercase() ?: return null
        return when {
            key.startsWith("date de ") || key.startsWith("date d'") || key.startsWith("date d’") -> "fr"
            key.startsWith("fecha ") || key == "fecha" -> "es"
            german.matches(key) -> "de"
            key.endsWith(" date") -> "en"
            key.endsWith('日') && kana.containsMatchIn(key) -> "ja"
            key.endsWith('일') || key.endsWith("날짜") -> "ko"
            else -> null
        }
    }

    suspend fun translate(row: String, src: String, infer: suspend (String) -> String?): String? {
        val key = label(row) ?: return null
        val valid = when (src) {
            "en" -> key.endsWith(" date", true) || key.equals("Date", true)
            "fr" -> key.equals("Date", true) || key.startsWith("Date ", true)
            "es" -> key.equals("Fecha", true) || key.startsWith("Fecha ", true)
            "de" -> german.matches(key.lowercase())
            "ja" -> key.length > 1 && key.endsWith('日') || key.endsWith("日付")
            "ko" -> key.length > 1 && (key.endsWith('일') || key.endsWith("날짜"))
            "zh-CN", "zh-TW" -> key.endsWith("日期")
            else -> false
        }
        if (!valid) return null
        // Korean compounds ending in 일 often mean something different without
        // a calendar value. Keep the context and copy back the original digits.
        val contextual = src == "ko" && key.endsWith('일')
        val raw = infer(if (contextual) row else key)?.trim()?.replace(period, "")?.trimEnd() ?: return null
        val result = (if (contextual) datedLabel.matchEntire(raw)?.groupValues?.get(1) ?: raw else raw)
            .trimEnd(':', '：').trimEnd()
        if (result.none(Char::isLetter) || result.any { it.isDigit() || it in "\n\r:：\uFFFD" }) return null
        return result + row.substring(key.length)
    }
}
