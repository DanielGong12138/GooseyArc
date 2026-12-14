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
    val languages = listOf("en", "ja", "zh-CN", "zh-TW")
    val rows = listOf(
        "Start|スタート|开始|開始", "Continue|つづきから|继续|繼續", "New Game|はじめから|新游戏|新遊戲",
        "Save|セーブ|保存|儲存", "Load|ロード|读取|讀取", "Options|オプション|选项|選項",
        "Settings|設定|设置|設定", "Cancel|キャンセル|取消|取消", "Back|戻る|返回|返回",
        "Yes|はい|是|是", "No|いいえ|否|否", "Exit|終了|退出|退出",
        "Attack|こうげき|攻击|攻擊", "Defend|ぼうぎょ|防御|防禦", "Run|にげる|逃跑|逃跑",
        "Fight|たたかう|战斗|戰鬥", "Item|どうぐ|道具|道具", "Magic|まほう|魔法|魔法",
        "Bag|バッグ|背包|背包", "Map|地図|地图|地圖", "Help|ヘルプ|帮助|幫助",
        "Shop|ショップ|商店|商店", "Buy|買う|购买|購買", "Sell|売る|出售|出售",
        "Sound|サウンド|声音|聲音", "Pause|一時停止|暂停|暫停", "Resume|再開|恢复|恢復",
        "Reset|リセット|重置|重設", "Retry|もう一度|重试|重試", "Game Over|ゲームオーバー|游戏结束|遊戲結束",
    ).map { it.split('|') }
    override suspend fun translate(text: String, from: String, to: String): AssistResult {
        val dst = languages.indexOf(to)
        if (dst < 0) return AssistResult.Unavailable
        val src = languages.indexOf(from)
        val result = ArrayList<String>()
        for (line in text.trim().lines()) {
            val token = line.trim()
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

    private fun lines(image: AssistImage): List<Word> {
        val w = image.width
        val h = image.height
        if (w < 4 || h < 5 || w > 1024 || h > 1024 || w * h != image.argb.size) return emptyList()
        val y = IntArray(w * h) {
            val p = image.argb[it]
            ((p shr 16 and 255) * 3 + (p shr 8 and 255) * 6 + (p and 255)) / 10
        }
        val low = y.min()
        val high = y.max()
        if (high - low < 64) return emptyList()
        val mid = (low + high) / 2
        val light = y.count { it > mid } < y.size / 2
        val mask = BooleanArray(y.size) { (y[it] > mid) == light }
        var start = -1
        val words = ArrayList<Word>()
        for (row in 0..h) {
            if (row < h && (row*w until (row+1)*w).any { mask[it] }) {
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
        val samples = mutableListOf<Pair<String, Word>>()
        try {
            for (term in MenuTerms.rows.flatten().distinct()) {
                val english = term.first() in 'A'..'Z'
                for (font in listOf(Typeface.DEFAULT, Typeface.DEFAULT_BOLD, Typeface.MONOSPACE)) {
                    paint.typeface = font
                    for (size in listOf(14f, 24f)) for (value in if (english) listOf(term, term.uppercase()) else listOf(term)) {
                        bmp.eraseColor(background)
                        paint.textSize = size
                        canvas.drawText(value, 4f, 33f, paint)
                        bmp.getPixels(pixels, 0, 320, 0, 0, 320, 48)
                        lines(AssistImage(320, 48, pixels)).singleOrNull()?.let { samples.add(value to it) }
                    }
                }
            }
        } finally { bmp.recycle() }
        return samples
    }

    override suspend fun recognize(image: AssistImage): AssistResult = withContext(translationWorker) {
        val words = lines(image)
        if (words.size !in 1..12) return@withContext AssistResult.Unavailable
        val results = ArrayList<String>()
        for (word in words) {
            var best = 0.16f
            var label: String? = null
            for ((name, ref) in if (word.light) lightInk else darkInk) {
                val aspectError = abs(ref.aspect / word.aspect - 1f)
                if (aspectError > 0.22f) continue
                var sum = 0f
                for (i in word.cells.indices) sum += abs(ref.cells[i] - word.cells[i])
                val error = sum / word.cells.size + aspectError * 0.4f
                if (error < best) { best = error; label = name }
            }
            results.add(label ?: return@withContext AssistResult.Unavailable)
        }
        AssistResult.Text(results.joinToString("\n"))
    }
}
