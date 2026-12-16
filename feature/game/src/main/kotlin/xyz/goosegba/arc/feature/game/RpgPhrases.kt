// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/** A closed grammar for short instructions and replies. Never translate a fragment. */
internal object RpgPhrases {
    // Classifier and noun. Only regular plurals are admitted.
    private val items = mapOf(
        "key" to ("把" to "钥匙"), "potion" to ("瓶" to "药水"), "coin" to ("枚" to "硬币"),
        "gem" to ("颗" to "宝石"), "crystal" to ("颗" to "水晶"), "pearl" to ("颗" to "珍珠"),
        "herb" to ("株" to "药草"), "seed" to ("粒" to "种子"), "flower" to ("朵" to "花"),
        "apple" to ("个" to "苹果"), "egg" to ("枚" to "蛋"), "feather" to ("根" to "羽毛"),
        "map" to ("张" to "地图"), "letter" to ("封" to "信"), "ticket" to ("张" to "票"),
        "sword" to ("把" to "剑"), "shield" to ("面" to "盾牌"), "helmet" to ("顶" to "头盔"),
        "coat" to ("件" to "外套"), "cloak" to ("件" to "披风"), "hat" to ("顶" to "帽子"),
        "flag" to ("面" to "旗帜"), "book" to ("本" to "书"), "badge" to ("枚" to "徽章"),
        "lantern" to ("盏" to "灯笼"), "arrow" to ("支" to "箭"), "rope" to ("根" to "绳子"),
        "ring" to ("枚" to "戒指"), "scroll" to ("张" to "卷轴"), "bag" to ("个" to "背包"),
        "bracelet" to ("只" to "手镯"), "necklace" to ("条" to "项链"), "amulet" to ("枚" to "护身符"),
        "pendant" to ("枚" to "吊坠"), "crown" to ("顶" to "王冠"), "belt" to ("条" to "腰带"),
        "robe" to ("件" to "长袍"), "cape" to ("件" to "披风"), "wand" to ("根" to "魔杖"),
        "stone" to ("块" to "石头"), "shell" to ("枚" to "贝壳"), "shard" to ("块" to "碎片"),
        "rune" to ("枚" to "符文"), "orb" to ("颗" to "宝珠"), "relic" to ("件" to "遗物"),
        "antidote" to ("瓶" to "解毒剂"), "elixir" to ("瓶" to "灵药"), "item" to ("件" to "道具"),
        "bell" to ("口" to "钟"), "medal" to ("枚" to "奖章"), "statue" to ("尊" to "雕像"),
        "umbrella" to ("把" to "伞"),
    )
    // Correct a generic classifier only after a quantity and before an
    // unmodified, complete noun. "门卫" and "地图商人" are people.
    private val measures = mapOf(
        "把" to "剑 劍 钥匙 鑰匙 斧头 斧頭 伞 傘 刀 弓",
        "张" to "地图 地圖 票 纸 紙 卡片",
        "扇" to "门 門 窗 窗户 窗戶",
        "座" to "桥 橋 塔 山 城堡 村庄 村莊",
        "条" to "路 小路 河 河流 项链 項鍊 绳子 繩子",
        "匹" to "马 馬", "枚" to "硬币 硬幣 戒指 奖章 獎章 徽章",
        "本" to "书 書", "面" to "盾牌 旗帜 旗幟",
    ).flatMap { (measure, nouns) -> nouns.split(' ').map { it to measure } }.toMap()
    private val countNoun = Regex("""([0-9零〇一二两兩三四五六七八九十百千万萬几幾]+)[个個]([\u3400-\u9fff]{1,3})(?=[，。！？、；：,.!?;:\s]|$)""")

    fun countItems(text: String, target: String): String {
        if (target != "zh-CN" && target != "zh-TW" || '个' !in text && '個' !in text) return text
        return countNoun.replace(text) { m ->
            val noun = m.groupValues[2]
            val measure = measures[noun] ?: return@replace m.value
            val local = if (target == "zh-TW") when (measure) {
                "张" -> "張"
                "条" -> "條"
                else -> measure
            } else measure
            m.groupValues[1] + local + noun
        }
    }

