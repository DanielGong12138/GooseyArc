// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.util.Locale

class LibraryEngineTest {

    private fun game(
        id: String, title: String, platform: Platform = Platform.GBA, played: Long? = null,
        imported: Long = 0, fav: Boolean = false, code: String? = null,
    ) = Game(id, title, platform, code, 1024, imported, played, fav, excludeFromSeries = false, isDemo = true)

    @Test fun seriesKey_mergesVersionsAndTags_perSpecExample() {
        // FUNCTIONAL_SPEC F-LIB-10 acceptance example.
        val a = SeriesKey.of(Platform.GBA, "某游戏 v1.0")
        val b = SeriesKey.of(Platform.GBA, "某游戏 v1.2 修复版")
        val c = SeriesKey.of(Platform.GBA, "某游戏（汉化）")
        assertEquals(a, b)
        assertEquals(a, c)
    }

    @Test fun seriesKey_doesNotMergeSequelsOrOtherPlatforms() {
        assertFalse(SeriesKey.of(Platform.GBA, "Test Cart 2") == SeriesKey.of(Platform.GBA, "Test Cart"))
        assertFalse(SeriesKey.of(Platform.GB, "Test Cart") == SeriesKey.of(Platform.GBA, "Test Cart"))
        assertEquals(SeriesKey.of(Platform.GBA, "Test Cart"), SeriesKey.of(Platform.GBA_EXTENDED, "Test Cart beta"))
        assertEquals("prefix", SeriesKey.baseTitle("Prefix"))
    }

    @Test fun versionLabel() {
        assertEquals("v1.2", SeriesKey.versionLabel("某游戏 v1.2 修复版"))
        assertEquals("v2.0.1", SeriesKey.versionLabel("Demo 2.0.1"))
        assertNull(SeriesKey.versionLabel("Test Cart 2"))
    }

    @Test fun grouping_countsMergedSeries_andSingleMemberIsNotASeries() {
        val games = listOf(game("1", "某游戏 v1.0"), game("2", "某游戏 v1.2 修复版"), game("3", "另一个"))
        val r = LibraryEngine.apply(games, LibraryQuery())
        assertEquals(2, r.items.size)
        assertEquals(1, r.mergedSeries)
        assertEquals(3, r.shownGames)
    }

    @Test fun search_pausesGrouping_andMatchesGameCodeCaseInsensitive() {
        val games = listOf(game("1", "某游戏 v1.0", code = "TSTA"), game("2", "某游戏 v1.2"))
        val r = LibraryEngine.apply(games, LibraryQuery(search = "tsta"))
        assertEquals(1, r.items.size)
        val r2 = LibraryEngine.apply(games, LibraryQuery(search = "某游戏"))
        assertEquals(2, r2.items.size) // not grouped while searching
    }

    @Test fun platformFilter_extendedGbaCountsAsGba() {
        val games = listOf(game("1", "A", Platform.GBA_EXTENDED), game("2", "B", Platform.GB))
        val r = LibraryEngine.apply(games, LibraryQuery(platform = Platform.GBA))
        assertEquals(listOf("1"), r.items.map { it.representative.id })
    }

    @Test fun recentSort_neverPlayedLast_tieBrokenByImport() {
        val games = listOf(game("a", "A", imported = 5), game("b", "B", played = 100), game("c", "C", imported = 9))
        val ids = LibraryEngine.sort(games, LibrarySort.RECENT, Locale.ROOT).map { it.id }
        assertEquals(listOf("b", "c", "a"), ids)
    }

    @Test fun recent_excludesContinueCard_andCapsAt12() {
        val games = (1..13).map { game("g$it", "G$it", played = it.toLong() * 1000) }
        val (last, recent) = LibraryEngine.recent(games)
        assertEquals("g13", last?.id)
        assertEquals(12, recent.size)
        assertTrue(recent.none { it.id == "g13" })
        assertEquals("g12", recent.first().id)
    }

    @Test fun relativeTime_buckets() {
        val z = ZoneOffset.UTC
        val now = 1_000_000_000_000L
        assertEquals(RelativeTime.Never, RelativeTime.of(null, now, z))
        assertEquals(RelativeTime.JustNow, RelativeTime.of(now - 10_000, now, z))
        assertEquals(RelativeTime.Minutes(5), RelativeTime.of(now - 5 * 60_000, now, z))
        assertEquals(RelativeTime.Yesterday, RelativeTime.of(now - 24 * 3_600_000L, now, z))
        assertEquals(RelativeTime.Days(3), RelativeTime.of(now - 3 * 24 * 3_600_000L, now, z))
        assertTrue(RelativeTime.of(now - 30 * 24 * 3_600_000L, now, z) is RelativeTime.Date)
    }

    @Test fun settingsDefaults_matchSettingsSpec() {
        assertEquals(80, SettingKeys.volume.default)
        assertEquals(85, SettingKeys.opacity.default)
        assertEquals(4, SettingKeys.vibrateLevel.default)
        assertEquals(false, SettingKeys.vibrate.default)
        assertEquals(true, SettingKeys.fps60.default)
        assertEquals(4, SettingKeys.quiet.default)
        assertEquals(17, SettingKeys.quiet.max)
        assertEquals(5, SettingKeys.rewindSeconds.default)
        assertEquals(listOf(1.0, 2.0, 3.0, 5.0, 8.0), SettingKeys.ffStopsDefault)
        assertEquals(24, SettingKeys.ffSpeeds.size)
        assertEquals(SettingKeys.all.size, SettingKeys.all.map { it.key }.toSet().size)
    }
}
