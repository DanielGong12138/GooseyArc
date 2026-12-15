// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.designsystem.DialogButton
import xyz.goosegba.arc.core.designsystem.GaBottomSheet
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.designsystem.GaFullScreenLayer
import xyz.goosegba.arc.core.designsystem.GaHintBar
import xyz.goosegba.arc.core.designsystem.SheetAction
import xyz.goosegba.arc.core.designsystem.SliderRow
import xyz.goosegba.arc.core.designsystem.SwitchRow
import xyz.goosegba.arc.core.gamedata.Cheat
import xyz.goosegba.arc.core.gamedata.GameDataStore
import xyz.goosegba.arc.core.gamedata.MemorySearch
import xyz.goosegba.arc.core.gamedata.PrefsStore
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.SettingKeys
import xyz.goosegba.arc.feature.saves.SaveColors
import java.text.SimpleDateFormat
import java.util.Date
import xyz.goosegba.arc.core.data.storage.MediaResult
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.storage.Kind
import java.util.Locale
import kotlin.math.roundToInt

// ---- screenshot (F-RUN-07) --------------------------------------------------------------------------------

/**
 * Saves the current game picture into the unified storage (E0-S, X-STORE-05):
 * `Download/GooseyArc[/_Dev]/Screenshots/<平台>/<名称>_<id>/<名称>_<yyyyMMdd_HHmmss>.png`. With the folder granted it
 * is written through SAF (`.part` first); without a grant Android 10+ writes the same path through MediaStore, and
 * Android 8–9 asks for the grant instead of saving.
 *
 * Content (unchanged since F-RUN-07): the core frame only — no keys, menus or other overlays — every native pixel 3 × 3,
 * NDS top screen over bottom screen. E4-C (D-105): with [filter] set (the player chose "应用当前滤镜" and a filter other
 * than 原始像素 is on) the same 3× picture goes through that filter with its colour, sampling and pattern
 * ([FilterStage.still]); otherwise it is the raw picture as before. E4-D: "应用当前滤镜" also applies the colour
 * adjustment [adjust] (before the filter, as on screen); the raw choice stays the untouched core picture.
 */
