// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.Wordmark
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.SettingKeys
import java.util.Locale
import kotlin.math.roundToInt

/*
 * Phase 7 / E7 (X-TOOL-02 / 03 / 04, D-122): "画面文字辅助", a page of the toolbox opened over the held game (quick menu ›
 * 图鉴 › 智能辅助). The game supplies the page through [LocalGameAssist]; in the library the tool is shown but not opened.
 *  - picture: one copy of the raw frame (GameRuntime.copyFrame — never the filtered picture), in memory only, dropped
 *    when the page leaves; nothing is written to disk;
 *  - recognition and translation: whole-frame recognition, editable text and opt-in live translation;
 *  - text: typed or corrected by hand, copied with the system clipboard (no permission);
 *  - reading: system TextToSpeech through [SpeechController] (released when the page leaves or the activity stops).
 * Saved: only the two languages, the speech rate and the pitch (SettingKeys.assist… / tts…).
 */

typealias AssistPageContent = @Composable (onBack: () -> Unit, onDone: () -> Unit) -> Unit

/** The assist page of the held game, read by the toolbox (null outside a game). */
val LocalGameAssist = compositionLocalOf<AssistPageContent?> { null }

/** Lets the toolbox opened over this game show the assist page for [runtime] (NDS: [dual] = two stacked screens). */
@Composable
internal fun ProvideGameAssist(
    runtime: GameRuntime, dual: Boolean, settings: SettingsStore, live: LiveTranslationState, content: @Composable () -> Unit,
) {
    val page = remember(runtime, dual, settings, live) {
        val p: AssistPageContent = { back, done -> AssistPage(runtime, dual, settings, back, done, live = live) }
        p
    }
    CompositionLocalProvider(LocalGameAssist provides page, content = content)
}

/** One copy of the raw frame (ARGB). Memory only. */
private class AssistFrame(val width: Int, val height: Int, val argb: IntArray) {
    companion object {
        fun take(runtime: GameRuntime): AssistFrame? {
            val (w, h) = runtime.frameSize() ?: return null
            if (w <= 0 || h <= 0) return null
            val buf = IntArray(w * h)
            val got = runtime.copyFrame(buf) ?: return null
            return AssistFrame(got.first, got.second, buf)
        }
    }
}

private const val TEXT_MAX = 4000

// Match joinToString("\n").take(TEXT_MAX), retaining only displayed text for translation.
internal fun visibleAssistBlocks(blocks: List<String>): List<String> = buildList {
    var room = TEXT_MAX
    for (block in blocks) {
        if (isNotEmpty()) room--
        if (room < 0) break
        add(block.take(room))
        room -= block.length
    }
}

