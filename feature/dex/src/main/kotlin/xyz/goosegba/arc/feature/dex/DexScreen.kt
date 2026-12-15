// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.dex

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import kotlinx.coroutines.launch
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.Wordmark
import xyz.goosegba.arc.core.i18n.R

/*
 * GooseyArc Dex (DEX-001 … DEX-008, docs/dex/DEX_REQUIREMENTS.md): an independent module with its own
 * route, opened from the library's fixed "图鉴" button. Until the owner and a lawyer confirm the scope
 * of the data licence (PokéAPI enquiry pending), it uses only invented test data: no network access,
 * no downloads, no official data or images, no internet permission.
 */

/** One entry as the toolbox shows it. Fields are deliberately generic; the real schema waits for the licence decision. */
data class DexEntry(val number: Int, val name: String, val kinds: List<String>, val note: String)

/** Where entries come from. An online or bundled source needs the owner's approval (DEX-006). */
interface DexSource {
    val isTestData: Boolean
    fun entries(): List<DexEntry>
}

enum class ControllerTool { PAD_TEST, STICK_CAL }

private enum class DexPage { HOME, LIST, PAD_TEST, STICK_CAL, ROM_CHECK, CALC, FORMULA, MATRIX, STOPWATCH, COUNTDOWN, TIME_LOG, ASSIST }

/**
 * E6-A: "图鉴与工具箱". [onLink] opens a page outside the toolbox (null inside a game: those tools are shown but not
 * opened there, so the held game is never left from here).
 */
