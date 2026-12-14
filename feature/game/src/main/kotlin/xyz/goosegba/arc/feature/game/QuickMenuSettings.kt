// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialog
import xyz.goosegba.arc.core.designsystem.GaOverlay
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.feature.saves.ReorderableStrip

/** Display name of a quick function. */
fun quickLabel(a: QuickAction): Int = when (a) {
    QuickAction.QUICK_SAVE -> R.string.qa_qs
    QuickAction.QUICK_LOAD -> R.string.qa_ql
    QuickAction.SCREENSHOT -> R.string.qa_shot
    QuickAction.DEX -> R.string.qa_dex
    QuickAction.NOTES -> R.string.qa_notes
    QuickAction.MUTE -> R.string.qa_mute
    QuickAction.LAYOUT -> R.string.qa_layout
    QuickAction.FILTERS -> R.string.qa_filter
    QuickAction.REWIND -> R.string.qa_rewind
    QuickAction.SPEED -> R.string.qa_speed
    QuickAction.PAUSE -> R.string.qa_pause
    QuickAction.KEY_LOCK -> R.string.qa_keylock
    QuickAction.FULL_MENU -> R.string.qa_menu
    QuickAction.LIBRARY -> R.string.qa_lib
    QuickAction.RANDOM -> R.string.qa_random
    QuickAction.SWITCH -> R.string.qa_switch
    QuickAction.RESET -> R.string.qa_reset
    QuickAction.RECORD -> R.string.qa_record
    QuickAction.TILT -> R.string.qa_tilt
    QuickAction.RECALIBRATE -> R.string.qa_recal
}