    private val equipment = setOf("bracelet", "necklace", "amulet", "pendant", "ring", "crown", "belt",
        "sword", "shield", "helmet", "wand", "badge")
    private val materialLabels = setOf("key", "coin", "bell", "medal", "statue")
    private val medicines = setOf("potion", "elixir", "antidote")
    private val clothing = setOf("hat", "robe", "cape", "cloak", "coat", "belt", "bag")
    private val fabrics = mapOf("cotton" to "棉布", "silk" to "丝绸", "wool" to "羊毛",
        "woolen" to "羊毛", "linen" to "亚麻", "leather" to "皮制", "velvet" to "天鹅绒")
    private val seasons = mapOf("spring" to "春季", "summer" to "夏季", "autumn" to "秋季", "winter" to "冬季")
    private val timber = mapOf("oak" to "橡木", "pine" to "松木", "birch" to "桦木", "beech" to "山毛榉木",
        "cedar" to "雪松木", "maple" to "枫木", "willow" to "柳木", "ebony" to "乌木")
    private val materials = mapOf("iron" to "铁", "steel" to "钢", "bronze" to "青铜", "copper" to "铜",
        "silver" to "银", "gold" to "金", "platinum" to "铂金", "wooden" to "木制", "leather" to "皮制")
    private val elements = mapOf("fire" to "火焰", "ice" to "寒冰", "water" to "水", "earth" to "大地",
        "wind" to "风", "thunder" to "雷电", "light" to "光明", "dark" to "黑暗", "sea" to "海洋")
    private val magical = setOf("gem", "crystal", "pearl", "orb", "rune", "shard", "stone", "amulet")
    private val casters = mapOf("mage" to "法师", "wizard" to "巫师", "sorcerer" to "术士")
    private val roles = mapOf("knight" to "骑士", "warrior" to "战士", "archer" to "弓箭手",
        "healer" to "治疗师", "paladin" to "圣骑士", "alchemist" to "炼金术士", "merchant" to "商人",
        "priest" to "祭司", "ranger" to "游侠", "blacksmith" to "铁匠", "bard" to "吟游诗人")
    private val ranks = mapOf("royal" to "皇家", "elite" to "精英", "veteran" to "资深",
        "novice" to "新手", "apprentice" to "见习", "master" to "大师级")
    private val standalone = setOf("bracelet", "necklace", "amulet", "pendant", "helmet", "potion",
        "elixir", "antidote", "lantern", "relic", "rune", "orb", "sword", "wand")
    private val colors = mapOf("red" to "红色", "blue" to "蓝色", "green" to "绿色",
        "yellow" to "黄色", "white" to "白色", "black" to "黑色", "purple" to "紫色", "pink" to "粉色")
    private val owners = mapOf("" to "", "the" to "", "my" to "我的", "your" to "你的",
        "his" to "他的", "her" to "她的", "our" to "我们的", "their" to "他们的")
    private val counts = mapOf("a" to "一", "an" to "一", "one" to "一", "two" to "两", "three" to "三",
        "four" to "四", "five" to "五", "six" to "六", "seven" to "七", "eight" to "八", "nine" to "九", "ten" to "十")
    private val noun = Regex(
        """(?:(the|my|your|his|her|our|their|[A-Za-z]+(?:[-'][A-Za-z]+)?'[sS]) )?""" +
            """(?:([0-9]+|${counts.keys.joinToString("|")}) )?(more )?(?:([a-z]+) )?([a-z]+)""")
    private val contractions = setOf("it's", "he's", "she's", "there's", "what's", "who's", "that's", "let's")

