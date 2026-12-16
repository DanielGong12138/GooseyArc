// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.text.Normalizer

/** Only a single, explicit metric quantity. Never infer a conversion from a different unit. */
internal object DialogueMeasure {
    private val symbols = buildMap {
        fun names(symbol: String, forms: String) {
            put(symbol, symbol)
            for (name in forms.split(' ')) put(name, symbol)
        }
        names("km", "kilometer kilometers kilometre kilometres kilometern kilomètre kilomètres kilómetro kilómetros 公里 千米 キロメートル 킬로미터")
        names("m", "meter meters metre metres metern mètre mètres metro metros 公尺 米 メートル 미터")
        names("cm", "centimeter centimeters centimetre centimetres zentimeter zentimetern centimètre centimètres centímetro centímetros 厘米 公分 センチメートル 센티미터")
        names("mm", "millimeter millimeters millimetre millimetres millimetern millimètre millimètres milímetro milímetros 毫米 公釐 ミリメートル 밀리미터")
        names("kg", "kilogram kilograms kilogramm kilogramme kilogrammes kilogramo kilogramos 千克 公斤 キログラム 킬로그램")
        names("g", "gram grams gramm gramme grammes gramo gramos 克 公克 グラム 그램")
        names("mg", "milligram milligrams milligramm milligramme milligrammes miligramo miligramos 毫克 ミリグラム 밀리그램")
    }
    private val unit = Regex("^(" + symbols.keys.sortedByDescending { it.length }.joinToString("|") + ")")
    private val literal = Regex("""(?:0|[1-9][0-9]{0,5})(?:[.,][0-9]{1,2})?""")
    // NFKC also expands squared and cubed symbols, e.g. ㎢ becomes km2.
    private val compound = Regex("""^(?:[0-9/^%×·・]|per\b|pro\b|por\b|par\b|毎|每|당|平方|立方)""")
    private val ratePrefix = Regex("""(?:每|毎|时速|時速|秒速|分速|시속|분속|초속)""")
    private val bareEnd = Regex("""[.!?。！？]?""")

    private data class Quantity(val range: IntRange, val amount: String, val symbol: String, val label: String)

    private fun decimalComma(lang: String) = lang == "fr" || lang == "es" || lang == "de"
    private fun Char.latin() = isLetter() && code < 0x250

    private fun quantity(text: String, lang: String): Quantity? {
        val start = text.indexOfFirst(Char::isDigit)
        if (start < 0) return null
        // Include everything between the first and last digit. Ranges, clocks, IDs,
        // dates, grouped thousands and secondary counts must not look like one number.
        val end = text.indexOfLast(Char::isDigit)
        if (end - start > 8) return null
        val before = text.substring(0, start)
        if (before.lastOrNull()?.latin() == true || ratePrefix.containsMatchIn(before)) return null
        val mark = before.trimEnd().lastOrNull()
        if (mark != null && (mark in "+-−±#/_~～%‰第" || mark.category == CharCategory.CURRENCY_SYMBOL)) return null
        if (start > 0 && text[start - 1] in ".,．") return null
        val number = Normalizer.normalize(text.substring(start, end + 1), Normalizer.Form.NFKC)
        if (!literal.matches(number) || ',' in number && !decimalComma(lang)) return null
        val amount = number.replace(',', '.')
        val tail = text.substring(end + 1).trimStart()
        if (before.isBlank() && bareEnd.matches(tail.trimEnd())) return Quantity(start..end, amount, "", "")
        val normalized = Normalizer.normalize(tail, Normalizer.Form.NFKC)
        val lower = normalized.lowercase()
        val label = unit.find(lower)?.value ?: return null
        if (label.length == 1 && normalized.first() in "MG") return null
        val after = lower.drop(label.length)
        if (after.firstOrNull()?.latin() == true || compound.containsMatchIn(after.trimStart())) return null
        if ((label == "米" || label == "克") && after.firstOrNull()?.isLetter() == true &&
            after.first() !in "的了高深宽寬长長重远遠处處外内內到以ですだの") return null
        return Quantity(start..end, amount, symbols.getValue(label), label)
    }

    fun preserve(input: String, translated: String, src: String, dst: String): String {
        if (input.length > 512 || translated.length > 512 || src == dst) return translated
        val original = quantity(input, src) ?: return translated
        if (original.symbol.isEmpty()) return translated
        val output = quantity(translated, dst) ?: return translated
        val same = original.amount == output.amount ||
            original.amount.toBigDecimal().compareTo(output.amount.toBigDecimal()) == 0
        if (output.symbol.isEmpty()) {
            // Only restore a missing unit on a bare, unchanged number. A sentence
            // without a unit may instead contain a level, place name or count.
            if (!same || original.label == "m" || original.label == "g") return translated
            return translated.replaceRange(output.range.last + 1, output.range.last + 1, " " + original.symbol)
        }
        if (same || original.symbol != output.symbol) return translated
        if (original.label == output.label && (original.label == "m" || original.label == "g")) return translated
        val corrected = if (decimalComma(dst)) original.amount.replace('.', ',') else original.amount
        return translated.replaceRange(output.range, corrected)
    }
}
