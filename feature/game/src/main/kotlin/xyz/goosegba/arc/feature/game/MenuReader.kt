// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** Original menu vocabulary. Unknown lines are rejected instead of inventing text. */
object MenuTerms : Translator {
    override val available = true
    val languages = listOf("en", "ja", "zh-CN", "zh-TW", "es", "fr", "de", "ko")
    internal val glyphTerms = listOf(
        "Start|スタート|开始|開始|Iniciar|Démarrer|Starten|시작",
        "Continue|つづきから|继续|繼續|Continuar|Continuer|Fortsetzen|계속",
        "New Game|はじめから|新游戏|新遊戲|Nueva partida|Nouvelle partie|Neues Spiel|새 게임",
        "Save|セーブ|保存|儲存|Guardar|Sauvegarder|Speichern|저장",
        "Load|ロード|读取|讀取|Cargar|Charger|Laden|불러오기",
        "Options|オプション|选项|選項|Opciones|Options|Optionen|옵션",
        "Settings|設定|设置|設定|Ajustes|Paramètres|Einstellungen|설정",
        "Cancel|キャンセル|取消|取消|Cancelar|Annuler|Abbrechen|취소",
        "Back|戻る|返回|返回|Volver|Retour|Zurück|뒤로",
        "Yes|はい|是|是|Sí|Oui|Ja|예",
        "No|いいえ|否|否|No|Non|Nein|아니요",
        "Exit|終了|退出|退出|Salir|Quitter|Beenden|종료",
        "Attack|こうげき|攻击|攻擊|Atacar|Attaquer|Angreifen|공격",
        "Defend|ぼうぎょ|防御|防禦|Defender|Défendre|Verteidigen|방어",
        "Run|にげる|逃跑|逃跑|Huir|Fuir|Fliehen|도망",
        "Fight|たたかう|战斗|戰鬥|Luchar|Combattre|Kämpfen|싸우기",
        "Item|どうぐ|道具|道具|Objeto|Objet|Gegenstand|아이템",
        "Magic|まほう|魔法|魔法|Magia|Magie|Magie|마법",
        "Bag|バッグ|背包|背包|Bolsa|Sac|Beutel|가방",
        "Map|地図|地图|地圖|Mapa|Carte|Karte|지도",
        "Help|ヘルプ|帮助|幫助|Ayuda|Aide|Hilfe|도움말",
        "Shop|ショップ|商店|商店|Tienda|Boutique|Geschäft|상점",
        "Buy|買う|购买|購買|Comprar|Acheter|Kaufen|구입",
        "Sell|売る|出售|出售|Vender|Vendre|Verkaufen|판매",
        "Sound|サウンド|声音|聲音|Sonido|Son|Ton|소리",
        "Pause|一時停止|暂停|暫停|Pausa|Pause|Pause|일시 정지",
        "Resume|再開|恢复|恢復|Reanudar|Reprendre|Fortfahren|재개",
        "Reset|リセット|重置|重設|Reiniciar|Réinitialiser|Zurücksetzen|초기화",
        "Retry|もう一度|重试|重試|Reintentar|Réessayer|Erneut versuchen|재시도",
        "Game Over|ゲームオーバー|游戏结束|遊戲結束|Fin del juego|Fin de partie|Spiel vorbei|게임 오버",
    ).map { it.split('|') }
    // Distinguish an instruction, a prohibition and an observed event. An
    // unknown condition or extra clause must reach the sentence model.
    private val events = listOf(
        "Turn on the light|電気をつけて|开灯|開燈|Enciende la luz|Allume la lumière|Mach das Licht an|불을 켜 주세요",
        "Turn off the light|電気を消して|关灯|關燈|Apaga la luz|Éteins la lumière|Mach das Licht aus|불을 꺼 주세요",
        "Light the torch|たいまつに火をつけて|点燃火把|點燃火把|Enciende la antorcha|Allume la torche|Zünde die Fackel an|횃불을 켜 주세요",
        "Put out the torch|たいまつの火を消して|熄灭火把|熄滅火把|Apaga la antorcha|Éteins la torche|Lösch die Fackel|횃불을 꺼 주세요",
        "Light the campfire|たき火をつけて|点燃篝火|點燃營火|Enciende la hoguera|Allume le feu de camp|Zünde das Lagerfeuer an|모닥불을 피워 주세요",
        "Put out the campfire|たき火を消して|熄灭篝火|熄滅營火|Apaga la hoguera|Éteins le feu de camp|Lösch das Lagerfeuer|모닥불을 꺼 주세요",
        "Open the door|ドアを開けて|开门|開門|Abre la puerta|Ouvre la porte|Öffne die Tür|문을 열어 주세요",
        "Close the door|ドアを閉めて|关门|關門|Cierra la puerta|Ferme la porte|Schließ die Tür|문을 닫아 주세요",
        "Lock the door|ドアに鍵をかけて|锁门|鎖門|Cierra la puerta con llave|Ferme la porte à clé|Schließ die Tür ab|문을 잠가 주세요",
        "Unlock the door|ドアの鍵を開けて|打开门锁|打開門鎖|Desbloquea la puerta|Déverrouille la porte|Schließ die Tür auf|문을 열쇠로 열어 주세요",
        "Ring the bell|鐘を鳴らして|敲钟|敲鐘|Toca la campana|Sonne la cloche|Läute die Glocke|종을 쳐 주세요",
        "Don't ring the bell|鐘を鳴らさないで|别敲钟|別敲鐘|No toques la campana|Ne sonne pas la cloche|Läute die Glocke nicht|종을 치지 마세요",
        "The bell rang|鐘が鳴った|钟响了|鐘響了|Sonó la campana|La cloche a sonné|Die Glocke hat geläutet|종이 울렸다",
        "The bell stopped ringing|鐘が鳴りやんだ|钟声停了|鐘聲停了|La campana dejó de sonar|La cloche a cessé de sonner|Die Glocke hat aufgehört zu läuten|종소리가 멈췄다",
        "The light went out|明かりが消えた|灯灭了|燈滅了|Se apagó la luz|La lumière s'est éteinte|Das Licht ging aus|불이 꺼졌다",
        "The light came on|明かりがついた|灯亮了|燈亮了|Se encendió la luz|La lumière s'est allumée|Das Licht ging an|불이 켜졌다",
        "The torch went out|たいまつの火が消えた|火把熄灭了|火把熄滅了|Se apagó la antorcha|La torche s'est éteinte|Die Fackel erlosch|횃불이 꺼졌다",
        "The campfire went out|たき火が消えた|篝火熄灭了|營火熄滅了|Se apagó la hoguera|Le feu de camp s'est éteint|Das Lagerfeuer erlosch|모닥불이 꺼졌다",
        "The door opened|ドアが開いた|门开了|門開了|Se abrió la puerta|La porte s'est ouverte|Die Tür ging auf|문이 열렸다",
        "The door closed|ドアが閉まった|门关了|門關了|Se cerró la puerta|La porte s'est fermée|Die Tür ging zu|문이 닫혔다",
        "Raise the bridge|跳ね橋を上げて|升起吊桥|升起吊橋|Sube el puente|Lève le pont|Zieh die Brücke hoch|도개교를 올려 주세요",
        "Lower the bridge|跳ね橋を下ろして|放下吊桥|放下吊橋|Baja el puente|Baisse le pont|Lass die Brücke herunter|도개교를 내려 주세요",
    ).map { it.split('|') }