    private fun item(phrase: String, original: String, menu: Boolean = false): String? {
        val (owner, count, extra, modifier, word) = noun.matchEntire(phrase)?.destructured ?: return null
        if (extra.isNotEmpty() && (count.isEmpty() || owner.isNotEmpty())) return null
        val plural = word.endsWith("s")
        val head = word.removeSuffix("s")
        val (unit, kind) = items[head] ?: return null
        if (menu && (owner.isNotEmpty() || extra.isNotEmpty() || count == "a" || count == "an")) return null
        val shade = when {
            modifier.isEmpty() -> ""
            modifier in colors -> colors.getValue(modifier)
            modifier == "magic" -> "魔法"
            head in clothing && modifier in seasons -> seasons.getValue(modifier)
            (head in clothing || head == "rope") && modifier in fabrics -> fabrics.getValue(modifier)
            head in equipment && modifier in timber -> timber.getValue(modifier)
            head in magical && modifier in elements -> elements.getValue(modifier)
            head in equipment || menu && head in materialLabels -> materials[modifier] ?: return null
            else -> return null
        }
        val whose = owners[owner] ?: run {
            val name = original.take(owner.length - 2)
            if (!name.first().isUpperCase() || owner.lowercase() in contractions) return null
            name + "的"
        }
        val amount = counts[count] ?: count
        if (count.isEmpty()) {
            if (menu && shade.isEmpty() && head !in standalone) return null
            if (!menu && !plural && owner.isEmpty()) return null
        } else {
            if (count == "a" || count == "an") {
                val initial = modifier.ifEmpty { word }.first()
                if (owner.isNotEmpty() || initial != 'h' && (count == "an") != (initial in "aeiou")) return null
            }
            if (plural == (amount == "一" || count.toIntOrNull() == 1)) return null
        }
        val nounLabel = if (head == "coin" && modifier in materials) "币" else kind
        return whose + (if (extra.isEmpty()) "" else "额外的") +
            (if (amount.isEmpty()) "" else amount + unit) + shade + nounLabel
    }

    // A label has no sentence context. Restrict ambiguous words to game UI
    // compounds, so "party" means a team and "bow" means a weapon there only.
    private val teams = mapOf("party" to "队伍", "team" to "队伍", "guild" to "公会",
        "squad" to "小队", "raid" to "团队", "enemy" to "敌方", "player" to "玩家")
    private val menuSubjects = mapOf(
        "battle" to "战斗", "combat" to "战斗", "tactics" to "战术", "skill" to "技能",
        "quest" to "任务", "mission" to "任务", "task" to "任务", "event" to "事件",
        "item" to "道具", "equipment" to "装备", "gear" to "装备", "armor" to "护甲",
        "trade" to "交易", "market" to "市场", "shop" to "商店", "achievement" to "成就",
        "crafting" to "制作", "fishing" to "钓鱼", "cooking" to "烹饪", "mining" to "采矿",
        "training" to "训练", "talent" to "天赋", "class" to "职业", "weapon" to "武器",
        "character" to "角色", "monster" to "怪物", "friend" to "好友", "pet" to "宠物",
        "world" to "世界", "dungeon" to "地牢", "area" to "区域", "region" to "地区",
        "route" to "路线", "map" to "地图", "zone" to "区域", "spell" to "法术",
    )
    private val records = mapOf(
        "list" to "列表", "log" to "日志", "logs" to "日志", "guide" to "指南",
        "record" to "记录", "records" to "记录", "history" to "历史", "journal" to "日志",
        "details" to "详情", "info" to "信息", "screen" to "界面", "menu" to "菜单",
        "level" to "等级", "rank" to "排名", "stats" to "属性", "status" to "状态",
        "skills" to "技能", "points" to "点数", "rewards" to "奖励", "slots" to "栏位",
        "filter" to "筛选", "filters" to "筛选", "book" to "手册", "plan" to "计划",
        "map" to "地图", "atlas" to "图集", "settings" to "设置", "options" to "选项",
    )
    private val meters = mapOf("hp" to "生命", "mp" to "魔力", "health" to "生命", "mana" to "魔力",
        "spirit" to "精神", "stamina" to "体力", "energy" to "能量", "rage" to "怒气",
        "experience" to "经验", "exp" to "经验", "magic" to "魔法", "action" to "行动")
    private val weapons = mapOf("bow" to "弓术", "axe" to "斧术", "staff" to "杖术",
        "sword" to "剑术", "spear" to "枪术", "dagger" to "匕首", "shield" to "盾牌",
        "archery" to "弓术", "weapon" to "武器", "spell" to "法术")
    private val settings = mapOf("text" to "文本", "message" to "消息", "dialogue" to "对话", "camera" to "镜头",
        "game" to "游戏", "sound" to "音效", "audio" to "音频", "voice" to "语音", "music" to "音乐",
        "screen" to "屏幕", "display" to "显示", "control" to "控制", "button" to "按键", "input" to "输入",
        "aim" to "瞄准", "target" to "目标", "color" to "色彩", "video" to "视频", "system" to "系统")