suspend fun saveScreenshot(
    frame: Bitmap?, contentId: String, title: String, platform: xyz.goosegba.arc.core.model.Platform,
    filter: DisplayFilter = DisplayFilter.RAW, strength: Float = 1f, screens: Int = 1, adjust: ColorAdjust = ColorAdjust(),
): MediaResult = withContext(Dispatchers.IO) {
    if (frame == null || !StorageHub.initialized) return@withContext MediaResult.Failed(needsGrant = false, noSpace = false)
    val big = if (filter == DisplayFilter.RAW && adjust.neutral) Bitmap.createScaledBitmap(frame, frame.width * SHOT_SCALE, frame.height * SHOT_SCALE, false)
    else FilterStage.still(frame, screens, filter, strength, SHOT_SCALE, adjust)
    val bytes = java.io.ByteArrayOutputStream().also { big.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
    StorageHub.saveMedia(Kind.SCREENSHOTS, StorageHub.refFor(contentId, title, platform), stamp, "png", "image/png", bytes).also { r ->
        // E1-D: the screenshot album indexes it by the game's content id (the file itself stays the player's)
        if (r is MediaResult.Saved) runCatching { xyz.goosegba.arc.core.data.ScreenshotsHub.record(r.path, if (r.publicFolder) "saf" else "mediastore", contentId, platform, r.name, r.size) }
    }
}

/** Screenshot size: native pixels × 3 (both modes, so raw and filtered screenshots of one moment line up). */
const val SHOT_SCALE = 3

// ---- cheats (F-CHT-01 / F-CHT-02, S07-01) ---------------------------------------------------------------------

/**
 * Full-screen cheat page (S07-01). Cheats are stored per game; whether they act depends on the core's
 * CHEATS capability — MockCore has none, so the page says they are saved but not applied yet. Only
 * neutral code formats are offered (automatic, RAW address:value); third-party format names stay out
 * until reviewed (R-07).
 */
@Composable
fun CheatsScreen(
    title: String, data: GameDataStore, coreSupportsCheats: Boolean, onMemorySearch: () -> Unit, onClose: () -> Unit,
    /** D-124 M-5: the format open on this real core (null: MockCore / no cheats; the old free input stays). */
    kind: xyz.goosegba.arc.core.gamedata.CheatLines.Kind? = null,
    /** Result of the last apply per index ([xyz.goosegba.arc.engine.api.CoreResult]). */
    status: Map<Int, Int> = emptyMap(),
    /** The stored list changed: the session sets the core's cheats again. */
    onChanged: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var cheats by remember { mutableStateOf<List<Cheat>>(emptyList()) }
    var version by remember { mutableIntStateOf(0) }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Int?>(null) }
    val real = coreSupportsCheats && kind != null
    fun store(list: List<Cheat>) = scope.launch { withContext(Dispatchers.IO) { data.cheats.save(list) }; version++; onChanged() }
    var hint by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(version) { cheats = withContext(Dispatchers.IO) { data.cheats.list() } }
    val savedMsg = stringResource(if (coreSupportsCheats) R.string.ch_saved else R.string.ch_saved_inactive)
    GaFullScreenLayer(onBack = onClose) {
        Box(Modifier.fillMaxSize().background(GaColors.Bg).testTag("cheatsScreen")) {
            Column(Modifier.fillMaxSize().padding(horizontal = 18.dp).verticalScroll(rememberScrollState())) {
                Box(Modifier.fillMaxWidth().height(64.dp)) {
                    Text(title, fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.align(Alignment.CenterStart))
                    Text(stringResource(R.string.ch_title), fontSize = 21.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink, modifier = Modifier.align(Alignment.Center))
                    Text(
                        stringResource(R.string.ch_back), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = GaColors.OnAccent,
                        modifier = Modifier.align(Alignment.CenterEnd).clip(RoundedCornerShape(22.dp)).background(GaColors.Accent).clickable(onClick = onClose)
                            .padding(horizontal = 18.dp, vertical = 10.dp).testTag("cheatsBack"),
                    )
                }
                WideButton("＋ " + stringResource(R.string.ch_add), primary = true, tag = "cheatsAdd") { adding = true }
                Spacer(Modifier.height(10.dp))
                if (kind != xyz.goosegba.arc.core.gamedata.CheatLines.Kind.NDS_AR) WideButton("⌕ " + stringResource(R.string.pm_memsearch), primary = false, tag = "cheatsSearch", onClick = onMemorySearch)
                if (!coreSupportsCheats) {
                    Text(stringResource(R.string.ch_core_none), fontSize = 13.sp, color = GaColors.Accent, modifier = Modifier.padding(top = 14.dp).testTag("cheatsCoreNote"))
                }
                if (cheats.isEmpty()) {
                    Text(stringResource(R.string.ch_empty), fontSize = 14.sp, color = GaColors.Muted, modifier = Modifier.padding(top = 14.dp))
                }
                cheats.forEachIndexed { i, c ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 4.dp).testTag("cheat$i"), verticalAlignment = Alignment.CenterVertically) {
                        // tap the name / code to edit (D-124 M-5)
                        Column(Modifier.weight(1f).clickable { editing = i }.testTag("cheatEdit$i")) {
                            Text(c.name, fontSize = 15.sp, color = GaColors.Ink)
                            Text(c.code.lines().first() + if (c.code.lines().size > 1) " …" else "", fontSize = 12.sp, color = GaColors.Muted)
                            val r = status[i]
                            if (real && r != null && r != xyz.goosegba.arc.engine.api.CoreResult.OK) {
                                Text(stringResource(R.string.ch_not_applied), fontSize = 12.sp, color = GaColors.Danger, modifier = Modifier.testTag("cheatBad$i"))
                            }
                        }
                        Switch(
                            checked = c.enabled,
                            onCheckedChange = { on -> store(cheats.mapIndexed { j, x -> if (j == i) x.copy(enabled = on) else x }) },
                            colors = SwitchDefaults.colors(checkedTrackColor = GaColors.Accent),
                            modifier = Modifier.testTag("cheatSwitch$i"),
                        )
                        Text("✕", fontSize = 16.sp, color = GaColors.Danger, modifier = Modifier.clickable {
                            store(cheats.filterIndexed { j, _ -> j != i })
                        }.padding(12.dp).testTag("cheatDelete$i"))
                    }
                }
            }
            GaHintBar(hint, { hint = null })
        }
    }
    if (adding) AddCheatDialog(onSave = { c ->
        adding = false
        scope.launch { withContext(Dispatchers.IO) { data.cheats.add(c) }; version++; hint = savedMsg; onChanged() }
    }, onDismiss = { adding = false }, kind = if (real) kind else null)
    editing?.let { i ->
        val c = cheats.getOrNull(i)
        if (c == null) editing = null else AddCheatDialog(
            onSave = { n -> editing = null; store(cheats.mapIndexed { j, x -> if (j == i) n else x }) },
            onDismiss = { editing = null }, initialName = c.name, initialCode = c.code, enabled = c.enabled,
            kind = if (real) kind else null, title = stringResource(R.string.ch_edit),
        )
    }
}

