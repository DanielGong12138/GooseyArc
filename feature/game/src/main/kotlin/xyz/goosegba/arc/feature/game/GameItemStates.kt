// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.util.Locale

/** Complete, unambiguous observations and requests. Leave other constructions to the model. */
internal object GameItemStates {
    private data class Words(val ja: String, val cn: String, val tw: String = cn) {
        fun render(dst: String) = when (dst) {
            "ja" -> ja
            "zh-TW" -> tw
            else -> cn
        }
    }

    private enum class State(val en: String, val fr: String, val words: Words) {
        RUST("rusty", "rouillé", Words("は錆びている", "生锈了", "生鏽了")),
        BROKEN("broken", "cassé", Words("は壊れている", "坏了", "壞了")),
        DAMAGED("damaged", "endommagé", Words("は傷んでいる", "受损了", "受損了")),
        LOCKED("locked", "verrouillé", Words("には鍵がかかっている", "上锁了", "上鎖了")),
        OPEN("open", "ouvert", Words("は開いている", "开着", "開著")),
        CLOSED("closed", "fermé", Words("は閉まっている", "关着", "關著")),
        EMPTY("empty", "vide", Words("は空だ", "是空的")),
        TORN("torn", "déchiré", Words("は破れている", "破了"));

        fun matches(word: String, french: Boolean, feminine: Boolean): Boolean {
            if (!french) return word == en || this == RUST && word == "rusted"
            val suffix = if (feminine && this != EMPTY) "e" else ""
            return word == fr + suffix || this == BROKEN && word == "brisé" + suffix
        }
    }

    private data class Item(
        val en: String, val fr: String, val feminine: Boolean, val name: Words, val states: Set<State>,
        val germanSubject: String? = null,
    )

    private val metal = setOf(State.RUST, State.BROKEN, State.DAMAGED)
    private val hatch = setOf(State.LOCKED, State.OPEN, State.CLOSED)
    private val items = listOf(
        Item("key", "clé", true, Words("鍵", "钥匙", "鑰匙"), metal),
        Item("lock", "serrure", true, Words("錠前", "锁", "鎖"), metal),
        Item("trap", "piège", false, Words("罠", "陷阱"), metal),
        Item("shield", "bouclier", false, Words("盾", "盾牌"), metal),
        Item("sword", "épée", true, Words("剣", "剑", "劍"), metal),
        Item("helmet", "casque", false, Words("兜", "头盔", "頭盔"), metal),
        Item("armor", "armure", true, Words("鎧", "盔甲"), metal),
        Item("door", "porte", true, Words("扉", "门", "門"), hatch + State.BROKEN, "Die Tür"),
        Item("window", "fenêtre", true, Words("窓", "窗户", "窗戶"), hatch + State.BROKEN, "Das Fenster"),
        Item("gate", "grille", true, Words("門", "大门", "大門"), hatch + metal, "Das Tor"),
        Item("chest", "coffre", false, Words("宝箱", "宝箱", "寶箱"), hatch + State.EMPTY, "Die Schatztruhe"),
        Item("cage", "cage", true, Words("檻", "笼子", "籠子"), hatch + State.EMPTY + State.RUST, "Der Käfig"),
        Item("bag", "sac", false, Words("袋", "袋子"), setOf(State.EMPTY, State.TORN)),
        Item("cloak", "cape", true, Words("マント", "披风", "披風"), setOf(State.TORN, State.DAMAGED)),
        Item("bow", "arc", false, Words("弓", "弓"), setOf(State.BROKEN, State.DAMAGED)),
    )

    private val definite = Words("", "")
    private val near = Words("この", "这", "這")
    private val far = Words("あの", "那")
    private val mine = Words("私の", "我的")
    private val yours = Words("あなたの", "你的")
    private val english = mapOf("the" to definite, "this" to near, "that" to far, "my" to mine, "your" to yours)

    private fun classifier(item: Item, dst: String): String = when (item.en) {
        "gate", "door", "window" -> "扇"
        "key", "lock", "sword", "bow" -> "把"
        "shield" -> "面"
        "armor", "cloak" -> "件"
        "helmet" -> if (dst == "zh-TW") "頂" else "顶"
        else -> if (dst == "zh-TW") "個" else "个"
    }

