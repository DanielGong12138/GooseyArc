// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import xyz.goosegba.arc.core.designsystem.GaBottomSheet
import xyz.goosegba.arc.core.designsystem.CheatIcon
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaOverlay
import xyz.goosegba.arc.core.gamedata.SlotInfo
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.feature.saves.ReorderableStrip
import xyz.goosegba.arc.feature.saves.SaveColors
import xyz.goosegba.arc.feature.saves.SlotButton
import xyz.goosegba.arc.feature.saves.SlotWell
import xyz.goosegba.arc.feature.saves.rememberThumb
import xyz.goosegba.arc.feature.saves.slotName
import xyz.goosegba.arc.feature.saves.timeShort

/** Everything the pause menu can ask for (F-RUN-02). */
sealed interface PauseAction {
    /** Batch 6: "布局" opens the layout presets (S04-10); [Layout] opens the key editor directly. */
    data object LayoutPresets : PauseAction
    data object Studio : PauseAction
    data object Translate : PauseAction
    data object Motion : PauseAction
    data object Notes : PauseAction
    data object Feedback : PauseAction
    data object Guard : PauseAction
    data object Resume : PauseAction
    data object QuickSave : PauseAction
    data object QuickLoad : PauseAction
    data object Screenshot : PauseAction
    data class SaveSlot(val slot: Int) : PauseAction
    data class LoadSlot(val slot: Int) : PauseAction
    data object Cheats : PauseAction
    data object Filters : PauseAction
    data object Layout : PauseAction
    data object Settings : PauseAction
    data object MemorySearch : PauseAction
    data object SaveManager : PauseAction
    data object ExportSav : PauseAction
    data object GbaSaveType : PauseAction
    /** NDS-only grid items (S08-12, NDS_SPEC §8). */
    data object NdsLayout : PauseAction
    data object NdsSwap : PauseAction
    data object NdsAdjust : PauseAction
    data object NdsMic : PauseAction
    data object DeviceMic : PauseAction
    data object NdsLid : PauseAction
    /** Reset Game (D-103): restart the current game from power-on. */
    data object Reset : PauseAction
    /** E5-C: the global mute (the same value as the quick menu's). */
    data object Mute : PauseAction
    data object Exit : PauseAction
}

/** Pause menu sizes measured on S06-01 ~ S06-05 (DESIGN_TOKENS_APPLIED §8). */
private object PauseDims {
    val BigHeight = 62.dp
    val BigGap = 8.dp
    val BigRadius = 14.dp
    val CardWidth = 119.dp
    val CardPitch = 128.dp
    val WellHeight = 76.dp
    val CellHeight = 63.dp
    val CellGap = 9.dp
}

