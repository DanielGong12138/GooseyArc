// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/**
 * Reading-side six-dot Japanese, decoded phonetically. No guess at kanji, particle spelling or
 * missing punctuation. Rules, independently implemented from dot positions:
 * https://www.braille.jp/topics/yonndemiyo.html
 * https://www.mext.go.jp/content/20250331-mxt_tokubetu01-000040846_2.pdf
 * https://www.hokuten.com/document_gojuon.html
 */
internal object JapaneseBraille {
    private const val YOON = 8    // dot 4
    private const val VOICE = 16  // dot 5
    private const val SEMI = 32   // dot 6
    private const val WIDE = 34   // dots 2,6
    private const val NUMBER = 60 // dots 3,4,5,6

    fun decode(cells: String): String? {
        if (cells.isEmpty() || cells.any { it !in '\u2800'..'\u283f' }) return null
        val out = StringBuilder(cells.length)
        var i = 0
        fun dot(index: Int) = cells[index] - '\u2800'
        while (i < cells.length) {
            val mask = dot(i++)
            if (mask == NUMBER) {
                val start = i
                while (i < cells.length) {
                    // Digits share the vowel and R rows. Dot 5 separates the two sets.
                    val n = "ろあいうるらえれりお".indexOf(plain(dot(i)) ?: break)
                    if (n < 0) break
                    out.append(n)
                    i++
                }
                if (i == start) return null
                if (i < cells.length && dot(i) == 36) {
                    i++ // dots 3,6 separate a following kana that would otherwise read as a digit
                    if (i == cells.length || plain(dot(i))?.let { it in "ろあいうるらえれりお" } != true) return null
                }
                continue
            }
            val boundary = i == cells.length || dot(i) == 0
            when {
                mask == 0 -> out.append(' ')
                mask == 48 -> out.append('、')
                mask == 22 -> out.append('！')
                mask == WIDE && boundary -> out.append('？')
                mask == WIDE + VOICE && boundary -> out.append('。')
                mask == YOON || mask == VOICE || mask == SEMI || mask == YOON + VOICE ||
                    mask == YOON + SEMI || mask == WIDE || mask == WIDE + VOICE || mask == 56 -> {
                    if (i == cells.length) return null
                    out.append(compose(mask, plain(dot(i++)) ?: return null) ?: return null)
                }
                else -> out.append(plain(mask) ?: return null)
            }
        }
        return out.toString().takeIf { it.isNotBlank() }
    }

    // The vowel occupies dots 1,2,4. The remaining 3,5,6 choose the consonant.
    private fun plain(mask: Int): Char? {
        val vowel = when (mask and 11) {
            1 -> 0
            3 -> 1
            9 -> 2
            11 -> 3
            10 -> 4
            else -> return when (mask) {
                2 -> 'っ'
                18 -> 'ー'
                4 -> 'わ'
                20 -> 'を'
                52 -> 'ん'
                12 -> 'や'
                44 -> 'ゆ'
                28 -> 'よ'
                else -> null
            }
        }
        val row = when (mask and 52) {
            0 -> "あいうえお"
            32 -> "かきくけこ"
            48 -> "さしすせそ"
            20 -> "たちつてと"
            4 -> "なにぬねの"
            36 -> "はひふへほ"
            52 -> "まみむめも"
            else -> "らりるれろ"
        }
        return row[vowel]
    }

    private fun compose(prefix: Int, c: Char): String? {
        when (prefix) {
            VOICE -> return when (c) {
                'う' -> "ゔ"
                in "かきくけこさしすせそたちつてとはひふへほ" -> (c + 1).toString()
                else -> null
            }
            SEMI -> return if (c in "はひふへほ") (c + 2).toString() else null
            WIDE, WIDE + VOICE -> {
                val voiced = prefix == WIDE + VOICE
                if (c == 'つ') return if (voiced) "どぅ" else "とぅ"
                val stem = when (c) {
                    in "いえお" -> if (!voiced) 'う' else return null
                    in "かきけこ" -> if (voiced) 'ぐ' else 'く'
                    in "たちてと" -> if (!voiced) 'つ' else return null
                    in "はひへほ" -> if (voiced) 'ゔ' else 'ふ'
                    else -> return null
                }
                val tail = when (c) {
                    in "かたは" -> 'ぁ'
                    in "いきちひ" -> 'ぃ'
                    in "えけてへ" -> 'ぇ'
                    else -> 'ぉ'
                }
                return "$stem$tail"
            }
            YOON + SEMI, 56 -> {
                val voiced = prefix == 56
                if (c == 'つ') return if (voiced) "でゅ" else "てゅ"
                if (c == 'ゆ' || c == 'よ') return (if (voiced) "ゔ" else "ふ") + (c - 1)
                if (voiced) return null
            }
        }
        // Contracted syllables use the I-column stem and a small Ya, Yu or Yo.
        val onset = when (prefix) {
            YOON -> "きしちにひみり"
            YOON + VOICE -> "ぎじぢにびみり"
            else -> "きしちにぴみり"
        }
        if (prefix == YOON + VOICE && c !in "かくこさしすせそたちつとはふほ") return null
        if (prefix == YOON + SEMI && c !in "はふほ") return null
        when (c) {
            'え' -> return "いぇ"
            'し' -> return if (prefix == YOON) "すぃ" else "ずぃ"
            'ち' -> return if (prefix == YOON) "てぃ" else "でぃ"
            'け' -> return "きぇ"
            'せ' -> return if (prefix == YOON) "しぇ" else "じぇ"
            'て' -> return "ちぇ"
            'ね' -> return "にぇ"
            'へ' -> return "ひぇ"
        }
        val index = "かくこさすそたつとなぬのはふほまむもらるろ".indexOf(c)
        if (index < 0) return null
        return onset[index / 3].toString() + "ゃゅょ"[index % 3]
    }
}