/**
 * E3-A quick-menu settings (X-PLAY-01), confirmed layout: platform and orientation tabs, style, position (with a
 * drag-to-place editor for the custom position), number 5–8 with the counting rule, touch mode, the chosen functions
 * (long-press drag to sort) and the ones that can be added, restore defaults (with a confirmation when something
 * custom would be lost) and a live preview. Every platform and orientation has its own configuration, stored in the
 * portable settings (so sync, full backup and moving to another device keep it). Scrolls on every screen size.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuickMenuSettingsScreen(settings: SettingsStore, family: LayoutFamily, landscape: Boolean, onBack: () -> Unit, onGuard: (() -> Unit)? = null) {
    val scope = rememberCoroutineScope()
    var fam by remember { mutableStateOf(family) }
    var land by remember { mutableStateOf(landscape) }
    val key = QuickMenuConfig.key(fam, land)
    val stored by remember(key) { settings.text(key) }.collectAsState(initial = null)
    val cfg = QuickMenuConfig.fromJson(stored)
    fun save(c: QuickMenuConfig) { scope.launch { settings.setText(key, c.toJson()) } }
    var confirmReset by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf(false) }
    var placing by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    // window y of the scrolled content's top, so the sorting strip knows where it sits inside the page
    val contentTop = remember { floatArrayOf(0f) }
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    val famName = when (fam) { LayoutFamily.GB -> "GB / GBC"; LayoutFamily.GBA -> "GBA"; LayoutFamily.NDS -> "NDS" }
    val orient = stringResource(if (land) R.string.qms_landscape else R.string.qms_portrait)
    BackHandler(enabled = !preview && !placing) { onBack() }

    Box(Modifier.fillMaxSize().background(GaColors.Bg).pointerInput(Unit) { detectTapGestures { } }.testTag("quickSettings")) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(scroll).onGloballyPositioned { contentTop[0] = it.positionInWindow().y }.padding(horizontal = 20.dp, vertical = 12.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("‹", fontSize = 26.sp, color = GaColors.Ink, modifier = Modifier.clip(CircleShape).clickable(onClick = onBack).padding(horizontal = 8.dp).testTag("qsBack"))
                    Text(stringResource(R.string.qms_entry), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink)
                }
                Spacer(Modifier.weight(1f))
                Seg(listOf(stringResource(R.string.qms_landscape), stringResource(R.string.qms_portrait)), if (land) 0 else 1, "qsOrient") { land = it == 0 }
                Seg(listOf("GBA", "GB / GBC", "NDS"), when (fam) { LayoutFamily.GBA -> 0; LayoutFamily.GB -> 1; else -> 2 }, "qsFamily") {
                    fam = when (it) { 0 -> LayoutFamily.GBA; 1 -> LayoutFamily.GB; else -> LayoutFamily.NDS }
                }
            }
            Spacer(Modifier.height(12.dp))
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column {
                    Label(stringResource(R.string.qms_style))
                    Seg(listOf(stringResource(R.string.qms_style_ring), stringResource(R.string.qms_style_list)), cfg.style.ordinal, "qsStyle") { save(cfg.copy(style = RingStyle.entries[it])) }
                }
                Column {
                    Label(stringResource(R.string.qms_position))
                    Seg(listOf(stringResource(R.string.qms_pos_center), stringResource(R.string.qms_pos_menu), stringResource(R.string.qms_pos_custom)), cfg.position.ordinal, "qsPos") {
                        val p = RingPosition.entries[it]
                        save(cfg.copy(position = p)); if (p == RingPosition.CUSTOM) placing = true
                    }
                    if (cfg.position == RingPosition.CUSTOM) Text(
                        stringResource(R.string.qms_pos_adjust) + " ›", fontSize = 13.sp, color = GaColors.Accent,
                        modifier = Modifier.padding(top = 6.dp).clip(RoundedCornerShape(8.dp)).clickable { placing = true }.padding(4.dp).testTag("qsPlace"),
                    )
                }
                Column {
                    Label(stringResource(R.string.qms_count))
                    Seg(QuickMenuConfig.COUNTS.map { stringResource(R.string.qms_count_n, it) }, cfg.count - QuickMenuConfig.COUNTS.first, "qsCount") { save(cfg.copy(count = QuickMenuConfig.COUNTS.first + it)) }
                }
            }
            Spacer(Modifier.height(12.dp))
            Label(stringResource(R.string.qms_touch))
            Radio(stringResource(R.string.qms_touch_slide), null, cfg.touch == RingTouch.SLIDE, "qsTouchSlide") { save(cfg.copy(touch = RingTouch.SLIDE)) }
            Radio(stringResource(R.string.qms_touch_tap), null, cfg.touch == RingTouch.TAP, "qsTouchTap") { save(cfg.copy(touch = RingTouch.TAP)) }
            Box(Modifier.padding(vertical = 10.dp).fillMaxWidth().height(1.dp).background(GaOverlay.Edge))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                if (onGuard != null) Text(stringResource(R.string.qms_guard_link) + " ›", fontSize = 13.sp, color = GaColors.Accent, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onGuard).padding(8.dp).testTag("qsGuard"))
                Text(stringResource(R.string.qms_preview), fontSize = 13.sp, color = GaColors.Accent, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { preview = true }.padding(8.dp).testTag("qsPreview"))
                Text(stringResource(R.string.qms_reset), fontSize = 13.sp, color = GaColors.Accent, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                    if (cfg != QuickMenuConfig()) confirmReset = true
                }.padding(8.dp).testTag("qsReset"))
            }
            Spacer(Modifier.height(8.dp))
            val chosen: @Composable (Modifier) -> Unit = { m -> ChosenCard(m, cfg, scroll, contentTop, onOrder = { save(cfg.copy(items = it)) }, onRemove = { a -> save(cfg.copy(items = cfg.items - a)) }) }
            val addable: @Composable (Modifier) -> Unit = { m -> AddCard(m, cfg) { a -> save(cfg.copy(items = cfg.items + a)) } }
            if (wide) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) { chosen(Modifier.weight(1f)); addable(Modifier.weight(1f)) }
            else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { chosen(Modifier.fillMaxWidth()); addable(Modifier.fillMaxWidth()) }
            Spacer(Modifier.height(24.dp))
        }
        if (preview) {
            val items = cfg.shown { true }.map { RingItem(it.id, it.icon, stringResource(quickLabel(it))) }
            Box(Modifier.fillMaxSize().background(Color(0xFF0B0F14))) {
                QuickMenuOverlay(cfg, items, -1, stringResource(R.string.qm_title), stringResource(if (cfg.touch == RingTouch.SLIDE) R.string.qm_hint_slide else R.string.qm_hint_tap), "", null, 1f, interactive = true, onPick = { preview = false }, onClose = { preview = false })
            }
            BackHandler { preview = false }
        }
        if (placing) PlaceEditor(cfg, onDone = { x, y -> save(cfg.copy(position = RingPosition.CUSTOM, customX = x, customY = y)); placing = false }, onCancel = { placing = false })
        if (confirmReset) GaDialog(
            stringResource(R.string.qms_reset), stringResource(R.string.qms_reset_confirm, famName, orient), stringResource(R.string.qms_reset),
            onConfirm = { confirmReset = false; scope.launch { settings.setText(key, null) } }, dismiss = stringResource(R.string.qms_cancel), onDismiss = { confirmReset = false },
        )
    }
}

@Composable
private fun Label(t: String) = Text(t, fontSize = 12.sp, color = GaColors.Muted, modifier = Modifier.padding(bottom = 6.dp))

@Composable
private fun Seg(items: List<String>, sel: Int, tag: String, onPick: (Int) -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xFF10141A)).border(1.dp, GaOverlay.Edge, RoundedCornerShape(10.dp)).padding(3.dp).testTag(tag)) {
        items.forEachIndexed { i, t ->
            Box(Modifier.clip(RoundedCornerShape(8.dp)).background(if (i == sel) GaColors.Accent else Color.Transparent).clickable { onPick(i) }.heightIn(min = 36.dp).padding(horizontal = 14.dp, vertical = 8.dp).testTag("${tag}_$i"), contentAlignment = Alignment.Center) {
                Text(t, fontSize = 13.sp, color = if (i == sel) GaColors.OnAccent else GaColors.Ink, fontWeight = if (i == sel) FontWeight.Bold else FontWeight.Normal)
            }
        }
    }
}

@Composable
private fun Radio(title: String, desc: String?, on: Boolean, tag: String, onPick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onPick).padding(vertical = 8.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(22.dp).clip(CircleShape).border(2.dp, if (on) GaColors.Accent else GaColors.Faint, CircleShape), contentAlignment = Alignment.Center) {
            if (on) Box(Modifier.size(10.dp).clip(CircleShape).background(GaColors.Accent))
        }
        Text(title, fontSize = 15.sp, color = GaColors.Ink, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.padding(start = 12.dp, end = 12.dp))
        if (!desc.isNullOrEmpty()) Text(desc, fontSize = 12.sp, color = GaColors.Muted)
    }
}

@Composable
private fun IconWell(icon: String, dim: Boolean) {
    Box(Modifier.size(30.dp).clip(CircleShape).background(Color(0xFF1A222C)).border(1.dp, Color(0xFF3B4550), CircleShape), contentAlignment = Alignment.Center) {
        Text(icon, fontSize = 14.sp, color = if (dim) GaColors.Faint else GaColors.Ink)
    }
}

@Composable
private fun ChosenCard(m: Modifier, cfg: QuickMenuConfig, scroll: ScrollState, contentTop: FloatArray, onOrder: (List<QuickAction>) -> Unit, onRemove: (QuickAction) -> Unit) {
    Column(m.clip(RoundedCornerShape(14.dp)).background(GaColors.Tray).padding(12.dp).testTag("qsChosen")) {
        Text(stringResource(R.string.qms_selected), fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.padding(bottom = 6.dp))
        val room = cfg.count - 1
        val stripTop = remember { floatArrayOf(0f) }
        ReorderableStrip(
            cfg.items, 44.dp, vertical = true, scroll = scroll, onDrop = onOrder,
            modifier = Modifier.onGloballyPositioned { stripTop[0] = it.positionInWindow().y },
            offsetInScroll = { stripTop[0] - contentTop[0] },
        ) { a, lifted ->
            val i = cfg.items.indexOf(a)
            val shown = i < room
            Row(
                Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(10.dp)).background(if (lifted) Color(0xFF2A3441) else Color.Transparent).padding(horizontal = 4.dp).testTag("qsChosen_${a.id}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("${i + 1}", fontSize = 12.sp, color = GaColors.Faint, modifier = Modifier.width(22.dp))
                IconWell(a.icon, !shown)
                Column(Modifier.padding(start = 10.dp).weight(1f)) {
                    Text(stringResource(quickLabel(a)), fontSize = 14.sp, color = if (shown) GaColors.Ink else GaColors.Faint)
                    if (!shown) Text(stringResource(R.string.qms_hidden), fontSize = 11.sp, color = GaColors.Faint)
                }
                Text("✕", fontSize = 16.sp, color = GaColors.Muted, modifier = Modifier.clip(CircleShape).clickable { onRemove(a) }.padding(8.dp).testTag("qsRemove_${a.id}"))
                Text("≡", fontSize = 18.sp, color = GaColors.Faint, modifier = Modifier.padding(start = 6.dp, end = 4.dp))
            }
        }
        // the fixed full-menu place, always last in the ring
        Row(Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${minOf(cfg.items.size, room) + 1}", fontSize = 12.sp, color = GaColors.Faint, modifier = Modifier.width(22.dp))
            IconWell(QuickAction.FULL_MENU.icon, false)
            Text(stringResource(R.string.qa_menu), fontSize = 14.sp, color = GaColors.Ink, modifier = Modifier.padding(start = 10.dp).weight(1f))
            Text(stringResource(R.string.qms_fixed), fontSize = 11.sp, color = GaColors.Accent, modifier = Modifier.padding(end = 8.dp))
        }
    }
}

@Composable
private fun AddCard(m: Modifier, cfg: QuickMenuConfig, onAdd: (QuickAction) -> Unit) {
    Column(m.clip(RoundedCornerShape(14.dp)).background(GaColors.Tray).padding(12.dp).testTag("qsAddable")) {
        Text(stringResource(R.string.qms_available), fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.padding(bottom = 6.dp))
        val rest = QuickAction.choosable.filter { it !in cfg.items }
        for (a in rest.filter { it.ready }) Row(Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(10.dp)).clickable { onAdd(a) }.padding(horizontal = 4.dp).testTag("qsAdd_${a.id}"), verticalAlignment = Alignment.CenterVertically) {
            IconWell(a.icon, false)
            Column(Modifier.padding(start = 10.dp).weight(1f)) {
                Text(stringResource(quickLabel(a)), fontSize = 14.sp, color = GaColors.Ink)
            }
            Text("＋", fontSize = 18.sp, color = GaColors.Muted, modifier = Modifier.padding(end = 8.dp))
        }
        val later = QuickAction.choosable.filter { !it.ready }
        if (later.isNotEmpty()) Text(stringResource(R.string.qms_not_available), fontSize = 12.sp, color = GaColors.Faint, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp, start = 4.dp))
        for (a in later) Row(Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 4.dp).testTag("qsLater_${a.id}"), verticalAlignment = Alignment.CenterVertically) {
            IconWell(a.icon, true)
            Text(stringResource(quickLabel(a)), fontSize = 14.sp, color = GaColors.Faint, modifier = Modifier.padding(start = 10.dp).weight(1f))
            Text(stringResource(R.string.qms_later), fontSize = 11.sp, color = GaColors.Faint, modifier = Modifier.padding(end = 8.dp))
        }
    }
}

/**
 * Custom position: the ring is dragged over the usable screen (cutouts and bars excluded, the disc never leaves it).
 * Stores fractions of the usable area, so it fits every screen of the same orientation. Keys and layouts do not move.
 */