    // Imperatives and warnings have different meanings from noun labels. Limit
    // each verb to its object domain. Unknown objects and conditions go to MT.
    private val partyNouns = mapOf("member" to "队员", "ally" to "队友", "allies" to "队友",
        "companion" to "伙伴", "hero" to "英雄", "soldier" to "士兵", "mercenary" to "佣兵")
    private val commandsByObject = listOf(
        mapOf("recruit" to "招募", "invite" to "邀请", "dismiss" to "遣散", "heal" to "治疗",
            "revive" to "复活", "swap" to "交换", "select" to "选择") to partyNouns,
        mapOf("sort" to "整理", "store" to "存放", "discard" to "丢弃", "sell" to "出售",
            "buy" to "购买", "inspect" to "查看") to mapOf("inventory" to "物品栏", "bag" to "背包",
            "item" to "物品", "material" to "材料", "potion" to "药水", "equipment" to "装备"),
        mapOf("repair" to "修理", "upgrade" to "升级", "enhance" to "强化", "forge" to "锻造",
            "sell" to "出售", "equip" to "装备") to mapOf("gear" to "装备", "armor" to "护甲", "shield" to "盾牌",
            "sword" to "剑", "weapon" to "武器", "bow" to "弓", "helmet" to "头盔"),
        mapOf("accept" to "接受", "abandon" to "放弃", "track" to "追踪", "complete" to "完成",
            "view" to "查看") to mapOf("quest" to "任务", "mission" to "任务", "objective" to "目标", "task" to "任务"),
        mapOf("set" to "设置", "place" to "放置", "remove" to "移除", "show" to "显示",
            "hide" to "隐藏") to mapOf("marker" to "标记", "waypoint" to "路标", "pin" to "图钉", "flag" to "旗帜"),
        mapOf("claim" to "领取", "collect" to "收取", "receive" to "领取", "view" to "查看") to
            mapOf("reward" to "奖励", "bonus" to "奖励", "gift" to "礼物", "prize" to "奖品"),
    )
    private val danger = mapOf("trap" to "陷阱", "monster" to "怪物", "enemy" to "敌人", "enemies" to "敌人",
        "guard" to "守卫", "arrow" to "箭矢", "poison" to "毒药", "fire" to "火焰", "rock" to "岩石",
        "spike" to "尖刺", "snake" to "蛇", "ambush" to "埋伏", "ghost" to "幽灵", "wolf" to "狼", "wolves" to "狼")
    private val warning = Regex("""(?:watch out for|beware of|beware|be careful of) (?:the )?([a-z]+)""")
    private val arrive = Regex("""(i|we|you|they|he|she) (came|arrived|got here|got there|left) too late to (.+)""")
    private val departures = mapOf("train" to "火车", "boat" to "船", "bus" to "公交车", "ship" to "轮船",
        "flight" to "航班", "ferry" to "渡轮", "coach" to "长途客车", "plane" to "飞机", "tram" to "电车")
    private val actors = mapOf("i" to "我", "we" to "我们", "you" to "你", "they" to "他们",
        "he" to "他", "she" to "她")
    private val departureAction = Regex("""(?:catch|board|take) the (last |first )?([a-z]+)""")
    private val missedAction = mapOf("help" to "帮上忙", "escape" to "逃走", "stop them" to "阻止他们",
        "warn them" to "提醒他们", "save him" to "救他", "save her" to "救她", "save them" to "救他们")

    private fun missed(action: String): String? {
        missedAction[action]?.let { return "没能" + it }
        val (time, vehicle) = departureAction.matchEntire(action)?.destructured ?: return null
        val which = when (time) {
            "last " -> "最后一班"
            "first " -> "第一班"
            else -> ""
        }
        return "没赶上" + which + (departures[vehicle] ?: return null)
    }

