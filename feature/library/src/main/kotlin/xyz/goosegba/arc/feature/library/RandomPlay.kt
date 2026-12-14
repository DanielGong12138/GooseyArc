// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.library

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.data.PlayStatsHub
import xyz.goosegba.arc.core.designsystem.DialogButton
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Game
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.playstats.PlayStats
import java.io.File
import kotlin.random.Random

/** What the random pick draws from (X-LIB-05). [albumGames] set = one album's games. */
data class RandomScope(val platform: Platform? = null, val favorites: Boolean = false, val unplayed: Boolean = false, val albumGames: Set<String>? = null)

object RandomPlay {
    /**
     * Candidates: the games the current core set can run ([canRun]), within [scope]. "Unplayed" means no REAL play time
     * (MockCore demos and test sessions are not play history), so with MockCore only every game is unplayed.
     */
    fun candidates(games: List<Game>, scope: RandomScope, realPlayed: Set<String>, canRun: (Game) -> Boolean): List<Game> = games.filter { g ->
        !g.isDemo && canRun(g) &&
            (scope.platform == null || g.platform.filterGroup == scope.platform) &&
            (!scope.favorites || g.favorite) &&
            (!scope.unplayed || g.id !in realPlayed) &&
            (scope.albumGames == null || g.id in scope.albumGames)
    }

    /** Whether the game file can be opened now (a missing or no longer granted file is skipped, not deleted). */
    fun isAvailable(ctx: Context, g: Game): Boolean {
        val src = g.source ?: return false
        return runCatching {
            if (src.startsWith("content://")) ctx.contentResolver.openInputStream(Uri.parse(src))?.use { true } ?: false else File(src).isFile
        }.getOrDefault(false)
    }

    /** Draws one available game, never the same as [previous] when another exists; null when nothing is available. */
    fun pick(ctx: Context, candidates: List<Game>, previous: String?, random: Random = Random.Default): Game? {
        val pool = candidates.toMutableList()
        while (pool.isNotEmpty()) {
            val choices = pool.filter { it.id != previous }.ifEmpty { pool }
            val g = choices[random.nextInt(choices.size)]
            if (isAvailable(ctx, g)) return g
            pool.remove(g)
        }
        return null
    }
}

/**
 * "🎲 随机": shows the drawn cartridge and waits — the game starts only after "插卡启动" (the usual insert animation);
 * nothing is started automatically.
 */
@Composable
fun RandomPlayDialog(
    games: List<Game>, canRun: (Game) -> Boolean, albumScope: Pair<String, Set<String>>?, onStart: (Game) -> Unit, onDismiss: () -> Unit,
    /** E3-I in-game random switch: what confirming does (saving the current game first) and the confirm button's text. */
    note: String? = null, startLabel: String? = null,
) {
    val ctx = LocalContext.current
    var scope by remember { mutableStateOf(RandomScope(albumGames = albumScope?.second)) }
    var picked by remember { mutableStateOf<Game?>(null) }
    var count by remember { mutableIntStateOf(0) }
    var round by remember { mutableIntStateOf(0) }
    var realPlayed by remember { mutableStateOf<Set<String>?>(null) }
    val drawnFor = remember { arrayOfNulls<Any>(1) }
    val present = remember(games) { listOf(Platform.GB, Platform.GBC, Platform.GBA, Platform.NDS).filter { p -> games.any { it.platform.filterGroup == p } } }
    GaDialogFrame(
        stringResource(R.string.rnd_title),
        listOf(
            DialogButton(stringResource(R.string.cancel), tag = "rndCancel", onClick = onDismiss),
            DialogButton(stringResource(R.string.rnd_again), tag = "rndAgain") { round++ },
            DialogButton(startLabel ?: stringResource(R.string.rnd_start), tag = "rndStart") { picked?.let(onStart) },
        ),
        onDismiss = onDismiss, tag = "randomPlay",
    ) {
        // E4-F (E1AlbumsTest a3 / E1NotesRandomTest r1, intermittent also on b3ef28c): the card's content is composed in
        // its own dialog window, a moment after this function. The draw used to run out here, and a fast draw (a few ms)
        // could be stored before the content first read it — the content then showed "none" until "再抽一次". The
        // effects now run inside the content, so the draw always lands after the content reads it.
        // The album's games may still be loading when the dialog opens: follow them while the album chip is on.
        LaunchedEffect(albumScope?.second) { if (albumScope != null && scope.albumGames != null) scope = scope.copy(albumGames = albumScope.second) }
        LaunchedEffect(Unit) { realPlayed = PlayStats.history(PlayStatsHub.sessions()).map { it.gameId }.toSet() }
        // The list may also catch up after the dialog opened (E4-F r2): the draw follows the current candidates and
        // keeps a shown pick that is still one of them. Nothing starts without confirming.
        val candKey = realPlayed?.let { p -> RandomPlay.candidates(games, scope, p, canRun).map { it.id to it.source } }
        LaunchedEffect(scope, round, candKey) {
            val played = realPlayed ?: return@LaunchedEffect
            val c = RandomPlay.candidates(games, scope, played, canRun)
            count = c.size
            val drawKey = scope to round
            val shown = picked?.let { p -> c.firstOrNull { it.id == p.id } }
            if (shown != null && drawnFor[0] == drawKey) { picked = shown; return@LaunchedEffect }
            picked = withContext(Dispatchers.IO) { RandomPlay.pick(ctx, c, picked?.id) }
            drawnFor[0] = drawKey
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LibraryChip(stringResource(R.string.lib_filter_all), scope.platform == null && !scope.favorites && !scope.unplayed, { scope = RandomScope(albumGames = scope.albumGames) })
            for (p in present) LibraryChip(p.shortName, scope.platform == p, { scope = scope.copy(platform = if (scope.platform == p) null else p) }, GaColors.platformAccent(p))
            LibraryChip(stringResource(R.string.lib_filter_fav), scope.favorites, { scope = scope.copy(favorites = !scope.favorites) })
            LibraryChip(stringResource(R.string.rnd_unplayed), scope.unplayed, { scope = scope.copy(unplayed = !scope.unplayed) })
            if (albumScope != null) LibraryChip("📚 " + albumScope.first, scope.albumGames != null, { scope = scope.copy(albumGames = if (scope.albumGames == null) albumScope.second else null) })
        }
        Spacer(Modifier.size(14.dp))
        val g = picked
        if (g == null) {
            Text(stringResource(R.string.rnd_none), color = GaColors.Muted, fontSize = 14.sp, modifier = Modifier.testTag("rndNone"))
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(170.dp)) { Tray(contentPadding = 8.dp) { CartridgeSlot(g.platform, g.title, favorite = g.favorite, cover = rememberCover(g.coverPath), onClick = {}) } }
                Column(Modifier.padding(start = 18.dp)) {
                    Text(g.title, color = GaColors.Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("rndTitle"))
                    Text(stringResource(R.string.rnd_from, g.platform.shortName, count), color = GaColors.Muted, fontSize = 13.sp)
                    if (note != null) Text(note, color = GaColors.Faint, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
    }
}
