// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/**
 * A complete, colon-delimited HUD row. The source owns the value, including
 * leading zeros, grouping, sign and currency. Never use this for prose.
 */
internal class NumericField private constructor(
    private val label: String, private val suffix: String, private val value: String,
) {
    private fun local(src: String, dst: String): String? {
        val from = MenuTerms.languages.indexOf(src)
        val to = MenuTerms.languages.indexOf(dst)
        if (from < 0 || to < 0 || from == to) return null
        // Chance is a stat in French but a percentage is a probability
        // in English, French and German. The surrounding HUD owns the locale.
        if (label.equals("Chance", ignoreCase = true) && value.last() in "%％" &&
            (src == "en" || src == "fr" || src == "de")) return probability[to]
        // These uppercase abbreviations occur in every pack. They translate
        // as stats without voting for a source language.
        val row = when (label) {
            "XP", "EXP" -> localized[0]["experience"]
            "HP" -> localized[0]["hit points"]
            "LV", "Lv" -> localized[0]["level"]
            else -> localized[from][key(label)]
        }
        return row?.get(to)
    }

    suspend fun translate(src: String, dst: String, infer: suspend (String) -> String?): String? {
        local(src, dst)?.let { return it + suffix }
        // A single capitalized name can be a speaker. Keep the normal name
        // handling. Calendar dates also help resolve ambiguous short labels.
        if ((src == "en" && label.first().isUpperCase() && label.all(Char::isLetter)) ||
            date.matches(value)) return null
        // Keep a numeric cue for the model. A label alone can change sense.
        // Never display the cue, even if generation drops or duplicates it.
        val marker = number.replace(value, "1")
        val query = "$label: $marker"
        val reply = infer(query) ?: return null
        // Some decoders expand a currency sign into a localized unit. Strip
        // it only after the isolated cue. The original carries the exact sign.
        val result = parse(reply) ?: if (value.any { it.category == CharCategory.CURRENCY_SYMBOL })
            parse(currencyName.replace(reply, "")) ?: return null
        else return null
        if (result.value.filter(Char::isDigit) != "1") return null
        return result.label + suffix
    }

    companion object {
        // Only a unique stat name is a language signal. A shared label
        // (e.g. Score) leaves the existing contextual vote in charge.
        fun language(line: String): String? = parse(line)?.let { hints[key(it.label)] }

        private fun key(text: String) = text.lowercase().replace('’', '\'')
        // Shared even if this table only uses them in one locale.
        private val shared = setOf("chance", "force", "endurance", "or", "saldo", "balance", "ranking", "coins")
        private val probability = "Chance|確率|概率|機率|Probabilidad|Probabilité|Wahrscheinlichkeit|확률".split('|')
        private val sep = charArrayOf(':', '：')
        private val currencyName = Regex(
            """(?i)(?<=1)[ 　]*(?:美元|美金|欧元|歐元|韩元|韓元|日元|日圓|英镑|英鎊|元|円|ドル|ユーロ|ポンド|ウォン|달러|유로|엔|파운드|원|dollars?|euros?|yen|won|pounds?|dólares?|libra|livres?|Pfund)$"""
        )
        private val number = Regex("""[0-9](?:[0-9.,:/ ~～\-]*[0-9])?""")
        private val date = Regex("""[0-9]{2,4}[-/][0-9]{1,2}[-/][0-9]{1,4}""")
        private val literal = Regex("""[+\-−]?\p{Sc}? *[0-9](?:[0-9.,:/ ~～\-]*[0-9])? *[%％\p{Sc}]?""")

        fun parse(text: String): NumericField? {
            val colon = text.indexOfAny(sep)
            if (colon !in 1..40) return null
            val key = text.substring(0, colon).trimEnd()
            if (key.isEmpty() || !key.first().isLetter() || !key.last().isLetter() ||
                key.any { !it.isLetter() && it !in " -'’" }) return null
            val value = text.substring(colon + 1).trimStart()
            if (value.length !in 1..40 || !literal.matches(value)) return null
            return NumericField(key, text.substring(key.length), value)
        }

        // Game stats in MenuTerms language order. Restrict these senses to
        // structured fields. "Defense" in dialogue need not be a stat.
        private val terms = listOf(
            "Level|レベル|等级|等級|Nivel|Niveau|Stufe|레벨",
            "Experience/Experience points|経験値|经验值/经验|經驗值/經驗|Experiencia/Puntos de experiencia|Expérience/Points d'expérience|Erfahrung/Erfahrungspunkte|경험치",
            "Hit points|ヒットポイント|生命值|生命值|Puntos de vida|Points de vie|Lebenspunkte|생명력",
            "Stamina|体力|体力|體力|Resistencia|Endurance|Ausdauer|체력",
            "Magic power|魔力|魔力|魔力|Poder mágico|Puissance magique|Magiekraft|마력",
            "Attack power|攻撃力|攻击力|攻擊力|Poder de ataque|Puissance d'attaque|Angriffskraft|공격력",
            "Defense|防御力|防御力|防禦力|Defensa|Défense|Verteidigung|방어력",
            "Accuracy|命中率|命中率|命中率|Precisión|Précision|Trefferquote|명중률",
            "Speed|すばやさ|速度|速度|Velocidad|Vitesse|Geschwindigkeit|속도",
            "Luck|運|幸运|幸運|Suerte|Chance|Glück|행운",
            "Strength|ちから|力量|力量|Fuerza|Force|Stärke|힘",
            "Damage|ダメージ|伤害|傷害|Daño|Dégâts|Schaden|피해량",
            "Remaining lives|残機|剩余生命数|剩餘生命數|Vidas restantes|Vies restantes|Übrige Leben|남은 목숨",
            "Score|スコア|得分/分数|得分/分數|Puntuación|Score|Punktzahl|점수",
            "High score|ハイスコア|最高分|最高分|Récord|Meilleur score|Rekord|최고 점수",
            "Play time|プレイ時間|游戏时间|遊戲時間|Tiempo de juego|Temps de jeu|Spielzeit|플레이 시간",
            "Time|時間|时间|時間|Tiempo|Temps|Zeit|시간",
            "Time left/Remaining time|残り時間|剩余时间|剩餘時間|Tiempo restante|Temps restant|Restzeit/Verbleibende Zeit|남은 시간",
            "Countdown|カウントダウン|倒计时|倒數計時|Cuenta atrás/Cuenta regresiva|Compte à rebours|Countdown|카운트다운",
            "Time limit|制限時間|时限/时间限制|時限/時間限制|Límite de tiempo|Limite de temps/Temps limite|Zeitlimit|제한 시간",
            "Elapsed time|経過時間|已用时间|已用時間|Tiempo transcurrido|Temps écoulé|Vergangene Zeit|경과 시간",
            "Total time|合計時間|总时间|總時間|Tiempo total|Temps total|Gesamtzeit|총 시간",
            "Best time|ベストタイム|最佳时间|最佳時間|Mejor tiempo|Meilleur temps|Bestzeit|베스트 타임",
            "Money|所持金|金钱/持有金钱|金錢/持有金錢|Dinero|Argent|Geld|소지금",
            "Coins|コイン|硬币|硬幣|Monedas|Pièces|Münzen|동전/코인",
            "Gold|ゴールド|金币|金幣|Oro|Or|Gold|골드",
            "Currency|通貨|货币|貨幣|Moneda|Monnaie|Währung|화폐",
            "Balance|残高|余额|餘額|Saldo|Solde|Guthaben|잔액",
            "Price|価格/値段|价格|價格|Precio|Prix|Preis|가격",
            "Unit price|単価|单价|單價|Precio unitario|Prix unitaire|Stückpreis|단가",
            "Buy price/Purchase price|購入価格|买入价|買入價|Precio de compra|Prix d'achat|Kaufpreis|구매가",
            "Sell price/Sale price|売却価格|卖出价|賣出價|Precio de venta|Prix de vente|Verkaufspreis|판매가",
            "Total|合計|合计|合計|Total|Total|Gesamt|합계",
            "Round trip time|往復時間|往返时间|往返時間|Tiempo de ida y vuelta|Temps aller-retour|Hin- und Rückfahrzeit|왕복 시간",
            "Total price|合計金額|总价|總價|Precio total|Prix total|Gesamtpreis|총액",
            "Points|ポイント|点数|點數|Puntos|Points|Punkte|포인트",
            "Total score|合計点|总分|總分|Puntuación total|Score total|Gesamtpunktzahl|총점",
            "Bonus points|ボーナスポイント|奖励点数|獎勵點數|Puntos extra|Points bonus|Bonuspunkte|보너스 포인트",
            "Rank/Ranking|順位|排名|排名|Clasificación/Puesto|Rang/Classement|Rang/Platz|순위",
            "Next level|次のレベル|下一等级|下一等級|Siguiente nivel|Niveau suivant|Nächste Stufe|다음 레벨",
            "Required experience|必要経験値|所需经验值|所需經驗值|Experiencia necesaria|Expérience requise|Benötigte Erfahrung|필요 경험치",
        )

        // Compile aliases once. A numeric panel may be queried several times
        // per frame for segmentation, language detection and localization.
        private val localized = List(MenuTerms.languages.size) { HashMap<String, List<String>>() }
        private val hints = HashMap<String, String?>()
        init {
            for (spec in terms) {
                val columns = spec.split('|')
                val row = columns.map { it.substringBefore('/') }
                for ((i, column) in columns.withIndex()) for (alias in column.split('/')) {
                    val name = key(alias)
                    localized[i][name] = row
                    hints[name] = if (name in shared || name in hints) null else MenuTerms.languages[i]
                }
            }
        }
    }
}
