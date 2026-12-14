// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** E3-B (X-PLAY-02): quick slot settings without Android: defaults, codec, per-game override. */
class QuickSlotsLogicTest {

    @Test fun s1_defaultsAreQuickSlotWithConfirmAndProtect() {
        val d = QuickSlotConfig.fromJson(null)
        assertEquals(QuickSlotConfig(0, 0, confirmLoad = true, protectBeforeLoad = true), d)
        assertEquals(d, QuickSlotConfig.fromJson(""))
    }

    @Test fun s2_roundTrip() {
        for (s in 0..9) for (l in listOf(0, 4, 9)) for (c in listOf(true, false)) for (p in listOf(true, false)) {
            val a = QuickSlotConfig(s, l, c, p)
            assertEquals(a, QuickSlotConfig.fromJson(a.toJson()))
        }
    }

    @Test fun s3_badStoredValuesFallBackNeverFail() {
        assertEquals(QuickSlotConfig(), QuickSlotConfig.fromJson("not json"))
        assertEquals(QuickSlotConfig(save = 0, load = 3), QuickSlotConfig.fromJson("""{"save":12,"load":3}"""))
        assertEquals(QuickSlotConfig(load = 0, save = 2), QuickSlotConfig.fromJson("""{"save":2,"load":-1}"""))
        assertEquals(QuickSlotConfig(), QuickSlotConfig.fromJson("""{"save":"x"}"""))
        assertEquals(QuickSlotConfig(confirmLoad = false), QuickSlotConfig.fromJson("""{"confirm":false}"""))
    }

    @Test fun s4_rejectsOutOfRangeInCode() {
        assertTrue(runCatching { QuickSlotConfig(save = 10) }.isFailure)
        assertTrue(runCatching { QuickSlotConfig(load = -1) }.isFailure)
    }

    @Test fun s5_perGameOverridesOnlyWhatItSets() {
        val d = QuickSlotConfig(save = 2, load = 3, confirmLoad = false, protectBeforeLoad = true)
        assertEquals(d, QuickSlotConfig.resolve(d, null, null))
        assertEquals(d.copy(save = 7), QuickSlotConfig.resolve(d, "7", null))
        assertEquals(d.copy(load = 0), QuickSlotConfig.resolve(d, null, "0"))
        assertEquals(d.copy(save = 9, load = 1), QuickSlotConfig.resolve(d, "9", "1"))
        // unusable per-game values follow the default
        assertEquals(d, QuickSlotConfig.resolve(d, "10", "x"))
        assertNull(QuickSlotConfig.gameSlot(""))
        assertEquals(5, QuickSlotConfig.gameSlot(" 5 "))
    }
}