    private fun frenchArticle(item: Item, word: String): Words? {
        val vowel = item.fr.first() in "aeioué"
        val feminine = item.feminine
        return when (word) {
            (if (vowel) "l'" else if (feminine) "la" else "le") -> definite
            (if (feminine) "cette" else if (vowel) "cet" else "ce") -> near
            (if (feminine && !vowel) "ma" else "mon") -> mine
            (if (feminine && !vowel) "ta" else "ton") -> yours
            else -> null
        }
    }

    // Reverse only complete, unambiguous observations. Do not consume part of a
    // named item, a speaker label, a negation or the start of a longer predicate.
    private fun observation(body: String, src: String, dst: String): String? {
        val item: Item
        val state: State
        val still: Boolean
        val determiner: String
        if (src == "de") {
            // German noun capitals are grammatical. Match the article together
            // with the known noun, and distinguish predicative zu from zu + adjective.
            val split = body.indexOf(" ist ")
            if (split < 0) return null
            val subject = body.substring(0, split)
            item = items.singleOrNull { it.germanSubject == subject } ?: return null
            val predicate = body.substring(split + 5)
            val word = predicate.removePrefix("immer noch ").let {
                if (it != predicate) it else it.removePrefix("noch ")
            }
            still = word != predicate
            state = when (word) {
                "zu", "geschlossen" -> State.CLOSED
                "auf", "offen" -> State.OPEN
                "verschlossen", "verriegelt" -> State.LOCKED
                else -> return null
            }
            if (state !in item.states) return null
            if (dst == "zh-CN" || dst == "zh-TW") {
                val adjective = when (state) {
                    State.LOCKED -> if (dst == "zh-TW") "鎖著" else "锁着"
                    else -> state.words.render(dst)
                }
                return item.name.render(dst) + (if (still) "仍然" else "") + adjective
            }
            determiner = "The"
        } else {
            val prefix = english.entries.singleOrNull { (_, words) ->
                words != definite && body.startsWith(words.render(src))
            }
            val rest = body.substring(prefix?.value?.render(src)?.length ?: 0)
            val counted = prefix?.value == near || prefix?.value == far
            val noun = if (counted) rest.drop(1) else rest
            // 盾 and 盾牌 both occur as independent inventory nouns. Reject
            // unknown modifiers below by matching the entire remaining predicate.
            item = items.singleOrNull {
                (!counted || rest.startsWith(classifier(it, src))) &&
                    (noun.startsWith(it.name.render(src)) || it.en == "shield" && noun.startsWith("盾"))
            } ?: return null
            val predicate = if (item.en == "shield" && !noun.startsWith("盾牌")) noun.drop(1)
                else noun.removePrefix(item.name.render(src))
            val adverb = when {
                predicate.startsWith("仍然") || predicate.startsWith("依然") -> 2
                predicate.startsWith("仍") || predicate.startsWith(if (src == "zh-TW") "還" else "还") -> 1
                else -> 0
            }
            still = adverb > 0
            val word = predicate.substring(adverb)
            // With a change-of-state suffix, 还 can mean "also" rather than "still".
            if (still && word.endsWith("了")) return null
            state = item.states.singleOrNull {
                it.words.render(src) == word || it == State.LOCKED && when (src) {
                    "zh-TW" -> word == "鎖上了" || word == "鎖著" || word == "上了鎖"
                    else -> word == "锁上了" || word == "锁着" || word == "上了锁"
                }
            } ?: return null
            determiner = (prefix?.key ?: "the").replaceFirstChar { it.uppercaseChar() }
        }
        return determiner + " " + item.en + " is " + (if (still) "still " else "") + state.en
    }