    // Resolve ambiguous battle terminology only after recognizing the full label.
    // Do not force a match against long phrases or grow the optical template set.
    val rows = glyphTerms + listOf(
        "Turn Order|行動順|行动顺序|行動順序|Orden de turno|Ordre des tours|Zugreihenfolge|행동 순서",
        "Guard Break|ガードブレイク|破防|破防|Ruptura de guardia|Brise-garde|Deckungsbruch|가드 브레이크",
        "Status Effects|状態効果|状态效果|狀態效果|Efectos de estado|Effets de statut|Statuseffekte|상태 효과",
        "Status Ailments|状態異常|异常状态|異常狀態|Estados alterados|Altérations d’état|Statusprobleme|상태 이상",
        "Active Effects|発動中の効果|生效中的效果|生效中的效果|Efectos activos|Effets actifs|Aktive Effekte|적용 중인 효과",
        "Critical Hit|クリティカルヒット|暴击|暴擊|Golpe crítico|Coup critique|Kritischer Treffer|치명타",
        "Critical Rate|会心率|暴击率|暴擊率|Probabilidad de crítico|Taux de critique|Kritische Trefferchance|치명타 확률",
        "Hit Rate|命中率|命中率|命中率|Precisión|Précision|Trefferquote|명중률",
        "Evasion|回避|闪避|閃避|Evasión|Esquive|Ausweichen|회피",
        "Damage Taken|受けたダメージ|受到的伤害|受到的傷害|Daño recibido|Dégâts subis|Erlittener Schaden|받은 피해",
        "Damage Dealt|与えたダメージ|造成的伤害|造成的傷害|Daño infligido|Dégâts infligés|Verursachter Schaden|준 피해",
        "Retreat Chance|逃走成功率|撤退成功率|撤退成功率|Probabilidad de huida|Chances de fuite|Fluchtchance|도주 성공률",
        "Target All|全体を選択|选中全体|選取全體|Seleccionar a todos|Tout cibler|Alle auswählen|전체 선택",
        "All Allies|味方全体|我方全体|我方全體|Todos los aliados|Tous les alliés|Alle Verbündeten|아군 전체",
        "All Enemies|敵全体|敌方全体|敵方全體|Todos los enemigos|Tous les ennemis|Alle Gegner|적 전체",
        "Defeated Foes|倒した敵|已击败的敌人|已擊敗的敵人|Enemigos derrotados|Ennemis vaincus|Besiegte Gegner|쓰러뜨린 적",
        "Auto Battle|オートバトル|自动战斗|自動戰鬥|Combate automático|Combat automatique|Automatischer Kampf|자동 전투",
        "Party Leader|リーダー|队长|隊長|Líder del grupo|Chef du groupe|Gruppenleiter|파티장",
        "Equip|装備する|装备|裝備|Equipar|Équiper|Ausrüsten|장착",
        "Unequip|装備を外す|卸下装备|卸下裝備|Desequipar|Déséquiper|Ablegen|장착 해제",
    ).map { it.split('|') } + events

