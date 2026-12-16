// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.util.Locale

/** Source-language hints operate on an OCR block, never on ROM names or game identities. */
internal object GameLanguage {
    const val AUTO = "auto"
    private val words = Regex("""\p{L}+""")
    // Give unambiguous short words more weight than endings. Shared words
    // vote for both languages, so e.g. "la" alone does not settle French vs Spanish.
    private val lexicons = listOf(
        "en" to "i am the a an me we of and but to at if is in that this here there from with into before can could would do did my your he she you they are was were have has will who how what why when let look help ask speak take head go return please where north door key village defeat find " +
            "east south west road path route guide town forest trail camp tower river city shop house bridge " +
            "under over back next previous left right move select cancel load save start game equipment skills item " +
            "party battle quest map level status main new continue options settings " +
            "his her their its ours mine yours our theirs him them us not should shall any some whose which " +
            "need needs want wants know knows see seen think thought feel felt found give gave make made",
        "es" to "el la los las un una unos unas de del al para por que con sin y o tu tú te me mi su hay es son estás está están debes puedes tengo he ha hemos han antes después pero no si se en cuando dónde cómo ahora aquí hasta más muy este esta estos favor ve mira busca vuelve tienes juego puerta llave pueblo ciudad camino bosque guardar salir pulsa usa abre " +
            "mis tus sus nuestro nuestra nuestros nuestras vuestro vuestra vuestros vuestras usted ustedes " +
            "ella ellos ellas nosotros nosotras sí soy eres somos sois estoy estamos les quien qué " +
            "necesito necesitas queremos quiero quieres tiene tenemos conozco sabes veo venir volver",
        "fr" to "le la les une un des du de dans sur sous devant aux au pour que avec et ou où en mon ton votre notre tu vous est suis êtes sont peut peux pouvez dois avez nous leur ce cet cette ces ici très plus pas il elle je ne se avant après vers entre mais si quand comment bien merci ouvre allez prends attention porte clé village ville route guide pont tour maison gauche droite sauvegarder quitter appuyez " +
            "ma ta sa son mes tes ses nos vos leurs ils elles lui moi toi qui quel quelle quels quelles " +
            "oui non ai as ont avons sommes doit faut me tout tous sans cela ça " +
            "besoin veux veut voulais sais connais vois trouve faire venir revenir pouvoir prendre donner",
        "de" to "der die das ein eine einen einer einem den dem des mit zu im am ist sind bist habe hat haben werden wird war für auf oder und zu nach zum zur von vom aus bei an es wenn als ich du er sie wir ihr dein deine sich kann musst kannst bitte jetzt hier dort über nicht kein wie wo was geht gehe nimm finde öffne tür schlüssel stadt wald spiel speichern laden " +
            "mein meine mich mir dir ihm ihn ihnen unser unsere euch euer eure sein seine keine welcher auch " +
            "brauche brauchen willst wollen weiß kenne siehst sehe kommen machen geben finde helfen",
    ).map { (code, vocabulary) -> code to vocabulary.split(' ').toSet() }
    private val menu = run {
        buildMap {
            for (row in MenuTerms.rows) for (i in row.indices)
                putIfAbsent(row[i].lowercase(Locale.ROOT), MenuTerms.languages[i])
        }
    }
    private val traditional = "嗎這個與麼時說後來還開關門戰鬥車隊裡讓會島龍體劍書風過進頭學們對為見無從處將幫應請東當發現點經練聲歡獲選擇遊戲寶儲讀檔離備圖買賣錢輸轉愛長準"

    private val simplified = "吗这个与么时说后来还开关门战斗车队里让会岛龙体剑书风过进头学们对为见无从处将帮应请东当发现点经练声欢获选择游戏宝储读档离备图买卖钱输转爱长准"
    private val latin = lexicons.map { it.first }

    private data class Vote(val code: String, val tied: List<String> = emptyList(), val confident: Boolean = false)

    fun detect(text: String, selected: String): String =
        if (selected == AUTO) vote(text).code else GameEnglish.source(text, selected)

    // Keep short titles, ordinal numbers and measurements with what follows.
    // Only split complete sentences, never a quoted instruction or its speaker.
    private val shortForm = Regex("""(?i)(?:^|[^\p{L}])(?:\p{L}|mme|mlle|dr|pr|prof|mgr|st|ste|env|etc|art|n[ro]|sr|sra|srta|ud|uds|pág|tel|ggf|bzw|ca|inkl|vgl|bsp|usw|fr|hr|str|geb|dipl|abs)\.$""")