    // Short requests in inventory dialogues are easily misinterpreted in
    // isolation. Use full noun phrases with the correct article, counter or
    // particle. An unknown or modified noun must go to the translation model.
    private val supplies = listOf(
        "a rope|ロープが|一根绳子|一條繩子|una cuerda|une corde|ein Seil|밧줄이",
        "a key|鍵が|一把钥匙|一把鑰匙|una llave|une clé|einen Schlüssel|열쇠가",
        "a map|地図が|一张地图|一張地圖|un mapa|une carte|eine Karte|지도가",
        "a torch|たいまつが|一支火把|一支火把|una antorcha|une torche|eine Fackel|횃불이",
        "a lantern|ランタンが|一盏提灯|一盞提燈|un farol|une lanterne|eine Laterne|등불이",
        "a shovel|シャベルが|一把铲子|一把鏟子|una pala|une pelle|eine Schaufel|삽이",
        "a hammer|ハンマーが|一把锤子|一把錘子|un martillo|un marteau|einen Hammer|망치가",
        "a shield|盾が|一面盾牌|一面盾牌|un escudo|un bouclier|einen Schild|방패가",
        "a sword|剣が|一把剑|一把劍|una espada|une épée|ein Schwert|검이",
        "a boat|船が|一艘船|一艘船|un barco|un bateau|ein Boot|배가",
        "a ticket|切符が|一张票|一張票|un billete|un billet|eine Fahrkarte|표가",
        "an axe|斧が|一把斧头|一把斧頭|un hacha|une hache|eine Axt|도끼가",
        "an umbrella|傘が|一把伞|一把傘|un paraguas|un parapluie|einen Regenschirm|우산이",
    ).map { it.split('|') }.associateBy { it.first() }
    private val request = Regex("""(I|We|You) need (an? [a-z]+)([.!]?)""")
    private val templates = listOf(
        "I need %|私には%必要だ|我需要%|我需要%|Necesito %|J’ai besoin de %|Ich brauche %|나에게는 % 필요해",
        "We need %|私たちには%必要だ|我们需要%|我們需要%|Necesitamos %|Nous avons besoin de %|Wir brauchen %|우리에게는 % 필요해",
        "You need %|あなたには%必要だ|你需要%|你需要%|Necesitas %|Tu as besoin de %|Du brauchst %|너에게는 % 필요해",
    ).map { it.split('|') }

    private fun supplyRequest(text: String, dst: String): String? {
        val target = MenuTerms.languages.indexOf(dst)
        if (target <= 0 || text.length !in 12..24) return null
        val clean = if (text.none { it.isLowerCase() }) text.lowercase(Locale.ROOT).replaceFirstChar { it.uppercaseChar() } else text
        val (who, noun, punctuation) = request.matchEntire(clean)?.destructured ?: return null
        val phrase = supplies[noun]?.get(target) ?: return null
        val row = when (who) { "I" -> 0; "We" -> 1; else -> 2 }
        val line = templates[row][target].replace("%", phrase)
        val end = if (dst == "ja" || dst.startsWith("zh")) punctuation.replace('.', '。').replace('!', '！') else punctuation
        return (if (dst == "fr") line.replace("de un", "d’un") else line) + end
    }

    // Distinguish a missing item from an action, and going around an obstacle
    // from crossing it. A motion verb must agree with a counted terrain noun.
    private val possessionOrRoute = Regex(
        """([我你他她][们們]?|[这這那][个個][\u3400-\u9fff]{2})(没有|沒有|有|得|必须|必須|不得)([\u3400-\u9fff]{1,9})""",
    )
    private val actors = mapOf(
        "孩子" to "child", "男孩" to "boy", "女孩" to "girl", "士兵" to "soldier",
        "商人" to "merchant", "守卫" to "guard", "守衛" to "guard", "猎人" to "hunter", "獵人" to "hunter",
    )
    private val obstacles = mapOf(
        "条河" to "river", "条小溪" to "stream", "条路" to "road", "座山" to "mountain",
        "片森林" to "forest", "片沼泽" to "swamp", "片沼澤" to "swamp", "座城堡" to "castle",
        "个湖" to "lake", "座塔" to "tower", "堵墙" to "wall", "堵牆" to "wall",
    )

