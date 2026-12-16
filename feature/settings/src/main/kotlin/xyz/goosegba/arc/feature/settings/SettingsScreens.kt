// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.settings

import xyz.goosegba.arc.core.designsystem.ReleaseDot
import xyz.goosegba.arc.core.designsystem.LocalReleaseNotice
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.os.LocaleListCompat
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.designsystem.Divider
import xyz.goosegba.arc.core.designsystem.GaBottomSheet
import xyz.goosegba.arc.core.designsystem.Wordmark
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.SettingRow
import xyz.goosegba.arc.core.designsystem.SheetAction
import xyz.goosegba.arc.core.designsystem.SliderRow
import xyz.goosegba.arc.core.designsystem.SwitchRow
import xyz.goosegba.arc.core.designsystem.TrayCard
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Languages
import xyz.goosegba.arc.core.model.NdsRecLayout
import xyz.goosegba.arc.core.model.RecLayout
import xyz.goosegba.arc.core.model.SettingDef
import xyz.goosegba.arc.core.model.SettingKeys

/** One catalogue for phones, split windows and tablets. Only room for two readable panes enables the rail. */
@Composable
fun SettingsHomeScreen(
    store: SettingsStore, playChannel: Boolean, onDone: () -> Unit,
    onOpenPage: (SettingsPage) -> Unit, onLink: (String) -> Unit, devTools: Boolean = false,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    val prefs by store.prefs.collectAsState(initial = emptyPreferences())
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val results = rememberLazyListState()
    val clear = { query = ""; selected = null }
    BackHandler(query.isNotBlank() || selected != null) { clear() }
    BoxWithConstraints(Modifier.fillMaxSize().background(GaColors.Bg).windowInsetsPadding(WindowInsets.safeDrawing)) {
        val wide = maxWidth >= 840.dp && maxHeight >= 440.dp && query.isBlank()
        val detail = selected ?: SettingsPage.DISPLAY
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.Center) {
            if (wide || selected == null) {
                Column(if (wide) Modifier.width(344.dp) else Modifier.widthIn(max = 680.dp).fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Wordmark(70.dp, tint = GaColors.Faint)
                            Text(stringResource(R.string.set_title), style = MaterialTheme.typography.headlineSmall, color = GaColors.Ink)
                        }
                        Text(stringResource(R.string.set_done), color = GaColors.Accent, fontWeight = FontWeight.Bold,
                            modifier = Modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = onDone).heightIn(min = 48.dp).padding(14.dp))
                    }
                    Box(Modifier.padding(horizontal = 14.dp)) {
                        SearchField(query) {
                            query = it
                            if (it.isNotBlank()) selected = null
                            if (it.isNotBlank()) scope.launch { results.scrollToItem(0) }
                        }
                    }
                    LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 14.dp).testTag("settingsList"),
                        state = if (query.isBlank()) list else results, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item { Spacer(Modifier.size(1.dp)) }
                        if (query.isNotBlank()) {
                            item { SearchResults(store, query, playChannel, onLink, devTools) }
                        } else {
                            SettingsCatalogUi.groups.forEach { (heading, pages) ->
                                item(key = heading) {
                                    TrayCard(title = stringResource(heading)) {
                                        pages.forEachIndexed { i, page ->
                                            if (i > 0) Divider()
                                            val active = wide && detail == page
                                            val status = when (page) {
                                                SettingsPage.LANGUAGE -> choiceLabel(SettingKeys.lang, store.read(prefs, SettingKeys.lang) as String)
                                                SettingsPage.AUDIO -> if (store.read(prefs, SettingKeys.muted) as Boolean) stringResource(R.string.au_mute) else "${store.read(prefs, SettingKeys.volume)}%"
                                                SettingsPage.SPEED -> if (store.read(prefs, SettingKeys.rewindEnabled) as Boolean) stringResource(R.string.unit_seconds, store.read(prefs, SettingKeys.rewindSeconds) as Int) else ""
                                                SettingsPage.ADVANCED -> choiceLabel(SettingKeys.powerMode, store.read(prefs, SettingKeys.powerMode) as String)
                                                else -> ""
                                            }
                                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                                .background(if (active) GaColors.Accent.copy(alpha = .10f) else Color.Transparent)
                                                .clickable {
                                                    when {
                                                        page == SettingsPage.MOTION -> onLink(SettingsCatalogUi.TARGET_MOTION)
                                                        wide -> selected = page
                                                        else -> onOpenPage(page)
                                                    }
                                                }.semantics { if (wide) this.selected = active }.testTag("category_${page.name}").heightIn(min = 52.dp).padding(horizontal = 8.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically) {
                                                Box(Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(GaColors.Bg), contentAlignment = Alignment.Center) {
                                                    Text(page.mark(), modifier = Modifier.clearAndSetSemantics { }, color = GaColors.Accent, fontSize = 18.sp)
                                                }
                                                Text(stringResource(page.title), color = if (active) GaColors.Accent else GaColors.Ink,
                                                    modifier = Modifier.weight(1f).padding(horizontal = 10.dp), fontWeight = FontWeight.Medium)
                                                if (status.isNotEmpty()) Text(status, color = GaColors.Muted, fontSize = 12.sp,
                                                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 92.dp))
                                                if (page == SettingsPage.ABOUT) ReleaseDot { }
                                                Text("›", fontSize = 19.sp, color = GaColors.Muted, modifier = Modifier.padding(start = 6.dp).clearAndSetSemantics { })
                                            }
                                            if (page == SettingsPage.AUDIO) SwitchRow(stringResource(R.string.ui_sound), null,
                                                !(store.read(prefs, SettingKeys.muted) as Boolean)) { enabled ->
                                                scope.launch { store.setBool(SettingKeys.muted, !enabled) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        item { Spacer(Modifier.size(20.dp)) }
                    }
                }
            }
            if (wide || selected != null) {
                Box(Modifier.weight(1f).fillMaxSize()) {
                    key(detail) {
                        if (wide) LazyColumn(Modifier.fillMaxSize().padding(horizontal = 18.dp).testTag("settingsDetail"),
                            verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            item { Text(stringResource(detail.title), color = GaColors.Ink, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 24.dp)) }
                            item { TrayCard { RowsBlock(store, SettingsCatalogUi.rows(detail, playChannel, devTools), onLink) } }
                            item { Spacer(Modifier.size(24.dp)) }
                        } else SettingsSubScreen(store, detail, playChannel, clear, onDone, onLink, devTools)
                    }
                }
            }
        }
    }
}

