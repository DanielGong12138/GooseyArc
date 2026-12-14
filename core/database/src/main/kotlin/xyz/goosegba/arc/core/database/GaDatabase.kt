// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.database

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import xyz.goosegba.arc.core.model.Game
import xyz.goosegba.arc.core.model.Platform

/**
 * Game library table. [id] = stable content id (SHA-256 of ROM content, F-IMP-05).
 * Per-game data (saves, covers, cheats, settings) is keyed by this id so it survives
 * "remove from library" and comes back on re-import (F-LIB-13).
 */
@Entity(tableName = "games", indices = [Index("lastPlayedAt"), Index("platform")])
data class GameEntity(
    @PrimaryKey val id: String,
    val title: String,
    val fileName: String,
    val platform: String,
    val gameCode: String?,
    val sizeBytes: Long,
    /** SAF document URI when read in place, or the path of the app's own copy (F-IMP-01). */
    val sourceUri: String?,
    val importedAt: Long,
    val lastPlayedAt: Long?,
    val isDemo: Boolean,
    /** True when [sourceUri] is a copy the app made (deleted on removal); never true for the user's own file. */
    @ColumnInfo(defaultValue = "0") val ownedCopy: Boolean = false,
)

/** Per-game flags that must survive removal from the library (F-LIB-07, F-LIB-10, F-COV-02/03). */
@Entity(tableName = "game_prefs")
data class GamePrefsEntity(
    @PrimaryKey val gameId: String,
    val favorite: Boolean = false,
    val excludeFromSeries: Boolean = false,
    val noAutoCover: Boolean = false,
    /** File name of a custom cover inside the app's covers/ directory. */
    val coverPath: String? = null,
    /** The user removed this game on purpose: automatic folder rescans do not bring it back (UI batch 3). */
    @ColumnInfo(defaultValue = "0") val removedByUser: Boolean = false,
)

/** Folders remembered by "扫描文件夹" and rescanned on start (F-IMP-02). */
@Entity(tableName = "scan_folders")
data class ScanFolderEntity(@PrimaryKey val uri: String, val addedAt: Long)

data class GameRow(
    val id: String,
    val title: String,
    val platform: String,
    val gameCode: String?,
    val sizeBytes: Long,
    val importedAt: Long,
    val lastPlayedAt: Long?,
    val isDemo: Boolean,
    val sourceUri: String?,
    val favorite: Boolean?,
    val excludeFromSeries: Boolean?,
    val coverPath: String?,
) {
    fun toModel(coverDir: String? = null) = Game(
        id = id, title = title, platform = runCatching { Platform.valueOf(platform) }.getOrDefault(Platform.TEST),
        gameCode = gameCode, sizeBytes = sizeBytes, importedAtMillis = importedAt, lastPlayedAtMillis = lastPlayedAt,
        favorite = favorite ?: false, excludeFromSeries = excludeFromSeries ?: false, isDemo = isDemo,
        coverPath = coverPath?.let { if (coverDir != null) "$coverDir/$it" else it }, source = sourceUri,
    )
}

@Dao
interface GameDao {
    @Query(
        """SELECT g.id, g.title, g.platform, g.gameCode, g.sizeBytes, g.importedAt, g.lastPlayedAt, g.isDemo, g.sourceUri,
                  p.favorite AS favorite, p.excludeFromSeries AS excludeFromSeries, p.coverPath AS coverPath
           FROM games g LEFT JOIN game_prefs p ON p.gameId = g.id""",
    )
    fun observeAll(): Flow<List<GameRow>>

    @Query("SELECT COUNT(*) FROM games")
    suspend fun count(): Int

    @Query("SELECT * FROM games WHERE id = :id")
    suspend fun game(id: String): GameEntity?

    /** E0-S: library export (Collections/library.json) and migration of the app's own ROM copies. */
    @Query("SELECT * FROM games WHERE isDemo = 0")
    suspend fun allGames(): List<GameEntity>

    @Query("SELECT * FROM game_prefs")
    suspend fun allPrefs(): List<GamePrefsEntity>

    @Query("SELECT * FROM games WHERE id IN (:ids)")
    suspend fun games(ids: List<String>): List<GameEntity>

    @Upsert suspend fun upsertGame(game: GameEntity)
    @Upsert suspend fun upsertPrefs(prefs: GamePrefsEntity)

    @Query("SELECT * FROM game_prefs WHERE gameId = :id")
    suspend fun prefs(id: String): GamePrefsEntity?