    private fun equipmentOrTravel(body: String, src: String): String? {
        val (who, verb, rest) = possessionOrRoute.matchEntire(body)?.destructured ?: return null
        val person = when (who) {
            "我" -> "I"
            "我们", "我們" -> "We"
            "你", "你们", "你們" -> "You"
            "他" -> "He"
            "她" -> "She"
            "他们", "他們", "她们", "她們" -> "They"
            else -> (if (who[0] == '那') "That " else "This ") + (actors[who.drop(2)] ?: return null)
        }
        val singular = who == "他" || who == "她" || who.length > 2
        val have = if (singular) "has" else "have"
        if (verb.endsWith('有')) {
            val negative = verb.length > 1
            // Bare positive nouns can be plural. Bare negative nouns need no classifier.
            val noun = rest.replace("雨伞", "伞").replace("雨傘", "傘")
            val column = if (src == "zh-TW") 3 else 2
            val supply = supplies.values.singleOrNull {
                it[column] == noun || negative && it[column].drop(2) == noun
            }?.first() ?: return null
            val possession = when {
                !negative -> have
                singular -> "does not have"
                else -> "do not have"
            }
            return "$person $possession $supply"
        }
        if (rest.length < 5) return null
        val article = when (rest[2]) { '这', '這' -> "this"; '那' -> "that"; else -> return null }
        val place = obstacles[rest.drop(3).replace('條', '条').replace('個', '个')] ?: return null
        val action = when (rest.take(2)) {
            "绕过", "繞過" -> "go around"
            "渡过", "渡過" -> if (place == "river" || place == "stream" || place == "lake") "cross" else return null
            "穿过", "穿過" -> if (place == "forest" || place == "swamp") "go through" else return null
            "翻过", "翻過" -> if (place == "mountain" || place == "wall") "climb over" else return null
            else -> return null
        }
        val modal = when (verb) { "得" -> "$have to"; "不得" -> "must not"; else -> "must" }
        return "$person $modal $action $article $place"
    }

    private val fogClause = Regex(
        """(夜里|夜间|晚上|今晚|清晨|早上|白天|现在)?(山上|山谷里|森林里|河边|海上|外面|这里|那里)?(还|仍然)?有(浓|大|薄)?雾""",
    )

    private fun fog(body: String): String? {
        val simple = body.replace('裡', '里').replace('裏', '里').replace('間', '间').replace('現', '现')
            .replace('邊', '边').replace('這', '这').replace('還', '还').replace('濃', '浓').replace('霧', '雾')
        val (time, location, still, density) = fogClause.matchEntire(simple)?.destructured ?: return null
        if (still == "还" && time != "现在") return null // 还有 can also introduce another item
        val whenText = when (time) {
            "夜里", "夜间", "晚上" -> " at night"
            "今晚" -> " tonight"
            "清晨" -> " in the early morning"
            "早上" -> " in the morning"
            "白天" -> " during the day"
            "现在" -> " now"
            else -> ""
        }
        val where = when (location) {
            "山上" -> " on the mountain"
            "山谷里" -> " in the valley"
            "森林里" -> " in the forest"
            "河边" -> " by the river"
            "海上" -> " at sea"
            "外面" -> " outside"
            "这里" -> " here"
            "那里" -> " there"
            else -> ""
        }
        val amount = when (density) { "" -> ""; "薄" -> " light"; else -> " thick" }
        return "There is" + (if (still.isEmpty()) "" else " still") + amount + " fog" + where + whenText
    }

    // Warten can mean servicing equipment. Accept only an agreeing subject or
    // an imperative, with an optional place and auf + unambiguous accusative.
    private data class Person(
        val subject: String, val ending: String, val be: String, val accusative: String, val obj: String, val zh: String,
    )
    private val people = listOf(
        Person("Ich", "e", "I am", "mich", "me", "我"),
        Person("Du", "est", "You are", "dich", "you", "你"),
        Person("Er", "et", "He is", "ihn", "him", "他"),
        Person("Wir", "en", "We are", "uns", "us", "我们"),
        Person("Ihr", "et", "You are", "euch", "you", "你们"),
    )
    private val waiting = Regex(
        """(?:(Ich|Du|Er|Wir|Ihr) wart(e|est|et|en)|(Warte|Wartet|Warten Sie|Bitte warte|Bitte wartet|Bitte warten Sie))""" +
            """( bitte)?(?: (hier|dort))?(?: auf ([a-z]+))?""",
    )