@Composable
private fun WideButton(text: String, primary: Boolean, tag: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(30.dp)
    Box(
        Modifier.fillMaxWidth().height(if (primary) 54.dp else 50.dp).clip(shape).background(if (primary) GaColors.Accent else SaveColors.Button)
            .then(if (primary) Modifier else Modifier.border(1.dp, SaveColors.ButtonEdge, shape)).clickable(onClick = onClick).testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Text(text, fontSize = 16.sp, color = if (primary) GaColors.OnAccent else GaColors.Ink) }
}

@Composable
fun AddCheatDialog(
    onSave: (Cheat) -> Unit, onDismiss: () -> Unit, initialName: String = "", initialCode: String = "", enabled: Boolean = true,
    /** D-124 M-5: a real core's open format: the code is checked line by line and stored in that format. */
    kind: xyz.goosegba.arc.core.gamedata.CheatLines.Kind? = null,
    title: String? = null,
) {
    var name by remember { mutableStateOf(initialName) }
    var code by remember { mutableStateOf(initialCode) }
    var raw by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val needName = stringResource(R.string.ch_need_name)
    val needCode = stringResource(R.string.ch_need_code)
    val badRaw = stringResource(R.string.ch_bad_raw)
    val badLine = stringResource(R.string.ch_bad_line)
    GaDialogFrame(
        title ?: stringResource(R.string.ch_add),
        listOf(
            DialogButton(stringResource(R.string.sv_cancel), onClick = onDismiss),
            DialogButton(stringResource(R.string.ch_save), tag = "cheatSave") {
                val lines = code.lines().map { it.trim() }.filter { it.isNotEmpty() }
                if (kind != null) {
                    val chk = xyz.goosegba.arc.core.gamedata.CheatLines.check(kind, code)
                    error = when {
                        name.isBlank() -> needName
                        chk is xyz.goosegba.arc.core.gamedata.CheatLines.Check.Empty -> needCode
                        chk is xyz.goosegba.arc.core.gamedata.CheatLines.Check.Bad -> badLine.format(chk.line, chk.text)
                        else -> null
                    }
                    if (error == null) onSave(Cheat(name.trim(), kind.name, (chk as xyz.goosegba.arc.core.gamedata.CheatLines.Check.Ok).lines.joinToString("\n"), enabled))
                    return@DialogButton
                }
                error = when {
                    name.isBlank() -> needName
                    lines.isEmpty() -> needCode
                    raw && lines.any { !Regex("^[0-9A-Fa-f]{1,8}:[0-9A-Fa-f]{1,8}$").matches(it) } -> badRaw
                    else -> null
                }
                if (error == null) onSave(Cheat(name.trim(), if (raw) "RAW" else "AUTO", lines.joinToString("\n"), enabled))
            },
        ),
        onDismiss, tag = "addCheat",
    ) {
        if (kind != null) {
            Text(stringResource(when (kind) {
                xyz.goosegba.arc.core.gamedata.CheatLines.Kind.GBA_RAW -> R.string.ch_real_gba_help
                xyz.goosegba.arc.core.gamedata.CheatLines.Kind.NDS_AR -> R.string.ch_real_nds_help
                else -> R.string.ch_real_gb_help
            }),
                fontSize = 12.sp, color = GaColors.Faint, modifier = Modifier.testTag("cheatFormatHelp"))
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip(stringResource(R.string.ch_fmt_auto), !raw) { raw = false }
                Chip(stringResource(R.string.ch_fmt_raw), raw) { raw = true }
            }
        }
        Field(stringResource(R.string.ch_name), name, single = true, tag = "cheatName") { name = it }
        Field(stringResource(R.string.ch_code), code, single = false, tag = "cheatCode") { code = it }
        error?.let { Text(it, fontSize = 13.sp, color = GaColors.Danger, modifier = Modifier.padding(top = 4.dp).testTag("cheatError")) }
    }
}

@Composable
private fun Chip(text: String, on: Boolean, onClick: () -> Unit) {
    Text(
        text, fontSize = 13.sp, color = if (on) GaColors.OnAccent else GaColors.Ink,
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) GaColors.Accent else SaveColors.Button).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

@Composable
private fun Field(label: String, value: String, single: Boolean, tag: String, onChange: (String) -> Unit) {
    Text(label, fontSize = 12.sp, color = GaColors.Muted, modifier = Modifier.padding(top = 10.dp))
    BasicTextField(
        value, onChange, singleLine = single, minLines = if (single) 1 else 3,
        textStyle = TextStyle(fontSize = 16.sp, color = GaColors.Ink), cursorBrush = SolidColor(GaColors.Accent),
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag(tag),
    )
    Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFFC9CED6)))
}

