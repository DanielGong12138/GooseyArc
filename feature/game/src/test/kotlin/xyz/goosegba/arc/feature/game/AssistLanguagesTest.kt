// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.goosegba.arc.core.model.SettingKeys

class AssistLanguagesTest {
    private val primary = listOf("en", "ja", "es", "zh-CN", "zh-TW")

    @Test fun defaultRowsShowBothChineseScriptsAndAutoOnlyForSource() {
        assertEquals(listOf("auto") + primary, assistLanguageOptions(SettingKeys.assistSources, "auto", false))
        assertEquals(primary, assistLanguageOptions(SettingKeys.assistLangs, "zh-CN", false))
    }

    @Test fun savedLanguagesStayVisibleAndExpandingRestoresAllOptionsOnce() {
        for (available in listOf(SettingKeys.assistSources, SettingKeys.assistLangs)) {
            val defaults = if ("auto" in available) listOf("auto") + primary else primary
            for (saved in listOf("ko", "fr", "de")) {
                assertEquals(defaults + saved, assistLanguageOptions(available, saved, false))
                val expanded = assistLanguageOptions(available, saved, true)
                assertEquals(defaults, expanded.take(defaults.size))
                assertEquals(available.sorted(), expanded.sorted())
            }
        }
    }
}