    private fun waitClause(body: String, ending: String, dst: String): String? {
        val (subject, suffix, imperative, bitte, place, obj) = waiting.matchEntire(body)?.destructured ?: return null
        val command = imperative.isNotEmpty()
        val actor = if (command) null else (people.find { it.subject == subject && it.ending == suffix } ?: return null)
        val whom = if (obj.isEmpty()) null else (people.find { it.accusative == obj } ?: return null)
        if (bitte.isNotEmpty() && (!command || imperative.startsWith("Bitte "))) return null
        if (body == "Warte" && ending != "!" && ending != "！") return null // also a noun
        val polite = bitte.isNotEmpty() || imperative.startsWith("Bitte ") || imperative.endsWith(" Sie")
        if (dst == "en") {
            val verb = actor?.let { it.be + " waiting" } ?: if (polite) "Please wait" else "Wait"
            val where = when (place) { "hier" -> " here"; "dort" -> " there"; else -> "" }
            return verb + where + (whom?.let { " for " + it.obj } ?: "")
        }
        val who = actor?.zh ?: if (polite) "请" else ""
        val where = when (place) { "hier" -> "在这里"; "dort" -> "在那里"; else -> if (command) "" else "在" }
        val verb = if (command && place.isEmpty() && whom == null) "等等" else "等"
        val result = who + where + verb + whom?.zh.orEmpty()
        return if (dst == "zh-CN") result else result.replace("们", "們").replace("请", "請")
            .replace("这", "這").replace("里", "裡")
    }

    // Tener + a bare sensation noun is predicative. Articles, possessives,
    // complements and names may instead refer to a concrete object or a dream.
    private val sensation = Regex(
        """(?:(yo|tú|él|ella|nosotros|nosotras) )?(no )?(tengo|tienes|tiene|tenemos) (much[oa] )?(sueño|hambre|sed|frío|calor|miedo)""",
    )
    private val feelings = mapOf(
        "sueño" to ("sleepy" to "困"), "hambre" to ("hungry" to "饿"), "sed" to ("thirsty" to "渴"),
        "frío" to ("cold" to "冷"), "calor" to ("hot" to "热"), "miedo" to ("afraid" to "害怕"),
    )

    private fun physicalState(text: String, dst: String): String? {
        val body = when (text.last()) {
            '!' -> text.dropLast(1).removePrefix("¡")
            '.' -> text.dropLast(1)
            else -> text
        }
        val (who, no, verb, degree, noun) = sensation.matchEntire(
            body.replaceFirstChar { it.lowercaseChar() },
        )?.destructured ?: return null
        val subject = when (verb) {
            "tengo" -> if (who == "" || who == "yo") "I am" to "我" else return null
            "tienes" -> if (who == "" || who == "tú") "You are" to "你" else return null
            "tenemos" -> if (who == "" || who == "nosotros" || who == "nosotras") "We are" to "我们" else return null
            else -> when (who) { "él" -> "He is" to "他"; "ella" -> "She is" to "她"; else -> return null }
        }
        if (degree.isNotEmpty() && (degree == "mucha ") != (noun == "hambre" || noun == "sed")) return null
        val (en, zh) = feelings.getValue(noun)
        val value = if (dst == "en") {
            subject.first + (if (no.isEmpty()) "" else " not") + (if (degree.isEmpty()) " " else " very ") + en
        } else {
            val amount = when {
                no.isNotEmpty() -> if (degree.isEmpty()) "不" else "不太"
                degree.isNotEmpty() -> "非常"
                else -> "很"
            }
            val result = subject.second + amount + zh
            if (dst == "zh-TW") result.replace('们', '們').replace('饿', '餓').replace('热', '熱') else result
        }
        return punctuateAction(text, value, dst)
    }