    private fun interfaceLabel(first: String, second: String): String? {
        val singular = second.removeSuffix("s")
        val subject = teams[first] ?: menuSubjects[first] ?: sites[first]
        if (first == "max" || first == "maximum") meters[second]?.let { return it + "上限" }
        if (second == "bonus") (meters[first] ?: subject ?: if (first == "level") "等级" else null)?.let {
            return it + "加成"
        }
        if (second == "limit" && first in setOf("carry", "weight", "item", "party", "storage")) {
            return (subject ?: when (first) {
                "carry" -> "携带"
                "weight" -> "负重"
                else -> "存储"
            }) + "上限"
        }
        for ((actions, nouns) in commandsByObject) {
            val verb = actions[first] ?: continue
            val obj = nouns[second] ?: nouns[singular] ?: continue
            return verb + obj
        }
        val tag = settings[first]
        if (tag != null) {
            when (second) {
                "mode" -> return tag + "模式"
                "layout" -> return tag + "布局"
                "settings", "options" -> return tag + records.getValue(second)
                "speed" -> return tag + "速度"
                "size" -> return tag + "大小"
                "assist" -> return "辅助" + tag
                "volume", "level" -> if (first in setOf("sound", "audio", "music", "voice")) return tag + "音量"
            }
        }
        if (singular == "slot") {
            when (first) {
                "quick", "shortcut" -> return "快捷栏"
                "save" -> return "存档位"
                "empty" -> return "空栏位"
            }
            if (subject != null) return subject + "栏位"
        }
        if (first == "trade" && singular == "offer") return "交易提议"
        if (subject != null) records[second]?.let { return subject + it }
        when (second) {
            "leader" -> return when (first) {
                "team", "party", "squad", "raid" -> "队长"
                "guild" -> "会长"
                else -> null
            }
            "orders", "commands" -> return teams[first]?.plus("指令")
            "member", "members" -> return teams[first]?.plus("成员")
            "formation" -> return teams[first]?.plus("阵型")
            "gauge", "meter", "bar" -> return meters[first]?.plus("槽")
            "mastery", "proficiency" -> return (weapons[first] ?: menuSubjects[first])?.plus("熟练度")
            "resistance", "resist" -> return (elements[first] ?: meters[first])?.plus("抗性")
            "tree" -> if (first in setOf("skill", "talent", "class", "weapon")) return menuSubjects.getValue(first) + "树"
            "stance" -> if (first in setOf("combat", "battle")) return menuSubjects.getValue(first) + "姿态"
            "range", "power", "damage", "speed", "cost" -> {
                val action = when (first) {
                    "attack" -> "攻击"
                    "healing" -> "治疗"
                    "casting" -> "施法"
                    "movement" -> "移动"
                    "magic" -> "魔法"
                    "weapon", "spell", "skill" -> subject
                    else -> elements[first]
                } ?: return null
                return action + when (second) {
                    "range" -> "范围"
                    "power" -> "力"
                    "damage" -> "伤害"
                    "speed" -> "速度"
                    else -> "消耗"
                }
            }
        }
        return null
    }

    // Only standalone labels may omit an article. Keep mixed-case identifiers out.
    private val label = Regex("""(?:[A-Z]?[a-z]+|[A-Z]+|[0-9]+)(?: (?:[A-Z]?[a-z]+|[A-Z]+)){0,2}""")
    private fun menuLabel(raw: String): String? {
        if (!label.matches(raw)) return null
        val s = raw.lowercase()
        val space = s.indexOf(' ')
        if (space > 0 && space == s.lastIndexOf(' ')) {
            interfaceLabel(s.substring(0, space), s.substring(space + 1))?.let { return it }
        }
        val head = s.substringAfterLast(' ').removeSuffix("s")
        // Bare "staff" is ambiguous between personnel and a piece of equipment.
        if (head == "staff" && !s.endsWith("s")) {
            val material = s.substringBeforeLast(' ', "")
            return (timber[material] ?: materials[material] ?: elements[material] ?: return null) + "法杖"
        }
        val role = casters[head] ?: roles[head] ?: return item(s, raw, menu = true)
        val modifier = s.substringBeforeLast(' ', "")
        if (modifier.isEmpty()) return role
        val title = ranks[modifier] ?: if (head in casters) {
            if (modifier == "healing") "治疗" else elements[modifier]
        } else null
        return (title ?: return null) + role
    }

