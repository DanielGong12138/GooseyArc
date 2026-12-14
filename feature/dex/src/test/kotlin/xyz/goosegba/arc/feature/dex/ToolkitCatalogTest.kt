// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.dex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** E6-A: the toolbox groups (task §11), one entry per existing feature, nothing unbuilt opens. */
class ToolkitCatalogTest {
    private val all = ToolkitCatalog.groups.flatMap { it.items }

    @Test fun groups_inOrder_withTheRequiredTools() {
        assertEquals(listOf("dex", "device", "files", "calc", "assist"), ToolkitCatalog.groups.map { it.id })
        val ids = ToolkitCatalog.groups.associate { g -> g.id to g.items.map { it.id } }
        assertEquals(listOf("dexList", "dexMatch", "dexNotes", "dexSource"), ids["dex"])
        assertEquals(listOf("padTest", "stickCal", "padMap", "perf"), ids["device"])
        assertEquals(listOf("romCheck", "backup", "shots", "recordings", "notes", "storage"), ids["files"])
        assertEquals(listOf("calc", "percent", "formula", "stopwatch", "countdown", "timeLog", "matrix"), ids["calc"])
        assertEquals(listOf("assist"), ids["assist"])
        assertEquals("ids and tags unique", all.size, all.map { it.tag }.toSet().size)
    }

    @Test fun eachExistingFeature_linkedOnce_nothingPlannedOpens() {
        assertEquals("every link used exactly once", ToolLink.entries.toSet(), all.mapNotNull { it.link }.toSet())
        assertEquals(all.mapNotNull { it.link }.size, all.mapNotNull { it.link }.toSet().size)
        for (i in all) {
            if (i.state != ToolState.OPEN) {
                assertFalse("${i.id} must not open", ToolkitCatalog.usable(i, fromGame = false))
                // Phase 7: the assist page is the one in-game page (it needs the held game's picture)
                if (i.page == ToolPage.ASSIST) assertEquals(ToolState.IN_GAME_ONLY, i.state)
                else assertTrue("${i.id} has nowhere to go", i.link == null && i.page == null)
            } else assertTrue("${i.id} opens something", i.link != null || i.page != null)
        }
        // real dex data not approved (B-1): matchups / notes / source stay closed
        assertTrue(all.filter { it.id in setOf("dexMatch", "dexNotes", "dexSource") }.all { it.state == ToolState.NOT_OPENED })
    }

    @Test fun fromAGame_onlyToolboxPagesOpen() {
        val list = all.first { it.id == "dexList" }; val backup = all.first { it.id == "backup" }
        assertTrue(ToolkitCatalog.usable(list, fromGame = true))
        assertFalse(ToolkitCatalog.usable(backup, fromGame = true))
        assertTrue(ToolkitCatalog.usable(backup, fromGame = false))
    }

    @Test fun assist_onlyFromAGameThatSuppliesThePage() {
        val assist = all.first { it.id == "assist" }
        assertFalse("library", ToolkitCatalog.usable(assist, fromGame = false, inGamePages = true))
        assertFalse("game without the page", ToolkitCatalog.usable(assist, fromGame = true, inGamePages = false))
        assertTrue(ToolkitCatalog.usable(assist, fromGame = true, inGamePages = true))
        // the performance display stays a pointer to the game settings (no page)
        assertFalse(ToolkitCatalog.usable(all.first { it.id == "perf" }, fromGame = true, inGamePages = true))
    }
}
