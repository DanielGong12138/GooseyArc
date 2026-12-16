// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/** Resolve a single noun conflict only in a clearly related group of lines.
 * Never cache this choice with a model line, since the next screen may use
 * the same word in a different sense. No rule supplies a sentence. */
internal object SceneTerms {
    private class Sense(
        val language: String,
        noun: String,
        evidence: String,
        exclusion: String,
        val targets: Map<String, Pair<String, String>>,
    ) {
        val term = Regex(noun, RegexOption.IGNORE_CASE)
        val cues = Regex(evidence, RegexOption.IGNORE_CASE)
        val conflicts = Regex(exclusion, RegexOption.IGNORE_CASE)
        val alternatives = targets.mapValues { Regex(it.value.first, RegexOption.IGNORE_CASE) }
    }

    private const val shrine = "神社|鳥居|境内|神主|参拝|賽銭|神様|祭り|御守|お守り|清め|祈願|巫女"
    private const val business = "本社|新聞社|会社|社員|支社|社長|入社|退社|出社|就職|仕事|職場|商社|企業|事務所"
    private const val sea = """\b(?:mar|puerto|barcos?|naves?|buques?|velero|costa|isla|muelle|marineros?|navegar|capitán)\b"""
    private const val roads = """\b(?:autos?|motos?|vehículos?|carreteras?|coches?|camiones?|automóvil|conducir|faros)\b"""
    // A second mention of "track" cannot disambiguate its meaning.
    // If both senses have supporting clues, preserve the model's wording.
    private const val trail = """\b(?:trail|mud|snow|footprints?|thief|prey|wolves|hunting|hunt|ground|scent|footsteps|beast)\b"""
    private const val rail = """\b(?:rail|railway|railroad|trains?|locomotives?|trams?)\b"""
    private const val transport = rail + """|\b(?:station|trucks?|racing|race|sound|music|album|audio|songs?)\b"""
    private val otherLight = Regex("""\b(?:luz|foco|lámpara|linterna)\b""", RegexOption.IGNORE_CASE)
    private val rules = listOf(
        Sense("ja", "巫女", shrine, "魔女|妖女|魔法|魔術|黒魔|魔導|呪術|魔力", mapOf(
            "en" to ("""\bwitch\b""" to "shrine maiden"), "es" to ("""\bbruja\b""" to "sacerdotisa"),
            "zh" to ("魔女|女巫" to "巫女"))),
        Sense("ja", "(?:神社|(?<![一-鿿])社)(?=[をのへにがもでとはかま、。！？]|$)", shrine, business, mapOf(
            "en" to ("""\bcompany\b""" to "shrine"), "zh" to ("公司" to "神社"),
            "es" to ("""\bla empresa\b""" to "el santuario"))),
        Sense("es", """\bfaro\b""", sea, roads, mapOf(
            "zh" to ("光线|光線|前灯|前燈|车灯|車燈" to "灯塔"),
            "en" to ("""\b(?:headlight|headlamp|light)\b""" to "lighthouse"),
            "ja" to ("ヘッドライト|(?<![一-鿿])光(?=[がをのはにで])" to "灯台"))),
        Sense("en", """\btracks\b""", trail, transport + """|\b(?:road|path|route)\b""", mapOf(
            "ja" to ("(?:トラック|コース)(?![ァ-ヿ])" to "足跡"),
            "zh" to ("卡车|卡車|音轨|音軌|轨道|軌道" to "足迹"))),
        Sense("en", """\btracks\b""", rail,
            trail + """|\b(?:paw|wildlife|forest|animal|audio|music|album|songs?)\b""", mapOf(
            "ja" to ("トラック(?![ァ-ヿ])|足跡" to "線路"), "zh" to ("足印|脚印|腳印|足迹|足跡|卡车|卡車" to "铁轨"))),
        Sense("es", """\bfaro\b""", roads, sea, mapOf(
            "en" to ("""\b(?:light|lighthouse)\b""" to "headlight"),
            "zh" to ("灯塔|燈塔" to "车灯"), "ja" to ("灯台" to "ヘッドライト"))),
        Sense("en", """\bparty\b""", """\b(?:allies|squad|teammates?|inventory|dungeon|mana|hp|healer|battle|level|equip)\b""",
            """\b(?:dance|invite|celebrate|feast|birthday|election|dinner|political|festival)\b""", mapOf(
            "ja" to ("政党|宴会" to "パーティー"), "zh" to ("派对|派對|政党|政黨|宴会|宴會" to "队伍"))),
        Sense("zh", "齿轮|齒輪", "机械|機械|零件|齿轮|齒輪|轴承|軸承|图纸|圖紙|维修|維修|修好|螺丝|螺絲|润滑|潤滑",
            "窗|帘|簾|轮胎|輪胎|車輪|车轮|轮子|輪子", mapOf(
            "ja" to ("カーテン" to "歯車"),
            "es" to ("""\bla rueda\b""" to "el engranaje"), "en" to ("""\bcurtain\b""" to "gear"))),
    )

    fun resolve(page: String, line: String, src: String, dst: String, decoded: String): String {
        if ('\n' !in page || line == decoded) return decoded
        val target = dst.substringBefore('-')
        val language = src.substringBefore('-')
        for (rule in rules) {
            if (language != rule.language) continue
            val conflict = rule.alternatives[target] ?: continue
            val token = conflict.findAll(decoded).singleOrNull() ?: continue
            val term = rule.term.findAll(line).singleOrNull() ?: continue
            if (rule.conflicts.containsMatchIn(page)) continue
            if (language == "es" && otherLight.containsMatchIn(line)) continue
            if (rule.cues.findAll(page).none { !it.value.equals(term.value, ignoreCase = true) }) continue
            // Light can go out while the structure remains in place.
            val replacement = when {
                language == "es" && token.value in listOf("光线", "光線") -> "灯塔的灯光"
                language == "es" && token.value == "光" -> "灯台の明かり"
                else -> rule.targets.getValue(target).second
            }
            val noun = when {
                dst == "zh-TW" -> replacement.replace('灯','燈').replace('迹','跡').replace('队','隊')
                    .replace('铁','鐵').replace('轨','軌').replace('车','車')
                token.range.first == 0 && token.value.first().isUpperCase() -> replacement.replaceFirstChar { it.uppercaseChar() }
                else -> replacement
            }
            if (!decoded.contains(noun, ignoreCase = true)) return decoded.replaceRange(token.range, noun)
        }
        return decoded
    }
}