    private val eventKeys = buildMap {
        for (row in events) for (i in row.indices)
            put(row[i].lowercase(java.util.Locale.ROOT), i to row)
    }

    private fun event(token: String): Pair<Int, List<String>>? {
        if (token.length !in 2..64 || '\n' in token) return null
        val body = when (token.last()) {
            '.', '。', '！' -> token.dropLast(1)
            '!' -> token.dropLast(1).removePrefix("¡")
            else -> token
        }.trimEnd().lowercase(java.util.Locale.ROOT).replace('’', '\'')
        return eventKeys[body] ?: if (body.startsWith("do not "))
            eventKeys["don't " + body.removePrefix("do not ")] else null
    }

    fun eventLanguage(token: String): String? = event(token)?.let { languages[it.first] }

    // Preserve the polarity of a complete short reply, even when it was
    // split off from another sentence. Never infer polarity from a prefix.
    private val replies = glyphTerms.filter { it.first() == "Yes" || it.first() == "No" }
    internal fun reply(token: String, from: String, to: String): String? {
        if (token.length !in 1..12 || '\n' in token || from == to) return null
        val src = languages.indexOf(from)
        val dst = languages.indexOf(to)
        if (src < 0 || dst < 0) return null
        val body = when (token.last()) {
            '!', '！' -> token.dropLast(1).trimEnd().let { if (from == "es") it.removePrefix("¡") else it }
            '.', '。' -> token.dropLast(1).trimEnd()
            else -> token
        }
        val reply = replies.firstOrNull { it[src].equals(body, ignoreCase = true) } ?: return null
        return punctuateAction(token, reply[dst], to)
    }

    // Only split a free-standing answer followed by a real clause. Do
    // not strip "No" from item numbers, contractions or negative sentences.
    internal fun leadingReply(text: String, from: String, to: String): Pair<String, String>? {
        if (from == to || from.startsWith("zh")) return null
        val comma = text.indexOfAny(charArrayOf(',', '，', '、'))
        if (comma !in 1..12) return null
        val head = text.substring(0, comma).trim()
        if (!head.all(Char::isLetter)) return null
        val answer = reply(head, from, to) ?: return null
        val tail = text.substring(comma + 1).trimStart()
        if (tail.firstOrNull()?.isLetter() != true || tail.count(Char::isLetter) < 2) return null
        val label = when (to) {
            "zh-CN", "zh-TW" -> if (answer == "否") "不，" else "是的，"
            "ja" -> "$answer、"
            else -> "$answer, "
        }
        return label to tail
    }

    override suspend fun translate(text: String, from: String, to: String): AssistResult {
        val dst = languages.indexOf(to)
        if (dst < 0) return AssistResult.Unavailable
        val src = languages.indexOf(from)
        val result = ArrayList<String>()
        for (line in text.trim().lines()) {
            val token = line.trim()
            val choice = reply(token, from, to)
            if (choice != null) {
                result.add(choice)
                continue
            }
            val direction = TerrainDirections.translate(token, from, to)
            if (direction != null) {
                result.add(direction)
                continue
            }
            val event = event(token)
            if (event != null && (src < 0 || src == event.first)) {
                result.add(punctuateAction(token, event.second[dst], to))
                continue
            }
            val row = rows.firstOrNull { src >= 0 && it[src].equals(token, true) }
                ?: rows.singleOrNull { r -> r.any { it.equals(token, true) } } ?: return AssistResult.Unavailable
            result.add(row[dst])
        }
        return AssistResult.Text(result.joinToString("\n"))
    }
}

/** Narrow, offline word OCR for selected high-contrast menus. Rasterise system fonts locally.
 * Normalise line bounds and compare cell coverage. No screenshots, templates or fonts leave the device. */
