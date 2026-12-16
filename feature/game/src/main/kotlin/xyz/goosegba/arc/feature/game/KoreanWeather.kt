// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/** Resolve polysemous weather words only in complete, affirmative clauses.
 * Send unknown modifiers and predicates to MT. */
internal object KoreanWeather {
    private val clause = Regex(
        """(?:(오늘|지금|아침부터|계속) )?(?:(산 위|\S+?)(?:에는|에|에서) )?(?:(지금|계속) )?(눈이|비가) (?:(많이|조금|세차게) )?""" +
            """(옵니다|와요|온다|오고 있어요|내립니다|내려요|내린다|내리고 있어요)([.!?]?)""",
    )
    private val whenWords = mapOf("오늘" to "今天", "지금" to "现在", "아침부터" to "从早上起", "계속" to "一直")
    private val location = mapOf(
        "산" to "山上", "산 위" to "山上", "산꼭대기" to "山顶", "마을" to "村里",
        "밖" to "外面", "숲" to "林中", "여기" to "这里", "북쪽" to "北方", "섬" to "岛上",
    )
    private val weather = mapOf("눈이" to "雪", "비가" to "雨")
    private val englishPlaces = mapOf(
        "산" to "on the mountain", "산 위" to "on the mountain", "산꼭대기" to "on the summit",
        "마을" to "in the village", "밖" to "outside", "숲" to "in the forest", "여기" to "here",
        "북쪽" to "in the north", "섬" to "on the island",
    )

    // A bare temperature predicate needs no invented speaker. More general
    // adjectives (a refreshing drink, warm words) require a weather or place cue.
    private data class Temperature(val en: String, val zh: String, val needsContext: Boolean)
    private val temperatures = buildMap<String, Temperature> {
        fun adjective(stem: String, casual: String, formal: String, value: Temperature) {
            for (form in listOf(stem + "다", stem + "네", stem + "네요", casual, casual + "요",
                    formal + "다", casual + "요?", formal + "까?")) put(form, value)
        }
        adjective("춥", "추워", "춥습니", Temperature("cold", "冷", false))
        adjective("덥", "더워", "덥습니", Temperature("hot", "热", false))
        fun descriptive(root: String, value: Temperature) =
            adjective(root + "하", root + "해", root + "합니", value)
        descriptive("선선", Temperature("cool", "凉爽", false))
        descriptive("시원", Temperature("cool", "凉快", true))
        descriptive("따뜻", Temperature("warm", "暖和", true))
        descriptive("쌀쌀", Temperature("chilly", "冷", true))
    }
    private val temperatureClause = Regex(
        """(?:(오늘|지금)은? )?(?:((?:산 위|산꼭대기|여기)는|(?:밖|산|마을|숲|북쪽|섬)은) )?""" +
            """(?:(날씨[가는]) )?(?:(아주|매우|조금|좀) )?([가-힣]+)([.!?]?)""",
    )

    private fun temperature(text: String, target: String): String? {
        val m = temperatureClause.matchEntire(text) ?: return null
        val (time, topic, weatherCue, degree, word, mark) = m.destructured
        val question = mark == "?"
        val value = temperatures[if (question) word + "?" else word] ?: return null
        if (topic.isEmpty() && weatherCue.isEmpty() && (question || value.needsContext)) return null
        val place = topic.dropLast(1)
        val mild = degree == "좀" || degree == "조금"
        if (target == "en") {
            val subject = if (question) "Is it " else "It is "
            val modifier = when { mild -> "a little "; degree.isNotEmpty() -> "very "; else -> "" }
            val where = if (place.isEmpty()) "" else " " + (englishPlaces[place] ?: return null)
            val at = when (time) { "오늘" -> " today"; "지금" -> " now"; else -> "" }
            return subject + modifier + value.en + where + at + mark
        }
        val modifier = when {
            mild -> "有点"
            degree.isNotEmpty() -> "非常"
            question -> ""
            else -> "很"
        }
        val where = if (place.isEmpty()) "" else location[place] ?: return null
        val subject = if (weatherCue.isEmpty()) "" else "天气"
        return chinese(whenWords[time].orEmpty() + where + subject + modifier + value.zh, mark, target)
    }