private fun SettingsPage.mark() = when (this) {
    SettingsPage.DISPLAY -> "▣"
    SettingsPage.LANGUAGE -> "文"
    SettingsPage.AUDIO -> "♪"
    SettingsPage.VIBRATION -> "≈"
    SettingsPage.STUDIO -> "✎"
    SettingsPage.MOTION -> "◉"
    SettingsPage.INPUT -> "✚"
    SettingsPage.SPEED -> "»"
    SettingsPage.APP -> "▤"
    SettingsPage.RECORD -> "▶"
    SettingsPage.ADVANCED -> "▥"
    SettingsPage.HELP -> "?"
    SettingsPage.ABOUT -> "i"
}

/** Sub-page (F-SET-03). */
@Composable
fun SettingsSubScreen(store: SettingsStore, page: SettingsPage, playChannel: Boolean, onBack: () -> Unit, onDone: () -> Unit, onLink: (String) -> Unit, devTools: Boolean = false) {
    SettingsScaffold(title = stringResource(page.title), onBack = onBack, onDone = onDone) {
        // F-SET-03: first card title equals page title → not repeated.
        item { TrayCard { RowsBlock(store, SettingsCatalogUi.rows(page, playChannel, devTools), onLink) } }
    }
}

@Composable
private fun SettingsScaffold(title: String, onBack: (() -> Unit)?, onDone: () -> Unit, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Box(Modifier.fillMaxSize().background(GaColors.Bg).windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 14.dp).testTag("settingsList"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(18.dp)).background(GaColors.Surface).padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onBack != null) Text(stringResource(R.string.lib_back), color = GaColors.Ink, modifier = Modifier.clickable(onClick = onBack).padding(horizontal = 10.dp, vertical = 14.dp))
                    Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        Wordmark(64.dp, tint = GaColors.Faint) // brand wordmark vector (D-036)
                        Text(title, style = MaterialTheme.typography.headlineSmall, color = GaColors.Ink)
                    }
                    Box(
                        Modifier.clip(RoundedCornerShape(12.dp)).background(GaColors.Bg).clickable(onClick = onDone)
                            .heightIn(min = 44.dp).padding(horizontal = 18.dp, vertical = 12.dp),
                    ) { Text(stringResource(R.string.set_done), color = GaColors.Ink, fontWeight = FontWeight.Bold) }
                }
            }
            content()
            item { Spacer(Modifier.size(24.dp)) }
        }
    }
}

