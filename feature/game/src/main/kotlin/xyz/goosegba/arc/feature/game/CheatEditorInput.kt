// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import xyz.goosegba.arc.core.gamedata.CheatLines
import xyz.goosegba.arc.core.gamedata.CheatLines.Kind

internal object CheatEditorInput {
    private val gbaFormats = listOf(Kind.GBA_AUTO, Kind.GBA_CB, Kind.GBA_RAW, Kind.GBA_V12, Kind.GBA_V3,
        Kind.GBA_GS_V12_RAW, Kind.GBA_GS_V12, Kind.GBA_AR_V3_RAW, Kind.GBA_AR_V3)

    fun formats(kind: Kind?): List<Kind> = when {
        kind == null -> listOf(Kind.GBA_AUTO, Kind.GBA_RAW)
        kind.fc -> listOf(Kind.FC_GAME_GENIE, Kind.FC_RAW)
        kind.gba -> gbaFormats
        else -> listOf(kind)
    }

    fun initial(kind: Kind?, saved: Kind?): Kind =
        saved?.takeIf { it in formats(kind) } ?: kind ?: Kind.GBA_AUTO

    // Separate complete instructions pasted in successive taps. Keep replacements and partial fields literal.
    fun insertion(format: Kind?, code: String, start: Int, text: String): String {
        if (format == null) return text
        if (start != code.length || code.isBlank() || text.isBlank() ||
            code.last() in "\r\n\u2028\u2029" || text.first() in "\r\n\u2028\u2029") return text
        return if (CheatLines.canSeparateInput(format, "$code\n$text")) "\n$text" else text
    }

    // A condition and its action can be separate clipboard items. Never keep a
    // partial program, and never read URIs or intents to coerce them to text.
    fun paste(count: Int, item: (Int) -> CharSequence?): String? {
        if (count <= 0) return null
        return buildString {
            repeat(count) { index ->
                val text = item(index) ?: return null
                if (index > 0) append('\n')
                append(text.removePrefix("\uFEFF"))
            }
        }.takeUnless { it.isBlank() }
    }
}
