// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/** Supply the model with the standard calendar spelling in kana-only dialogue.
 * Keep the original OCR text and never substitute words in the translated output. */
internal object JapaneseDates {
    private val spelling = mapOf(
        "あした" to "明日", "きょう" to "今日",
        "らいしゅう" to "来週", "せんしゅう" to "先週",
        "らいねん" to "来年", "きょねん" to "去年",
        "らいげつ" to "来月", "せんげつ" to "先月",
    )
    private val date = Regex(
        """(^|[\s、。！？「」…,.!?]|^また)(""" + spelling.keys.joinToString("|") +
            """)(?=$|[\s、。！？「」…,.!?はのにもでがをとね]|から|まで|だよ|です|[一-龯])"""
    )

    fun normalize(text: String): String = date.replace(text) {
        it.groupValues[1] + spelling.getValue(it.groupValues[2])
    }
}