@Composable
internal fun AssistPage(
    runtime: GameRuntime, dual: Boolean, settings: SettingsStore, onBack: () -> Unit, onDone: () -> Unit,
    recognizer: TextRecognizer = MenuReader, translator: Translator = MenuTerms,
    live: LiveTranslationState? = null,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var frame by remember { mutableStateOf(AssistFrame.take(runtime)) }
    val image = remember(frame) { frame?.let { f -> Bitmap.createBitmap(f.argb, f.width, f.height, Bitmap.Config.ARGB_8888).asImageBitmap() } }
    var text by remember { mutableStateOf("") }
    var recognized by remember { mutableStateOf<List<String>>(emptyList()) }
    var copied by remember { mutableStateOf(false) }
    var translated by remember { mutableStateOf<String?>(null) }
    var reading by remember { mutableStateOf(false) }
    var translating by remember { mutableStateOf(false) }
    var translationFailed by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var ttsFailed by remember { mutableStateOf(false) }

    val src by settings.string(SettingKeys.assistSrcLang).collectAsState(initial = SettingKeys.assistSrcLang.default)
    val dst by settings.string(SettingKeys.assistDstLang).collectAsState(initial = SettingKeys.assistDstLang.default)
    androidx.compose.runtime.LaunchedEffect(text, src, dst, frame) { translationFailed = false }
    val rate by settings.int(SettingKeys.ttsRate).collectAsState(initial = SettingKeys.ttsRate.default)
    val pitch by settings.int(SettingKeys.ttsPitch).collectAsState(initial = SettingKeys.ttsPitch.default)

    fun clearScan() {
        if (recognized.isNotEmpty()) {
            text = ""
            recognized = emptyList()
            copied = false
        }
        translated = null
        translationFailed = false
        failed = false
    }

    // system speech: bound while the page is shown and the activity started; released on stop and when the page leaves
    val speech = remember { SpeechController(ctx) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, speech) {
        // addObserver replays ON_START when the activity is already started, which binds the engine
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> speech.start()
                Lifecycle.Event.ON_STOP -> speech.pause()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs); speech.close() }
    }

    val startLive = offerModel { live?.toggle(); onDone() }
    var manage by remember { mutableStateOf(false) }
    if (manage) ModelDialog({ manage = false })
    AssistScaffold(onBack, onDone) {
        if (TranslationPack.available) {
            Btn(stringResource(xyz.goosegba.arc.feature.game.R.string.model_title), "assistModels") { manage = true }
        }
        if (live != null && frame != null) {
            val label = if (live.enabled) xyz.goosegba.arc.feature.game.R.string.live_tr_stop
                else xyz.goosegba.arc.feature.game.R.string.live_tr_start
            Btn(stringResource(label), "assistLiveToggle", enabled = !reading && !translating) {
                if (live.enabled) {
                    live.toggle()
                    onDone()
                } else startLive()
            }
        }
        Notice(stringResource(R.string.as_privacy), "assistPrivacy")

        // ① The raw picture, including both native NDS screens. No controller or system UI.
        Card {
            val f = frame
            val img = image
            if (f == null || img == null) {
                Text(stringResource(R.string.as_no_frame), fontSize = 13.sp, color = GaColors.Accent, modifier = Modifier.testTag("assistNoFrame"))
            } else {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.heightIn(max = 300.dp).aspectRatio(f.width.toFloat() / f.height)
                        .clip(RoundedCornerShape(4.dp)).testTag("assistFullFrame")) {
                        drawImage(img, srcOffset = IntOffset.Zero, srcSize = IntSize(f.width, f.height),
                            dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), filterQuality = FilterQuality.None)
                    }
                }
            }
            Btn(stringResource(R.string.as_recapture), "assistRecapture") {
                frame = AssistFrame.take(runtime)
                clearScan()
            }
            Btn(stringResource(R.string.as_ocr), "assistOcr", enabled = !reading && recognizer.available && f != null) {
                if (f != null) scope.launch {
                    reading = true
                    try {
                        val lang = src
                        val before = text
                        val lines = f.recognizeAll(ctx.applicationContext, dual, lang, recognizer)
                        if (frame !== f || src != lang || text != before) return@launch
                        clearScan()
                        failed = lines.isEmpty()
                        copied = false
                        if (!failed) {
                            recognized = lines
                            text = lines.joinToString("\n")
                        }
                    } finally { reading = false }
                }
            }
            Text(stringResource(R.string.menu_reader_scope), fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.testTag("menuReaderScope"))
            if (failed) Text(stringResource(R.string.menu_no_match), color = GaColors.Accent, modifier = Modifier.testTag("menuNoMatch"))
            if (!recognizer.available) Text(stringResource(R.string.as_ocr_unavailable), fontSize = 13.sp, color = GaColors.Accent, modifier = Modifier.testTag("assistOcrUnavailable"))
        }

        // ② text
        Card {
            Title(stringResource(R.string.as_text_label))
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(GaColors.Bg).padding(10.dp)) {
                if (text.isEmpty()) Text(stringResource(R.string.as_text_hint), fontSize = 14.sp, color = GaColors.Faint)
                BasicTextField(
                    text, { text = it.take(TEXT_MAX); recognized = emptyList(); copied = false; translated = null; failed = false },
                    textStyle = TextStyle(color = GaColors.Ink, fontSize = 15.sp), cursorBrush = SolidColor(GaColors.Accent),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp).testTag("assistText"),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Btn(stringResource(R.string.as_copy), "assistCopy", enabled = text.isNotEmpty()) {
                    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("GooseyArc", text))
                    copied = true
                }
                Btn(stringResource(R.string.as_clear), "assistClear", enabled = text.isNotEmpty()) {
                    text = ""; recognized = emptyList(); copied = false; translated = null; failed = false
                }
                if (copied) Text(stringResource(R.string.as_copied), fontSize = 13.sp, color = GaColors.Accent, modifier = Modifier.testTag("assistCopied"))
            }
        }

        // ③ One-shot translation of the editable text. The live overlay uses only built-in engines.
        Card {
            Title(stringResource(R.string.as_tr_title))
            Text(stringResource(R.string.term_hint), color = GaColors.Muted, fontSize = 13.sp, modifier = Modifier.testTag("termHint"))
            androidx.compose.runtime.LaunchedEffect(src) { clearScan() }
            androidx.compose.runtime.LaunchedEffect(dst) {
                translated = null
                translationFailed = false
                failed = false
            }
            LangRow(stringResource(R.string.as_tr_from), src, "assistSrc") { t -> scope.launch { settings.setString(SettingKeys.assistSrcLang, t) } }
            LangRow(stringResource(R.string.as_tr_to), dst, "assistDst") { t -> scope.launch { settings.setString(SettingKeys.assistDstLang, t) } }
            val automatic = text.isBlank() && frame != null && recognizer.available
            val label = if (automatic) xyz.goosegba.arc.feature.game.R.string.model_scan_translate else R.string.as_translate
            Btn(stringResource(label), "assistTranslate", enabled = !translating && !reading && translator.available && (text.isNotBlank() || automatic)) {
                val before = text
                val previousBlocks = recognized
                val from = src
                val to = dst
                val capture = frame
                scope.launch {
                    translating = true
                    try {
                        val blocks = if (automatic && capture != null)
                            capture.recognizeAll(ctx.applicationContext, dual, from, recognizer) else previousBlocks
                        val original = if (automatic && capture != null) {
                            val scanned = blocks.joinToString("\n")
                            if (text != before || src != from || dst != to || frame !== capture) return@launch
                            failed = scanned.isBlank()
                            translated = null
                            if (failed) return@launch
                            recognized = blocks
                            text = scanned
                            copied = false
                            scanned
                        } else before
                        val panels = blocks.flatMap { GameLanguage.scriptBlocks(it, from) }
                        val result = if (translator === MenuTerms && panels.size > 1) {
                            OfflineModel.withSession(ctx) { session ->
                                translateBlocks(panels, to, from, fallback = { rows, lang ->
                                    translateOnDevice(ctx, rows, lang, to)
                                }) { line, lang -> session.translate(line, lang, to) }
                            }
                        } else {
                            val detected = if (from == GameLanguage.AUTO || (automatic && recognizer === MenuReader && translator === MenuTerms))
                                GameLanguage.detect(original, from) else from
                            val glossary = translator.translate(original, detected, to)
                            (glossary as? AssistResult.Text)?.text
                                ?: if (translator === MenuTerms && !original.contains(PINYIN_LABEL)) {
                                    OfflineModel.withSession(ctx) { session ->
                                        translatePageParts(original, detected, to) { line -> session.translate(line, detected, to) }
                                    }.fillTranslationGaps { rows, lang -> translateOnDevice(ctx, rows, lang, to) }
                                } else null
                        }
                        if (original == text && from == src && to == dst && frame === capture) {
                            translated = result
                            failed = false
                            translationFailed = result == null
                        }
                    } finally { translating = false }
                }
            }
            if (!translator.available) Text(stringResource(R.string.as_tr_unavailable), fontSize = 13.sp, color = GaColors.Accent, modifier = Modifier.testTag("assistTrUnavailable"))
            if (failed && text.isBlank()) Text(stringResource(R.string.menu_no_match), color = GaColors.Accent)
            if (translationFailed && TranslationPack.available && TranslationPack.status.value.phase != TranslationPack.Phase.READY)
                Btn(stringResource(xyz.goosegba.arc.feature.game.R.string.model_title), "assistGetPack") { manage = true }
            if (translationFailed) Text(stringResource(R.string.tr_device_unavailable), color = GaColors.Accent,
                modifier = Modifier.testTag("menuNoMatch"))
            translated?.let { Text(it, fontSize = 15.sp, color = GaColors.Ink, modifier = Modifier.testTag("assistTranslated")) }
        }

        // ④ reading aloud with the system voice
        Card {
            Title(stringResource(R.string.as_tts_title))
            val engine = speech.engine
            val spoken = remember(text, src) { if (src == GameLanguage.AUTO) GameLanguage.detect(text, src) else src }
            val voice = remember(engine, spoken) { speech.voice(spoken) }
            val name = langName(spoken)
            val status = when (engine) {
                SpeechController.Engine.STARTING -> stringResource(R.string.as_tts_starting)
                SpeechController.Engine.NONE -> stringResource(R.string.as_tts_none)
                SpeechController.Engine.IDLE, SpeechController.Engine.CLOSED -> stringResource(R.string.as_tts_off)
                SpeechController.Engine.READY -> when (voice) {
                    SpeechController.Voice.AVAILABLE -> stringResource(R.string.as_tts_lang_ok, name)
                    SpeechController.Voice.MISSING_DATA -> stringResource(R.string.as_tts_lang_missing, name)
                    SpeechController.Voice.NOT_SUPPORTED, SpeechController.Voice.UNKNOWN -> stringResource(R.string.as_tts_lang_unsupported, name)
                }
            }
            val ready = engine == SpeechController.Engine.READY && voice == SpeechController.Voice.AVAILABLE
            Text(status, fontSize = 13.sp, color = if (ready) GaColors.Ink else GaColors.Accent, modifier = Modifier.testTag("assistTtsStatus"))
            PctSlider(R.string.as_rate, rate, "assistRate") { v -> scope.launch { settings.setInt(SettingKeys.ttsRate, v) } }
            PctSlider(R.string.as_pitch, pitch, "assistPitch") { v -> scope.launch { settings.setInt(SettingKeys.ttsPitch, v) } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Btn(stringResource(R.string.as_speak), "assistSpeak", enabled = ready && text.isNotBlank()) { ttsFailed = !speech.speak(text, spoken, rate, pitch) }
                Btn(stringResource(R.string.as_stop), "assistStop", enabled = speech.speaking) { speech.stop() }
            }
            if (ttsFailed) Text(stringResource(R.string.as_tts_failed), fontSize = 13.sp, color = GaColors.Accent, modifier = Modifier.testTag("assistTtsFailed"))
        }
    }
}