@Composable
fun DexScreen(onDone: () -> Unit, source: DexSource? = null, onLink: ((ToolLink) -> Unit)? = null, settings: xyz.goosegba.arc.core.datastore.SettingsStore? = null,
    /** E6-D: saves a ROM check report to Reports/; returns where it went, or null when it could not be saved (not offered inside a game). */
    exportReport: (suspend (String, String) -> String?)? = null,
    controllerTool: ControllerTool? = null,
    /** Phase 7 (E7): the screen text assist page, supplied by the held game (null in the library: the tool is not opened). */
    assist: (@Composable (onBack: () -> Unit, onDone: () -> Unit) -> Unit)? = null,
) {
    var page by remember(controllerTool) {
        mutableStateOf(when (controllerTool) {
            ControllerTool.PAD_TEST -> DexPage.PAD_TEST
            ControllerTool.STICK_CAL -> DexPage.STICK_CAL
            null -> DexPage.HOME
        })
    }
    fun back() { if (controllerTool == null) page = DexPage.HOME else onDone() }
    BackHandler(enabled = page != DexPage.HOME) { back() }
    val pad = if (page == DexPage.PAD_TEST || page == DexPage.STICK_CAL) PadTestState() else null
    // E6-C: calibration (saved at once; global)
    val calText = settings?.let { s -> androidx.compose.runtime.remember(s) { s.text(xyz.goosegba.arc.core.model.StickCalibration.KEY) }.collectAsState(initial = null).value }
    val cal = xyz.goosegba.arc.core.model.StickCalibration.fromJson(calText)
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val sampler = remember { CalSampler() }
    var calMessage by remember { mutableStateOf<String?>(null) }
    val refused = stringResource(R.string.sc_center_refused)
    val (romSt, romPick) = rememberRomCheck()
    val romLabels = romCheckLabels()
    // D-133 RC-01: leaving the ROM check page (another tool or the tool list) ends a running check: the read stops and
    // the page shows "cancelled" when opened again, never a result that arrived after the player left
    androidx.compose.runtime.LaunchedEffect(page) { if (page != DexPage.ROM_CHECK && romSt.running) { romSt.cancel() } }
    // E6-E: page state lives as long as the toolbox (rotation is handled by the activity); timers also persist to files/toolbox
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val calcSt = remember { CalcState() }
    val fxSt = remember { FormulaState(ctx) }
    val mxSt = remember { MatrixState(ctx) }
    val tSt = remember { TimerState(ctx) }
    // a finished countdown stops redrawing (re-read on each recomposition, so the frame loop ends at 0)
    val timing = (page == DexPage.STOPWATCH && tSt.sw.running) || (page == DexPage.COUNTDOWN && tSt.cd.running && !tSt.cd.finished(android.os.SystemClock.elapsedRealtime()))
    val now = rememberNow(timing)
    // Phase 7: the assist page draws its own frame (it scrolls a picture and holds the speech engine, not lazy items)
    if (page == DexPage.ASSIST && assist != null) assist({ page = DexPage.HOME }, onDone) else DexScaffold(
        title = stringResource(when (page) { DexPage.HOME -> R.string.tk_title; DexPage.LIST -> R.string.dex_list; DexPage.PAD_TEST -> R.string.tk_pad_test; DexPage.STICK_CAL -> R.string.tk_stick_cal; DexPage.ROM_CHECK -> R.string.tk_rom_check
            DexPage.CALC -> R.string.tk_calc; DexPage.FORMULA -> R.string.tk_formula; DexPage.MATRIX -> R.string.tk_matrix
            DexPage.STOPWATCH -> R.string.tk_stopwatch; DexPage.COUNTDOWN -> R.string.tk_countdown; DexPage.TIME_LOG -> R.string.tk_time_log
            DexPage.ASSIST -> R.string.tk_assist }),
        onBack = if (page == DexPage.HOME) null else ({ back() }),
        onDone = onDone,
    ) {
        when (page) {
            DexPage.HOME -> {
                val fromGame = onLink == null
                for (g in ToolkitCatalog.groups) {
                    if (g.id == "dex" && source == null) continue
                    item(key = "g_" + g.id) { GroupTitle(stringResource(g.title), "toolGroup_" + g.id) }
                    if (g.id == "dex" && source?.isTestData == true) item(key = "dexNotice") { Notice(stringResource(R.string.dex_test_notice)) }
                    for (it in g.items) item(key = it.id) {
                        val usable = ToolkitCatalog.usable(it, fromGame, inGamePages = assist != null)
                        // D-132-A: a usable tool shows its name alone; a line appears only to say why it cannot be opened here
                        val desc = when {
                            usable -> null
                            it.state == ToolState.OPEN -> stringResource(R.string.tk_outside_game)
                            else -> it.desc?.let { id -> stringResource(id) }
                        }
                        // the dex list keeps its old tag (dexToolList) for the existing tests
                        Tool(it.icon, stringResource(it.title), desc, if (it.id == "dexList") "dexToolList" else it.tag, enabled = usable) {
                            when {
                                it.page == ToolPage.DEX_LIST -> page = DexPage.LIST
                                it.page == ToolPage.PAD_TEST -> page = DexPage.PAD_TEST
                                it.page == ToolPage.ROM_CHECK -> page = DexPage.ROM_CHECK
                                it.page == ToolPage.CALC -> page = DexPage.CALC
                                it.page == ToolPage.FORMULA -> page = DexPage.FORMULA
                                it.page == ToolPage.MATRIX -> page = DexPage.MATRIX
                                it.page == ToolPage.STOPWATCH -> page = DexPage.STOPWATCH
                                it.page == ToolPage.COUNTDOWN -> page = DexPage.COUNTDOWN
                                it.page == ToolPage.TIME_LOG -> page = DexPage.TIME_LOG
                                it.page == ToolPage.ASSIST -> page = DexPage.ASSIST
                                it.page == ToolPage.STICK_CAL -> { calMessage = null; page = DexPage.STICK_CAL }
                                it.link != null -> onLink?.invoke(it.link)
                            }
                        }
                    }
                }
            }
            DexPage.PAD_TEST -> pad?.let { (tester, v) -> padTestItems(tester, v, settings) }
            DexPage.CALC -> calcItems(calcSt)
            DexPage.FORMULA -> formulaItems(fxSt, ctx)
            DexPage.MATRIX -> matrixItems(mxSt, ctx)
            DexPage.STOPWATCH -> stopwatchItems(tSt, now)
            DexPage.COUNTDOWN -> countdownItems(tSt, now)
            DexPage.TIME_LOG -> timeLogItems(tSt)
            DexPage.ASSIST -> Unit // drawn above (assist != null); without it the tool is never opened
            DexPage.ROM_CHECK -> romCheckItems(romSt, romPick, exportReport?.let { ex -> { n: String, t: String -> scope.launch { romSt.saved = ex(n, t) ?: "" } } }, romLabels)
            DexPage.STICK_CAL -> pad?.let { (tester, _) ->
                stickCalItems(tester, cal, sampler, onChange = { c -> calMessage = null; settings?.let { s -> scope.launch { s.setText(xyz.goosegba.arc.core.model.StickCalibration.KEY, if (c.isDefault) null else c.toJson()) } } },
                    onCenterRefused = { calMessage = refused }, message = calMessage)
            }
            DexPage.LIST -> items(source?.entries().orEmpty()) { e ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(GaColors.Surface).padding(14.dp).testTag("dexEntry${e.number}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("No.%03d".format(e.number), fontSize = 13.sp, color = GaColors.Faint, modifier = Modifier.widthIn(min = 64.dp))
                    Column(Modifier.weight(1f)) {
                        Text(e.name, fontSize = 15.sp, color = GaColors.Ink)
                        Text(e.kinds.joinToString(" · ") + " · " + e.note, fontSize = 12.sp, color = GaColors.Muted)
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupTitle(text: String, tag: String) {
    Text(text, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = GaColors.Muted, modifier = Modifier.padding(start = 4.dp, top = 6.dp).testTag(tag))
}

@Composable
private fun Notice(text: String) {
    Text(
        text, fontSize = 13.sp, color = GaColors.Accent,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(GaColors.Surface).padding(12.dp).testTag("dexNotice"),
    )
}

@Composable
private fun Tool(icon: String, title: String, desc: String?, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(GaColors.Surface)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = 64.dp).padding(horizontal = 14.dp, vertical = 10.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(icon, fontSize = 20.sp, color = if (enabled) GaColors.Accent else GaColors.Faint, modifier = Modifier.widthIn(min = 36.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = if (enabled) GaColors.Ink else GaColors.Muted)
            if (desc != null) Text(desc, fontSize = 12.sp, color = GaColors.Muted)
        }
        if (enabled) Text("›", fontSize = 20.sp, color = GaColors.Muted)
    }
}

/** Same frame as the settings pages: rounded surface top bar with "‹ 返回" / brand + title / "完成". */
@Composable
private fun DexScaffold(title: String, onBack: (() -> Unit)?, onDone: () -> Unit, content: LazyListScope.() -> Unit) {
    Box(Modifier.fillMaxSize().background(GaColors.Bg).windowInsetsPadding(WindowInsets.safeDrawing).testTag("dexScreen"), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(18.dp)).background(GaColors.Surface).padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onBack != null) Text(stringResource(R.string.lib_back), color = GaColors.Ink, modifier = Modifier.clickable(onClick = onBack).padding(horizontal = 10.dp, vertical = 14.dp))
                    Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        Wordmark(64.dp, tint = GaColors.Faint)
                        Text(title, style = MaterialTheme.typography.headlineSmall, color = GaColors.Ink)
                    }
                    Box(
                        Modifier.clip(RoundedCornerShape(12.dp)).background(GaColors.Bg).clickable(onClick = onDone)
                            .heightIn(min = 44.dp).padding(horizontal = 18.dp, vertical = 12.dp).testTag("dexDone"),
                    ) { Text(stringResource(R.string.set_done), color = GaColors.Ink, fontWeight = FontWeight.Bold) }
                }
            }
            content()
            item { Spacer(Modifier.size(24.dp)) }
        }
    }
}
