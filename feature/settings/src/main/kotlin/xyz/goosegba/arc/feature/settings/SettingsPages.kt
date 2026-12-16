// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.settings

import androidx.annotation.StringRes
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.SettingDef
import xyz.goosegba.arc.core.model.SettingKeys

/** Settings page structure from SETTINGS_SPEC §1. */
enum class SettingsPage(@StringRes val title: Int) {
    DISPLAY(R.string.ui_appearance),
    LANGUAGE(R.string.ui_language),
    AUDIO(R.string.ui_audio),
    VIBRATION(R.string.ui_haptics),
    STUDIO(R.string.ui_studio),
    MOTION(R.string.ui_motion),
    INPUT(R.string.ui_controller),
    SPEED(R.string.ui_speed),
    APP(R.string.data_management_page),
    RECORD(R.string.ui_media),
    ADVANCED(R.string.ui_performance),
    HELP(R.string.page_help),
    ABOUT(R.string.page_about),
}

sealed interface Row {
    @get:StringRes val title: Int
    /** D-132-A: search-only keywords (a string resource of space-separated words); never shown. The settings search
     *  matches "title + keywords", so a row without an explanation line is still found by related words. */
    @get:StringRes val keys: Int? get() = null
    data class Setting(override val title: Int, val def: SettingDef, @StringRes override val keys: Int? = null) : Row
    data class Info(override val title: Int, @StringRes val value: Int) : Row
    data class Text(override val title: Int, val text: String) : Row
    data class Link(override val title: Int, val target: String, @StringRes override val keys: Int? = null) : Row
}

object SettingsCatalogUi {
    const val TARGET_MIGRATION = "save-migration"
    const val TARGET_FEEDBACK = "feedback"
    const val TARGET_UPDATES = "software-update"
    const val TARGET_HISTORY = "software-history"
    const val TARGET_ABOUT = "about"
    const val TARGET_SUPPORT = "support"
    const val TARGET_MOCKRUN = "mockrun"
    const val TARGET_DSI_FILES = "dsiPreflight"
    const val TARGET_LAYOUT = "layout"
    /** Batch 6: controller key mapping dialog (S05-14), shown on the settings page itself. */
    const val TARGET_PAD_MAPPING = "padMapping"
    /** Editor phase 3: "画面背景 / 机身皮肤" page (default body, own pictures, ＋ 导入). */
    const val TARGET_BACKGROUND = "background"
    /** E0-S: "存储与数据" page (public GooseyArc folder, sync, conflicts, migration, recovery). */
    const val TARGET_STORAGE = "storage"
    /** Expansion Phase 1: "游玩统计" page. */
    const val TARGET_STATS = "playStats"
    /** Expansion Phase 1: all game notes. */
    const val TARGET_NOTES = "notes"
    /** Expansion Phase 1: screenshot album. */
    const val TARGET_SHOTS = "shots"
    const val TARGET_RECORDINGS = "recordings"
    /** Owner feedback 2026-12-11: tilt control (Motion) had no entry outside a running game and was not found by the
     *  settings search; the same page as in-game "game settings -> tilt control", editing the same global settings. */
    const val TARGET_MOTION = "motion"

    const val TARGET_PAD = "controllerTest"
    const val TARGET_STICK = "stickCalibration"
    const val TARGET_SKIN = "studio"
    const val TARGET_GB = "gbLayout"
    const val TARGET_FC = "fcLayout"
    const val TARGET_NDS = "ndsLayout"

    val groups = listOf(
        R.string.ui_general to listOf(SettingsPage.DISPLAY, SettingsPage.LANGUAGE, SettingsPage.AUDIO, SettingsPage.VIBRATION),
        R.string.ui_game to listOf(SettingsPage.STUDIO, SettingsPage.MOTION, SettingsPage.INPUT, SettingsPage.SPEED),
        R.string.ui_data to listOf(SettingsPage.APP, SettingsPage.RECORD),
        R.string.ui_other to listOf(SettingsPage.ADVANCED, SettingsPage.HELP, SettingsPage.ABOUT),
    )