/** The timeline remains separate from quick save/load and the in-game SAV. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun PauseMenu(
    title: String,
    subtitle: String,
    note: String?,
    platform: Platform,
    slots: List<SlotInfo>,
    order: List<Int>,
    cheatCount: Int,
    hint: String?,
    onHintGone: () -> Unit,
    onReorder: (List<Int>) -> Unit,
    ndsSwapLabel: String = "",
    ndsLidClosed: Boolean = false,
    /** E5-C: null = no audio output can play (the item is not shown). */
    muted: Boolean? = null,
    onAction: (PauseAction) -> Unit,
    onDismiss: () -> Unit,
    /**
     * D-133 §七.3: what the running core can do (null = not known yet: everything is shown). A function the core cannot
     * perform is not offered — save states (quick save / load, timeline), memory search, SAV export, microphone, lid.
     */
    caps: Set<xyz.goosegba.arc.engine.api.CoreCapability>? = null,
    speedContent: (@Composable () -> Unit)? = null,
    onRewind: (() -> Unit)? = null,
    onRecord: (() -> Unit)? = null,
    recording: Boolean = false,
    hasNotes: Boolean = false,
    testTools: Boolean = false,
    deviceMic: Boolean? = null,
    onUndoLoad: (() -> Unit)? = null,
) {
    val states = caps == null || xyz.goosegba.arc.engine.api.CoreCapability.SAVESTATE in caps
    GaBottomSheet(title, subtitle, emptyList(), onDismiss, tag = "pauseSheet", hint = hint, onHintGone = onHintGone) { close ->
        if (note != null) Text(note, fontSize = 11.sp, color = GaColors.Accent, modifier = Modifier.padding(bottom = 8.dp).testTag("pauseMockNote"))
        val more = remember { BringIntoViewRequester() }
        val scope = rememberCoroutineScope()
        speedContent?.invoke()
        val entries = buildList {
            add(MenuTile("▶", stringResource(R.string.pm_resume), "pauseResume") { close { onAction(PauseAction.Resume) } })
            if (states) {
                add(MenuTile("⇩", stringResource(R.string.pm_quick_save), "pauseQuickSave") { onAction(PauseAction.QuickSave) })
                add(MenuTile("⇧", stringResource(R.string.pm_quick_load), "pauseQuickLoad") { onAction(PauseAction.QuickLoad) })
                if (onUndoLoad != null) add(MenuTile("↶", stringResource(R.string.qs_undo), "pauseUndoLoad", onUndoLoad))
                if (onRewind != null) add(MenuTile("↶", stringResource(R.string.qa_rewind), "pauseRewind", onRewind))
            }
            add(MenuTile("✎", stringResource(R.string.ui_studio), "pmStudio") { onAction(PauseAction.Studio) })
            add(MenuTile("◐", stringResource(R.string.pm_filters), "pmFilters") { onAction(PauseAction.Filters) })
            if (onRecord != null) add(MenuTile(if (recording) "■" else "●", stringResource(if (recording) R.string.ui_stop else R.string.qa_record), "pmRecord", onRecord))
            add(MenuTile("···", stringResource(R.string.ui_more), "pmMore") { scope.launch { more.bringIntoView() } })
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns = if (maxWidth < 320.dp) 2 else 4
            Column {
                for (line in entries.chunked(columns)) {
                    Row(Modifier.fillMaxWidth().padding(bottom = PauseDims.BigGap), horizontalArrangement = Arrangement.spacedBy(PauseDims.BigGap)) {
                        for (item in line) BigButton(item.icon, item.label, item.tag == "pauseResume", Modifier.weight(1f), item.tag, item.run)
                        repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        if (platform.filterGroup == Platform.NDS) {
            Row(Modifier.fillMaxWidth().padding(bottom = PauseDims.CellGap), horizontalArrangement = Arrangement.spacedBy(PauseDims.CellGap)) {
                GridCell("⇅", ndsSwapLabel, Modifier.weight(1f), "pmNdsSwap") { onAction(PauseAction.NdsSwap) }
                GridCell("▤", stringResource(R.string.pm_nds_layout), Modifier.weight(1f), "pmNdsLayout") { onAction(PauseAction.NdsLayout) }
            }
        }
        // ② timeline (save states only)
        if (states) {
        Text(stringResource(R.string.pm_timeline), fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.padding(top = 14.dp, bottom = 8.dp))
        val scroll = rememberScrollState()
        Box(Modifier.fillMaxWidth().horizontalScroll(scroll).testTag("pauseTimeline")) {
            ReorderableStrip(order, PauseDims.CardPitch, vertical = false, scroll = scroll, onDrop = onReorder) { id, _ ->
                SlotCard(slots.firstOrNull { it.slot == id } ?: SlotInfo(id, null, null), onAction)
            }
        }
        }
        Box(Modifier.padding(top = 12.dp, bottom = 10.dp).fillMaxWidth().height(1.dp).background(GaOverlay.Edge))
        // A scroll target instead of a second modal. Swiping and the More key reach the same tools.
        Column(Modifier.fillMaxWidth().bringIntoViewRequester(more).testTag("pauseMoreSection")) {
            Text(stringResource(R.string.ui_more), fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.padding(bottom = 8.dp))
            val items = gridItems(platform, cheatCount, ndsLidClosed, muted, hasNotes, testTools, deviceMic).filter {
                if (platform == Platform.FC && !states && it.action == PauseAction.SaveManager) return@filter capable(PauseAction.ExportSav, caps)
                (testTools && it.action == PauseAction.Cheats) || capable(it.action, caps)
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val columns = if (maxWidth < 360.dp) 2 else 4
                Column {
                    for (line in items.chunked(columns)) {
                        Row(Modifier.fillMaxWidth().padding(bottom = PauseDims.CellGap), horizontalArrangement = Arrangement.spacedBy(PauseDims.CellGap)) {
                            for (item in line) GridCell(item.icon, item.label, Modifier.weight(1f), item.tag, item.iconContent) { onAction(item.action) }
                            repeat(columns - line.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onAction(PauseAction.Reset) }
            .heightIn(min = 48.dp).testTag("pmReset"), verticalAlignment = Alignment.CenterVertically) {
            Text("↻", color = GaColors.Accent, textAlign = TextAlign.Center, modifier = Modifier.width(40.dp))
            Text(stringResource(R.string.pm_reset), color = GaColors.Ink)
        }
        // ⑤ back to the library
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { close { onAction(PauseAction.Exit) } }.padding(vertical = 10.dp).testTag("pauseExit"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("⌂", fontSize = 20.sp, color = GaColors.Ink, textAlign = TextAlign.Center, modifier = Modifier.width(40.dp))
            Column {
                Text(stringResource(R.string.pm_exit), fontSize = 17.sp, color = GaColors.Ink)
                val notice = fcLeaveNotice(platform, states, caps?.contains(xyz.goosegba.arc.engine.api.CoreCapability.SAVE_RAM) == true)
                Text(stringResource(notice ?: R.string.pm_exit_desc), fontSize = 13.sp, color = GaColors.Muted)
            }
        }
    }
}

/** A core without snapshots can keep only the current cartridge's battery RAM. */
internal fun fcLeaveNotice(platform: Platform, states: Boolean, battery: Boolean): Int? = when {
    platform != Platform.FC || states -> null
    battery -> R.string.fc_leave_battery
    else -> R.string.fc_leave_volatile
}

/** D-133 §七.3: whether the core can perform the menu [a] (null caps = not known: offered). */
internal fun capable(a: PauseAction, caps: Set<xyz.goosegba.arc.engine.api.CoreCapability>?): Boolean {
    if (caps == null) return a !in listOf(PauseAction.Cheats, PauseAction.NdsMic, PauseAction.DeviceMic, PauseAction.NdsLid)
    val need = when (a) {
        PauseAction.Cheats -> xyz.goosegba.arc.engine.api.CoreCapability.CHEATS
        PauseAction.MemorySearch -> xyz.goosegba.arc.engine.api.CoreCapability.MEMORY_READ
        PauseAction.ExportSav -> xyz.goosegba.arc.engine.api.CoreCapability.SAVE_RAM
        PauseAction.NdsMic, PauseAction.DeviceMic -> xyz.goosegba.arc.engine.api.CoreCapability.MICROPHONE
        PauseAction.NdsLid -> xyz.goosegba.arc.engine.api.CoreCapability.LID
        PauseAction.QuickSave, PauseAction.QuickLoad -> xyz.goosegba.arc.engine.api.CoreCapability.SAVESTATE
        else -> return true
    }
    return need in caps
}

private data class MenuTile(val icon: String, val label: String, val tag: String, val run: () -> Unit)
private data class GridItem(val icon: String, val label: String, val action: PauseAction, val tag: String,
                            val iconContent: (@Composable () -> Unit)? = null)

@Composable
private fun gridItems(p: Platform, cheats: Int, lidClosed: Boolean, muted: Boolean?, hasNotes: Boolean, testTools: Boolean, deviceMic: Boolean?): List<GridItem> = buildList {
    add(GridItem("⚙", stringResource(R.string.ui_game_settings), PauseAction.Settings, "pmSettings"))
    add(GridItem("◉", stringResource(R.string.pm_screenshot), PauseAction.Screenshot, "pauseScreenshot"))
    add(GridItem("▥", stringResource(R.string.pm_save_manage), PauseAction.SaveManager, "pmSaveManage"))
    add(GridItem("⇡", stringResource(R.string.pm_export_sav), PauseAction.ExportSav, "pmExportSav"))
    add(GridItem("", if (cheats > 0) stringResource(R.string.pm_cheats_n, cheats) else stringResource(R.string.pm_cheats), PauseAction.Cheats, "pmCheats") { CheatIcon() })
    if (p.filterGroup == Platform.NDS) {
        add(GridItem("▧", stringResource(R.string.pm_nds_adjust), PauseAction.NdsAdjust, "pmNdsAdjust"))
        add(GridItem("◍", stringResource(R.string.pm_nds_mic), PauseAction.NdsMic, "pmNdsMic"))
        if (deviceMic != null) {
            add(GridItem("◉", stringResource(if (deviceMic) R.string.nds_mic_disable else R.string.nds_mic_enable), PauseAction.DeviceMic, "pmDeviceMic"))
        }
        add(GridItem("◫", stringResource(if (lidClosed) R.string.pm_nds_lid_open else R.string.pm_nds_lid), PauseAction.NdsLid, "pmNdsLid"))
    } else {
        add(GridItem("▤", stringResource(R.string.pm_layout), PauseAction.LayoutPresets, "pauseLayout"))
        add(GridItem("⌕", stringResource(R.string.pm_memsearch), PauseAction.MemorySearch, "pmMemSearch"))
        if (p.filterGroup == Platform.GBA) add(GridItem("▣", stringResource(R.string.pm_gba_type), PauseAction.GbaSaveType, "pmGbaType"))
    }
    add(GridItem("?", stringResource(R.string.pm_feedback), PauseAction.Feedback, "pmFeedback"))
    if (hasNotes) add(GridItem("✎", stringResource(R.string.qa_notes), PauseAction.Notes, "pmNotes"))
    add(GridItem("文", stringResource(R.string.menu_translate), PauseAction.Translate, "pmTranslate"))
    add(GridItem("◉", stringResource(R.string.mt_settings_row), PauseAction.Motion, "pmMotion"))
    add(GridItem("◇", stringResource(R.string.ui_guard), PauseAction.Guard, "pmGuard"))
    if (muted != null) add(GridItem("♪", stringResource(if (muted) R.string.pm_unmute else R.string.pm_mute), PauseAction.Mute, "pmMute"))
}

@Composable
private fun BigButton(icon: String, label: String, primary: Boolean, modifier: Modifier, tag: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(PauseDims.BigRadius)
    Column(
        modifier.heightIn(min = PauseDims.BigHeight).clip(shape)
            .background(if (primary) GaColors.Accent else SaveColors.Button)
            .then(if (primary) Modifier else Modifier.border(1.dp, SaveColors.ButtonEdge, shape))
            .clickable(onClick = onClick).testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        val ink = if (primary) GaColors.OnAccent else GaColors.Ink
        Text(icon, fontSize = 18.sp, lineHeight = 20.sp, color = ink)
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = ink, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun GridCell(icon: String, label: String, modifier: Modifier, tag: String, iconContent: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier.heightIn(min = PauseDims.CellHeight).clip(shape).background(SaveColors.Button).border(1.dp, SaveColors.ButtonEdge, shape)
            .clickable(onClick = onClick).testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        if (iconContent != null) iconContent() else Text(icon, fontSize = 20.sp, lineHeight = 22.sp, color = GaColors.Ink)
        Text(label, fontSize = 12.sp, color = GaColors.Ink, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp))
    }
}

@Composable
private fun SlotCard(s: SlotInfo, onAction: (PauseAction) -> Unit) {
    val thumb = rememberThumb(s.thumbnail)
    Column(Modifier.width(PauseDims.CardWidth).testTag("slotCard${s.slot}")) {
        SlotWell(thumb, PauseDims.CardWidth, PauseDims.WellHeight)
        Spacer(Modifier.height(6.dp))
        Text(slotName(s.slot), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink, maxLines = 1)
        Text(s.state?.let { timeShort(it.updatedAt) } ?: stringResource(R.string.sv_empty), fontSize = 13.sp, color = GaColors.Muted, maxLines = 1)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SlotButton(stringResource(R.string.sv_save), accent = true, enabled = true, modifier = Modifier.weight(1f), tag = "slotSave${s.slot}") { onAction(PauseAction.SaveSlot(s.slot)) }
            SlotButton(stringResource(R.string.sv_load), accent = false, enabled = s.state != null, modifier = Modifier.weight(1f), tag = "slotLoad${s.slot}") { onAction(PauseAction.LoadSlot(s.slot)) }
        }
    }
}

/**
 * "✓ 已保存" card (F-SLOT-05, UI_SPEC §8.5): top-left, 60×40 screenshot well + text, fades in moving 8 dp
 * down, fades out after 2.5 s; tapping it opens the pause menu timeline.
 */
@Composable
fun SavedToast(
    thumbnail: ByteArray, slotLabel: String, onTap: () -> Unit, onGone: () -> Unit,
    onBounds: (androidx.compose.ui.geometry.Rect) -> Unit = {},
    ndsObstacles: (() -> List<PerfObstacle>)? = null,
) {
    val p = remember(thumbnail) { Animatable(0f) }
    LaunchedEffect(thumbnail) {
        p.animateTo(1f, tween(180))
        delay(2_500)
        p.animateTo(0f, tween(220))
        onGone()
    }
    val thumb = rememberThumb(thumbnail)
    val card: @Composable (Boolean) -> Unit = { interactive ->
        Row(
            Modifier.onGloballyPositioned { onBounds(it.boundsInRoot()) }.graphicsLayer { alpha = p.value; translationY = (p.value * 8f - 8f) * density }
                .clip(RoundedCornerShape(12.dp)).background(Color(0xEE17202B)).border(1.dp, GaOverlay.Edge, RoundedCornerShape(12.dp))
                .then(if (interactive) Modifier.clickable(onClick = onTap) else Modifier)
                .padding(8.dp).testTag(if (interactive) "savedToast" else "savedToastPassive"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SlotWell(thumb, 60.dp, 40.dp, radius = 6.dp)
            Spacer(Modifier.width(10.dp))
            Column {
                Text(stringResource(R.string.pm_saved), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = GaColors.Accent)
                Text(slotLabel, fontSize = 12.sp, color = GaColors.Ink)
            }
        }
    }
    if (ndsObstacles == null) {
        Box(Modifier.fillMaxSize().padding(start = 14.dp, top = 10.dp)) { card(true) }
    } else {
        NdsTouchOverlay(ndsObstacles, top = 10.dp, start = 14.dp, rise = 8.dp, passive = { card(false) }) { card(true) }
    }
}
