// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** E3-F storage: variant slots share the layout store and Layouts/ files (JSON parts are device tests: LayoutVariantLogicTest). */
class LayoutVariantStoreTest {
    @Test fun slotsAndFileNames() {
        val cases = mapOf(
            "layout_GBA_land" to "Layouts/GBA-land.json",
            "layout_GB_port" to "Layouts/GB-port.json",
            "layout_GBA_land_LEFT" to "Layouts/GBA-land-LEFT.json",
            "layout_NDS_port_RIGHT" to "Layouts/NDS-port-RIGHT.json",
            "layout_NDS_land_MIRROR" to "Layouts/NDS-land-MIRROR.json",
            // NDS portrait presets: the preset name has "_" itself (left out of Layouts/ before E3-F)
            "layout_NDS_port_PORTRAIT_BALANCED" to "Layouts/NDS-port-PORTRAIT_BALANCED.json",
            "layout_NDS_port_PORTRAIT_TOUCH_FOCUS_LEFT" to "Layouts/NDS-port-PORTRAIT_TOUCH_FOCUS-LEFT.json",
            "layout_NDS_port_STACKED" to "Layouts/NDS-port-STACKED.json",
        )
        for ((k, path) in cases) {
            assertEquals(k, path, LayoutSync.pathOf(k))
            assertEquals(k, LayoutSync.keyOf(path.substringAfter('/')))
        }
        for (bad in listOf("layout_GBA", "layout_XYZ_land", "layout_GBA_side", "layout_GBA_land_PORTRAIT_BALANCED", "layout_NDS_land_PORTRAIT_BALANCED", "layout_NDS_port_NOPE", "editor_grid", "layout_GBA_land_UP"))
            assertNull(bad, LayoutSync.pathOf(bad))
        assertEquals(LayoutVariant.LEFT, LayoutSync.slotOf("layout_NDS_port_PORTRAIT_TOUCH_FOCUS_LEFT")!!.variant)
        assertEquals(NdsLayoutKind.PORTRAIT_TOUCH_FOCUS, LayoutSync.slotOf("layout_NDS_port_PORTRAIT_TOUCH_FOCUS_LEFT")!!.preset)
    }
}
