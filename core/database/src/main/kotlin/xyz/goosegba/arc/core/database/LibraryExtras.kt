// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.database

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/*
 * Expansion Phase 1 (E1) tables, schema v4. Everything is keyed by the game's content id (SHA-256 of the ROM, F-IMP-05),
 * never by file name, title or path, so it survives renames, moves, re-imports and a game being temporarily missing.
 * Removing a game from the library never touches these rows.
 */

/**
 * One play session (X-LIB-01/02). [activeMs] counts only time the core really ran (monotonic clock; pause, background,
 * editor, menus and loading excluded), written at checkpoints so a killed process keeps what was confirmed.
 * [kind]: REAL (approved core), DEMO (MockCore / test core) or TEST (automated tests) — only REAL is ever counted.
 */
@Entity(tableName = "play_sessions", indices = [Index("gameId"), Index("startedAt")])
data class PlaySessionEntity(
    @PrimaryKey val id: String,
    val gameId: String,
    val platform: String,
    val coreId: String,
    val kind: String,
    /** Wall-clock start (display only; durations never use the wall clock). */
    val startedAt: Long,
    val endedAt: Long?,
    val activeMs: Long,
    /** Longest uninterrupted running stretch inside this session. */
    val longestRunMs: Long,
    val open: Boolean,
    val updatedAt: Long,
)

/** Active play time per game and calendar day ("yyyy-MM-dd", device zone at the time it was played). */
@Entity(tableName = "play_days", primaryKeys = ["gameId", "day", "kind"])
data class PlayDayEntity(val gameId: String, val day: String, val kind: String, val ms: Long)

/** A player's own cartridge album (X-LIB-03); independent of the automatic series grouping (F-LIB-10). */
@Entity(tableName = "albums")
data class AlbumEntity(
    @PrimaryKey val id: String,
    val name: String,
    /** Content id of the game whose cover represents the album, or null (first game). */
    val coverGameId: String?,
    val position: Int,
    val createdAt: Long,
    val updatedAt: Long,
)

/** Album membership; one game can be in many albums. */
@Entity(tableName = "album_games", primaryKeys = ["albumId", "gameId"], indices = [Index("gameId")])
data class AlbumGameEntity(val albumId: String, val gameId: String, val position: Int, val addedAt: Long)

