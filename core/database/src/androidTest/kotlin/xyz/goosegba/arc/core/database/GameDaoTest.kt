// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GameDaoTest {

    @Test fun removeFromLibrary_keepsFavourite_andRestoresOnReimport() = runTest {
        val db = GaDatabase.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        val dao = db.games()
        val g = GameEntity("demo-1", "测试卡带", "f.gba", "GBA", "TSTA", 1024, null, 1, null, true)
        dao.upsertGame(g)
        dao.upsertPrefs(GamePrefsEntity("demo-1", favorite = true))
        assertTrue(dao.observeAll().first().single().favorite == true)

        dao.removeFromLibrary("demo-1")
        assertEquals(0, dao.count())
        dao.upsertGame(g) // re-import same content id
        assertEquals(true, dao.observeAll().first().single().favorite)
        db.close()
    }
}
