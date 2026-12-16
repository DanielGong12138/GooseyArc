// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.designsystem.DialogButton
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.i18n.R

private enum class StepState { WAIT, NOW, DONE, FAILED }

/**
 * E3-I the switch over the held game: the steps (save, end play time, release the core), then either the insert
 * animation (drawn by the caller) or a stop: a failed save keeps the game and offers "重试" / "继续游戏"; a failed release
 * offers only "返回游戏库" (the old core did not stop in time, so no other game may start).
 */
@Composable
fun SwitchProgress(phase: SwitchPhase, from: String, to: String, saveResult: SwitchSave?, onRetry: () -> Unit, onContinue: () -> Unit, onLibrary: () -> Unit, fc: Boolean = false) {
    val buttons = when (phase) {
        SwitchPhase.SAVE_FAILED -> listOf(
            DialogButton(stringResource(R.string.sw_continue), tag = "switchContinue", onClick = onContinue),
            DialogButton(stringResource(R.string.sw_retry), tag = "switchRetry", onClick = onRetry),
        )
        SwitchPhase.RELEASE_FAILED -> listOf(DialogButton(stringResource(R.string.sw_library), tag = "switchLibrary", onClick = onLibrary))
        else -> emptyList()
    }
    GaDialogFrame(
        stringResource(R.string.sw_title), buttons,
        onDismiss = { if (phase == SwitchPhase.SAVE_FAILED) onContinue() },
        tag = "switchProgress",
    ) {
        Text("$from  →  $to", color = GaColors.Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(bottom = 12.dp).testTag("switchRoute"))
        val save = when (phase) { SwitchPhase.SAVING -> StepState.NOW; SwitchPhase.SAVE_FAILED -> StepState.FAILED; else -> StepState.DONE }
        val play = when (phase) { SwitchPhase.SAVING, SwitchPhase.SAVE_FAILED -> StepState.WAIT; else -> StepState.DONE }
        val release = when (phase) {
            SwitchPhase.SAVING, SwitchPhase.SAVE_FAILED -> StepState.WAIT
            SwitchPhase.RELEASING -> StepState.NOW
            SwitchPhase.RELEASE_FAILED -> StepState.FAILED
            SwitchPhase.INSERTING -> StepState.DONE
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Step(save, stringResource(if (fc) R.string.fc_switch_prepare else R.string.sw_step_save, from), "switchStepSave")
            Step(play, stringResource(R.string.sw_step_play), "switchStepPlay")
            Step(release, stringResource(R.string.sw_step_release), "switchStepRelease")
            Step(StepState.WAIT, stringResource(R.string.sw_step_insert, to), "switchStepInsert")
        }
        val note = when (phase) {
            SwitchPhase.SAVE_FAILED -> if (fc) stringResource(R.string.fc_switch_failed, from)
                else stringResource(R.string.sw_save_failed, from) + " " + stringResource(when (saveResult) {
                SwitchSave.RESUME_FAILED -> R.string.sw_fail_resume
                SwitchSave.TIMEOUT -> R.string.sw_fail_timeout
                SwitchSave.STILL_SAVING -> R.string.sw_fail_busy
                else -> R.string.sw_fail_sav
            })
            SwitchPhase.RELEASE_FAILED -> stringResource(if (fc) R.string.fc_release_failed else R.string.sw_release_failed, from)
            else -> null
        }
        // only a stop says something; the steps above show the rest
        if (note != null) Text(note, color = GaColors.Danger, fontSize = 12.sp, modifier = Modifier.padding(top = 14.dp).testTag("switchNote"))
    }
}

@Composable
private fun Step(s: StepState, text: String, tag: String) {
    val (mark, color) = when (s) {
        StepState.WAIT -> "○" to GaColors.Faint
        StepState.NOW -> "…" to GaColors.Accent
        StepState.DONE -> "✓" to Color(0xFF7BD88F)
        StepState.FAILED -> "✕" to GaColors.Danger
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag(tag + "_" + s.name)) {
        Text(mark, color = color, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(24.dp))
        Text(text, color = if (s == StepState.WAIT) GaColors.Muted else GaColors.Ink, fontSize = 14.sp)
    }
}