    private val commands = mapOf("find" to "找到", "collect" to "收集", "gather" to "收集",
        "bring" to "带来", "bring me" to "给我带来", "give me" to "给我", "show me" to "给我看看",
        "take" to "拿上", "pick up" to "捡起", "equip" to "装备", "drop" to "丢下",
        "buy" to "购买", "sell" to "卖出", "use" to "使用", "deliver" to "送去",
        "hide" to "藏好", "carry" to "携带", "keep" to "保留", "select" to "选择",
        "store" to "存放", "retrieve" to "取回", "discard" to "丢弃")
    private val instruction = Regex("""(?:(please|can you|could you) )?(pick up|[a-z]+(?: me)?) (.+)""")
    private val verbs = mapOf("need" to "需要", "have" to "有", "want" to "想要")
    private val inventory = Regex("""(do )?(i|we|you) (need|have|want) (.+)""")

    private val sites = mapOf("village" to "村庄", "town" to "城镇", "shop" to "商店", "inn" to "旅馆",
        "gate" to "大门", "bridge" to "桥", "river" to "河", "lake" to "湖", "forest" to "森林",
        "cave" to "洞穴", "castle" to "城堡", "tower" to "塔", "station" to "车站", "port" to "港口",
        "pier" to "码头", "harbor" to "港湾", "beach" to "海滩", "bank" to "银行",
        "camp" to "营地", "school" to "学校", "market" to "集市", "palace" to "宫殿",
        "entrance" to "入口", "exit" to "出口", "fountain" to "喷泉", "temple" to "神殿")
    private val relations = mapOf("next to" to "旁边", "near" to "附近", "behind" to "后面", "in front of" to "前面",
        "east of" to "东边", "west of" to "西边", "north of" to "北边", "south of" to "南边")
    private val directions = mapOf("left" to "左", "right" to "右", "east" to "东", "west" to "西",
        "north" to "北", "south" to "南")
    private val relative = Regex("""the ([a-z]+) is ([a-z ]+) the ([a-z]+)""")
    private val destination = Regex("""(where is|how do i get to|wait at|meet me at|meet me by|wait by) the ([a-z]+)""")
    private val direction = Regex("""(please )?(do not |don't |never )?(go|walk|head|turn) ([a-z]+)(?: (here|there)| at the ([a-z]+))?""")
    private val objects = mapOf("gate" to "大门", "door" to "门", "chest" to "宝箱")
    private val states = mapOf("locked" to "锁上了", "open" to "开着", "closed" to "关着")
    private val state = Regex("""the ([a-z]+) is ([a-z]+)""")

    // The model can invert a switch or emit an unknown token in a creature
    // name. Only apply the rules when every word has an unambiguous role.
    private val devices = mapOf(
        "lamp" to "灯", "light" to "灯", "lights" to "灯", "lantern" to "提灯", "radio" to "收音机",
        "computer" to "电脑", "machine" to "机器", "generator" to "发电机", "engine" to "引擎",
        "power" to "电源", "music" to "音乐", "sound" to "声音", "alarm" to "警报", "fan" to "风扇",
    )
    private val toggle = Regex("""(please )?(do not |don't )?(?:turn|switch) (?:(on|off) (?:the )?([a-z]+)|(?:the )?([a-z]+) (on|off))""")
    private val wildlife = mapOf(
        "bird" to "鸟", "bear" to "熊", "cat" to "猫", "dog" to "狗", "fox" to "狐狸", "rabbit" to "兔子",
        "wolf" to "狼", "tiger" to "老虎", "lion" to "狮子", "mouse" to "老鼠", "owl" to "猫头鹰",
        "butterfly" to "蝴蝶", "frog" to "青蛙", "duck" to "鸭子", "goose" to "鹅", "eagle" to "鹰",
    )
    private val sighting = Regex("""(i|we|you) (see|saw|can see|found|spotted) (?:a|an) (?:([a-z]+) )?([a-z]+)(?: (near|by|beside|behind|in front of|next to) the ([a-z]+))?""")