private suspend fun AssistFrame.recognizeAll(context: android.content.Context, dual: Boolean, language: String, reader: TextRecognizer) =
    kotlinx.coroutines.withContext(recognitionWorker) {
        if (WideGlyphs.usesVocabulary(language)) OfflineModel.prepareVocabulary(context)
        PixelOcr(context).use { pixel ->
            val blocks = LiveRegion.split(width, height, dual).flatMap { screen ->
                val frame = screen.frame
                val image = AssistImage(frame.width, frame.height, AssistRegion.crop(argb, width, height, frame))
                textBlocks(context, image, language).mapNotNull { (local, decoded) ->
                    if (decoded != null) return@mapNotNull decoded
                    val block = AssistImage(local.width, local.height,
                        AssistRegion.crop(image.argb, image.width, image.height, local))
                    readBlock(block, language, reader, pixel)
                }
            }
            visibleAssistBlocks(blocks)
        }
    }

/** Label Chinese by script while preserving the language tags used by the engines. */
@Composable
private fun langName(tag: String): String = when (tag) {
    GameLanguage.AUTO -> stringResource(xyz.goosegba.arc.feature.game.R.string.tr_auto_detect)
    "zh-CN" -> stringResource(R.string.as_zh_hans)
    "zh-TW" -> stringResource(R.string.as_zh_hant)
    else -> Locale.forLanguageTag(tag).let { it.getDisplayName(it) }
}