// ---- memory search (F-CHT-03, S07-03 / S07-04) ---------------------------------------------------------------

/** Kept for the running game while the screen lives ("同一款游戏再次打开时保留进度"). */
class MemorySearchState { var search: MemorySearch? = null }

@Composable
fun MemorySearchSheet(state: MemorySearchState, isTestCore: Boolean, platform: Platform, read: suspend () -> ByteArray?, onSaveCheat: (Cheat) -> Unit, onBackToGame: () -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var step by remember { mutableIntStateOf(if (state.search == null) 0 else 2) }
    var width by remember { mutableIntStateOf(8) }
    var input by remember { mutableStateOf("") }
    var hint by remember { mutableStateOf<String?>(null) }
    var version by remember { mutableIntStateOf(0) }
    var pick by remember { mutableStateOf<Pair<Int, Long>?>(null) }
    val outOfRange = stringResource(R.string.ms_out_of_range)
    val readFail = stringResource(R.string.ms_read_failed)
    fun parse(s: String): Long? = s.trim().let { if (it.startsWith("0x", true)) it.drop(2).toLongOrNull(16) else it.toLongOrNull() }
    val actions: List<SheetAction> = when (step) {
        0 -> listOf(8, 16, 32).map { w ->
            SheetAction("", stringResource(R.string.ms_start, w), stringResource(when (w) { 8 -> R.string.ms_8_desc; 16 -> R.string.ms_16_desc; else -> R.string.ms_32_desc }), keepOpen = true, tag = "msWidth$w") { width = w; step = 1 }
        } + SheetAction("▶", stringResource(R.string.ms_back_to_game), null, accent = true, tag = "msBackToGame", onClick = onBackToGame)
        1 -> listOf(
            SheetAction("✓", stringResource(R.string.ms_with_value), null, keepOpen = true, tag = "msStartValue") {
                val v = parse(input)
                val s = MemorySearch(width)
                if (v == null || !s.inRange(v)) { hint = outOfRange; return@SheetAction }
                scope.launch { val m = read(); if (m == null) hint = readFail else { s.start(m, v); state.search = s; step = 2; version++ } }
            },
            SheetAction("?", stringResource(R.string.ms_unknown), null, keepOpen = true, tag = "msStartUnknown") {
                val s = MemorySearch(width)
                scope.launch { val m = read(); if (m == null) hint = readFail else { s.start(m, null); state.search = s; step = 2; version++ } }
            },
        )
        else -> buildList {
            val s = state.search!!
            for ((f, label) in listOf(MemorySearch.Filter.INCREASED to R.string.ms_inc, MemorySearch.Filter.DECREASED to R.string.ms_dec, MemorySearch.Filter.CHANGED to R.string.ms_changed, MemorySearch.Filter.UNCHANGED to R.string.ms_same)) {
                add(SheetAction("·", stringResource(label), null, keepOpen = true, tag = "msF_${f.name}") { scope.launch { read()?.let { s.next(it, f); version++ } ?: run { hint = readFail } } })
            }
            add(SheetAction("=", stringResource(R.string.ms_equals), null, keepOpen = true, tag = "msEquals") {
                val v = parse(input)
                if (v == null || !s.inRange(v)) hint = outOfRange else scope.launch { read()?.let { s.next(it, MemorySearch.Filter.EQUALS, v); version++ } }
            })
            add(SheetAction("▶", stringResource(R.string.ms_back_to_game), null, accent = true, divider = true, tag = "msBackToGame", onClick = onBackToGame))
            add(SheetAction("↺", stringResource(R.string.ms_restart), null, keepOpen = true, tag = "msRestart") { state.search = null; step = 0 })
        }
    }
    GaBottomSheet(stringResource(R.string.pm_memsearch), null, actions, onDismiss, tag = "memSearch", hint = hint, onHintGone = { hint = null }) {
        if (step >= 1) {
            Field(stringResource(R.string.ms_value), input, single = true, tag = "msValue") { input = it }
        }
        if (step == 2) {
            val s = state.search
            if (s != null) {
                @Suppress("UNUSED_EXPRESSION") version
                Text(stringResource(R.string.ms_remaining, s.remaining, s.rounds), fontSize = 13.sp, color = GaColors.Accent, modifier = Modifier.padding(vertical = 8.dp).testTag("msRemaining"))
                for ((off, v) in s.top()) {
                    Text(
                        "0x%06X  →  %d".format(off, v), fontSize = 13.sp, color = GaColors.Ink,
                        modifier = Modifier.fillMaxWidth().clickable { pick = off to v }.padding(vertical = 4.dp),
                    )
                }
                Text(stringResource(R.string.ms_note), fontSize = 12.sp, color = GaColors.Faint, modifier = Modifier.padding(vertical = 6.dp))
            }
        }
    }
    pick?.let { (off, v) ->
        val s = state.search ?: return@let
        val base = if (platform.filterGroup == Platform.GBA) 0x02000000L else 0xC000L
        val code = if (platform.filterGroup == Platform.GBA) MemorySearch.gbaRaw(base, off, v, s.width)
        else MemorySearch.gbGameShark(base.toInt(), off, v, s.width).joinToString("\n")
        AddCheatDialog(onSave = { c -> pick = null; onSaveCheat(c) }, onDismiss = { pick = null }, initialName = "0x%X".format(base + off), initialCode = code, enabled = false)
    }
}

