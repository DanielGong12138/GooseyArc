// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import java.text.Collator
import java.util.Locale

/**
 * Pure filtering / sorting / grouping for the library home (F-LIB-05 ~ F-LIB-10).
 * Kept free of Android types so it can be unit-tested on the JVM.
 */
object LibraryEngine {

    fun apply(all: List<Game>, query: LibraryQuery, locale: Locale = Locale.getDefault()): LibraryResult {
        val needle = query.search.trim().lowercase(locale)
        val filtered = all.filter { g ->
            (query.platform == null || g.platform.filterGroup == query.platform) &&
                (!query.favoritesOnly || g.favorite) &&
                (needle.isEmpty() || g.title.lowercase(locale).contains(needle) ||
                    (g.gameCode?.lowercase(locale)?.contains(needle) == true))
        }
        val sorted = sort(filtered, query.sort, locale)

        // F-LIB-05: grouping pauses while searching; F-LIB-09: list view never groups.
        val group = query.groupSeries && needle.isEmpty() && query.view == LibraryView.SLOTS
        val items = if (!group) {
            sorted.map { LibraryItem(it, listOf(it)) }
        } else {
            val buckets = LinkedHashMap<String, MutableList<Game>>()
            for (g in sorted) {
                val key = if (g.excludeFromSeries) "single|" + g.id else g.seriesKey
                buckets.getOrPut(key) { mutableListOf() }.add(g)
            }
            // The representative is the first member in the current sort order (F-LIB-08).
            buckets.values.map { LibraryItem(it.first(), it.toList()) }
        }
        return LibraryResult(
            items = items,
            shownGames = filtered.size,
            totalGames = all.size,
            mergedSeries = items.count { it.isSeries },
        )
    }

    fun sort(games: List<Game>, sort: LibrarySort, locale: Locale): List<Game> {
        val collator = Collator.getInstance(locale)
        return when (sort) {
            LibrarySort.NAME -> games.sortedWith { a, b -> collator.compare(a.title, b.title) }
            LibrarySort.IMPORTED -> games.sortedByDescending { it.importedAtMillis }
            // F-LIB-08: never-played games go last; ties broken by import time.
            LibrarySort.RECENT -> games.sortedWith(
                compareByDescending<Game> { it.lastPlayedAtMillis ?: Long.MIN_VALUE }
                    .thenByDescending { it.importedAtMillis },
            )
        }
    }

    /**
     * Members of a series for the version panel (S02-09): most recently played first, then the
     * higher version, then the name — "v1.2, v1.1, v1.0" when none has been played.
     */
    fun seriesMembers(all: List<Game>, key: String, locale: Locale = Locale.getDefault()): List<Game> {
        val collator = Collator.getInstance(locale)
        return all.filter { !it.excludeFromSeries && it.seriesKey == key }.sortedWith(
            compareByDescending<Game> { it.lastPlayedAtMillis ?: Long.MIN_VALUE }
                .thenComparator { a, b -> compareVersions(b.versionLabel, a.versionLabel) }
                .thenComparator { a, b -> collator.compare(b.title, a.title) },
        )
    }

    /** Natural version order: "v1.10" > "v1.2" > "v1"; a missing version sorts lowest. */
    fun compareVersions(a: String?, b: String?): Int {
        if (a == b) return 0
        if (a == null) return -1
        if (b == null) return 1
        val pa = a.trimStart('v', 'V').split('.').map { p -> p.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        val pb = b.trimStart('v', 'V').split('.').map { p -> p.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val c = (pa.getOrElse(i) { 0 }).compareTo(pb.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return a.compareTo(b)
    }

    /** F-LIB-04: up to 12 recently played games, excluding the one in the continue card. */
    fun recent(all: List<Game>, limit: Int = 12): Pair<Game?, List<Game>> {
        val played = all.filter { it.lastPlayedAtMillis != null }.sortedByDescending { it.lastPlayedAtMillis }
        val last = played.firstOrNull()
        return last to played.drop(1).take(limit)
    }
}