    fun sentences(text: String, src: String): List<String> {
        val compact = src == "ja" || src.startsWith("zh")
        if (!compact && src !in listOf("fr", "de", "es", "ko")) return listOf(text)
        if (text.any { it in "“”「」『』«»„\"()（）[]【】" }) return listOf(text)
        val result = mutableListOf<String>()
        var start = 0
        for (i in text.indices) {
            val mark = text[i]
            if (mark !in ".!?。！？" || i == text.lastIndex) continue
            var next = i + 1
            while (next < text.length && text[next].isWhitespace()) next++
            if (next == text.length) break
            val head = text[next]
            if (compact || src == "ko") {
                if (!head.isLetter() || (next == i + 1 && mark == '.')) continue
            } else if (next == i + 1 || !(head.isUpperCase() || head in "¿¡")) continue
            if (mark == '.' && (i == 0 || text[i - 1] == '.' || text[i - 1].isDigit() ||
                    shortForm.containsMatchIn(text.substring(start, i + 1)))) continue
            if ((start until i).none { text[it].isLetter() }) continue
            result.add(text.substring(start, i + 1))
            start = next
        }
        if (start == 0) return listOf(text)
        result.add(text.substring(start))
        return result
    }

    // A wrapped name can supply both the accents and the short connecting
    // words behind a strong vote. Check which language the preceding words support.
    private val nameTail = Regex("""(?:^|\s)(\p{Lu}\p{Ll}+)(?:\s+\p{Ll}{1,3}){0,2}\s+\p{Lu}\p{Ll}+[.!?]+$""")

    private fun nameOnlySwitch(text: String, candidate: String): Boolean {
        val tail = nameTail.find(text) ?: return false
        if (tail.range.first == 0) {
            val first = tail.groupValues[1].lowercase(Locale.ROOT)
            return lexicons.none { first in it.second }
        }
        val lead = vote(text.substring(0, tail.range.first))
        return lead.tied.isEmpty() && lead.code != candidate
    }

    // A translated button legend can share a crop with a foreign paragraph.
    // Preserve soft wraps and Japanese kana/kanji runs. Single-letter A/B
    // controls, digits and punctuation do not establish a Latin boundary.
    fun scriptBlocks(text: String, selected: String): List<String> {
        if (selected != AUTO || '\n' !in text) return listOf(text)
        fun wide(c: Char) = c in '\u3041'..'\u30ff' || c in '\u3400'..'\u9fff' ||
            c in '\uac00'..'\ud7a3' || c in '\uff66'..'\uff9d'
        val result = mutableListOf<String>()
        var start = 0
        var previous: Boolean? = null
        var language: String? = null
        var pending = -1
        var at = 0
        for (line in text.split('\n')) {
            val east = line.any(::wide)
            val known = east || (1 until line.length).any { line[it - 1].isLetter() && line[it].isLetter() }
            if (known) {
                // Split two languages of the same script only between complete
                // sentences with strong evidence. A proper noun or accent alone
                // must not change the language of a wrapped paragraph.
                val first = if (pending >= 0 && previous == east) pending else at
                val row = line.trim()
                val field = NumericField.language(row) ?: CalendarField.language(row)
                val stop = field != null || row.lastOrNull()?.let { it in ".?!。？！" } == true
                // Vote once at the end of a soft-wrapped sentence. Keep the
                // original offsets for output, even when a particle is on its own row.
                val clean = if (!stop || first == at || field != null) row else {
                    val sentence = text.substring(first, at + line.length).trimEnd()
                    if (east) sentence.replace("\n", "") else sentence
                }
                val hint = field ?: if (!stop) null else if (east) when {
                    clean.any { it in '\uac00'..'\ud7a3' } -> "ko"
                    clean.any { it in '\u3041'..'\u3096' || it in '\u30a1'..'\u30fa' || it in '\uff66'..'\uff9d' } -> "ja"
                    // A sentence-final Mandarin particle establishes a language
                    // boundary even when the rest consists of shared Han glyphs.
                    // Do not split Japanese labels such as 依頼完了 or short titles.
                    mandarinEnd(clean) || prohibition.containsMatchIn(clean) -> when {
                        isTraditional(clean) -> "zh-TW"
                        clean.any { it in simplified } -> "zh-CN"
                        else -> "zh" // Grammar alone does not select a script variant.
                    }
                    // Bare Han characters may belong to a Japanese title.
                    clean.any { it in "這個麼說還們裡讓對誰請應幫帶" } && clean.count { it in traditional } >= 2 -> "zh-TW"
                    clean.any { it in "这个么说还们让对谁请应帮带" } && clean.count { it in simplified } >= 2 -> "zh-CN"
                    else -> null
                } else vote(clean).takeIf { it.confident }?.code?.takeUnless {
                    first < at && language != null && it != language && nameOnlySwitch(clean, it)
                }
                val sameChinese = language == "zh" && hint?.startsWith("zh-") == true ||
                    hint == "zh" && language?.startsWith("zh-") == true
                if (previous != null && (previous != east ||
                    (field == null || first == at) && language != null && hint != null && language != hint && !sameChinese)) {
                    result.add(text.substring(start, first - 1))
                    start = first
                    language = null
                }
                previous = east
                pending = if (stop) -1 else first
                if (hint != null && !(sameChinese && hint == "zh")) language = hint
            }
            at += line.length + 1
        }
        result.add(text.substring(start))
        return result
    }

