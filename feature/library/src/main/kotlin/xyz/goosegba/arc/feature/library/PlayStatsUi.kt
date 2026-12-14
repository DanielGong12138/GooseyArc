// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.data.PlayStatsHub
import xyz.goosegba.arc.core.designsystem.GaBottomSheet
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.gameNameOr
import xyz.goosegba.arc.core.designsystem.TrayCard
import xyz.goosegba.arc.core.designsystem.Wordmark
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Game
import xyz.goosegba.arc.core.playstats.GameTotals
import xyz.goosegba.arc.core.playstats.PlayStats
import xyz.goosegba.arc.core.playstats.PlaySession
import xyz.goosegba.arc.core.playstats.StatsSummary
import java.text.DateFormat
import java.util.Date

/** "1 小时 5 分" / "12 分钟" / "不到 1 分钟" / "0 分钟". */
@Composable
fun durationText(ms: Long): String {
    val m = ms / 60_000
    return when {
        m >= 60 -> stringResource(R.string.dur_h_m, (m / 60).toInt(), (m % 60).toInt())
        m > 0 -> stringResource(R.string.dur_m, m.toInt())
        ms > 0 -> stringResource(R.string.dur_lt1)
        else -> stringResource(R.string.dur_zero)
    }
}

private fun dateTime(at: Long) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(at))

@Composable
private fun StatRow(label: String, value: String, tag: String? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp).then(if (tag != null) Modifier.testTag(tag) else Modifier), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = GaColors.Muted, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(value, color = GaColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

/** Long-press menu → "游玩记录": this game's totals and its session time line (X-LIB-01 / X-LIB-02). */
@Composable
fun PlayHistorySheet(g: Game, onDismiss: () -> Unit) {
    var data by remember(g.id) { mutableStateOf<Pair<GameTotals?, List<PlaySession>>?>(null) }
    LaunchedEffect(g.id) {
        val all = PlayStatsHub.sessions()
        data = PlayStatsHub.summary().perGame.firstOrNull { it.gameId == g.id } to PlayStats.history(all, g.id)
    }
    GaBottomSheet(stringResource(R.string.ph_title), g.title, emptyList(), onDismiss, tag = "playHistory", extra = {
        val (t, list) = data ?: (null to emptyList())
        if (t == null || t.totalMs == 0L) {
            Text(stringResource(R.string.ph_none), color = GaColors.Muted, fontSize = 14.sp, modifier = Modifier.padding(vertical = 8.dp).testTag("phNone"))
        } else {
            StatRow(stringResource(R.string.ph_total), durationText(t.totalMs), "phTotal")
            StatRow(stringResource(R.string.ph_launches), t.launches.toString(), "phLaunches")
            t.lastPlayedAt?.let { StatRow(stringResource(R.string.ph_last), dateTime(it)) }
            StatRow(stringResource(R.string.ph_last_session), durationText(t.lastSessionMs))
            StatRow(stringResource(R.string.ph_longest), durationText(t.longestSessionMs))
            StatRow(stringResource(R.string.ph_longest_run), durationText(t.longestRunMs))
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.ph_sessions), color = GaColors.Ink, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            for (s in list.take(20)) StatRow(dateTime(s.startedAt), durationText(s.activeMs))
        }
    })
}

/** Settings › 应用 › "游玩统计": today / week / month / all, platforms, most played, recent sessions. */
@Composable
fun PlayStatsScreen(games: List<Game>, onBack: () -> Unit) {
    var s by remember { mutableStateOf<StatsSummary?>(null) }
    var recent by remember { mutableStateOf<List<PlaySession>>(emptyList()) }
    LaunchedEffect(Unit) { s = PlayStatsHub.summary(); recent = PlayStats.history(PlayStatsHub.sessions()).take(30) }
    val names = games.associate { it.id to it.title }
    Box(Modifier.fillMaxSize().background(GaColors.Bg).windowInsetsPadding(WindowInsets.safeDrawing).testTag("playStatsScreen"), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(18.dp)).background(GaColors.Surface).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.lib_back), color = GaColors.Ink, modifier = Modifier.clickable(onClick = onBack).padding(horizontal = 10.dp, vertical = 14.dp))
                    Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        Wordmark(64.dp, tint = GaColors.Faint)
                        Text(stringResource(R.string.stat_title), style = MaterialTheme.typography.headlineSmall, color = GaColors.Ink)
                    }
                }
            }
            val sum = s
            item {
                TrayCard {
                    StatRow(stringResource(R.string.stat_today), durationText(sum?.todayMs ?: 0), "statToday")
                    StatRow(stringResource(R.string.stat_week), durationText(sum?.weekMs ?: 0), "statWeek")
                    StatRow(stringResource(R.string.stat_month), durationText(sum?.monthMs ?: 0), "statMonth")
                    StatRow(stringResource(R.string.stat_all), durationText(sum?.totalMs ?: 0), "statAll")
                }
            }
            if (sum != null && sum.byPlatform.isNotEmpty()) item {
                TrayCard(title = stringResource(R.string.stat_platforms)) { for ((p, ms) in sum.byPlatform.toSortedMap()) StatRow(p, durationText(ms)) }
            }
            if (sum != null && sum.mostPlayed.isNotEmpty()) item {
                TrayCard(title = stringResource(R.string.stat_most)) {
                    for (t in sum.mostPlayed.take(10)) StatRow(gameNameOr(names[t.gameId], t.gameId), stringResource(R.string.stat_most_row, durationText(t.totalMs), t.launches))
                }
            }
            if (recent.isNotEmpty()) item {
                TrayCard(title = stringResource(R.string.stat_recent)) {
                    for (r in recent) StatRow(gameNameOr(names[r.gameId], r.gameId) + " · " + dateTime(r.startedAt), durationText(r.activeMs))
                }
            }
            item { Spacer(Modifier.size(24.dp)) }
        }
    }
}
