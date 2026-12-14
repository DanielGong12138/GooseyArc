// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import xyz.goosegba.arc.core.i18n.R

/** Texts of save / load / rewind events on the game screen (kept outside GameScreen: its method is at the JVM limit). */
class EventTexts(
    val tEmpty: String,
    val tUnsupported: String,
    val tSaveFailSpace: String,
    val tSaveFail: String,
    val tSaveLocked: String,
    val tLoaded: String,
    val tUndone: String,
    val tUndo: String,
    val tNoUndo: String,
    val tSlotEmpty: String,
    val tProtectFail: String,
    val tProtectFailSpace: String,
    val tLoadedPrev: String,
    val tLoadFailed: String,
    val tRewound: String,
    val tRewindShort: String,
    val tStartBackup: String,
    val tReserve: String,
    val tResume: String,
)

@Composable
fun rememberEventTexts() = EventTexts(
    stringResource(R.string.pm_quick_empty),
    stringResource(R.string.pm_states_unsupported),
    stringResource(R.string.pm_save_failed_space),
    stringResource(R.string.pm_save_failed),
    stringResource(R.string.pm_save_locked),
    stringResource(R.string.pm_loaded),
    stringResource(R.string.qs_undone),
    stringResource(R.string.qs_undo),
    stringResource(R.string.qs_no_undo),
    stringResource(R.string.qs_slot_empty),
    stringResource(R.string.qs_protect_failed),
    stringResource(R.string.qs_protect_failed_space),
    stringResource(R.string.pm_loaded_prev),
    stringResource(R.string.pm_load_failed),
    stringResource(R.string.pm_rewound),
    stringResource(R.string.pm_rewind_short),
    stringResource(R.string.pm_start_backup_failed),
    stringResource(R.string.pm_reserve_failed),
    stringResource(R.string.pm_resume_failed),
)