/** A local game note (X-LIB-04). [kind]: NOTE, GUIDE, PROGRESS, CHECKLIST, CHEAT. Checklist lines are "[ ] …" / "[x] …". */
@Entity(tableName = "notes", indices = [Index("gameId")])
data class NoteEntity(
    @PrimaryKey val id: String,
    val gameId: String,
    val title: String,
    val body: String,
    val kind: String,
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * Screenshot index (X-LIB-06): files GooseyArc wrote under Screenshots/ (public path relative to the GooseyArc folder,
 * or a MediaStore uri without a grant). The file itself is the player's; the index only finds and groups it.
 */
@Entity(tableName = "screenshots", indices = [Index("gameId"), Index("takenAt")])
data class ScreenshotEntity(
    @PrimaryKey val path: String,
    val gameId: String,
    val platform: String,
    val name: String,
    val takenAt: Long,
    val sizeBytes: Long,
    /** "saf" (inside the granted folder) or "mediastore". */
    val source: String,
    val missing: Boolean,
)

@Dao
interface LibraryExtrasDao {
    // ---- play sessions ----
    @Upsert suspend fun upsertSession(s: PlaySessionEntity)
    @Query("SELECT * FROM play_sessions WHERE open = 1") suspend fun openSessions(): List<PlaySessionEntity>
    @Query("SELECT * FROM play_sessions ORDER BY startedAt DESC") suspend fun sessions(): List<PlaySessionEntity>
    @Query("SELECT * FROM play_sessions ORDER BY startedAt DESC") fun observeSessions(): Flow<List<PlaySessionEntity>>
    @Query("SELECT * FROM play_sessions WHERE id = :id") suspend fun session(id: String): PlaySessionEntity?
    @Query("SELECT * FROM play_days") suspend fun days(): List<PlayDayEntity>
    @Query("SELECT * FROM play_days WHERE gameId = :gameId AND day = :day AND kind = :kind") suspend fun day(gameId: String, day: String, kind: String): PlayDayEntity?
    @Upsert suspend fun upsertDay(d: PlayDayEntity)
    @Query("DELETE FROM play_sessions WHERE gameId = :gameId") suspend fun deleteSessionsFor(gameId: String)
    @Query("DELETE FROM play_sessions WHERE id = :id") suspend fun deleteSession(id: String)
    @Query("DELETE FROM play_days WHERE gameId = :gameId AND day = :day AND kind = :kind") suspend fun deleteDay(gameId: String, day: String, kind: String)
    @Query("DELETE FROM play_days WHERE gameId = :gameId") suspend fun deleteDaysFor(gameId: String)

    @Transaction
    suspend fun addDay(gameId: String, day: String, kind: String, ms: Long) {
        val cur = day(gameId, day, kind)?.ms ?: 0
        upsertDay(PlayDayEntity(gameId, day, kind, cur + ms))
    }

    // ---- albums ----
    @Query("SELECT * FROM albums ORDER BY position, createdAt") fun observeAlbums(): Flow<List<AlbumEntity>>
    @Query("SELECT * FROM albums ORDER BY position, createdAt") suspend fun albums(): List<AlbumEntity>
    @Query("SELECT * FROM albums WHERE id = :id") suspend fun album(id: String): AlbumEntity?
    @Upsert suspend fun upsertAlbum(a: AlbumEntity)
    @Query("DELETE FROM albums WHERE id = :id") suspend fun deleteAlbumRow(id: String)
    @Query("DELETE FROM album_games WHERE albumId = :id") suspend fun deleteAlbumMembers(id: String)

    /** Deletes the album and its memberships only: games, ROMs, saves and other albums stay. */
    @Transaction
    suspend fun deleteAlbum(id: String) { deleteAlbumMembers(id); deleteAlbumRow(id) }

    @Query("SELECT * FROM album_games ORDER BY position, addedAt") fun observeAlbumGames(): Flow<List<AlbumGameEntity>>
    @Query("SELECT * FROM album_games ORDER BY position, addedAt") suspend fun albumGames(): List<AlbumGameEntity>
    @Upsert suspend fun upsertAlbumGame(m: AlbumGameEntity)
    @Query("DELETE FROM album_games WHERE albumId = :albumId AND gameId = :gameId") suspend fun removeFromAlbum(albumId: String, gameId: String)

    // ---- notes ----
    @Query("SELECT * FROM notes ORDER BY updatedAt DESC") fun observeNotes(): Flow<List<NoteEntity>>
    @Query("SELECT * FROM notes ORDER BY updatedAt DESC") suspend fun notes(): List<NoteEntity>
    @Query("SELECT * FROM notes WHERE gameId = :gameId ORDER BY updatedAt DESC") suspend fun notesFor(gameId: String): List<NoteEntity>
    @Query("SELECT * FROM notes WHERE id = :id") suspend fun note(id: String): NoteEntity?
    @Upsert suspend fun upsertNote(n: NoteEntity)
    @Query("DELETE FROM notes WHERE id = :id") suspend fun deleteNote(id: String)

    // ---- screenshots ----
    @Query("SELECT * FROM screenshots ORDER BY takenAt DESC") fun observeScreenshots(): Flow<List<ScreenshotEntity>>
    @Query("SELECT * FROM screenshots ORDER BY takenAt DESC") suspend fun screenshots(): List<ScreenshotEntity>
    @Upsert suspend fun upsertScreenshot(s: ScreenshotEntity)
    @Query("DELETE FROM screenshots WHERE path = :path") suspend fun deleteScreenshot(path: String)
}