@Composable
private fun PlaceEditor(cfg: QuickMenuConfig, onDone: (Float, Float) -> Unit, onCancel: () -> Unit) {
    val dens = LocalDensity.current
    val insets = WindowInsets.safeDrawing
    val dir = LocalLayoutDirection.current
    val n = cfg.count
    val sample = cfg.shown { true }.map { RingItem(it.id, it.icon, stringResource(quickLabel(it))) }
    BackHandler { onCancel() }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF0B0F14)).testTag("qsPlaceEditor")) {
        val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
        val area = Area(insets.getLeft(dens, dir).toFloat(), insets.getTop(dens).toFloat(), w - insets.getRight(dens, dir), h - insets.getBottom(dens))
        val disc = RingGeometry.disc(n) * dens.density
        var fx by remember { mutableStateOf(cfg.customX) }
        var fy by remember { mutableStateOf(cfg.customY) }
        val (cx, cy) = ringCenter(cfg.copy(position = RingPosition.CUSTOM, customX = fx, customY = fy), area, null, disc, 10f * dens.density)
        Box(Modifier.fillMaxSize().pointerInput(area) {
            detectDragGestures { ch, d ->
                ch.consume()
                // follow the finger from where the ring really is (already kept inside the area)
                val (x0, y0) = ringCenter(cfg.copy(position = RingPosition.CUSTOM, customX = fx, customY = fy), area, null, disc, 10f * dens.density)
                fx = ((x0 + d.x - area.left) / area.w).coerceIn(0f, 1f); fy = ((y0 + d.y - area.top) / area.h).coerceIn(0f, 1f)
                val (x1, y1) = ringCenter(cfg.copy(position = RingPosition.CUSTOM, customX = fx, customY = fy), area, null, disc, 10f * dens.density)
                fx = ((x1 - area.left) / area.w); fy = ((y1 - area.top) / area.h)
            }
        }) {
            QuickRing(sample, -1, stringResource(R.string.qm_title), "", anchor = Offset(cx, cy))
        }
        Row(Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.qms_cancel), fontSize = 15.sp, color = GaColors.Ink, modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xFF202B38)).clickable(onClick = onCancel).padding(horizontal = 22.dp, vertical = 12.dp))
            Text(stringResource(R.string.qms_done), fontSize = 15.sp, color = GaColors.OnAccent, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(GaColors.Accent).clickable { onDone(fx, fy) }.padding(horizontal = 22.dp, vertical = 12.dp).testTag("qsPlaceDone"))
        }
        Text(stringResource(R.string.qms_pos_drag), fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp))
    }
}
