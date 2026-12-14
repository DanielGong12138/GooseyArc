// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

/** The selected pixels, copied out of the raw frame (ARGB, row by row). Kept in memory only. */
class AssistImage(val width: Int, val height: Int, val argb: IntArray)

sealed interface AssistResult {
    data class Text(val text: String) : AssistResult
    /** No approved engine is included: the page shows that this is not provided. */
    data object Unavailable : AssistResult
}

/** Text recognition (OCR) on a cropped part of the game picture. */
interface TextRecognizer {
    /** false = nothing can be recognised; [recognize] always answers [AssistResult.Unavailable]. */
    val available: Boolean
    suspend fun recognize(image: AssistImage): AssistResult
}

/** Translation between two BCP-47 language tags (SettingKeys.assistLangs). */
interface Translator {
    val available: Boolean
    suspend fun translate(text: String, from: String, to: String): AssistResult
}

/** Fallback recognizer: no model provided (needs the owner's approval). */
object UnavailableTextRecognizer : TextRecognizer {
    override val available = false
    override suspend fun recognize(image: AssistImage): AssistResult = AssistResult.Unavailable
}

/** Fallback translator: no offline model provided (needs the owner's approval). */
object UnavailableTranslator : Translator {
    override val available = false
    override suspend fun translate(text: String, from: String, to: String): AssistResult = AssistResult.Unavailable
}