    // A noun label can resemble an imperative. Require command punctuation,
    // correct negative inflection and the whole clause, not just the verb.
    private enum class Motion(val en: String, val zh: String) {
        RUN("run", "跑"), FLEE("flee", "逃跑"), ADVANCE("move forward", "前进"),
        BACK("step back", "后退"), STOP("stop", "停下"),
    }
    private val frenchOrders = mapOf(
        "cours" to Motion.RUN, "courez" to Motion.RUN, "fuis" to Motion.FLEE, "fuyez" to Motion.FLEE,
        "avance" to Motion.ADVANCE, "avancez" to Motion.ADVANCE, "recule" to Motion.BACK, "reculez" to Motion.BACK,
    )
    private val spanishOrders = mapOf(
        "corre" to Motion.RUN, "corred" to Motion.RUN, "corran" to Motion.RUN, "huye" to Motion.FLEE,
        "huid" to Motion.FLEE, "avanza" to Motion.ADVANCE, "retrocede" to Motion.BACK, "alto" to Motion.STOP,
    )
    private val negativeOrders = mapOf(
        "corras" to Motion.RUN, "corráis" to Motion.RUN, "huyas" to Motion.FLEE,
        "avances" to Motion.ADVANCE, "retrocedas" to Motion.BACK,
    )

    private fun movement(text: String, src: String, dst: String): String? {
        if (!text.endsWith('!')) return null
        val spanish = src == "es"
        if (spanish != text.startsWith('¡')) return null
        val body = text.removePrefix("¡").dropLast(1).trimEnd().replaceFirstChar { it.lowercaseChar() }
        val negative = if (spanish) body.startsWith("no ") else body.startsWith("ne ") && body.endsWith(" pas")
        val fast = if (spanish) " más rápido" else " plus vite"
        val faster = !negative && body.endsWith(fast)
        val order = (when {
            spanish && negative -> negativeOrders[body.removePrefix("no ")]
            spanish -> spanishOrders[body.removeSuffix(fast)]
            negative -> frenchOrders[body.removeSurrounding("ne ", " pas")]
            else -> frenchOrders[body.removeSuffix(fast)]
        }) ?: return null
        if (faster && order == Motion.STOP) return null
        val value = if (dst == "en") {
            if (negative) "Do not " + order.en
            else order.en.replaceFirstChar { it.uppercaseChar() } + if (faster) " faster" else ""
        } else {
            val result = when {
                negative -> "别" + order.zh
                faster -> order.zh + "得再快一点"
                else -> order.zh
            }
            if (dst == "zh-TW") result.replace('别', '別').replace('进', '進')
                .replace('后', '後').replace('点', '點') else result
        }
        return punctuateAction(text, value, dst)
    }

    fun shortSource(text: String): String? {
        if (text.length !in 4..40 || '\n' in text || '\r' in text) return null
        if (text.endsWith('!')) {
            val src = if (text.startsWith('¡')) "es" else "fr"
            if (movement(text, src, "en") != null) return src
        }
        return if (' ' in text && physicalState(text, "en") != null) "es" else null
    }

    // Route imperatives are short enough that the generic model can drop
    // negation. Consume every word, including any following clause, or defer
    // the entire utterance. Never split on arbitrary dialogue commas.
    private val compass = mapOf(
        "东" to "east", "西" to "west", "南" to "south", "北" to "north",
        "东北" to "northeast", "西北" to "northwest", "东南" to "southeast", "西南" to "southwest",
        "左" to "left", "右" to "right", "前" to "forward", "后" to "back",
    )
    private val pathNouns = mapOf(
        "路" to "road", "道路" to "road", "小路" to "path", "桥" to "bridge", "木桥" to "wooden bridge",
        "吊桥" to "suspension bridge", "隧道" to "tunnel", "大门" to "gate", "码头" to "pier",
    )
    private val pathStates = mapOf(
        "还没修好" to "hasn't been repaired yet", "还没有修好" to "hasn't been repaired yet",
        "已经修好了" to "has been repaired", "被封锁了" to "has been blocked off",
        "还没开放" to "isn't open yet", "已经开放了" to "is open now",
    )
    private val compassCommand = Regex("(请)?(不要|别)?(?:[向往朝]([东西南北左右前后]{1,2})(走|跑)|走([东西南北左右])边)")
    private fun routeInstruction(body: String): String? {
        val parts = body.replace('東','东').replace('後','后').replace('邊','边').replace('請','请')
            .replace('別','别').replace('橋','桥').replace('門','门').replace('碼','码').replace('頭','头')
            .replace('還','还').replace('沒','没').replace('經','经').replace('鎖','锁').replace('開','开')
            .split('，', ',', limit = 2)
        fun command(text: String): String? {
            val (please, negative, direction, verb, side) = compassCommand.matchEntire(text)?.destructured ?: return null
            val heading = compass[direction.ifEmpty { side }] ?: return null
            val action = when {
                side.isNotEmpty() -> "take the $heading side"
                verb == "跑" -> "run $heading"
                else -> "go $heading"
            }
            return (if (please.isEmpty()) "" else "please ") +
                (if (negative.isEmpty()) "" else "do not ") + action
        }
        val first = command(parts.first()) ?: return null
        val start = first.replaceFirstChar { it.uppercaseChar() }
        if (parts.size == 1) return start
        val next = parts.last()
        command(next)?.let { return "$start. " + it.replaceFirstChar { c -> c.uppercaseChar() } }
        val (noun, name) = pathNouns.entries.firstOrNull { next.startsWith(it.key) } ?: return null
        val predicate = pathStates[next.removePrefix(noun)] ?: return null
        return "$start. The $name $predicate"
    }

