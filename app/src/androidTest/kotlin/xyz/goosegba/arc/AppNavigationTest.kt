// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import xyz.goosegba.arc.core.model.RomIdentify
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import xyz.goosegba.arc.core.i18n.R

/** Basic UI smoke test: brand page → library → settings → about → licences, and the MockCore page. */
@RunWith(AndroidJUnit4::class)
class AppNavigationTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    /** S-1: pause a running core before the rule closes the Activity (see TestUi.quiesce). */
    @org.junit.After fun quiesce() = TestUi.quiesce()

    private fun s(id: Int, vararg args: Any) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)

    private fun waitText(t: String) = rule.waitUntil(5_000) { rule.onAllNodesWithText(t).fetchSemanticsNodes().isNotEmpty() }

    private fun scrollAndClick(listTag: String, text: String) {
        rule.onNodeWithTag(listTag).performScrollToNode(hasText(text))
        rule.onNodeWithText(text).performClick()
    }

    @Test fun importSheetListsAllRecognizedCartridgeAndArchiveExtensions() {
        waitText(s(R.string.lib_import))
        rule.onNodeWithText(s(R.string.lib_import)).performClick()
        waitText(s(R.string.imp_title))
        val formats = (RomIdentify.gameExtensions(BuildConfig.FC_ENABLED) + RomIdentify.archiveExtensions).joinToString(" ") { ".$it" }
        // The clickable sheet merges the subtitle into its own node. Check the actual
        // text child, scoped to the sheet so the library behind it cannot satisfy the test.
        val subtitle = rule.onNode(
            hasAnyAncestor(hasTestTag("importSheet")) and hasText(s(R.string.lib_formats, formats)),
            useUnmergedTree = true,
        )
        rule.waitUntil(5_000) { subtitle.isDisplayed() }
        subtitle.assertIsDisplayed()
    }

    @Test fun navigateMainPages() {
        waitText(s(R.string.lib_settings))
        rule.onNodeWithText(s(R.string.lib_all_games)).assertIsDisplayed()
        rule.onNodeWithText(s(R.string.lib_settings)).performClick()
        rule.onNodeWithText(s(R.string.ui_general)).assertIsDisplayed()
        scrollAndClick("settingsList", s(R.string.page_about))
        scrollAndClick("settingsList", s(R.string.ui_version))
        scrollAndClick("pageList", s(R.string.about_licenses))
        waitText("Kotlin Standard Library")
        rule.onNodeWithText("AndroidX (Jetpack)").assertIsDisplayed()
    }

    @Test fun mockCorePageShowsHonestBannerAndRunsFrames() {
        waitText(s(R.string.lib_settings))
        rule.onNodeWithText(s(R.string.lib_settings)).performClick()
        scrollAndClick("settingsList", s(R.string.ui_performance))
        // The page opens paused with one rendered frame (a running loop never lets Compose go idle).
        scrollAndClick("settingsList", s(R.string.s_mockrun))
        rule.onNodeWithTag("mockBanner").assertIsDisplayed()
        rule.onNodeWithText(s(R.string.mock_banner)).assertIsDisplayed()
        rule.onNodeWithTag("mockStats").assertExists()
    }
}