@Composable
private fun SearchField(text: String, onChange: (String) -> Unit) {
    // the search mark sits outside the text field and the hint is drawn inside it (decorationBox), so the cursor starts
    // where the typed text and the hint start - before, the cursor stood on top of the mark (owner feedback 2026-12-11)
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(GaColors.Surface).border(1.dp, GaColors.Line, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("⌕", color = GaColors.Faint, fontSize = 15.sp, modifier = Modifier.padding(end = 8.dp))
        // the enter key searches and closes the keyboard: in landscape the keyboard covers every result (owner phone)
        val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
        val focus = androidx.compose.ui.platform.LocalFocusManager.current
        BasicTextField(text, onChange, singleLine = true, textStyle = TextStyle(color = GaColors.Ink, fontSize = 13.sp), cursorBrush = SolidColor(GaColors.Accent),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { keyboard?.hide(); focus.clearFocus() }),
            modifier = Modifier.weight(1f).testTag("settingsSearch"),
            decorationBox = { inner -> Box(contentAlignment = Alignment.CenterStart) { if (text.isEmpty()) Text(stringResource(R.string.set_search_hint), color = GaColors.Faint, fontSize = 13.sp); inner() } })
    }
}

@Composable
private fun SearchResults(store: SettingsStore, query: String, playChannel: Boolean, onLink: (String) -> Unit, devTools: Boolean) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val needle = query.trim().lowercase()
    var any = false
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (p in SettingsPage.entries) {
            // the title, the shown value and the row's hidden search keywords are searched (e.g. "陀螺仪" finds motion control)
            val available = SettingsCatalogUi.rows(p, playChannel, devTools)
            val matches = available.filter { r ->
                val extra = when (r) { is Row.Info -> ctx.getString(r.value); is Row.Text -> r.text; else -> "" }
                val keys = r.keys?.let { ctx.getString(it) } ?: ""
                (ctx.getString(p.title) + " " + ctx.getString(r.title) + " " + extra + " " + keys).lowercase().contains(needle)
            }
            if (matches.isEmpty()) continue // cards without matches are hidden (F-SET-02)
            any = true
            // A hidden dependent control is discoverable through its parent switch.
            val reveal: List<SettingDef> = matches.mapNotNull { match ->
                when ((match as? Row.Setting)?.def) {
                    SettingKeys.quiet -> SettingKeys.normalAudio
                    SettingKeys.rewindSeconds -> SettingKeys.rewindEnabled
                    else -> null
                }
            }
            val filtered = available.filter { it in matches || (it is Row.Setting && it.def in reveal) }
            TrayCard(title = stringResource(p.title)) { RowsBlock(store, filtered, onLink) }
        }
        if (!any) Text(stringResource(R.string.set_no_result), color = GaColors.Muted, modifier = Modifier.padding(12.dp))
    }
}