    // The navigation list and search index use the same rows. Development links are opt-in.
    fun rows(page: SettingsPage, playChannel: Boolean, devTools: Boolean = false): List<Row> = when (page) {
        SettingsPage.DISPLAY -> listOf(
            Row.Setting(R.string.s_orientation, SettingKeys.orientation),
            Row.Link(R.string.s_frame, TARGET_BACKGROUND),
            Row.Setting(R.string.button_animations, SettingKeys.buttonAnimations, R.string.button_keywords),
            Row.Setting(R.string.s_reduce_motion, SettingKeys.reduceMotion),
            Row.Info(R.string.ui_picture, R.string.ui_display_hint),
        )
        SettingsPage.LANGUAGE -> listOf(
            Row.Setting(R.string.s_lang, SettingKeys.lang),
        )
        SettingsPage.AUDIO -> listOf(
            Row.Setting(R.string.au_volume_all, SettingKeys.volume),
            Row.Setting(R.string.au_mute, SettingKeys.muted),
            Row.Setting(R.string.au_buffer, SettingKeys.audioBuffer),
            Row.Setting(R.string.s_normal_audio, SettingKeys.normalAudio),
            Row.Setting(R.string.s_quiet, SettingKeys.quiet),
        )
        SettingsPage.VIBRATION -> listOf(
            Row.Setting(R.string.vb_game, SettingKeys.vibrate, R.string.rumble_keywords),
            Row.Setting(R.string.cart_rumble, SettingKeys.cartridgeRumble, R.string.rumble_keywords),
            Row.Setting(R.string.vb_func, SettingKeys.vibrateFunc),
            Row.Setting(R.string.s_vibrate_level, SettingKeys.vibrateLevel),
        )
        SettingsPage.STUDIO -> listOf(
            Row.Link(R.string.ui_skin, TARGET_SKIN),
            Row.Link(R.string.ui_gba, TARGET_LAYOUT),
            Row.Link(R.string.ui_gb, TARGET_GB),
            Row.Link(R.string.ui_fc, TARGET_FC),
            Row.Link(R.string.ui_nds, TARGET_NDS),
            Row.Setting(R.string.s_dpad_style, SettingKeys.dpadStyle),
            Row.Setting(R.string.s_ab_style, SettingKeys.abStyle),
            Row.Setting(R.string.s_opacity, SettingKeys.opacity),
            Row.Setting(R.string.s_hit_zones, SettingKeys.showHitZones),
        )
        SettingsPage.MOTION -> listOf(
            Row.Link(R.string.mt_settings_row, TARGET_MOTION, R.string.mt_settings_row_keys),
        )
        SettingsPage.INPUT -> listOf(
            Row.Link(R.string.s_mapping, TARGET_PAD_MAPPING, R.string.s_mapping_keys),
            Row.Link(R.string.tk_pad_test, TARGET_PAD),
            Row.Link(R.string.tk_stick_cal, TARGET_STICK),
            Row.Setting(R.string.tb_rate, SettingKeys.turboRate),
            Row.Setting(R.string.s_diagonal, SettingKeys.diagonal),
        )
        SettingsPage.SPEED -> listOf(
            Row.Text(R.string.s_ff_stops, SettingKeys.ffStopsDefault.joinToString(" · ") { "${it.toInt()}×" }),
            Row.Setting(R.string.ui_boost, SettingKeys.holdRate),
            Row.Setting(R.string.s_rewind, SettingKeys.rewindEnabled),
            Row.Setting(R.string.s_rewind_seconds, SettingKeys.rewindSeconds),
        )
        SettingsPage.APP -> listOf(
            Row.Link(R.string.s_migrate_saves, TARGET_MIGRATION),
            Row.Link(R.string.ui_folder, TARGET_STORAGE, R.string.st_title_keys),
            Row.Link(R.string.stat_title, TARGET_STATS, R.string.stat_title_keys),
            Row.Link(R.string.note_all_title, TARGET_NOTES),
        )
        SettingsPage.RECORD -> listOf(
            Row.Setting(R.string.s_shot_filtered, SettingKeys.shotFiltered),
            Row.Link(R.string.shot_title, TARGET_SHOTS),
            Row.Setting(R.string.s_rec_source, SettingKeys.recSource),
            Row.Setting(R.string.s_rec_scale, SettingKeys.recScale),
            Row.Setting(R.string.s_rec_fps, SettingKeys.recFps),
            Row.Setting(R.string.s_rec_quality, SettingKeys.recQuality),
            Row.Setting(R.string.s_rec_audio, SettingKeys.recAudio),
            Row.Setting(R.string.s_rec_nds, SettingKeys.recNdsLayout),
            Row.Link(R.string.rec_title, TARGET_RECORDINGS, R.string.rec_title_keys),
            Row.Info(R.string.page_record, R.string.s_rec_note),
        )
        SettingsPage.ADVANCED -> listOf(
            Row.Setting(R.string.pw_title, SettingKeys.powerMode),
            Row.Setting(R.string.s_quick_start, SettingKeys.quickStart),
            Row.Setting(R.string.s_reset_confirm, SettingKeys.resetConfirm),
        ) + if (devTools) listOf(
            // Historical, unconnected preferences remain available for diagnostics only.
            Row.Setting(R.string.s_screen_mode, SettingKeys.screenMode),
            Row.Setting(R.string.s_borderless, SettingKeys.borderless),
            Row.Setting(R.string.s_quality, SettingKeys.quality),
            Row.Setting(R.string.s_offset_x, SettingKeys.offsetX),
            Row.Setting(R.string.s_offset_y, SettingKeys.offsetY),
            Row.Setting(R.string.s_ff_style, SettingKeys.ffStyle),
            Row.Setting(R.string.s_hold_boost, SettingKeys.holdBoost),
            Row.Setting(R.string.s_fps60, SettingKeys.fps60),
            Row.Setting(R.string.s_high_refresh, SettingKeys.keysHighRefresh),
            Row.Info(R.string.s_rewind_eval, R.string.s_rewind_eval_off),
            Row.Link(R.string.s_mockrun, TARGET_MOCKRUN),
            Row.Link(R.string.dsi_files, TARGET_DSI_FILES),
        ) else emptyList()
        SettingsPage.HELP -> listOf(
            Row.Link(R.string.s_feedback, TARGET_FEEDBACK),
            Row.Info(R.string.ui_guide, R.string.ui_guide_text),
            Row.Link(R.string.about_email, TARGET_SUPPORT),
        )
        SettingsPage.ABOUT -> listOf(
            Row.Link(R.string.version_credits, TARGET_ABOUT),
            Row.Link(R.string.s_update, TARGET_UPDATES),
            Row.Link(R.string.about_changelog, TARGET_HISTORY),
            Row.Link(R.string.oss_title, "oss-licenses"),
            Row.Link(R.string.s_feedback, TARGET_FEEDBACK),
        )
    }
}