private val primaryAssistLanguages = listOf(GameLanguage.AUTO, "en", "ja", "es", "zh-CN", "zh-TW")

internal fun assistLanguageOptions(available: List<String>, selected: String, expanded: Boolean): List<String> =
    buildList {
        for (language in primaryAssistLanguages) if (language in available) add(language)
        // The source also selects the reading voice. Keep saved choices and all other voices accessible.
        for (language in available) if ((expanded || language == selected) && language !in this) add(language)
    }

@Composable
private fun LangRow(label: String, value: String, tag: String, onPick: (String) -> Unit) {
    var expanded by remember(tag) { mutableStateOf(false) }
    val available = if (tag == "assistSrc") SettingKeys.assistSources else SettingKeys.assistLangs
    val options = remember(available, value, expanded) { assistLanguageOptions(available, value, expanded) }
    Text(label, fontSize = 12.sp, color = GaColors.Muted)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (t in options) Chip(langName(t), selected = t == value, tag = tag + "_" + t) { onPick(t) }
        val remaining = available.size - options.size
        if (remaining > 0) {
            Chip(stringResource(R.string.rs_more, remaining), selected = false, tag = tag + "_more") { expanded = true }
        }
    }
}

/** A percent slider (50 … 200 %, steps of 10) saved when the finger lifts. */
@Composable
private fun PctSlider(label: Int, saved: Int, tag: String, onSave: (Int) -> Unit) {
    var draft by remember { mutableStateOf<Float?>(null) }
    val shown = draft ?: saved.toFloat()
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(label, shown.roundToInt()), color = GaColors.Ink, fontSize = 13.sp, modifier = Modifier.width(96.dp).testTag(tag + "Value"))
        Slider(
            shown, { draft = it }, valueRange = 50f..200f, steps = 14,
            onValueChangeFinished = { draft?.let { v -> onSave((v / 10f).roundToInt() * 10) }; draft = null },
            colors = SliderDefaults.colors(thumbColor = GaColors.Ink, activeTrackColor = GaColors.Accent, inactiveTrackColor = Color(0xFF4A5563)),
            modifier = Modifier.weight(1f).heightIn(min = 30.dp).testTag(tag),
        )
    }
}