// ---- screen filters (UI_SPEC §9, E4-C / D-105) -----------------------------------------------------------------

/** The ten original display modes with their names (stable ids in [DisplayFilter]). */
val FILTERS: List<Pair<DisplayFilter, Int>> = listOf(
    DisplayFilter.RAW to R.string.ft_raw, DisplayFilter.CLEAR to R.string.ft_clear,
    DisplayFilter.CRISP to R.string.ft_crisp, DisplayFilter.PAPER to R.string.ft_paper,
    DisplayFilter.NIGHT to R.string.ft_night, DisplayFilter.LATTICE to R.string.ft_lattice,
    DisplayFilter.SOFT to R.string.ft_soft, DisplayFilter.CRT to R.string.ft_crt,
    DisplayFilter.PEA to R.string.ft_pea, DisplayFilter.POCKET to R.string.ft_pocket,
)

/**
 * The in-game "画面设置" sheet: E4-A scaling, then the E4-C filter, its own strength (live percentage and live picture
 * through [onPreview]; saved when the finger lifts), how screenshots are saved, and "恢复默认". Filter and strengths
 * belong to [config] (this platform group and orientation, [DisplayConfig.key]); [onSave] stores it.
 */
@Composable
fun FilterSheet(
    onDismiss: () -> Unit, config: DisplayConfig, scaleAreas: ScaleAreas?, onSave: (DisplayPatch) -> Unit,
    onPreview: (DisplayConfig?) -> Unit = {}, shotFiltered: Boolean = false, onShotFiltered: (Boolean) -> Unit = {},
) {
    var dragging by remember { mutableStateOf<Int?>(null) }
    // E4-D: the colour adjustment being dragged (preview only; saved when the finger lifts)
    var adjDrag by remember { mutableStateOf<ColorAdjust?>(null) }
    // the colour preview starts from the config as it is when the finger moves
    val latest by rememberUpdatedState(config)
    val adj = adjDrag ?: config.adj
    val f = config.filter
    val shown = dragging ?: config.strengthOf(f)
    // screen pixels per native pixel of every visible screen, to say when an effect cannot show at the current size
    val factors = scaleAreas?.areas?.map { (_, a) ->
        val fit = DisplayFit.fit(0f, 0f, a.first, a.second, scaleAreas.srcW, scaleAreas.srcH, config.scale, config.maxMultiple)
        if (scaleAreas.srcW > 0) fit.width.toFloat() / scaleAreas.srcW else 0f
    }.orEmpty()
    val visible = factors.isEmpty() || factors.any { FilterMath.visibleAt(f, it) }
    val rec = stringResource(R.string.ft_recommended)
    GaBottomSheet(
        stringResource(R.string.pm_filters), null,
        FILTERS.map { (key, name) ->
            SheetAction(
                if (key == f) "✓" else "", stringResource(name) + if (key.recommended) " · $rec" else "",
                if (key.hasStrength) "${config.strengthOf(key)}%" else null,
                keepOpen = true, tag = "filter_${key.key}",
            ) { dragging = null; onPreview(null); onSave { it.copy(filter = key) } }
        } + SheetAction("＋", stringResource(R.string.ft_import), stringResource(R.string.ft_import_desc), enabled = false, divider = true) {} +
            SheetAction("↺", stringResource(R.string.ft_reset), stringResource(R.string.ft_reset_desc), keepOpen = true, tag = "filterReset") {
                dragging = null; onPreview(null); onSave { it.filtersReset() }
            },
        onDismiss, tag = "filterSheet",
    ) {
        // E4-A: picture scaling first; the filter follows.
        DisplayScaleSection(config, scaleAreas) { c -> onSave { it.copy(scale = c.scale, maxMultiple = c.maxMultiple) } }
        ColorAdjustSection(
            adj, onPreview = { a -> adjDrag = a; onPreview(latest.copy(adj = a)) },
            onSave = { a -> adjDrag = null; onSave { it.copy(adj = a) } },
            onReset = { adjDrag = null; dragging = null; onPreview(null); onSave { it.adjustReset() } },
        )
        Text(stringResource(R.string.ft_shot), fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.padding(top = 6.dp, bottom = 6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
            ShotChip(stringResource(R.string.ft_shot_raw), !shotFiltered, "shotRaw") { onShotFiltered(false) }
            ShotChip(stringResource(R.string.ft_shot_filtered), shotFiltered, "shotFiltered") { onShotFiltered(true) }
        }
        // D-132-C 1.3: the ten filters are this sheet's rows, which GaBottomSheet always puts below the custom content;
        // the "画面滤镜" heading (and the strength of the chosen filter) therefore comes last here, right above them,
        // instead of first with only the colour adjustment under it.
        Text(stringResource(R.string.ft_section), fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.padding(top = 6.dp, bottom = 6.dp).testTag("filterSection"))
        if (f.hasStrength) {
            if (visible) Box(Modifier.testTag("filterStrength")) {
                SliderRow(
                    stringResource(R.string.ft_strength) + " · " + stringResource(FILTERS.first { it.first == f }.second), "$shown%", shown.toFloat(), 0f..100f, 0,
                    { v -> val n = v.toInt(); dragging = n; onPreview(config.withStrength(f, n)) },
                ) { val n = dragging ?: return@SliderRow; dragging = null; onSave { it.withStrength(f, n) } }
            }
            if (!visible) {
                Text(
                    stringResource(if (f == DisplayFilter.CRISP) R.string.ft_no_effect_integer else R.string.ft_no_effect_small),
                    fontSize = 12.sp, color = GaColors.Accent, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp).testTag("filterNoEffect"),
                )
            }
        }
    }
}