    // Only a complete question with a determiner and known common noun.
    // Mixed-case names, indirect questions and quoted speech stay with the model.
    private val animalQuestion = Regex("""where (did|is) ([a-z]+) (?:([a-z]+) )?([a-z]+)""")
    private val memoryObject = mapOf(
        "name" to "名字", "address" to "地址", "birthday" to "生日",
        "face" to "长相", "voice" to "声音", "password" to "密码",
    )
    private val recall = Regex("""(i|we|you|they) (forgot|remember) ([a-z]+) ([a-z]+)""")

    // A destination and an obstacle require different verbs. Restrict
    // these readings to complete commands with a definite object.
    private val crossing = mapOf(
        "river" to "渡过河流", "stream" to "渡过小溪", "lake" to "横渡湖泊",
        "sea" to "横渡大海", "ocean" to "横渡大洋", "canal" to "渡过运河",
        "bridge" to "过桥", "road" to "穿过道路", "street" to "过街",
        "desert" to "穿越沙漠", "valley" to "穿过山谷", "forest" to "穿越森林",
    )
    private val objective = Regex("""(please )?(do not |don't |never )?(cross|guard|defend|find|locate|protect) the ([a-z]+)""")
    private val section = Regex("""(chapter|episode|stage|round|part) ([0-9]{1,3}|[a-z]+)""")
    private val sections = mapOf("chapter" to "章", "episode" to "集", "stage" to "关", "round" to "轮", "part" to "部分")
    private fun heading(s: String): String? {
        section.matchEntire(s)?.destructured?.let { (type, number) ->
            val n = when (number) {
                "zero" -> "零"
                "two" -> "二"
                else -> counts[number]?.takeUnless { number == "a" || number == "an" }
                    ?: number.takeIf { it.all(Char::isDigit) } ?: return null
            }
            return "第" + n + sections.getValue(type)
        }
        return if (s.endsWith("bound")) directions[s.removeSuffix("bound")]?.let { "向${it}行驶" } else null
    }

    private fun scene(s: String): String? {
        warning.matchEntire(s)?.destructured?.let { (noun) ->
            return "小心" + (danger[noun] ?: danger[noun.removeSuffix("s")] ?: return null)
        }
        arrive.matchEntire(s)?.destructured?.let { (who, travel, action) ->
            val verb = when (travel) {
                "came", "got here" -> "来"
                "left" -> "出发"
                else -> "到"
            }
            return actors.getValue(who) + verb + "得太晚了，" + (missed(action) ?: return null)
        }
        toggle.matchEntire(s)?.destructured?.let { (please, negative, before, obj, other, after) ->
            val noun = devices[obj + other] ?: return null
            return (if (please.isEmpty()) "" else "请") + (if (negative.isEmpty()) "" else "不要") +
                (if (before + after == "off") "关闭" else "打开") + noun
        }
        sighting.matchEntire(s)?.destructured?.let { (who, verb, shade, species, prep, place) ->
            val animal = wildlife[species] ?: return null
            val color = if (shade.isEmpty()) "" else (colors[shade] ?: return null) + "的"
            val at = if (place.isEmpty()) "" else "在" + (sites[place] ?: return null) +
                (if (prep == "by" || prep == "beside") "旁边" else relations[prep] ?: return null)
            val action = when (verb) {
                "see" -> "看见"
                "can see" -> "能看见"
                "found", "spotted" -> "发现了"
                else -> "看见了"
            }
            return actors.getValue(who) + at + action + "一只" + color + animal
        }
        relative.matchEntire(s)?.destructured?.let { (what, prep, where) ->
            return (sites[what] ?: return null) + "在" + (sites[where] ?: return null) + (relations[prep] ?: return null)
        }
        destination.matchEntire(s)?.destructured?.let { (intent, place) ->
            val site = sites[place] ?: return null
            return when (intent) {
                "where is" -> site + "在哪里"
                "how do i get to" -> "去${site}怎么走"
                "wait at" -> "在${site}等候"
                "wait by" -> "在${site}旁等候"
                "meet me by" -> "到${site}旁和我见面"
                else -> "到${site}和我见面"
            }
        }
        direction.matchEntire(s)?.destructured?.let { (polite, negative, verb, dir, location, place) ->
            val prefix = (if (polite.isNotEmpty()) "请" else "") + when (negative) {
                "never " -> "千万不要"
                "" -> ""
                else -> "不要"
            }
            val start = prefix + when (location) {
                "here" -> "在这里"
                "there" -> "在那里"
                else -> if (place.isEmpty()) "" else "在" + (sites[place] ?: return null) +
                    when (place) { "river", "lake", "bridge" -> "边"; else -> "" }
            }
            if (dir == "straight" && verb != "turn") return start + "直走"
            val side = directions[dir] ?: return null
            if (verb == "turn" && dir != "left" && dir != "right") return null
            return start + "向" + side + if (verb == "turn") "转" else "走"
        }
        val (what, how) = state.matchEntire(s)?.destructured ?: return null
        return (objects[what] ?: return null) + (states[how] ?: return null)
    }

