// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialog
import xyz.goosegba.arc.core.designsystem.GaOverlay
import xyz.goosegba.arc.core.designsystem.LocalGaReduceMotion
import xyz.goosegba.arc.core.designsystem.SwitchRow
import xyz.goosegba.arc.core.gamedata.GameDataStore
import xyz.goosegba.arc.core.i18n.R

/** Groups on the settings page (owner 2026-12-03): saves and progress, quick actions, picture and tools. */
private val GUARD_GROUPS = listOf(
    R.string.gd_group_save to listOf(QuickAction.QUICK_SAVE, QuickAction.QUICK_LOAD, QuickAction.REWIND, QuickAction.RESET, QuickAction.LIBRARY),
    R.string.gd_group_quick to listOf(QuickAction.SPEED, QuickAction.PAUSE, QuickAction.SCREENSHOT, QuickAction.RECORD),
    R.string.gd_group_tools to listOf(QuickAction.NOTES, QuickAction.DEX, QuickAction.FILTERS, QuickAction.LAYOUT, QuickAction.TILT, QuickAction.RECALIBRATE),
)

/**
 * E3-C anti-mis-touch settings (X-PLAY-03): master switch, one card per lockable function, functions that come later,
 * the number locked now, "解除全部功能锁定", "恢复默认" and how locks work. "所有游戏默认" is stored in the portable
 * settings ([GuardConfig.KEY]: settings.json, sync, full backup); "本游戏" in this game's prefs ([GuardConfig.GAME_KEY]).
 * [data] null = only the default (opened outside a game). Changes are stored at once; [onChanged] tells the game.
 */