    // Bare Han can also be Japanese. A prohibitive particle followed by
    // a verb is stronger evidence than a shared noun containing 別.
    private val prohibition = Regex("""(?<![特分區区識识告個个離离送差類类性鑑])[别別][把让讓去来來走跑出入碰动動掉拿看吃喝打开開关關说說忘怕哭站买買用]""")

    private fun isTraditional(line: String) = line.any { it in traditional } ||
        '別' in line && prohibition.containsMatchIn(line)

    private fun mandarinEnd(line: String): Boolean {
        val end = line.indexOfLast { it !in ".?!。？！" }
        if (end < 2 || line[end] !in "了吗嗎呢吧啦啊") return false
        if (line[end] == '了' && line[end - 1] in "完終修満未投読諒校了") return false
        return line[end - 1] in '\u3400'..'\u9fff' && line[end - 2] in '\u3400'..'\u9fff'
    }

    // Ambiguous lines abstain. Only a majority of at least two strong readings
    // on the same screen may break a tie. Explicit selections keep precedence.
    fun sources(rows: List<Reading>, selected: String): List<String> {
        if (selected != AUTO || rows.size < 3) return rows.map { detect(it.text, selected) }
        val votes = rows.map { vote(it.text) }
        if (votes.none { it.tied.isNotEmpty() }) return votes.map { it.code }
        val hints = rows.indices.groupBy { rows[it].region.screen }.mapValues { (_, indices) ->
            val clear = indices.filter { votes[it].tied.isEmpty() }
            val counts = clear.groupingBy { votes[it].code }.eachCount()
            counts.keys.singleOrNull { counts.getValue(it) > maxOf(1, clear.size / 2) }
        }
        return rows.mapIndexed { i, row ->
            hints[row.region.screen]?.takeIf { it in votes[i].tied } ?: votes[i].code
        }
    }

    private fun vote(text: String): Vote {
        if (':' in text || '：' in text) {
            // For a panel containing only numeric rows, a uniquely localized
            // label can identify the whole panel. Do not override prose.
            val lines = text.trim().lines()
            if (lines.size == 1 || lines.all { NumericField.parse(it.trim()) != null }) {
                lines.mapNotNull { NumericField.language(it.trim()) ?: CalendarField.language(it.trim()) }.distinct().singleOrNull()?.let {
                    return Vote(it, confident = true)
                }
            }
        }
        TerrainDirections.language(text)?.let { return Vote(it) }
        MenuTerms.eventLanguage(text)?.let { return Vote(it) }
        GameItemStates.shortSource(text)?.let { return Vote(it) }
        if (text.any { it in '\uac00'..'\ud7a3' || it in '\u3131'..'\u318e' || it in '\u1100'..'\u11ff' }) return Vote("ko")
        if (text.any { it in '\u3041'..'\u3096' || it in '\u30a1'..'\u30fa' || it in '\uff66'..'\uff9d' }) return Vote("ja")
        val normalized = text.trim().lowercase(Locale.ROOT)
        menu[normalized]?.let { return Vote(it) }
        if (text.any { it in '\u3400'..'\u9fff' }) return when {
            isTraditional(text) -> Vote("zh-TW")
            text.any { it in simplified } -> Vote("zh-CN")
            else -> Vote("zh-CN", listOf("zh-CN", "zh-TW"))
        }
        val scores = IntArray(lexicons.size)
        val hits = IntArray(lexicons.size)
        var count = 0
        for (match in words.findAll(normalized)) {
            count++
            val word = match.value
            lexicons.forEachIndexed { i, pair ->
                if (word in pair.second) {
                    scores[i] += if (word.length <= 2) 2 else 4
                    hits[i]++
                }
            }
            when {
                word.endsWith("ción") || word.endsWith("ando") || word.endsWith("iendo") -> scores[1] += 2
                word.endsWith("eaux") || word.endsWith("ez") || word.endsWith("aux") -> scores[2] += 2
                word.endsWith("ung") || word.endsWith("chen") || word.endsWith("lich") -> scores[3] += 2
            }
        }
        for (c in normalized) when (c) {
            in "¿¡ñíóáú" -> scores[1] += 5
            in "àâçèêëîïôùûœ" -> scores[2] += 5
            'é' -> scores[2]++
            in "äöß" -> scores[3] += 5
            'ü' -> scores[3] += 2
        }
        val best = scores.indices.maxBy { scores[it] }
        val tied = scores.indices.filter { scores[it] == scores[best] }
        val clear = count >= 3 && hits[best] >= 2 && scores.indices.all { it == best || scores[best] >= scores[it] + 4 }
        return Vote(latin[best], if (tied.size > 1) tied.map { latin[it] } else emptyList(), clear)
    }
}
