// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/** Offline English → simplified Chinese for common RPG labels and short instructions.
 * Only accept a complete parse. Unknown words, extra clauses and other language
 * pairs still go through the user's translation model. */
internal object GameEnglish {
    // Called after language selection. Allow Latin names and loanwords through
    // unchanged. The tokenizer still rejects unknown pieces before inference.
    internal fun bilingualAlphabet(text: String): Boolean =
        text.any { it in 'A'..'Z' || it in 'a'..'z' } &&
            text.all { it.code <= 127 || it in "‘’“”–—…" || it.code in 0xC0..0x24F && it.isLetter() }


    private val nouns = mapOf(
        "rematch" to "再战", "battle" to "对战", "team" to "队伍", "bag" to "背包", "map" to "地图",
        "challenge" to "挑战", "quest" to "任务", "quests" to "任务", "mission" to "任务",
        "level" to "等级", "skills" to "技能", "moves" to "招式",
        "equipment" to "装备", "inventory" to "物品栏", "items" to "道具", "key items" to "重要道具",
        "status" to "状态", "party" to "队伍", "reward" to "奖励", "rewards" to "奖励",
        "ability" to "特性", "nature" to "性格", "summary" to "概要",
    )
    private val terms = nouns + mapOf(
        "level up" to "升级", "switch" to "切换",
        "confirm" to "确认", "close" to "关闭", "next" to "下一页", "previous" to "上一页",
        "press start" to "按下 START", "press any button" to "按任意键",
        "save game" to "保存游戏", "load game" to "读取存档", "game saved" to "游戏已保存",
        "saving..." to "正在保存…", "loading..." to "正在加载…", "please wait" to "请稍候",
    )
    private val words = Regex("[A-Za-z]+")
    private val possessive = Regex("""\b[A-Za-z]+ *['’‘ʼ] *[sS] +[A-Za-z]{2,}""")
    // A tight bitmap font can lose the gap *after* 's. Recover only a complete
    // noun label with a visible apostrophe, never split an ordinary s-word.
    private val ownedLabel = Regex("""([A-Z][A-Za-z]{0,24}(?:[-'][A-Z][A-Za-z]{1,18})?)'[sS] *([A-Za-z]+(?: [A-Za-z]+)?)""")
    private val contractions = setOf("it", "he", "she", "let", "here", "there", "that", "this", "who",
        "what", "where", "when", "why", "how", "which", "everyone", "someone", "nobody", "one")
    private val functionWords = setOf("the", "is", "are", "was", "were", "and", "to", "from",
        "with", "your", "you", "her", "his", "our", "of", "in", "at", "for", "on", "after", "before")

    // Japanese is the initial setting. An English label or dialogue in that mode
    // should not require a CJK font search. Never switch a mixed-script block.
    fun source(text: String, selected: String): String {
        // U+02BC is a modifier letter in Unicode, but acts as an apostrophe here.
        if (selected != "ja" || text.any { it.isLetter() && it != 'ʼ' && it !in 'a'..'z' && it !in 'A'..'Z' }) return selected
        if (possessive.containsMatchIn(text)) return "en"
        val label = text.trim().trimEnd('.', '!', '?').lowercase()
        if (label in terms || MenuTerms.rows.any { it[0].equals(label, true) }) return "en"
        var first: String? = null
        var longWords = 0
        for (word in words.findAll(label)) {
            // ASCII sentences without stop words still occur in dialogue. Do
            // not switch for isolated names, counters or button legends.
            if (word.value.length >= 3 && ++longWords >= 2) return "en"
            if (word.value !in functionWords) continue
            if (first != null && first != word.value) return "en"
            first = word.value
        }
        return selected
    }

    private val abbreviations = setOf("HP", "MP", "PP", "TP", "XP", "EXP", "NPC", "ID", "KO", "SP", "LV", "OK", "TM", "HM", "PC", "TV", "IV", "EV", "DNA", "AP", "BP", "BGM", "SFX")
    private val buttonVerb = Regex("""\b(?:PRESS|TAP|HOLD|PUSH|BUTTON|RELEASE|AND|OR) $""")
    private val capitals = Regex("""\b[A-Z]+(?:'[A-Z]+)?\b""")

