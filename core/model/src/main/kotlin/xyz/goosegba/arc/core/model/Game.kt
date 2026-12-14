// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

/**
 * A game-library entry.
 *
 * [id] is the stable content identifier (F-IMP-05): SHA-256 of the ROM content once importing is
 * implemented (Phase 2). Demo entries ([isDemo]) use ids prefixed with "demo-" and are never real games.
 */
data class Game(
    val id: String,
    val title: String,
    val platform: Platform,
    val gameCode: String?,
    val sizeBytes: Long,
    val importedAtMillis: Long,
    val lastPlayedAtMillis: Long?,
    val favorite: Boolean,
    val excludeFromSeries: Boolean,
    val isDemo: Boolean,
    /** Absolute path of a custom cover image (F-COV-02), kept by content id across removal. */
    val coverPath: String? = null,
    /** Where the ROM is read from: a SAF document URI (in place) or a file path of the app's own copy. */
    val source: String? = null,
) {
    val seriesKey: String get() = SeriesKey.of(platform, title)
    val versionLabel: String? get() = SeriesKey.versionLabel(title)
    val coverKind: CoverKind get() = if (coverPath != null) CoverKind.CUSTOM else CoverKind.DEFAULT
}

enum class LibrarySort { RECENT, NAME, IMPORTED }
enum class LibraryView { SLOTS, LIST }

data class LibraryQuery(
    val search: String = "",
    val platform: Platform? = null,
    val favoritesOnly: Boolean = false,
    val sort: LibrarySort = LibrarySort.RECENT,
    val groupSeries: Boolean = true,
    val view: LibraryView = LibraryView.SLOTS,
)

enum class CoverKind { DEFAULT, CUSTOM }

/** One cell in the library grid: either a single game or a merged series (F-LIB-10). */
data class LibraryItem(val representative: Game, val members: List<Game>) {
    val isSeries: Boolean get() = members.size > 1
}

data class LibraryResult(
    val items: List<LibraryItem>,
    val shownGames: Int,
    val totalGames: Int,
    val mergedSeries: Int,
)