    fun translate(text: String): String? {
        val end = when (text.lastOrNull()) {
            '.' -> "。"
            '!' -> "！"
            '?' -> "？"
            else -> ""
        }
        val raw = text.dropLast(end.length).replace('’', '\'')
        if (raw.any { it.code > 127 }) return null
        if (end.isEmpty()) menuLabel(raw)?.let { return it }
        val s = if (raw.none { it.isLowerCase() }) raw.lowercase()
            else raw.replaceFirstChar { it.lowercaseChar() }.replace(" I ", " i ")
        if (end.isEmpty()) heading(s)?.let { return it }
        if (end != "？") objective.matchEntire(s)?.destructured?.let { (please, negation, verb, place) ->
            val action = when (verb) {
                "cross" -> crossing[place]
                "guard", "defend" -> sites[place]?.let { "守卫" + it }
                "protect" -> sites[place]?.let { "保护" + it }
                else -> sites[place]?.let { "找到" + it }
            }
            if (action != null) {
                val polarity = when (negation) { "" -> ""; "never " -> "千万不要"; else -> "不要" }
                return (if (please.isEmpty()) "" else "请") + polarity + action + end
            }
        }
        if (s.startsWith("where ") && (end == "？" || end.isEmpty())) {
            animalQuestion.matchEntire(s.removeSuffix(" go"))?.destructured?.let { (verb, owner, shade, species) ->
                val moving = verb == "did"
                if (moving != s.endsWith(" go")) return@let
                val animal = wildlife[species] ?: return@let
                val color = if (shade.isEmpty()) "" else colors[shade] ?: return@let
                val prefix = owners[owner] ?: return@let
                return prefix + color + animal + (if (moving) "去哪儿了" else "在哪里") + end
            }
        }
        if (end != "？") recall.matchEntire(s)?.destructured?.let { (who, verb, owner, noun) ->
            if (owner == "the" || owner !in owners || noun !in memoryObject) return null
            return actors.getValue(who) + (if (verb == "forgot") "忘了" else "记得") +
                owners.getValue(owner) + memoryObject.getValue(noun) + end
        }
        if (end == "？" && direction.matches(s)) return null
        scene(s)?.let { return it + end }
        for (start in listOf("where is ", "where are ")) {
            if (s.startsWith(start)) {
                val noun = s.removePrefix(start)
                return (item(noun, raw.takeLast(noun.length)) ?: return null) + "在哪里" + end
            }
        }
        inventory.matchEntire(s)?.destructured?.let { (question, subject, verb, obj) ->
            val thing = item(obj, raw.takeLast(obj.length)) ?: return null
            return actors.getValue(subject) + verbs.getValue(verb) + thing + (if (question.isEmpty()) "" else "吗") + end
        }
        val (prefix, verb, obj) = instruction.matchEntire(s)?.destructured ?: return null
        val action = commands[verb] ?: return null
        if (verb == "take" && obj.substringAfterLast(' ').removeSuffix("s") in medicines) return null
        val thing = item(obj, raw.takeLast(obj.length)) ?: return null
        return when (prefix) {
            "" -> action + thing
            "please" -> "请" + action + thing
            else -> "你能" + action + thing + "吗"
        } + end
    }
}
