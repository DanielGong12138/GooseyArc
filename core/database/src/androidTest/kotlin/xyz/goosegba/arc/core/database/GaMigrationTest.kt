// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.database

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * v1 (Phase 1 / UI batch 1) → v2 (UI batch 2): a library created by the earlier build keeps its games
 * and favourites, and Room's schema validation accepts the migrated tables.
 * The v1 tables are created from schemas/…/1.json.
 */
@RunWith(AndroidJUnit4::class)
class GaMigrationTest {

    @Test fun migrate1To4_keepsGamesAndPrefs() = runTest {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-test.db"
        ctx.deleteDatabase(name)
        SQLiteDatabase.openOrCreateDatabase(ctx.getDatabasePath(name), null).use { db ->
            db.execSQL("CREATE TABLE IF NOT EXISTS `games` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `fileName` TEXT NOT NULL, `platform` TEXT NOT NULL, `gameCode` TEXT, `sizeBytes` INTEGER NOT NULL, `sourceUri` TEXT, `importedAt` INTEGER NOT NULL, `lastPlayedAt` INTEGER, `isDemo` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_games_lastPlayedAt` ON `games` (`lastPlayedAt`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_games_platform` ON `games` (`platform`)")
            db.execSQL("CREATE TABLE IF NOT EXISTS `game_prefs` (`gameId` TEXT NOT NULL, `favorite` INTEGER NOT NULL, `excludeFromSeries` INTEGER NOT NULL, `noAutoCover` INTEGER NOT NULL, PRIMARY KEY(`gameId`))")
            db.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
            db.execSQL("INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, 'ba151235d8a4a302e694e6feffc8fa62')")
            db.execSQL("INSERT INTO games VALUES('demo-1','测试卡带 v1.0','f.gba','GBA','TST1',1024,NULL,1,5,1)")
            db.execSQL("INSERT INTO game_prefs VALUES('demo-1',1,0,0)")
            db.version = 1
        }
        val room = Room.databaseBuilder(ctx, GaDatabase::class.java, name).addMigrations(GaDatabase.MIGRATION_1_2, GaDatabase.MIGRATION_2_3, GaDatabase.MIGRATION_3_4).build()
        val rows = room.games().observeAll().first()
        assertEquals(1, rows.size)
        assertEquals("测试卡带 v1.0", rows[0].title)
        assertEquals(true, rows[0].favorite)
        assertNull(rows[0].coverPath)
        assertEquals(false, room.games().game("demo-1")!!.ownedCopy)
        assertTrue(room.games().scanFolders().isEmpty())
        assertEquals(false, room.games().prefs("demo-1")!!.removedByUser)
        // v4 (Expansion Phase 1): the new tables exist and are empty; nothing of the library changed
        assertTrue(room.extras().sessions().isEmpty())
        assertTrue(room.extras().albums().isEmpty())
        assertTrue(room.extras().notes().isEmpty())
        assertTrue(room.extras().screenshots().isEmpty())
        room.extras().upsertAlbum(AlbumEntity("a1", "测试收藏册", null, 0, 1, 1))
        room.extras().upsertAlbumGame(AlbumGameEntity("a1", "demo-1", 0, 1))
        room.extras().deleteAlbum("a1")
        assertEquals(1, room.games().observeAll().first().size)
        assertTrue(room.extras().albumGames().isEmpty())
        room.close()
        ctx.deleteDatabase(name)
    }
}