@Composable
fun GuardSettingsScreen(settings: SettingsStore, data: GameDataStore?, onChanged: () -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val def by remember { settings.text(GuardConfig.KEY).map { GuardConfig.fromJson(it) } }.collectAsState(initial = GuardConfig())
    var gameRaw by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(data == null) }
    var forGame by remember { mutableStateOf(data != null) }
    var confirmReset by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (data != null) { gameRaw = withContext(Dispatchers.IO) { data.prefs[GuardConfig.GAME_KEY] }; loaded = true } }
    val following = gameRaw.isNullOrBlank()
    val cfg = if (forGame) GuardConfig.resolve(def, gameRaw) else def
    fun store(c: GuardConfig?) {
        if (forGame && data != null) {
            gameRaw = c?.toJson()
            scope.launch { withContext(Dispatchers.IO) { data.prefs.set(GuardConfig.GAME_KEY, c?.toJson()) }; onChanged() }
        } else scope.launch { settings.setText(GuardConfig.KEY, c?.toJson()); onChanged() }
    }
    fun save(c: GuardConfig) = store(c)
    val conf = LocalConfiguration.current
    val land = conf.screenWidthDp > conf.screenHeightDp // landscape: two columns, portrait: one
    BackHandler(enabled = !confirmReset) { onBack() }

    Box(Modifier.fillMaxSize().background(GaColors.Bg).pointerInput(Unit) { detectTapGestures { } }.testTag("guardSettings")) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("‹", fontSize = 26.sp, color = GaColors.Ink, modifier = Modifier.clip(CircleShape).clickable(onClick = onBack).padding(horizontal = 8.dp).testTag("gdBack"))
                Text(stringResource(R.string.gd_title), fontSize = 22.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink, modifier = Modifier.weight(1f))
                ShieldMark(cfg.enabled)
            }
            Spacer(Modifier.height(10.dp))
            if (data != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Chip(stringResource(R.string.gd_scope_game), forGame, "gdScopeGame") { forGame = true }
                    Chip(stringResource(R.string.gd_scope_all), !forGame, "gdScopeAll") { forGame = false }
                }
                // only for "本游戏": follow the default or its own settings (a second, smaller choice under it)
                if (forGame) {
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        SmallChip(stringResource(R.string.gd_follow), following, "gdFollow") { if (!following) store(null) }
                        SmallChip(stringResource(R.string.gd_own), !following, "gdOwn") { if (following) save(def) }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            Box(Modifier.clip(RoundedCornerShape(14.dp)).background(GaColors.Tray).testTag("gdMaster")) {
                SwitchRow(stringResource(R.string.gd_master), null, cfg.enabled) { v -> if (loaded) save(cfg.copy(enabled = v)) }
            }
            if (!cfg.enabled && cfg.locked.isNotEmpty()) Text(
                stringResource(R.string.gd_off_banner), fontSize = 13.sp, color = GaColors.Accent,
                modifier = Modifier.padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(GaColors.Accent.copy(alpha = 0.10f))
                    .padding(horizontal = 12.dp, vertical = 8.dp).testTag("gdOffBanner"),
            )
            val cols = if (land) 2 else 1
            val later = GuardConfig.RESERVED + GUARD_GROUPS.flatMap { it.second }.filter { it !in GuardConfig.LOCKABLE && it !in GuardConfig.RESERVED }
            for ((title, list) in GUARD_GROUPS) {
                val shown = list.filter { it in GuardConfig.LOCKABLE }
                if (shown.isEmpty()) continue
                Text(stringResource(title), fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 6.dp))
                Grid(shown, cols, 8.dp) { a ->
                    val ticked = a in cfg.locked
                    FunctionCard(a, ticked, cfg.enabled) { if (loaded) save(cfg.copy(locked = if (ticked) cfg.locked - a else cfg.locked + a)) }
                }
            }
            // D-132-C 1.4: every quick function exists in this version (RESERVED is empty), so the "以后提供的功能" group is
            // shown only when something really is reserved, never as an empty heading.
            if (later.isNotEmpty()) {
                Text(stringResource(R.string.gd_group_later), fontSize = 13.sp, color = GaColors.Faint, modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 6.dp))
                Grid(later, cols, 8.dp) { a -> ReservedCard(a) }
            }
            Box(Modifier.padding(vertical = 16.dp).fillMaxWidth().height(1.dp).background(GaOverlay.Edge))
            val n = cfg.lockedNow().size
            Text(stringResource(R.string.gd_count, n), fontSize = 15.sp, color = if (n > 0) GaColors.Accent else GaColors.Muted, modifier = Modifier.padding(start = 4.dp, bottom = 10.dp).testTag("gdCount"))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val any = cfg.locked.isNotEmpty()
                Text(
                    stringResource(R.string.gd_unlock_all), fontSize = 15.sp, color = if (any) GaColors.Ink else GaColors.Faint,
                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(24.dp)).border(1.dp, if (any) GaColors.Muted else GaOverlay.Edge, RoundedCornerShape(24.dp))
                        .clickable(enabled = any && loaded) { save(cfg.copy(locked = emptySet())) }.padding(vertical = 12.dp).testTag("gdUnlockAll"),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                Text(
                    stringResource(R.string.gd_reset), fontSize = 15.sp, color = GaColors.Accent,
                    modifier = Modifier.clip(RoundedCornerShape(24.dp)).clickable(enabled = loaded) { if (cfg != GuardConfig()) confirmReset = true }
                        .padding(horizontal = 18.dp, vertical = 12.dp).testTag("gdReset"),
                )
            }
            Column(Modifier.padding(top = 16.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(GaColors.Surface).padding(14.dp).testTag("gdNotes")) {
                Text(stringResource(R.string.gd_note_title), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink, modifier = Modifier.padding(bottom = 6.dp))
                for (r in listOf(R.string.gd_note_2, R.string.gd_note_4, R.string.gd_note_5)) Row(Modifier.padding(vertical = 3.dp)) {
                    Text("•", fontSize = 13.sp, color = GaColors.Accent, modifier = Modifier.padding(end = 8.dp))
                    Text(stringResource(r), fontSize = 13.sp, lineHeight = 19.sp, color = if (r == R.string.gd_note_5) GaColors.Ink else GaColors.Muted)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
        if (confirmReset) GaDialog(
            stringResource(R.string.gd_reset), stringResource(R.string.gd_reset_confirm), stringResource(R.string.gd_reset),
            onConfirm = { confirmReset = false; store(if (forGame && data != null) GuardConfig() else null) }, dismiss = stringResource(R.string.gd_cancel), onDismiss = { confirmReset = false },
        )
    }
}

@Composable
private fun <T> Grid(items: List<T>, cols: Int, gap: Dp, cell: @Composable (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
        for (row in items.chunked(cols)) Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            for (it in row) Box(Modifier.weight(1f)) { cell(it) }
            repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun Chip(text: String, on: Boolean, tag: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(if (on) GaColors.Accent else GaColors.Surface2)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp).testTag(tag),
    ) { Text(text, color = if (on) GaColors.OnAccent else GaColors.Ink, fontSize = 13.sp, maxLines = 1) }
}

@Composable
private fun SmallChip(text: String, on: Boolean, tag: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).border(1.dp, if (on) GaColors.Accent else GaOverlay.Edge, RoundedCornerShape(50))
            .background(if (on) GaColors.Accent.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 5.dp).testTag(tag),
    ) { Text(text, color = if (on) GaColors.Accent else GaColors.Muted, fontSize = 12.sp, maxLines = 1) }
}

