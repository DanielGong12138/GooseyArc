// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.util.Locale

/** Short route instructions on signs and quest screens. Match the entire
 * instruction, including the article and verb. Never replace part of a name,
 * a conditional ("if ..."), or a prohibited action with a positive command. */
internal object TerrainDirections {
    private val languages = MenuTerms.languages
    private val forms = listOf(
        "Walk along the %|%に沿って歩け|沿着%走|沿著%走|Camina junto %|Marche le long %|Geh % entlang|% 따라 걸어",
        "Run along the %|%に沿って走れ|沿着%跑|沿著%跑|Corre junto %|Cours le long %|Renn % entlang|% 따라 달려",
        "Don't walk along the %|%に沿って歩くな|不要沿着%走|不要沿著%走|No camines junto %|Ne marche pas le long %|Geh nicht % entlang|% 따라 걷지 마",
        "Don't run along the %|%に沿って走るな|不要沿着%跑|不要沿著%跑|No corras junto %|Ne cours pas le long %|Renn nicht % entlang|% 따라 달리지 마",
    ).map { it.split('|') }

    // Nouns carry the article, case or final consonant particle required by this verb family.
    private val routes = listOf(
        "river|川|河流|河流|al río|de la rivière|den Fluss|강을",
        "stream|小川|小溪|小溪|al arroyo|du ruisseau|den Bach|개울을",
        "canal|運河|运河|運河|al canal|du canal|den Kanal|운하를",
        "fence|柵|围栏|圍欄|a la valla|de la clôture|den Zaun|울타리를",
        "wall|壁|墙壁|牆壁|al muro|du mur|die Mauer|벽을",
        "coast|海岸|海岸|海岸|a la costa|de la côte|die Küste|해안을",
        "shore|岸|岸边|岸邊|a la orilla|du rivage|das Ufer|물가를",
        "cliff|崖|悬崖|懸崖|al acantilado|de la falaise|die Klippe|절벽을",
        "hedge|生け垣|树篱|樹籬|al seto|de la haie|die Hecke|생울타리를",
        "railway|線路|铁路|鐵路|a la vía|de la voie ferrée|die Bahnlinie|철길을",
        "riverbank|川岸|河岸|河岸|a la ribera|de la berge|das Flussufer|강둑을",
        "lake|湖|湖边|湖邊|al lago|du lac|den See|호수를",
    ).map { it.split('|') }

    private data class Instruction(val form: Int, val route: Int) {
        fun render(language: Int) = forms[form][language].replace("%", routes[route][language])
    }

    private val byLanguage = languages.indices.map { lang ->
        buildMap {
            for (form in forms.indices) for (route in routes.indices) {
                val entry = Instruction(form, route)
                put(entry.render(lang).lowercase(Locale.ROOT), entry)
            }
        }
    }

    private fun key(line: String): String {
        val body = if (line.last() in ".!。！") line.dropLast(1).trimEnd() else line
        val normalized = if (line.startsWith('¡') && line.endsWith('!')) body.drop(1) else body
        return normalized.lowercase(Locale.ROOT).replace('’', '\'')
    }

    fun language(line: String): String? {
        if (line.length !in 4..60 || '\n' in line) return null
        val k = key(line)
        return languages.getOrNull(byLanguage.indexOfFirst { k in it })
    }

    fun translate(text: String, from: String, to: String): String? {
        if (text.length !in 4..60 || from == to) return null
        val src = languages.indexOf(from)
        val dst = languages.indexOf(to)
        if (src < 0 || dst < 0) return null
        val phrase = if (from == "es" && text.endsWith('!')) text.removePrefix("¡") else text
        if ((from == "en" || from == "es" || from == "fr") && phrase.any(Char::isLowerCase) &&
            phrase.drop(1).any(Char::isUpperCase)) return null
        val entry = byLanguage[src][key(phrase)] ?: return null
        return punctuateAction(text, entry.render(dst), to)
    }
}

internal fun punctuateAction(text: String, body: String, to: String): String {
    val wide = to == "ja" || to.startsWith("zh")
    val end = when (text.last()) {
        '.', '。' -> if (wide) "。" else "."
        '!', '！' -> if (wide) "！" else if (to == "fr") " !" else "!"
        else -> ""
    }
    val opening = if (to == "es" && end == "!") "¡" else ""
    return opening + body + end
}