@Composable
private fun Chip(text: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    Text(
        text, fontSize = 13.sp, color = if (selected) GaColors.OnAccent else GaColors.Ink,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(if (selected) GaColors.Accent else GaColors.Bg)
            .clickable(onClick = onClick).heightIn(min = 36.dp).padding(horizontal = 12.dp, vertical = 8.dp).testTag(tag),
    )
}

@Composable
private fun Btn(text: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        text, fontSize = 15.sp, color = if (enabled) GaColors.Ink else GaColors.Faint,
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(GaColors.Bg)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = 44.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp).testTag(tag),
    )
}

@Composable
private fun Title(text: String) {
    Text(text, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink)
}

@Composable
private fun Notice(text: String, tag: String) {
    Text(
        text, fontSize = 13.sp, color = GaColors.Accent,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(GaColors.Surface).padding(12.dp).testTag(tag),
    )
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(GaColors.Surface).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

/** The toolbox's page frame (DexScaffold): rounded top bar with "‹ 返回" / brand + title / "完成", scrolling content. */
@Composable
private fun AssistScaffold(onBack: () -> Unit, onDone: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(GaColors.Bg).windowInsetsPadding(WindowInsets.safeDrawing).testTag("assistScreen"), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 720.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(18.dp)).background(GaColors.Surface).padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.lib_back), color = GaColors.Ink, modifier = Modifier.clickable(onClick = onBack).padding(horizontal = 10.dp, vertical = 14.dp).testTag("assistBack"))
                Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    Wordmark(64.dp, tint = GaColors.Faint)
                    Text(stringResource(R.string.tk_assist), style = MaterialTheme.typography.headlineSmall, color = GaColors.Ink)
                }
                Box(
                    Modifier.clip(RoundedCornerShape(12.dp)).background(GaColors.Bg).clickable(onClick = onDone)
                        .heightIn(min = 44.dp).padding(horizontal = 18.dp, vertical = 12.dp).testTag("assistDone"),
                ) { Text(stringResource(R.string.set_done), color = GaColors.Ink, fontWeight = FontWeight.Bold) }
            }
            content()
            Spacer(Modifier.size(24.dp))
        }
    }
}