@Composable
private fun RowsBlock(store: SettingsStore, rows: List<Row>, onLink: (String) -> Unit) {
    val prefs by store.prefs.collectAsState(initial = emptyPreferences())
    val scope = rememberCoroutineScope()
    val dragging = remember { mutableStateMapOf<String, Float>() }
    val hostView = androidx.compose.ui.platform.LocalView.current
    val motor = remember(hostView) { xyz.goosegba.arc.core.designsystem.Feedback.of(hostView.context) }
    var choiceFor by remember { mutableStateOf<Pair<Int, SettingDef.Choice>?>(null) }
    var mapping by remember { mutableStateOf(false) }
    val notWired = stringResource(R.string.set_not_wired)
    var reference by rememberSaveable { mutableStateOf("GBA") }

    val preview = RecordingPreview(reference, store.read(prefs, SettingKeys.recFps).toString().toIntOrNull() ?: 30,
        NdsRecLayout.of(store.read(prefs, SettingKeys.recNdsLayout) as String))
    val visible = rows.filter { row ->
        when ((row as? Row.Setting)?.def) {
            SettingKeys.rewindSeconds -> store.read(prefs, SettingKeys.rewindEnabled) as Boolean
            SettingKeys.quiet -> !(store.read(prefs, SettingKeys.normalAudio) as Boolean)
            else -> true
        }
    }
    visible.forEachIndexed { i, row ->
        if (i > 0) Divider()
        if ((row as? Row.Setting)?.def == SettingKeys.recScale) {
            Text(stringResource(R.string.ui_record_reference), color = GaColors.Muted, fontSize = 13.sp, modifier = Modifier.padding(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (name in listOf("GB / GBC", "GBA", "NDS")) Box(
                    Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(if (reference == name) GaColors.Accent else GaColors.Bg)
                        .clickable { reference = name }.semantics { this.selected = reference == name }.heightIn(min = 48.dp), contentAlignment = Alignment.Center,
                ) { Text(name, color = if (reference == name) GaColors.Bg else GaColors.Ink, fontSize = 13.sp) }
            }
        }
        when (row) {
            // an explanation goes under the title: as a right-hand value a long note squeezed the title to one
            // character per line ("声音" / "录像" on the recording page, owner screenshot 2026-12-11)
            is Row.Info -> SettingRow(stringResource(row.title), stringResource(row.value))
            is Row.Text -> SettingRow(stringResource(row.title), null, row.text)
            is Row.Link -> if (row.target == SettingsCatalogUi.TARGET_DSI_FILES) {
                DsiFiles()
            } else if (row.target == SettingsCatalogUi.TARGET_UPDATES) {
                ReleaseDot { SettingRow(stringResource(row.title), value = LocalReleaseNotice.current.status, onClick = { onLink(row.target) }) }
            } else if (row.target == SettingsCatalogUi.TARGET_ABOUT) {
                SettingRow(stringResource(row.title), value = LocalReleaseNotice.current.version, onClick = { onLink(row.target) })
            } else SettingRow(stringResource(row.title), onClick = { if (row.target == SettingsCatalogUi.TARGET_PAD_MAPPING) mapping = true else onLink(row.target) })
            is Row.Setting -> when (val d = row.def) {
                is SettingDef.Toggle -> {
                    val enabled = store.read(prefs, d) as Boolean
                    val hint = when {
                        d == SettingKeys.vibrate -> xyz.goosegba.arc.core.designsystem.hapticHint(enabled)
                        d.wired || d == SettingKeys.rewindEnabled -> null
                        else -> notWired
                    }
                    SwitchRow(stringResource(row.title), hint, enabled) { v -> scope.launch {
                        store.setBool(d, v)
                        if (v && d == SettingKeys.vibrate) motor?.pulse(store.read(prefs, SettingKeys.vibrateLevel) as Int)
                    } }
                }
                is SettingDef.Range -> {
                    val stored = (store.read(prefs, d) as Int).toFloat()
                    val shown = dragging[d.key] ?: stored
                    val label = if (d == SettingKeys.quiet && shown.toInt() == d.max) stringResource(R.string.s_quiet_never) else if (d.unit == "s") stringResource(R.string.unit_seconds, shown.toInt()) else "${shown.toInt()}${d.unit}" // D-133 UI-D18: seconds in the UI language
                    SliderRow(
                        stringResource(row.title), label, shown, d.min.toFloat()..d.max.toFloat(), if ((d.max - d.min) / d.step > 20) 0 else (d.max - d.min) / d.step - 1,
                        onChange = { dragging[d.key] = it },
                        onFinished = { val v = dragging.remove(d.key) ?: stored; scope.launch { store.setInt(d, v.toInt()) } },
                    )
                }
                is SettingDef.Choice -> {
                    val v = store.read(prefs, d) as String
                    SettingRow(stringResource(row.title), if (d.wired) null else notWired, choiceLabel(d, v, preview), onClick = { choiceFor = row.title to d })
                }
            }
        }
    }
    if (motor != null && visible.any { it is Row.Setting && it.def == SettingKeys.vibrateLevel }) {
        SettingRow(stringResource(R.string.feedback_test), onClick = { motor.pulse(store.read(prefs, SettingKeys.vibrateLevel) as Int) })
    }
    if (mapping) PadMappingDialog(store, onDismiss = { mapping = false })
    choiceFor?.let { (title, d) ->
        val current = store.read(prefs, d) as String
        GaBottomSheet(stringResource(title), null, d.options.filter { preview.offers(d, it) }.map { o ->
            SheetAction(if (o == current) "✓" else "", choiceLabel(d, o, preview), null) {
                scope.launch {
                    store.setString(d, o)
                    if (d == SettingKeys.lang) {
                        applyLanguage(o)
                        // Before API 33 AppCompat updates Resources itself. Notify Compose in the retained window too.
                        if (android.os.Build.VERSION.SDK_INT < 33) {
                            hostView.dispatchConfigurationChanged(hostView.resources.configuration)
                        }
                    }
                }
                choiceFor = null
            }
        }, onDismiss = { choiceFor = null })
    }
}

@Composable
private fun choiceLabel(d: SettingDef.Choice, v: String, preview: RecordingPreview = RecordingPreview()): String = when {
    d == SettingKeys.lang && v == "system" -> stringResource(R.string.s_lang_system)
    d == SettingKeys.lang -> (Languages.endonyms[v] ?: v) + if (v in Languages.translated) "" else " (—)"
    d == SettingKeys.dpadStyle || d == SettingKeys.abStyle -> styleLabel(d, v)?.let { stringResource(it) } ?: v
    d == SettingKeys.powerMode -> stringResource(when (v) { "performance" -> R.string.pw_performance; "saver" -> R.string.pw_saver; else -> R.string.pw_balanced })
    d == SettingKeys.recSource -> stringResource(if (v == "filtered") R.string.rec_src_filtered else R.string.rec_src_raw)
    d == SettingKeys.audioBuffer -> stringResource(when (v) { "low" -> R.string.au_buffer_low; "stable" -> R.string.au_buffer_stable; else -> R.string.au_buffer_balanced })
    d == SettingKeys.turboRate -> (v.toIntOrNull() ?: 30).let { r -> if (v == d.default) stringResource(R.string.tb_rate_default, r) else stringResource(R.string.tb_rate_fmt, r) }
    d == SettingKeys.vibrateFunc -> stringResource(when (v) { "on" -> R.string.vb_func_on; "off" -> R.string.vb_func_off; else -> R.string.vb_func_follow })
    d == SettingKeys.recScale -> (v.toIntOrNull() ?: 1).let { k -> preview.plan(k).let { stringResource(R.string.rec_scale_fmt, k, it.width, it.height) } } +
        if (preview.offers(d, v)) "" else " (" + stringResource(R.string.rec_unsupported) + ")"
    d == SettingKeys.recFps -> stringResource(R.string.rec_fps_fmt, v.toIntOrNull() ?: 30) + if (preview.offers(d, v)) "" else " (" + stringResource(R.string.rec_unsupported) + ")"
    d == SettingKeys.recQuality -> stringResource(when (v) { "low" -> R.string.rec_q_low; "high" -> R.string.rec_q_high; else -> R.string.rec_q_standard })
    d == SettingKeys.recNdsLayout -> stringResource(when (v) { "side" -> R.string.rec_nds_side; "pip" -> R.string.rec_nds_pip; else -> R.string.rec_nds_stacked })
    // D-132-B: these choices were shown as their raw stored values ("default", "portrait", "native", "dial")
    d == SettingKeys.quality -> when (v) { "2x" -> stringResource(R.string.opt_q_2x); "4x" -> stringResource(R.string.opt_q_4x); "8x" -> stringResource(R.string.opt_q_8x); "4k" -> stringResource(R.string.opt_q_4k); "native" -> stringResource(R.string.opt_q_native); else -> v }
    d == SettingKeys.screenMode -> when (v) { "fit" -> stringResource(R.string.opt_sm_fit); "default" -> stringResource(R.string.opt_sm_default); "window" -> stringResource(R.string.opt_sm_window); "fill" -> stringResource(R.string.opt_sm_fill); else -> v }
    d == SettingKeys.orientation -> when (v) { "landscape" -> stringResource(R.string.opt_or_landscape); "portrait" -> stringResource(R.string.opt_or_portrait); "sensor" -> stringResource(R.string.opt_or_sensor); else -> v }
    d == SettingKeys.frameStyle -> when (v) { "goosey" -> stringResource(R.string.opt_fs_goosey); "plain" -> stringResource(R.string.opt_fs_plain); else -> v }
    d == SettingKeys.ffStyle -> when (v) { "dial" -> stringResource(R.string.opt_ff_dial); "segmented" -> stringResource(R.string.opt_ff_segmented); else -> v }
    else -> v
}

/**
 * The preview platform is transient. Recording still resolves the real frame size at start.
 */
private class RecordingPreview(reference: String = "GBA", val fps: Int = 30, val layout: NdsRecLayout = NdsRecLayout.STACKED) {
    // The DS core supplies one framebuffer with both 192-line screens stacked.
    private val width = when (reference) { "NDS" -> 256; "GBA" -> 240; else -> 160 }
    private val height = when (reference) { "NDS" -> 384; "GBA" -> 160; else -> 144 }
    private val screens = if (reference == "NDS") 2 else 1
    fun plan(scale: Int) = RecLayout.plan(width, height, screens, layout, scale)
    private fun scales(rate: Int) = RecLayout.scales(width, height, screens, layout, rate, xyz.goosegba.arc.core.data.DeviceEncoderCaps)

    fun offers(d: SettingDef.Choice, v: String) = when (d) {
        SettingKeys.recScale -> v.toInt() in scales(fps)
        SettingKeys.recFps -> scales(v.toInt()).isNotEmpty()
        else -> true
    }
}

fun applyLanguage(tag: String) {
    val list = if (tag == "system") LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(tag)
    AppCompatDelegate.setApplicationLocales(list)
}

/** Neutral style names (batch 6, D-031): D-pad styles in INPUT_SPEC §4.1 order, key styles in §4.2 order. */
private fun styleLabel(d: SettingDef.Choice, v: String): Int? = if (d == SettingKeys.dpadStyle) when (v) {
    "cross" -> R.string.dpad_cross; "disc" -> R.string.dpad_disc; "stick" -> R.string.dpad_stick
    "faceted" -> R.string.dpad_faceted; "disc_cross" -> R.string.dpad_disc_cross; "metal" -> R.string.dpad_metal
    "outline" -> R.string.dpad_outline; "goosey" -> R.string.dpad_goosey; else -> null
} else when (v) {
    "rubber" -> R.string.key_rubber; "rubber_concave" -> R.string.key_rubber_concave; "letters" -> R.string.key_letters
    "shapes" -> R.string.key_shapes; "warm" -> R.string.key_warm; "pixel" -> R.string.key_pixel
    "outline" -> R.string.key_outline; "goosey" -> R.string.key_goosey; else -> null
}