    // All-caps bitmap fonts inflate the BPE input. Do this only for the model,
    // after extracting names. Mixed case source, identifiers and OCR stay intact.
    fun modelInput(text: String): String {
        if (text.any { it.isLowerCase() } || ' ' !in text) return text
        if (capitals.findAll(text).count { it.value !in abbreviations && it.value.length > 1 } < 2) return text
        return capitals.replace(text) { match ->
            val word = match.value
            when {
                word == "A" && match.range.first > 0 && !buttonVerb.containsMatchIn(text.take(match.range.first)) -> "a"
                word.length == 1 || word in abbreviations -> word
                word.startsWith("I'") || match.range.first == 0 -> word.first() + word.drop(1).lowercase()
                else -> word.lowercase()
            }
        }
    }

    // In a shouting bitmap font, "DO" plus a personal pronoun is a useful
    // question cue. Do not turn "DO YOUR BEST" or "DO IT" into a question.
    private const val auxiliary = "(?:do|does|did|can|could|may|might|must|will|would|shall|should|am|are|is|was|were|have|has|had)"
    private const val pronoun = "(?:I|you|we|they|he|she|it)"
    private val inverted = Regex("""(?i)^$auxiliary $pronoun [a-z]""")
    private val imperative = Regex("""(?i)^(?:do|have) it """)
    private val whOpening = Regex("""(?i)^(?:(?:where|when|why|how|what) $auxiliary\b|(?:who|whom) $auxiliary $pronoun\b|(?:which|whose|how|what) (?!(?:$pronoun|$auxiliary|to)\b)[a-z])""")
    private val finalAuxiliary = Regex("""(?i)\b$auxiliary$""")

    // Leave temporal clauses ("when we ...") and relative clauses ("who had
    // vanished", "which was ...") attached to their subjects in longer text.
    fun opensWhQuestion(text: String): Boolean = whOpening.containsMatchIn(text)

    fun opensQuestion(text: String): Boolean = opensWhQuestion(text) ||
        inverted.containsMatchIn(text) && !imperative.containsMatchIn(text)

    fun endsWithAuxiliary(text: String): Boolean = finalAuxiliary.containsMatchIn(text)

    fun multilingualInput(text: String): String {
        val input = modelInput(text)
        if (input != text && input.lastOrNull()?.isLetter() == true && opensQuestion(input)) return input + "?"
        return input
    }

    // Unpunctuated English dialogue is common in all-capitals fonts.
    // Only submit inferred punctuation to the bilingual model, never to OCR.
    private val question = Regex("""^(?:Who|Where|How|Why|Which|Whose|Did|Does|Are|Is|Was|Were|Have|Has|Can|Could|Would|Will|Should) """)
    fun bilingualInput(text: String): String {
        val input = multilingualInput(text)
        if (text == input || input.lastOrNull()?.isLetter() != true) return input
        val asksWhen = input.startsWith("When ") && question.containsMatchIn(input.drop(5).replaceFirstChar { it.uppercaseChar() })
        return input + if (asksWhen || question.containsMatchIn(input)) "?" else "."
    }

    private val places = mapOf(
        "town" to "城镇", "city" to "城市", "village" to "村庄", "forest" to "森林",
        "home" to "家", "harbor" to "港口", "market" to "市场", "library" to "图书馆",
        "house" to "房子", "shop" to "商店", "school" to "学校", "castle" to "城堡",
        "cave" to "洞穴", "tower" to "塔", "gate" to "大门", "bridge" to "桥",
        "lake" to "湖", "river" to "河", "beach" to "海滩", "island" to "岛",
        "hill" to "山丘", "knoll" to "小丘", "mountain" to "山", "crater" to "火山口",
        "station" to "车站", "research station" to "研究站", "lab" to "实验室", "gym" to "道馆",
        "room" to "房间", "floor" to "楼层", "area" to "区", "zone" to "区", "route" to "道路",
    )
    private val directions = mapOf("north" to "北", "south" to "南", "east" to "东", "west" to "西")
    private val relation = mapOf("on" to "上", "in" to "里", "near" to "附近", "behind" to "后面", "by" to "旁")
    private val numbered = Regex("""([a-z ]+?) (?:no\. ?)?(\d{1,4}|zero|one|two|three|four|five|six|seven|eight|nine)""")
    private val numbers = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine")
    private val compass = Regex("""(north|south|east|west) of (.+)""")
    private val located = Regex("""([a-z ]+?) (on|in|near|behind|by) (.+)""")
    private val time = mapOf(
        "after the story" to "主线剧情结束后", "after the battle" to "对战结束后",
        "at night" to "夜间", "in the morning" to "早上", "every day" to "每天",
    )
    // Parse negation only for complete locatives. "isn't waiting" does not
    // mean "is away", and a possessive noun never proves a verb.
    private val actor = Regex("""(?i)([A-Za-z'-]+)(?: (lives|is(?: not| waiting)?|isn't)|'s(?: (not|waiting))?) (?:in|at) (.+)""")
    private val order = Regex("""(?i)(beat|defeat|challenge|talk to|speak to|meet|help) ([a-z'-]+)(?: in (?:a |the )?(rematch|battle))?""")
    private val travel = Regex("""(?i)(go to|return to|head to|visit|enter) (.+)""")

