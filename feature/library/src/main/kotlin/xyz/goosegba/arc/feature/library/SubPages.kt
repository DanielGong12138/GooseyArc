// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialog
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Game
import xyz.goosegba.arc.core.model.LibraryEngine
import xyz.goosegba.arc.core.model.LibrarySort
import java.util.Locale

enum class GameListKind { SERIES, FAVORITES, RECENT }

/**
 * Series (version panel, F-LIB-10), favourites (F-LIB-07) and recently played (F-LIB-04) pages.
 * Framework only: launching still reports that no approved core exists.
 */
@Composable
fun GameListScreen(vm: LibraryViewModel, state: LibraryUiState, kind: GameListKind, seriesKey: String?, onBack: () -> Unit) {
    var notReady by remember { mutableStateOf(false) }
    val now = System.currentTimeMillis()
    val games: List<Game> = when (kind) {
        GameListKind.SERIES -> LibraryEngine.sort(state.all.filter { it.seriesKey == seriesKey }, LibrarySort.RECENT, Locale.getDefault())
        GameListKind.FAVORITES -> LibraryEngine.sort(state.all.filter { it.favorite }, state.query.sort, Locale.getDefault())
        GameListKind.RECENT -> state.all.filter { it.lastPlayedAtMillis != null }.sortedByDescending { it.lastPlayedAtMillis }.take(12)
    }
    val title = stringResource(
        when (kind) {
            GameListKind.SERIES -> R.string.lib_series_title
            GameListKind.FAVORITES -> R.string.lib_favorites_title
            GameListKind.RECENT -> R.string.lib_recent_title
        },
    )
    LazyColumn(
        Modifier.fillMaxSize().background(GaColors.Bg).windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.lib_back), color = GaColors.Ink, modifier = Modifier.clickable(onClick = onBack).padding(horizontal = 10.dp, vertical = 14.dp))
                Spacer(Modifier.width(8.dp))
                Text(title, style = MaterialTheme.typography.headlineSmall, color = GaColors.Ink)
            }
            if (kind == GameListKind.SERIES && games.isNotEmpty()) {
                Text(stringResource(R.string.lib_series_versions, games.size), color = GaColors.Muted)
            }
        }
        if (games.isEmpty()) item { Text(stringResource(R.string.lib_nothing_here), color = GaColors.Muted) }
        items(games, key = { it.id }) { g ->
            ListRow(g, now, onClick = { if (!vm.canRun(g)) notReady = true }, onMore = { vm.toggleFavorite(g) })
        }
    }
    if (notReady) {
        GaDialog(stringResource(R.string.not_ready_title), stringResource(R.string.not_ready_body), stringResource(R.string.ok), { notReady = false }, null, { notReady = false })
    }
}
