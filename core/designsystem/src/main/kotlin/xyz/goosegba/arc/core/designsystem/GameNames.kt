// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.res.stringResource
import xyz.goosegba.arc.core.i18n.R

/**
 * D-133 UI-D06: the name a game is shown under on pages that list data by content id (save vault, timeline, locks,
 * recordings, notes, play statistics, screenshots). The library title when the game is in the library, else [title]
 * (a name kept with the data); otherwise "已移除的游戏"
 * with a short id (6 characters) so two removed games can still be told apart. A raw content id or hash is never shown
 * as a name.
 */
@Composable
fun gameNameOr(title: String?, contentId: String): String =
    LocalGameTitles.current[contentId]?.takeIf { it.isNotBlank() } ?: title?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.game_removed_short, GameNames.shortId(contentId))

/** Library titles by content id, provided once at the navigation root (pages outside the library read names here). */
val LocalGameTitles = compositionLocalOf<Map<String, String>> { emptyMap() }

object GameNames {
    /** First 6 characters of a content id (a "demo-4"-style id stays whole up to 6). */
    fun shortId(contentId: String): String = contentId.take(6)
}