    @Query("UPDATE games SET lastPlayedAt = :at WHERE id = :id")
    suspend fun markPlayed(id: String, at: Long)

    @Query("UPDATE games SET title = :title WHERE id = :id")
    suspend fun rename(id: String, title: String)

    /** Removes the library entry only; game_prefs (and, later, saves) are kept (F-LIB-13). */
    @Query("DELETE FROM games WHERE id = :id")
    suspend fun removeFromLibrary(id: String)

    @Transaction
    suspend fun removeAll(ids: List<String>) { ids.forEach { removeFromLibrary(it) } }

    @Query("DELETE FROM games WHERE isDemo = 1")
    suspend fun deleteDemo()

    @Query("DELETE FROM game_prefs WHERE gameId LIKE 'demo-%'")
    suspend fun deleteDemoPrefs()

    @Query("SELECT * FROM scan_folders ORDER BY addedAt")
    suspend fun scanFolders(): List<ScanFolderEntity>

    @Upsert suspend fun addScanFolder(f: ScanFolderEntity)
}

@Database(
    entities = [
        GameEntity::class, GamePrefsEntity::class, ScanFolderEntity::class,
        PlaySessionEntity::class, PlayDayEntity::class, AlbumEntity::class, AlbumGameEntity::class, NoteEntity::class, ScreenshotEntity::class,
    ],
    version = 4, exportSchema = true,
)
abstract class GaDatabase : RoomDatabase() {
    abstract fun games(): GameDao

    /** Expansion Phase 1: play statistics, albums, notes, screenshot index (schema v4). */
    abstract fun extras(): LibraryExtrasDao

    companion object {
        /** Library limit (F-IMP-01, Q-F17). */
        const val MAX_GAMES = 1000

        /** v1 → v2 (UI batch 2): custom covers, owned-copy flag, remembered scan folders. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE game_prefs ADD COLUMN coverPath TEXT")
                db.execSQL("ALTER TABLE games ADD COLUMN ownedCopy INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE IF NOT EXISTS `scan_folders` (`uri` TEXT NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`uri`))")
            }
        }

        /** v2 → v3 (UI batch 3): "removed by the user" mark that automatic rescans respect. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE game_prefs ADD COLUMN removedByUser INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v3 → v4 (Expansion Phase 1): new tables only (play sessions and days, albums, notes, screenshot index); the
         * library tables are not touched. Statements are the ones Room generated in schemas/…/4.json.
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `play_sessions` (`id` TEXT NOT NULL, `gameId` TEXT NOT NULL, `platform` TEXT NOT NULL, `coreId` TEXT NOT NULL, `kind` TEXT NOT NULL, `startedAt` INTEGER NOT NULL, `endedAt` INTEGER, `activeMs` INTEGER NOT NULL, `longestRunMs` INTEGER NOT NULL, `open` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_play_sessions_gameId` ON `play_sessions` (`gameId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_play_sessions_startedAt` ON `play_sessions` (`startedAt`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `play_days` (`gameId` TEXT NOT NULL, `day` TEXT NOT NULL, `kind` TEXT NOT NULL, `ms` INTEGER NOT NULL, PRIMARY KEY(`gameId`, `day`, `kind`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `albums` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `coverGameId` TEXT, `position` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `album_games` (`albumId` TEXT NOT NULL, `gameId` TEXT NOT NULL, `position` INTEGER NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`albumId`, `gameId`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_album_games_gameId` ON `album_games` (`gameId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `notes` (`id` TEXT NOT NULL, `gameId` TEXT NOT NULL, `title` TEXT NOT NULL, `body` TEXT NOT NULL, `kind` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_notes_gameId` ON `notes` (`gameId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `screenshots` (`path` TEXT NOT NULL, `gameId` TEXT NOT NULL, `platform` TEXT NOT NULL, `name` TEXT NOT NULL, `takenAt` INTEGER NOT NULL, `sizeBytes` INTEGER NOT NULL, `source` TEXT NOT NULL, `missing` INTEGER NOT NULL, PRIMARY KEY(`path`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_screenshots_gameId` ON `screenshots` (`gameId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_screenshots_takenAt` ON `screenshots` (`takenAt`)")
            }
        }

        @Volatile private var instance: GaDatabase? = null

        fun get(context: Context): GaDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, GaDatabase::class.java, "gooseyarc.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .build().also { instance = it }
        }

        fun inMemory(context: Context): GaDatabase =
            Room.inMemoryDatabaseBuilder(context, GaDatabase::class.java).build()
    }
}