/** E4-D (X-DISPLAY-04) sliders in processing order, with their names. */
private val ADJUST_ROWS = listOf(
    AdjustParam.TEMPERATURE to R.string.ca_temperature, AdjustParam.BRIGHTNESS to R.string.ca_brightness,
    AdjustParam.CONTRAST to R.string.ca_contrast, AdjustParam.SATURATION to R.string.ca_saturation, AdjustParam.GAMMA to R.string.ca_gamma,
)

/**
 * "色彩调整" (E4-D): five sliders −100…100 (0 = unchanged; values within ±3 snap to 0 so the neutral point is easy to
 * find) and the 灰阶 switch. Dragging previews through [onPreview] without saving; lifting the finger saves once
 * ([onSave]); "恢复色彩默认" sets everything back to neutral and keeps the filter and scaling.
 */
@Composable
private fun ColorAdjustSection(adj: ColorAdjust, onPreview: (ColorAdjust) -> Unit, onSave: (ColorAdjust) -> Unit, onReset: () -> Unit) {
    var cur by remember { mutableStateOf<ColorAdjust?>(null) }
    val shown = cur ?: adj
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)) {
        Text(stringResource(R.string.ca_section), fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.weight(1f).testTag("adjSection"))
        Text(
            stringResource(R.string.ca_reset), fontSize = 13.sp, color = if (shown.neutral) GaColors.Faint else GaColors.Accent,
            modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable(enabled = !shown.neutral) { cur = null; onReset() }
                .padding(horizontal = 10.dp, vertical = 4.dp).testTag("adjReset"),
        )
    }
    for ((p, name) in ADJUST_ROWS) {
        val v = shown.of(p)
        Box(Modifier.testTag("adj_${p.key}")) {
            SliderRow(
                stringResource(name), if (v > 0) "+$v" else "$v", v.toFloat(), -100f..100f, 0, { x ->
                    val n = x.roundToInt().let { if (kotlin.math.abs(it) <= 3) 0 else it }
                    val a = shown.with(p, n); cur = a; onPreview(a)
                },
                centerMark = true,
                ends = if (p == AdjustParam.TEMPERATURE) stringResource(R.string.ca_cool) to stringResource(R.string.ca_warm) else null,
                hint = if (p == AdjustParam.GAMMA) stringResource(R.string.ca_gamma_hint) else null,
            ) { val a = cur ?: return@SliderRow; cur = null; onSave(a) }
        }
    }
    Box(Modifier.testTag("adjGrey")) {
        SwitchRow(stringResource(R.string.ca_grey), null, shown.grey) { on -> cur = null; onSave(shown.copy(grey = on)) }
    }
}

@Composable
private fun ShotChip(text: String, on: Boolean, tag: String, onClick: () -> Unit) {
    Text(
        text, fontSize = 13.sp, color = if (on) GaColors.OnAccent else GaColors.Ink,
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) GaColors.Accent else SaveColors.Button)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp).testTag(tag),
    )
}

