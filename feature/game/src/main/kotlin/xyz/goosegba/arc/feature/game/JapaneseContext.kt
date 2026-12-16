// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/** Recover an omitted object for model input only. The caller supplies the
 * immediately preceding row in the same dialogue block, never a previous page. */
internal object JapaneseContext {
    // A bare katakana subject followed by a short adjective. Requiring the
    // whole row rules out quoted speech, lists, other objects and soft wraps.
    private val description = Regex(
        """([ァ-ヺ][ァ-ヺー]{1,15})[がは][一-龯][ぁ-ゖ]?(?:い|かった|すぎる|過ぎる|すぎた|過ぎた)(?:です)?[ねよな]?[。！.!]"""
    )

    // Only a complete existential with an inanimate counter. Do not infer
    // people, animals, time, frequency, or an explicit noun such as 一冊の本.
    private val quantity = Regex(
        """もう[一二三四五六七八九1-9１-９][本枚個台つ](?:ある|あります)(?:よね|[よねなかの])?[。！？.!?]"""
    )

    fun expand(previous: String?, current: String): String {
        if (previous == null || !quantity.matches(current)) return current
        val subject = description.matchEntire(previous)?.groupValues?.get(1) ?: return current
        return subject + "が" + current
    }
}