/**
 * One function (owner 2026-12-03): its own quick-menu icon on the left, name and state in the middle, a complete line
 * padlock on the right (closed and gold = locked, open and grey = normal). The whole card toggles. With the master
 * switch off a ticked function keeps its lock but says the protection is not active.
 */
@Composable
private fun FunctionCard(a: QuickAction, ticked: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    val active = ticked && enabled
    val reduce = LocalGaReduceMotion.current
    fun spec() = if (reduce) snap<Color>() else tween(180)
    val edge by animateColorAsState(when { active -> GaColors.Accent.copy(alpha = 0.75f); ticked -> GaColors.Accent.copy(alpha = 0.25f); else -> Color.Transparent }, spec(), label = "gdEdge")
    val iconInk by animateColorAsState(if (active) GaColors.Accent else if (ticked) GaColors.Muted else GaColors.Ink, spec(), label = "gdIcon")
    val lockInk by animateColorAsState(if (active) GaColors.Accent else if (ticked) GaColors.Muted else GaColors.Faint, spec(), label = "gdLock")
    // D-132-D §2: the state is no longer written under the name (the lock icon, the edge and the icon colour show it);
    // screen readers still hear it: locked / locked but the guard is off / works as usual.
    val state = stringResource(when { active -> R.string.gd_state_locked; ticked -> R.string.gd_state_off; else -> R.string.gd_state_normal })
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).background(GaColors.Tray)
            .border(1.dp, edge, RoundedCornerShape(12.dp))
            .semantics(mergeDescendants = true) { stateDescription = state }
            .clickable(role = Role.Checkbox, onClick = onToggle).padding(horizontal = 14.dp, vertical = 6.dp).testTag("gdItem_${a.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(a.icon, fontSize = 20.sp, color = iconInk, textAlign = TextAlign.Center, modifier = Modifier.width(28.dp))
        Text(stringResource(quickLabel(a)), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink, maxLines = 1,
            modifier = Modifier.padding(start = 12.dp).weight(1f))
        LineLockIcon(locked = ticked, color = lockInk)
    }
}

@Composable
private fun ReservedCard(a: QuickAction) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp)).background(GaColors.Surface).padding(horizontal = 14.dp, vertical = 8.dp).testTag("gdLater_${a.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(a.icon, fontSize = 20.sp, color = GaColors.Faint, textAlign = TextAlign.Center, modifier = Modifier.width(28.dp))
        Column(Modifier.padding(start = 12.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(stringResource(quickLabel(a)), fontSize = 15.sp, color = GaColors.Faint, maxLines = 1)
        }
        Text(stringResource(R.string.gd_reserved), fontSize = 12.sp, color = GaColors.Faint)
    }
}

/** Small shield in the page header: gold with a tick when the guard is on, grey when off. */
@Composable
private fun ShieldMark(on: Boolean) {
    val c = if (on) GaColors.Accent else GaColors.Faint
    Canvas(Modifier.size(24.dp).testTag(if (on) "gdShieldOn" else "gdShieldOff")) {
        val w = size.width; val h = size.height; val sw = 1.8.dp.toPx()
        val s = Path().apply {
            moveTo(w / 2f, h * 0.06f); lineTo(w * 0.88f, h * 0.2f); lineTo(w * 0.84f, h * 0.55f)
            quadraticTo(w * 0.78f, h * 0.82f, w / 2f, h * 0.95f); quadraticTo(w * 0.22f, h * 0.82f, w * 0.16f, h * 0.55f)
            lineTo(w * 0.12f, h * 0.2f); close()
        }
        drawPath(s, c, style = Stroke(sw))
        if (on) {
            val t = Path().apply { moveTo(w * 0.33f, h * 0.5f); lineTo(w * 0.46f, h * 0.63f); lineTo(w * 0.68f, h * 0.37f) }
            drawPath(t, c, style = Stroke(sw, cap = StrokeCap.Round))
        }
    }
}