    fun translate(text: String, src: String, dst: String): String? {
        if ((src == "es" || src == "fr") && (dst == "en" || dst == "zh-CN" || dst == "zh-TW") &&
            text.length in 4..40 && '\n' !in text && '\r' !in text) {
            movement(text, src, dst)?.let { return it }
            if (src == "es") physicalState(text, dst)?.let { return it }
        }
        if (src == "en") supplyRequest(text, dst)?.let { return it }
        if ((dst == "en" && (src == "zh-CN" || src == "zh-TW" || src == "de")) ||
            (src == "de" && (dst == "zh-CN" || dst == "zh-TW"))) {
            if (text.length !in 3..64 || '\n' in text || '\r' in text) return null
            val ending = if (text.last() in ".!。！") text.takeLast(1) else ""
            val body = text.removeSuffix(ending).trimEnd()
            val value = when {
                src == "de" && body.contains("wart", ignoreCase = true) -> waitClause(body, ending, dst)
                src != "de" && ending.isNotEmpty() && body.isNotEmpty() && body.first() in "请請别別不向往朝走" ->
                    routeInstruction(body)
                src != "de" && (body.endsWith('雾') || body.endsWith('霧')) -> fog(body)
                else -> observation(body, src, dst) ?: if (src != "de") equipmentOrTravel(body, src) else null
            } ?: return null
            return value + if (dst == "en") ending.replace('。', '.').replace('！', '!')
                else ending.replace('.', '。').replace('!', '！')
        }
        if (src != "en" && src != "fr" || dst != "ja" && dst != "zh-CN" && dst != "zh-TW") return null
        if (text.length !in 8..64 || '\n' in text || '\r' in text) return null
        val ending = if (text.last() in ".!。！") text.takeLast(1) else ""
        val body = text.removeSuffix(ending).trimEnd()
        // A title or capitalised name in mixed-case dialogue is ambiguous.
        if (body.any(Char::isLowerCase) && body.drop(1).any(Char::isUpperCase)) return null
        val french = src == "fr"
        val lower = body.lowercase(Locale.ROOT).replace('’', '\'')
        val words = if (french && lower.startsWith("l'")) "l' " + lower.drop(2) else lower
        val parts = words.split(' ')
        if (parts.size != 4 || parts[2] != (if (french) "est" else "is")) return null
        val item = items.firstOrNull { (if (french) it.fr else it.en) == parts[1] } ?: return null
        val prefix = (if (french) frenchArticle(item, parts[0]) else english[parts[0]]) ?: return null
        val state = item.states.firstOrNull { it.matches(parts[3], french, item.feminine) } ?: return null
        val counter = if (dst != "ja" && (prefix == near || prefix == far)) classifier(item, dst) else ""
        return prefix.render(dst) + counter + item.name.render(dst) + state.words.render(dst) + ending
    }
}