    // 뜨다 can also mean opening one's eyes or floating. Require a nominative
    // celestial body and distinguish a completed event from one in progress.
    private val sky = Regex(
        """(?:(이미|벌써|방금|드디어) )?(해가|태양이|달이|보름달이) (?:(이미|벌써|방금|드디어) )?""" +
            """(떴|졌|뜨고 있|지고 있)(다|어|어요|습니다|습니까|네|네요)([.!?]?)""",
    )

    private fun celestial(text: String, target: String): String? {
        val (before, noun, after, stem, ending, mark) = sky.matchEntire(text)?.destructured ?: return null
        if (before.isNotEmpty() && after.isNotEmpty()) return null
        val adverb = before + after
        val question = mark == "?"
        if (question && ending !in listOf("어", "어요", "습니까")) return null
        if (!question && ending == "습니까") return null
        val rising = stem == "떴" || stem == "뜨고 있"
        val ongoing = stem.endsWith("있")
        if (ongoing && adverb == "방금") return null
        if (target == "en") {
            val body = when (noun) { "달이" -> "moon"; "보름달이" -> "full moon"; else -> "sun" }
            val auxiliary = if (ongoing) "is" else "has"
            val start = if (question) auxiliary.replaceFirstChar { it.uppercaseChar() } + " the $body"
                else "The $body $auxiliary"
            val how = when (adverb) { "" -> ""; "방금" -> " just"; "드디어" -> " finally"; else -> " already" }
            val verb = when (stem) { "떴" -> "risen"; "졌" -> "set"; "뜨고 있" -> "rising"; else -> "setting" }
            return "$start$how $verb$mark"
        }
        val body = when (noun) { "달이" -> "月亮"; "보름달이" -> "满月"; else -> "太阳" }
        val how = when (adverb) { "" -> ""; "방금" -> "刚刚"; "드디어" -> "终于"; else -> "已经" }
        val verb = if (rising) "升起" else "落下"
        return chinese(body + how + (if (ongoing) "正在$verb" else verb + "了"), mark, target)
    }

    fun translate(text: String, target: String): String? {
        if (target != "en" && target != "zh-CN" && target != "zh-TW") return null
        val m = clause.matchEntire(text) ?: return temperature(text, target) ?: celestial(text, target)
        val (time, place, aspect, noun, amount, _, mark) = m.destructured
        if (aspect.isNotEmpty() && time in setOf("지금", "계속")) return null
        if (target == "en") {
            val duration = time == "아침부터"
            val subject = when {
                duration -> if (mark == "?") "Has it been" else "It has been"
                mark == "?" -> "Is it"
                else -> "It is"
            }
            val continuous = if (time == "계속" || aspect == "계속") " still" else ""
            val precipitation = if (noun == "눈이") " snowing" else " raining"
            val intensity = when (amount) { "" -> ""; "조금" -> " lightly"; else -> " heavily" }
            val where = if (place.isEmpty()) "" else " " + (englishPlaces[place] ?: return null)
            val whenText = when (time) { "오늘" -> " today"; "아침부터" -> " since this morning"; else -> "" }
            val now = if (time == "지금" || aspect == "지금") " now" else ""
            return subject + continuous + precipitation + intensity + where + now + whenText + mark
        }
        val before = if (time.isEmpty()) "" else whenWords[time] ?: return null
        val where = if (place.isEmpty()) "" else location[place] ?: return null
        val how = when (amount) { "조금" -> "小"; "" -> ""; else -> "大" }
        val verb = when (aspect) { "계속" -> "一直在下"; "지금" -> "现在正下着"; else -> "在下" }
        return chinese(before + where + verb + how + weather.getValue(noun), mark, target)
    }

    private fun chinese(body: String, mark: String, target: String): String {
        val end = when (mark) { "?" -> "吗？"; "!" -> "！"; "." -> "。"; else -> "" }
        val result = body + end
        if (target != "zh-TW") return result
        return result.replace("现", "現").replace("从", "從").replace("顶", "頂").replace("里", "裡")
            .replace("着", "著")
            .replace("这", "這").replace("岛", "島").replace("吗", "嗎")
            .replace("气", "氣").replace("凉", "涼").replace("热", "熱").replace("点", "點")
            .replace("阳", "陽").replace("满", "滿").replace("刚", "剛").replace("终于", "終於").replace("经", "經")
    }
}