object MenuReader : TextRecognizer {
    override val available = true
    private data class Word(val aspect: Float, val cells: FloatArray, val light: Boolean)
    private fun signature(width: Int, mask: BooleanArray, y0: Int, y1: Int, light: Boolean): Word? {
        var left = width
        var right = -1
        for (i in y0 * width until y1 * width) if (mask[i]) {
            left = minOf(left, i % width)
            right = maxOf(right, i % width)
        }
        val w = right + 1 - left
        val h = y1 - y0
        if (w < 4 || h < 5) return null
        val cells = FloatArray(48 * 12)
        for (i in cells.indices) {
            for (dy in 0..1) for (dx in 0..1) {
                val x = left + ((i % 48 * 4 + 2 * dx + 1) * w / 192)
                val y = y0 + ((i / 48 * 4 + 2 * dy + 1) * h / 48)
                if (mask[y * width + x]) cells[i] += 0.25f
            }
        }
        return Word(w.toFloat() / h, cells, light)
    }

    private fun lines(pixels: IntArray, w: Int, h: Int, y: IntArray, mask: BooleanArray): List<Word> {
        val count = w * h
        var low = 255
        var high = 0
        for (i in 0 until count) {
            val p = pixels[i]
            val v = ((p shr 16 and 255) * 3 + (p shr 8 and 255) * 6 + (p and 255)) / 10
            y[i] = v
            low = minOf(low, v)
            high = maxOf(high, v)
        }
        if (high - low < 64) return emptyList()
        val mid = (low + high) / 2
        var bright = 0
        for (i in 0 until count) if (y[i] > mid) bright++
        val light = bright < count / 2
        var start = -1
        val words = ArrayList<Word>()
        for (row in 0..h) {
            var occupied = false
            if (row < h) for (i in row * w until (row + 1) * w) {
                val stroke = (y[i] > mid) == light
                mask[i] = stroke
                if (stroke) occupied = true
            }
            if (occupied) {
                if (start < 0) start = row
            } else if (start >= 0) {
                signature(w, mask, start, row, light)?.let { words.add(it) }
                start = -1
            }
        }
        return words
    }

    // Font rasterisation can use different edge coverage on light and dark backgrounds.
    private val darkInk by lazy { templates(android.graphics.Color.BLACK, android.graphics.Color.WHITE) }
    private val lightInk by lazy { templates(android.graphics.Color.WHITE, android.graphics.Color.BLACK) }
    private fun templates(ink: Int, background: Int): List<Pair<String, Word>> {
        val bmp = Bitmap.createBitmap(320, 48, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink }
        val pixels = IntArray(320 * 48)
        val grey = IntArray(pixels.size)
        val mask = BooleanArray(grey.size)
        val samples = mutableListOf<Pair<String, Word>>()
        try {
            for (term in MenuTerms.glyphTerms.flatten().distinct()) {
                val english = term.first() in 'A'..'Z'
                for (font in listOf(Typeface.DEFAULT, Typeface.DEFAULT_BOLD, Typeface.MONOSPACE)) {
                    paint.typeface = font
                    for (size in listOf(14f, 24f)) for (value in if (english) listOf(term, term.uppercase()) else listOf(term)) {
                        bmp.eraseColor(background)
                        paint.textSize = size
                        canvas.drawText(value, 4f, 33f, paint)
                        // Keep a full em of padding beyond the advance. Even a short
                        // label used to scan 320 x 48 pixels for every font and size.
                        val width = (paint.measureText(value).toInt() + size.toInt() + 5).coerceAtMost(320)
                        bmp.getPixels(pixels, 0, width, 0, 0, width, 48)
                        lines(pixels, width, 48, grey, mask).singleOrNull()?.let { samples.add(value to it) }
                    }
                }
            }
        } finally { bmp.recycle() }
        return samples
    }

    override suspend fun recognize(image: AssistImage): AssistResult = withContext(fontWorker) {
        if (image.width !in 4..1024 || image.height !in 5..1024 || image.width * image.height != image.argb.size) {
            return@withContext AssistResult.Unavailable
        }
        val words = lines(image.argb, image.width, image.height, IntArray(image.argb.size), BooleanArray(image.argb.size))
        if (words.size !in 1..12) return@withContext AssistResult.Unavailable
        val results = ArrayList<String>()
        for (word in words) {
            var best = 0.16f
            var label: String? = null
            candidate@ for ((name, ref) in if (word.light) lightInk else darkInk) {
                val aspectError = abs(ref.aspect / word.aspect - 1f)
                if (aspectError > 0.22f) continue
                var sum = 0f
                for (i in word.cells.indices) {
                    sum += abs(ref.cells[i] - word.cells[i])
                    // Scores only increase. Keep the original tie and aspect rules.
                    if (sum > best * word.cells.size + 1f) continue@candidate
                }
                val error = sum / word.cells.size + aspectError * 0.4f
                if (error < best) { best = error; label = name }
            }
            results.add(label ?: return@withContext AssistResult.Unavailable)
        }
        AssistResult.Text(results.joinToString("\n"))
    }
}
