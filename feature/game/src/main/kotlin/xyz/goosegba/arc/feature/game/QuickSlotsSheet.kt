// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.designsystem.GaBottomSheet
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.SwitchRow
import xyz.goosegba.arc.core.gamedata.GameDataStore
import xyz.goosegba.arc.core.gamedata.PrefsStore
import xyz.goosegba.arc.core.i18n.R

/**
 * E3-B (X-PLAY-02): quick save / quick load settings — this game's own slots or the default for all games, the
 * confirmation before a quick load and the progress kept before a load. Changes are stored at once.
 */
@Composable
fun QuickSlotsSheet(
    settings: SettingsStore,
    data: GameDataStore,
    slotLabels: List<String>,
    onChanged: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val def by remember { settings.text(QuickSlotConfig.KEY).map { QuickSlotConfig.fromJson(it) } }.collectAsStateCompat2(QuickSlotConfig())
    var gameSave by remember { mutableStateOf<Int?>(null) }
    var gameLoad by remember { mutableStateOf<Int?>(null) }
    var locked by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var forGame by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val p = data.prefs.all()
            gameSave = QuickSlotConfig.gameSlot(p[PrefsStore.QUICK_SAVE_SLOT])
            gameLoad = QuickSlotConfig.gameSlot(p[PrefsStore.QUICK_LOAD_SLOT])
            locked = QuickSlotConfig.SLOTS.filter { data.slots.isLocked(it) }.toSet()
        }
    }
    fun setDefault(c: QuickSlotConfig) { scope.launch { settings.setText(QuickSlotConfig.KEY, c.toJson()) } }
    fun setGame(key: String, v: Int?) {
        if (key == PrefsStore.QUICK_SAVE_SLOT) gameSave = v else gameLoad = v
        scope.launch { withContext(Dispatchers.IO) { data.prefs.set(key, v?.toString()) }; onChanged() }
    }
    val effSave = if (forGame) gameSave ?: def.save else def.save
    val follow = stringResource(R.string.qs_follow)

    GaBottomSheet(stringResource(R.string.qs_title), null, emptyList(), onDismiss, tag = "quickSlotsSheet") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            SlotChip(stringResource(R.string.qs_scope_game), forGame, "qsScopeGame") { forGame = true }
            SlotChip(stringResource(R.string.qs_scope_all), !forGame, "qsScopeAll") { forGame = false }
        }
        Label(stringResource(R.string.qs_save_slot))
        ChipRow {
            if (forGame) SlotChip(follow.format(slotLabels[def.save]), gameSave == null, "qsSaveFollow") { setGame(PrefsStore.QUICK_SAVE_SLOT, null) }
            for (i in QuickSlotConfig.SLOTS) {
                val on = if (forGame) gameSave == i else def.save == i
                SlotChip(slotLabels[i] + if (i in locked) " 🔒" else "", on, "qsSave_$i") {
                    if (forGame) setGame(PrefsStore.QUICK_SAVE_SLOT, i) else setDefault(def.copy(save = i))
                }
            }
        }
        if (effSave in locked) Text(
            stringResource(R.string.qs_locked_note, slotLabels[effSave]), fontSize = 12.sp, color = GaColors.Danger,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp).testTag("qsLockedNote"),
        )
        Label(stringResource(R.string.qs_load_slot))
        ChipRow {
            if (forGame) SlotChip(follow.format(slotLabels[def.load]), gameLoad == null, "qsLoadFollow") { setGame(PrefsStore.QUICK_LOAD_SLOT, null) }
            for (i in QuickSlotConfig.SLOTS) {
                val on = if (forGame) gameLoad == i else def.load == i
                SlotChip(slotLabels[i], on, "qsLoad_$i") {
                    if (forGame) setGame(PrefsStore.QUICK_LOAD_SLOT, i) else setDefault(def.copy(load = i))
                }
            }
        }
        SwitchRow(stringResource(R.string.qs_confirm), stringResource(R.string.qs_confirm_desc), def.confirmLoad) { v -> setDefault(def.copy(confirmLoad = v)) }
        SwitchRow(stringResource(R.string.qs_protect), stringResource(R.string.qs_protect_desc), def.protectBeforeLoad) { v -> setDefault(def.copy(protectBeforeLoad = v)) }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 2.dp))
}

/** Wraps onto more lines, so all ten slots are visible and selectable on every screen (no hidden scrolling). */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
    ) { content() }
}

@Composable
private fun SlotChip(text: String, on: Boolean, tag: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(if (on) GaColors.Accent else GaColors.Surface2)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp).testTag(tag),
    ) { Text(text, color = if (on) GaColors.OnAccent else GaColors.Ink, fontSize = 13.sp, maxLines = 1) }
}

@Composable
private fun <T> kotlinx.coroutines.flow.Flow<T>.collectAsStateCompat2(initial: T) =
    androidx.compose.runtime.produceState(initial, this) { collect { value = it } }

/** E3-B: after a load that kept the progress before it, a short-lived chip brings that progress back. */
@Composable
fun UndoLoadChip(
    key: Int, label: String, onUndo: () -> Unit, onGone: () -> Unit,
    onBounds: (androidx.compose.ui.geometry.Rect) -> Unit = {},
    ndsObstacles: (() -> List<PerfObstacle>)? = null,
) {
    LaunchedEffect(key) { kotlinx.coroutines.delay(UNDO_CHIP_MS); onGone() }
    val chip: @Composable () -> Unit = {
        Text(
            "↶ $label", fontSize = 14.sp, color = GaColors.OnAccent,
            // E3-H: its place on screen, so the input display can step aside
            modifier = Modifier.onGloballyPositioned { onBounds(it.boundsInRoot()) }.clip(RoundedCornerShape(50)).background(GaColors.Accent)
                .clickable(role = Role.Button, onClick = onUndo).padding(horizontal = 14.dp, vertical = 8.dp).testTag("undoLoad"),
        )
    }
    if (ndsObstacles == null) {
        Box(Modifier.fillMaxSize().padding(top = 64.dp), contentAlignment = Alignment.TopCenter) { chip() }
    } else {
        // The pause menu also offers undo while this action is armed.
        NdsTouchOverlay(ndsObstacles, top = 64.dp, content = chip)
    }
}

/** How long the "撤销读档" chip stays (the kept copy itself stays until the next protected load). */
const val UNDO_CHIP_MS = 8_000L
