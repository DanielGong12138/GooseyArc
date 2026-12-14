// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

// Uncontracted six-dot text. ICEB UEB 2024, ONCE B2 v4 sections 5-8.
internal object LatinBraille {
    private const val LETTERS = "⠁⠃⠉⠙⠑⠋⠛⠓⠊⠚⠅⠇⠍⠝⠕⠏⠟⠗⠎⠞⠥⠧⠺⠭⠽⠵"
    private val spanish = mapOf('⠻' to 'ñ', '⠷' to 'á', '⠮' to 'é', '⠌' to 'í',
        '⠬' to 'ó', '⠾' to 'ú', '⠳' to 'ü')
    private val marks = mapOf('⠂' to ',', '⠆' to ';', '⠒' to ':', '⠤' to '-')

    fun decode(cells: String, es: Boolean): String? {
        val out = StringBuilder()
        var numeric = false
        var numberPending = false
        var caps = 0
        var needLetter = false
        var letters = 0
        for (c in cells) {
            val i = LETTERS.indexOf(c)
            val ch = when {
                i >= 0 -> 'a' + i
                es -> spanish[c]
                else -> null
            }
            when {
                numeric && i in 0..9 -> {
                    out.append("1234567890"[i])
                    numberPending = false
                }
                numberPending -> return null
                ch != null -> {
                    out.append(if (caps > 0) ch.uppercaseChar() else ch)
                    if (caps == 1) caps = 0
                    needLetter = false
                    numeric = false
                    letters++
                }
                c == (if (es) '⠨' else '⠠') -> {
                    if (++caps > 2) return null
                    needLetter = true
                    numeric = false
                }
                needLetter -> return null
                c == '⠼' -> {
                    numeric = true
                    numberPending = true
                }
                c == (if (es) '⠐' else '⠰') -> {
                    numeric = false
                    needLetter = true
                }
                else -> {
                    val start = out.isEmpty() || out.last() == ' '
                    val mark = when (c) {
                        '⠀' -> ' '
                        '⠲' -> if (!es) '.' else return null
                        '⠄' -> if (es) '.' else '\''
                        '⠦' -> if (!es) '?' else return null
                        '⠢' -> if (!es) return null else if (start) '¿' else '?'
                        '⠖' -> if (es && start) '¡' else '!'
                        else -> marks[c] ?: return null
                    }
                    out.append(mark)
                    if (mark != '.' && mark != ',') numeric = false
                    if (mark == ' ') caps = 0
                }
            }
        }
        return out.toString().trim().takeIf { !needLetter && !numberPending && letters > 0 }
    }
}