// ---- in-game settings / core info -------------------------------------------------------------------------------

class NdsSettingsRows(val onLayout: () -> Unit, val onAdjust: () -> Unit, val onKeys: () -> Unit, val onStylus: () -> Unit = {})

@Composable
fun InGameSettingsSheet(settings: SettingsStore, coreLine: String, rewindLine: String?, onDismiss: () -> Unit, ndsRows: NdsSettingsRows? = null, onQuickMenu: (() -> Unit)? = null, onQuickSlots: (() -> Unit)? = null, onGuard: (() -> Unit)? = null, onAutoPause: (() -> Unit)? = null, onTimer: (() -> Unit)? = null, onInputDisplay: (() -> Unit)? = null, onPerfDisplay: (() -> Unit)? = null, onRecBadge: (() -> Unit)? = null, onMotion: (() -> Unit)? = null, onStudio: (() -> Unit)? = null, onOpacityPreview: (Int?) -> Unit = {}, onOpacitySave: ((Int) -> Unit)? = null, runtime: GameRuntime? = null, audio: GameAudio? = null, gameVolume: GameVolumeCtl? = null) {
    val scope = rememberCoroutineScope()
    val opacity by settings.int(SettingKeys.opacity).collectAsStateCompat(SettingKeys.opacity.default)
    val diagonal by settings.bool(SettingKeys.diagonal).collectAsStateCompat(false)
    val zones by settings.bool(SettingKeys.showHitZones).collectAsStateCompat(false)
    val rewind by settings.bool(SettingKeys.rewindEnabled).collectAsStateCompat(false)
    val resetConfirm by settings.bool(SettingKeys.resetConfirm).collectAsStateCompat(true)
    val rewindSec by settings.int(SettingKeys.rewindSeconds).collectAsStateCompat(SettingKeys.rewindSeconds.default)
    val powerOption by settings.string(SettingKeys.powerMode).collectAsStateCompat(SettingKeys.powerMode.default)
    var op by remember(opacity) { mutableIntStateOf(opacity) }
    // The keys preview the opacity slider while the finger is down (nothing is written then); the panel closing
    // under the finger drops the preview, so the keys go back to the saved value.
    var opDragging by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { if (opDragging) onOpacityPreview(null) } }
    var rs by remember(rewindSec) { mutableIntStateOf(rewindSec) }
    // NDS_SPEC §8: "画面比例 / 画面模式与大小 / 画质 / 画面位置" become "双屏布局" and "调整双屏"; plus the key layout editor.
    val ndsActions = if (ndsRows == null) emptyList() else listOf(
        SheetAction("▤", stringResource(R.string.pm_nds_layout), null, divider = true, tag = "gsNdsLayout", onClick = ndsRows.onLayout),
        SheetAction("▧", stringResource(R.string.pm_nds_adjust), null, tag = "gsNdsAdjust", onClick = ndsRows.onAdjust),
        SheetAction("✥", stringResource(R.string.pause_layout), null, tag = "gsNdsKeys", onClick = ndsRows.onKeys),
        SheetAction("✎", stringResource(R.string.nds_stylus_title), null, tag = "gsNdsStylus", onClick = ndsRows.onStylus),
    )
    // E3-A: the quick menu's own page (functions, order, position, touch mode), per platform and orientation.
    val quick = if (onQuickMenu == null) emptyList() else listOf(
        SheetAction("◎", stringResource(R.string.qms_entry), null, divider = ndsActions.isEmpty(), tag = "gsQuickMenu", onClick = onQuickMenu),
    ) + if (onQuickSlots == null) emptyList() else listOf(
        // E3-B: quick save / quick load slots, confirmation and the progress kept before a load.
        SheetAction("⇅", stringResource(R.string.qs_entry), null, divider = ndsActions.isEmpty() && onQuickMenu == null, tag = "gsQuickSlots", onClick = onQuickSlots),
    ) + if (onGuard == null) emptyList() else listOf(
        // E3-C: anti-mis-touch (locks of quick functions; separate from the save vault)
        SheetAction("⛨", stringResource(R.string.gd_entry), null, divider = ndsActions.isEmpty() && onQuickMenu == null && onQuickSlots == null, tag = "gsGuard", onClick = onGuard),
    ) + if (onAutoPause == null) emptyList() else listOf(
        // E3-D: auto pause (conditions, resume mode, hints, current reasons)
        SheetAction("‖", stringResource(R.string.ap_entry), null, divider = ndsActions.isEmpty() && onQuickMenu == null && onQuickSlots == null && onGuard == null, tag = "gsAutoPause", onClick = onAutoPause),
    ) + if (onTimer == null) emptyList() else listOf(
        // E3-E: timed pause and continuous-play reminder
        SheetAction("◷", stringResource(R.string.tm_entry), null, divider = ndsActions.isEmpty() && onQuickMenu == null && onQuickSlots == null && onGuard == null && onAutoPause == null, tag = "gsTimer", onClick = onTimer),
    ) + if (onInputDisplay == null) emptyList() else listOf(
        // E3-H: live input display (physical / mapped / final core input)
        SheetAction("⌖", stringResource(R.string.id_entry), null, divider = ndsActions.isEmpty() && onQuickMenu == null && onQuickSlots == null && onGuard == null && onAutoPause == null && onTimer == null, tag = "gsInputDisplay", onClick = onInputDisplay),
    ) + if (onPerfDisplay == null) emptyList() else listOf(
        // E5-A: live performance display (measured frame rates, speed, CPU, memory)
        SheetAction("▤", stringResource(R.string.pf_entry), null, divider = ndsActions.isEmpty() && onQuickMenu == null && onQuickSlots == null && onGuard == null && onAutoPause == null && onTimer == null && onInputDisplay == null, tag = "gsPerfDisplay", onClick = onPerfDisplay),
    ) + if (onRecBadge == null) emptyList() else listOf(
        // P6 §7.2: where the recording badge sits, its size and opacity
        SheetAction("●", stringResource(R.string.rb_entry), null, tag = "gsRecBadge", onClick = onRecBadge),
    ) + if (onMotion == null) emptyList() else listOf(
        // Phase 6 MOTION (X-MOTION-01 / 05): tilt control mode, calibration, angles, glass ball and its sound
        SheetAction("◉", stringResource(R.string.mt_entry), null, tag = "gsMotion", onClick = onMotion),
    ) + if (onStudio == null) emptyList() else listOf(
        // Phase 6 STUDIO (X-STUDIO-01..06): skins, stickers and materials
        SheetAction("✦", stringResource(R.string.sd_title), null, tag = "gsStudio", onClick = onStudio),
    )
    GaBottomSheet(stringResource(R.string.gs_title), null, ndsActions + quick, onDismiss, tag = "gameSettings") {
        SliderRow(stringResource(R.string.gs_opacity), "$op%", op.toFloat(), 15f..100f, 0, { op = it.toInt(); opDragging = true; onOpacityPreview(op) }) {
            opDragging = false
            when {
                op == opacity -> onOpacityPreview(null)
                onOpacitySave != null -> onOpacitySave(op)
                else -> { val v = op; scope.launch { settings.setInt(SettingKeys.opacity, v) } }
            }
        }
        VibrationRows(settings) // P6 (X-AUDIO-03): game keys, function keys, strength, device support
        SwitchRow(stringResource(R.string.gs_diagonal), null, diagonal) { v -> scope.launch { settings.setBool(SettingKeys.diagonal, v) } }
        SwitchRow(stringResource(R.string.gs_zones), null, zones) { v -> scope.launch { settings.setBool(SettingKeys.showHitZones, v) } }
        SwitchRow(stringResource(R.string.gs_rewind), rewindLine, rewind) { v -> scope.launch { settings.setBool(SettingKeys.rewindEnabled, v) } }
        SliderRow(stringResource(R.string.gs_rewind_seconds), stringResource(R.string.unit_seconds, rs), rs.toFloat(), 1f..30f, 28, { rs = it.toInt() }) { scope.launch { settings.setInt(SettingKeys.rewindSeconds, rs) } }
        SwitchRow(stringResource(R.string.s_reset_confirm), null, resetConfirm) { v -> scope.launch { settings.setBool(SettingKeys.resetConfirm, v) } }
        // E5-B (X-PERF-02): performance mode, global, applies at once
        PowerModeRows(PowerMode.fromString(powerOption), runtime) { m -> scope.launch { settings.setString(SettingKeys.powerMode, m.option) } }
        // E5-C (X-AUDIO-01 / 02): volume, mute, fast-forward sound and the output's live state
        AudioRows(settings, audio, testCore = runtime?.info?.isTestCore == true, game = gameVolume)
        Box(Modifier.padding(vertical = 6.dp).fillMaxWidth().height(1.dp).background(Color(0xFF333B45)))
        Text(stringResource(R.string.gs_core), fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.padding(horizontal = 12.dp))
        Text(coreLine, fontSize = 13.sp, color = GaColors.Ink, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp).testTag("coreInfo"))
    }
}

@Composable
private fun <T> kotlinx.coroutines.flow.Flow<T>.collectAsStateCompat(initial: T) = androidx.compose.runtime.produceState(initial, this) { collect { value = it } }
