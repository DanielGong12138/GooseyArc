// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FilterImportUiTest {
    private val table = ImportedFilter("a".repeat(64), "Warm", isShader = false)
    private val shader = ImportedFilter("b".repeat(64), "Warm.cube", isShader = true)

    @Test fun programsRequireConfirmationRegardlessOfTheirDisplayName() {
        assertNull(FilterScan(listOf(shader), 0, false).autoSelection())
        assertNull(FilterScan(listOf(table, shader), 0, false).autoSelection())
    }

    @Test fun previewNeverSharesConsentWithEnablingOrRemoval() {
        for (action in FilterAction.entries) {
            assertEquals(true, action.needsConfirmation(shader))
            assertEquals(action == FilterAction.REMOVE, action.needsConfirmation(table))
        }
        assertEquals(3, FilterAction.entries.map { it.prompt }.distinct().size)
    }

    @Test fun onlyOneUnambiguousDataFilterCanBeAppliedDirectly() {
        assertEquals(table, FilterScan(listOf(table), 0, false).autoSelection())
        assertNull(FilterScan(emptyList(), 0, false).autoSelection())
        assertNull(FilterScan(listOf(table), 1, false).autoSelection())
        assertNull(FilterScan(listOf(table), 0, true).autoSelection())
        assertNull(FilterScan(listOf(table, table.copy(id = "c".repeat(64))), 0, false).autoSelection())
    }

    @Test fun switchingBackKeepsBuiltInStrengthAndRemovesTheImportedSelection() {
        val original = DisplayConfig(scale = ScaleMode.INTEGER, filter = DisplayFilter.CLEAR).withStrength(DisplayFilter.CLEAR, 48)
        val imported = original.withImportedFilter(table).copy(importedStrength = 33)
        assertEquals(imported, DisplayConfig.fromJson(imported.toJson()))
        assertEquals(original, imported.withBuiltInFilter(DisplayFilter.CLEAR))
        assertEquals(original.copy(filter = DisplayFilter.RAW), imported.withBuiltInFilter(DisplayFilter.RAW))
    }

    @Test fun zeroMixIsRestoredAsSavedButNotShownAsRunning() {
        for (item in listOf(shader, table)) {
            val muted = DisplayConfig().withImportedFilter(item).copy(importedStrength = 0)
            val reopened = DisplayConfig.fromJson(muted.toJson())
            assertEquals(muted, reopened)
            assertEquals(false, reopened.processed)
            assertNull(reopened.activeImportId)
        }
    }

    @Test fun explicitEnableRestoresAZeroMixAndPreservesEveryPositiveSetting() {
        val original = DisplayConfig(scale = ScaleMode.INTEGER).withStrength(DisplayFilter.CLEAR, 42)
        for (item in listOf(shader, table)) {
            val full = original.withImportedFilter(item)
            for (mix in 0..100) {
                val saved = full.copy(importedStrength = mix)
                val enabled = saved.enableImport(item)
                assertEquals(if (mix == 0) full else saved, enabled)
                assertEquals(item.id, enabled.activeImportId)
                assertEquals(true, enabled.processed)
            }
        }
    }

    @Test fun switchingFromAnotherImportedOrBuiltInFilterUsesTheNewItemsOwnMix() {
        val start = DisplayConfig().withStrength(DisplayFilter.CLEAR, 38)
        val muted = start.withImportedFilter(shader).copy(importedStrength = 0)
        val alternate = muted.enableImport(table)
        assertEquals(start.withImportedFilter(table), alternate)
        assertEquals(start.withImportedFilter(shader), alternate.copy(importedStrength = 27).enableImport(shader))
        val builtIn = muted.withBuiltInFilter(DisplayFilter.CLEAR)
        assertNull(builtIn.activeImportId)
        assertEquals(start.withImportedFilter(shader), builtIn.enableImport(shader))
    }
}
