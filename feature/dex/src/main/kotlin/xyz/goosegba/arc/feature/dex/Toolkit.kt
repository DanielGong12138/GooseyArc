// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.dex

import androidx.annotation.StringRes
import xyz.goosegba.arc.core.i18n.R

/*
 * E6-A (X-TOOL-01 / X-TOOL-08, E6_PLAN §2 / §7, owner B-2): the "图鉴与工具箱" page is navigation only. Tools that
 * already exist open their own pages (no second database, storage folder, backup or settings); tools not built yet are
 * shown as planned and cannot be opened.
 */

/** Pages outside the toolbox that a tool opens (the app's own routes; see Navigation.kt). */
enum class ToolLink { PAD_MAPPING, BACKUP, SHOTS, RECORDINGS, NOTES, STORAGE }

/** Pages inside the toolbox (this module). */
/** [ASSIST] (Phase 7 / E7) needs the held game's picture: it is supplied by the game screen and opens only from a game. */
enum class ToolPage { DEX_LIST, PAD_TEST, STICK_CAL, ROM_CHECK, CALC, FORMULA, MATRIX, STOPWATCH, COUNTDOWN, TIME_LOG, ASSIST }

enum class ToolState { OPEN, PLANNED, IN_GAME_ONLY, NOT_OPENED }

data class ToolItem(
    val id: String, val icon: String, @StringRes val title: Int,
    /** D-132-A: shown only while the tool cannot be opened (why it is unavailable); a usable tool shows its name alone. */
    @StringRes val desc: Int?,
    val state: ToolState, val link: ToolLink? = null, val page: ToolPage? = null,
) {
    val tag: String get() = "tool_$id"
}

data class ToolGroup(val id: String, @StringRes val title: Int, val items: List<ToolItem>)

object ToolkitCatalog {
    val groups: List<ToolGroup> = listOf(
        ToolGroup("dex", R.string.tk_g_dex, listOf(
            ToolItem("dexList", "▤", R.string.dex_tool_list, null, ToolState.OPEN, page = ToolPage.DEX_LIST),
            ToolItem("dexMatch", "⇄", R.string.dex_tool_match, R.string.tk_not_opened_data, ToolState.NOT_OPENED),
            ToolItem("dexNotes", "☆", R.string.dex_tool_notes, R.string.tk_not_opened_data, ToolState.NOT_OPENED),
            ToolItem("dexSource", "ⓘ", R.string.dex_tool_source, R.string.dex_tool_source_desc, ToolState.NOT_OPENED),
        )),
        ToolGroup("device", R.string.tk_g_device, listOf(
            ToolItem("padTest", "✥", R.string.tk_pad_test, null, ToolState.OPEN, page = ToolPage.PAD_TEST),
            ToolItem("stickCal", "◎", R.string.tk_stick_cal, null, ToolState.OPEN, page = ToolPage.STICK_CAL),
            ToolItem("padMap", "⌨", R.string.tk_pad_map, null, ToolState.OPEN, link = ToolLink.PAD_MAPPING),
            ToolItem("perf", "▥", R.string.tk_perf, R.string.tk_perf_desc, ToolState.IN_GAME_ONLY),
        )),
        ToolGroup("files", R.string.tk_g_files, listOf(
            ToolItem("romCheck", "✓", R.string.tk_rom_check, null, ToolState.OPEN, page = ToolPage.ROM_CHECK),
            ToolItem("backup", "⛁", R.string.tk_backup, null, ToolState.OPEN, link = ToolLink.BACKUP),
            ToolItem("shots", "▣", R.string.tk_shots, null, ToolState.OPEN, link = ToolLink.SHOTS),
            ToolItem("recordings", "●", R.string.tk_recordings, null, ToolState.OPEN, link = ToolLink.RECORDINGS),
            ToolItem("notes", "✎", R.string.tk_notes, null, ToolState.OPEN, link = ToolLink.NOTES),
            ToolItem("storage", "▦", R.string.tk_storage, null, ToolState.OPEN, link = ToolLink.STORAGE),
        )),
        ToolGroup("calc", R.string.tk_g_calc, listOf(
            // E6-E: the percentage tools are on the calculator page (below the calculator)
            ToolItem("calc", "±", R.string.tk_calc, null, ToolState.OPEN, page = ToolPage.CALC),
            ToolItem("percent", "%", R.string.tk_percent, null, ToolState.OPEN, page = ToolPage.CALC),
            ToolItem("formula", "ƒ", R.string.tk_formula, null, ToolState.OPEN, page = ToolPage.FORMULA),
            ToolItem("stopwatch", "⏱", R.string.tk_stopwatch, null, ToolState.OPEN, page = ToolPage.STOPWATCH),
            ToolItem("countdown", "⏲", R.string.tk_countdown, null, ToolState.OPEN, page = ToolPage.COUNTDOWN),
            ToolItem("timeLog", "☰", R.string.tk_time_log, null, ToolState.OPEN, page = ToolPage.TIME_LOG),
            ToolItem("matrix", "▦", R.string.tk_matrix, null, ToolState.OPEN, page = ToolPage.MATRIX),
        )),
        // Phase 7 / E7 (X-TOOL-02 / 03 / 04, D-122): one page; it works on the held game's picture, so only from a game
        ToolGroup("assist", R.string.tk_g_assist, listOf(
            ToolItem("assist", "✧", R.string.tk_assist, R.string.tk_assist_desc, ToolState.IN_GAME_ONLY, page = ToolPage.ASSIST),
        )),
    )

    /**
     * Whether a tool can be opened where the toolbox is shown. From inside a game ([fromGame]) the pages outside the
     * toolbox are not opened (they would leave the held game); the toolbox's own pages are.
     */
    fun usable(item: ToolItem, fromGame: Boolean, inGamePages: Boolean = false): Boolean = when (item.state) {
        ToolState.OPEN -> item.link == null || !fromGame
        // Phase 7: an in-game page opens only from a game whose screen supplies it ([inGamePages])
        ToolState.IN_GAME_ONLY -> fromGame && inGamePages && item.page != null
        else -> false
    }
}