    private fun place(raw: String, depth: Int = 0): String? {
        if (depth > 3) return null
        val s = raw.removePrefix("the ").removePrefix("a ")
        places[s]?.let { return it }
        numbered.matchEntire(s)?.destructured?.let { (kind, number) ->
            val noun = places[kind] ?: return null
            val index = numbers.indexOf(number)
            val n = if (index < 0) number else "零一二三四五六七八九"[index].toString()
            return n + (if (noun == "区") "" else "号") + noun
        }
        compass.matchEntire(s)?.destructured?.let { (dir, parent) ->
            return (place(parent, depth + 1) ?: return null) + directions.getValue(dir) + "部"
        }
        located.matchEntire(s)?.destructured?.let { (what, prep, where) ->
            val noun = places[what] ?: return null
            val site = place(where, depth + 1) ?: return null
            return if (prep == "in" && site.endsWith("部")) site + noun
                else site + relation.getValue(prep) + "的" + noun
        }
        return null
    }

    fun translate(text: String, names: Set<String>): String? {
        terms[text.lowercase()]?.let { return it }
        RpgPhrases.translate(text)?.let { return it }
        val end = when (text.lastOrNull()) {
            '.' -> "。"
            '!' -> "！"
            else -> ""
        }
        val s = if (end.isEmpty()) text else text.dropLast(1)
        terms[s.lowercase()]?.let { return it + end }
        if ('\'' in s) ownedLabel.matchEntire(s)?.destructured?.let { (owner, label) ->
            val noun = nouns[label.lowercase()]
            if (noun != null && owner.length > 1 && owner.lowercase() !in contractions)
                return owner + "的" + noun + end
        }
        order.matchEntire(s)?.destructured?.let { (verb, who, event) ->
            val target = when (who.lowercase()) {
                "her" -> "她"
                "him" -> "他"
                "them" -> "他们"
                else -> who.takeIf { it in names } ?: return null
            }
            val action = when (verb.lowercase()) {
                "beat", "defeat" -> "击败$target"
                "challenge" -> "挑战$target"
                "help" -> "帮助$target"
                "meet" -> "去见$target"
                else -> "与${target}交谈"
            }
            return (if (event.isEmpty()) "" else "在${terms.getValue(event.lowercase())}中") + action + end
        }
        travel.matchEntire(s)?.destructured?.let { (verb, where) ->
            val action = when (verb.lowercase()) {
                "enter" -> "进入"
                "return to" -> "返回"
                else -> "前往"
            }
            return action + (place(where.lowercase()) ?: return null) + end
        }
        val heading = if (": " in s) (place(s.substringBefore(": ").lowercase()) ?: return null) + "：" else ""
        val clause = s.substringAfter(": ")
        val whenText = time[clause.substringBefore(", ").lowercase()]
        val body = if (whenText == null) clause else clause.substringAfter(", ")
        val (name, full, contracted, locations) = actor.matchEntire(body)?.destructured ?: return null
        if (name !in names) return null
        val verb = full.ifEmpty { "is $contracted" }.trimEnd().lowercase()
        val where = locations.lowercase().split(", ").map { place(it) ?: return null }
        val action = when (verb) {
            "is waiting" -> "正在"
            "is not", "isn't" -> "不在"
            "lives" -> "住在"
            else -> "在"
        }
        val suffix = if (verb == "is waiting") "等候" else ""
        return heading + (whenText?.plus("，") ?: "") + name + action + where.joinToString("，即") + suffix + end
    }
}
