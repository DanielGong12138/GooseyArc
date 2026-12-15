// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import android.text.Layout.Alignment.ALIGN_CENTER
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import android.graphics.Bitmap
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.model.SettingKeys
import kotlin.math.roundToInt

/** Owned by the current GameRuntime only. */
internal class LiveTranslationState {
    var enabled by mutableStateOf(false)
        private set
    var translated by mutableStateOf(false)
        private set
    val gate = Mutex()

    fun toggle() {
        enabled = !enabled
        translated = enabled
    }

    fun compare(showTranslation: Boolean) { translated = enabled && showTranslation }
}

internal data class Reading(val region: LiveRegion, val colors: LiveInk, val text: String, val image: AssistImage)
internal data class Replacement(val reading: Reading, val translation: String)

private class FrameReader(
    private val context: Context,
    private val runtime: GameRuntime,
    private val dual: Boolean,
    private val source: String,
    private val visible: Set<NdsScreen>,
) {
    private var buffer = IntArray(0)
    private data class Sample(val region: LiveRegion, val image: AssistImage, val reading: Reading?)
    private var previous = emptyMap<LiveRegion, List<Sample>>()
    private var frames = emptyMap<LiveRegion, AssistImage>()

    suspend fun read(): List<Reading> = withContext(translationWorker) {
        if (runtime.isPaused || runtime.state.value != RuntimeState.Running) return@withContext emptyList()
        val (width, height) = runtime.frameSize() ?: return@withContext emptyList()
        if (width !in 1..1024 || height !in 1..1024) return@withContext emptyList()
        if (buffer.size != width * height) buffer = IntArray(width * height)
        val (w, h) = runtime.copyFrame(buffer) ?: return@withContext emptyList()
        val parts = LiveRegion.split(w, h, dual).filter { it.screen == null || it.screen in visible }
        val current = mutableMapOf<LiveRegion, AssistImage>()
        previous = parts.associateWith { part ->
            ensureActive()
            val old = frames[part]
            if (old != null && part.unchanged(old, buffer, w)) {
                current[part] = old
                return@associateWith previous.getValue(part)
            }
            val r = part.crop
            val image = AssistImage(r.width, r.height, AssistRegion.crop(buffer, w, h, r))
            current[part] = image
            textBlocks(context, image, source).map { (local, decoded) ->
                ensureActive()
                val block = part.subregion(local)
                // A scrolling dialogue can move intact. Match the pixels, then relocate its ink.
                val cached = previous[part]?.firstOrNull { block.unchanged(it.image, buffer, w) }
                if (cached != null) {
                    if (cached.region == block) return@map cached
                    val moved = cached.reading?.let {
                        Reading(block, it.colors.relocate(cached.region.crop, block.crop), it.text, cached.image)
                    }
                    return@map Sample(block, cached.image, moved)
                }
                val img = if (block == part) image else AssistImage(local.width, local.height,
                    AssistRegion.crop(image.argb, image.width, image.height, local))
                val text = decoded ?: readBlock(img, source)
                val ink = if (text == null) null else LiveInk.detect(img, block.crop)
                Sample(block, img, if (text != null && ink != null) Reading(block, ink, text, img) else null)
            }
        }
        frames = current
        previous.values.flatten().mapNotNull { it.reading }
    }
}

// OCR lines may be soft wraps within one dialogue box. Do not cross an explicit
// sentence break, a new speaker, a blank row, a menu term or a screen boundary.
private fun continuesDialogue(left: String, right: String, cjk: Boolean, english: Boolean, wrapped: Boolean): Boolean {
    if (left.last() in ".!?…。！？:：;；」』”" || right.first() in "「『“¿¡•→—") return false
    if (left.last() in ",，、") return true
    // Once a soft wrap is established, a short middle line need not repeat the
    // opening quote or contain another space. Explicit breaks still win above.
    if (cjk) return wrapped || left.first() in "「『“" || right.last() in "。！？!?」』”"
    if (english && right.first().isUpperCase() && namePrefix.containsMatchIn(left + " ")) return true
    return right.first().isLowerCase() && (wrapped || ' ' in left)
}

/** Proper names in compact English dialogue. Capitalization alone is insufficient
 * at a sentence boundary. Keep the exact spelling for possessives, subjects of
 * common dialogue verbs and direct objects of verbs addressing a person. */
private val nameWord = Regex("""\b[A-Z][a-z]{1,24}\b""")
private val nameSuffix = Regex("""^(?:'s\b|:\s| (?:lives|says|asks|wants|tells|gave|gives|said|went|has|is waiting)\b)""")
private val namePrefix = Regex("""(?i)\b(?:ask|tell|meet|find|talk to|speak to|called|named|with|thanks,|hello,)\s+$""")
private val notNames = setOf("It", "He", "She", "Who", "That", "What", "Here", "There", "Where",
    "This", "You", "They", "We", "How", "Let", "When", "Everyone", "Someone", "Nobody")
private val apostropheSpacing = Regex("""(?<=[A-Za-z]) *' *(?=[a-z])""")
private val englishStop = Regex("""(?<=[.!?]) +(?=[A-Z])""")
private val abbreviation = Regex("""(?i)\b(?:mr|mrs|ms|dr|prof|st|no|[a-z])\.$""")

internal suspend fun translateEnglish(
    text: String, dst: String, offline: suspend (String) -> String?,
): String? {
    val normalized = text.replace('’', '\'').replace(apostropheSpacing, "'")
    val names = nameWord.findAll(normalized).filter {
        it.value !in notNames && (nameSuffix.containsMatchIn(normalized.substring(it.range.last + 1)) ||
            namePrefix.containsMatchIn(normalized.substring(0, it.range.first)))
    }.map { it.value }.toSet()
    suspend fun sentence(s: String): String? {
        if (names.isEmpty()) return offline(s)
        val matches = nameWord.findAll(s).filter { it.value in names }.toList()
        if (matches.isEmpty() || matches.size > 8) return offline(s)
        if (matches.size == 1 && dst.startsWith("zh") && s.startsWith(matches.first().value + "'s ")) {
            val noun = offline(s.substringAfter("'s "))?.takeIf { it.isNotBlank() } ?: return null
            return matches.first().value + "的" + noun
        }
        // Keep the entire clause together when the model can carry numeric markers.
        val start = (5100..5900 step 10).firstOrNull { n -> matches.indices.none { (n + it).toString() in s } }
        if (start != null) {
            var masked = s
            for (i in matches.indices.reversed()) masked = masked.replaceRange(matches[i].range, "[${start + i}]")
            var rendered = offline(masked).orEmpty()
            var intact = true
            for ((i, m) in matches.withIndex()) {
                val marker = "[${start + i}]"
                if (rendered.indexOf(marker) < 0 || rendered.indexOf(marker) != rendered.lastIndexOf(marker)) {
                    intact = false
                    break
                }
                rendered = rendered.replace(marker, m.value)
            }
            if (intact && (!dst.startsWith("zh") || rendered.any { it in '\u3400'..'\u9fff' })) return rendered
        }
        // If the model dropped a marker, translate only the surrounding prose.
        val output = StringBuilder()
        var pos = 0
        for (m in matches) {
            val part = s.substring(pos, m.range.first)
            if (part.any { it.isLetter() }) {
                output.append(offline(part.trim())?.takeIf { it.isNotBlank() } ?: return null)
                if (part.endsWith(' ') && !dst.startsWith("zh")) output.append(' ')
            } else output.append(part)
            output.append(m.value)
            pos = m.range.last + 1
            if (dst.startsWith("zh") && s.startsWith("'s ", pos)) {
                output.append('的')
                pos += 3
            }
        }
        val tail = s.substring(pos)
        if (tail.any { it.isLetter() }) {
            if (tail.startsWith(' ') && !dst.startsWith("zh")) output.append(' ')
            output.append(offline(tail.trim())?.takeIf { it.isNotBlank() } ?: return null)
        } else output.append(tail)
        return output.toString()
    }
    val parts = mutableListOf<String>()
    var pos = 0
    for (stop in englishStop.findAll(normalized)) {
        val s = normalized.substring(pos, stop.range.first)
        if (abbreviation.containsMatchIn(s)) continue
        parts.add(sentence(s)?.takeIf { it.isNotBlank() } ?: return null)
        pos = stop.range.last + 1
    }
    parts.add(sentence(normalized.substring(pos))?.takeIf { it.isNotBlank() } ?: return null)
    return parts.joinToString(if (dst.startsWith("zh") || dst == "ja") "" else " ")
}

internal suspend fun translateLiveLines(
    text: String, src: String, dst: String, offline: suspend (String) -> String?,
): String? {
    if (text.startsWith(PINYIN_LABEL)) return text
    if (text.isBlank() || text.length > 512) return null
    val lines = text.lines().map { it.trim() }
    val fixed = lines.map { line ->
        if (line.isEmpty()) "" else (MenuTerms.translate(line, src, dst) as? AssistResult.Text)?.text
    }
    val cjk = src == "ja" || src.startsWith("zh")
    suspend fun translate(s: String) = if (src == "en") translateEnglish(s, dst, offline) else offline(s)
    val output = mutableListOf<String>()
    var i = 0
    while (i < lines.size) {
        val known = fixed[i]
        if (known != null) {
            output.add(known)
            i++
            continue
        }
        var end = i + 1
        while (end < lines.size && fixed[end] == null &&
            continuesDialogue(lines[end - 1], lines[end], cjk, src == "en", wrapped = end > i + 1)
        ) end++
        val group = lines.subList(i, end)
        val joined = if (group.size > 1) translate(group.joinToString(if (cjk) "" else " ")) else null
        if (!joined.isNullOrBlank()) output.add(joined)
        else for (line in group) output.add(translate(line)?.takeIf { it.isNotBlank() } ?: return null)
        i = end
    }
    return output.joinToString("\n")
}

/** Two consecutive OCR matches per screen. Discard stale requests and keep only current translations. */
private suspend fun watch(
    context: Context, reader: FrameReader, src: String, dst: String, show: (List<Replacement>) -> Unit,
) {
    var last = emptyList<Reading>()
    val translated = mutableMapOf<String, String?>()
    val retried = mutableSetOf<String>()
    while (currentCoroutineContext().isActive) {
        val current = reader.read()
        val stable = current.filter { row -> last.any { it.region.screen == row.region.screen && it.text == row.text } }
        translated.keys.retainAll(current.map { it.text }.toSet())
        retried.retainAll(current.map { it.text }.toSet())
        fun ready() = stable.mapNotNull { row -> translated[row.text]?.let { Replacement(row, it) } }
        show(ready())
        last = current
        val next = stable.firstOrNull { it.text !in translated }
        if (next != null) {
            // Automatic mode never delegates recognized text to the system service.
            val translation = withTimeoutOrNull(15_000L) {
                translateLiveLines(next.text, src, dst) { line -> translateOffline(context, line, src, dst) }
            }?.takeIf { it.isNotBlank() }
            currentCoroutineContext().ensureActive()
            translated[next.text] = translation
            if (translation == null && TranslationPack.status.value.phase == TranslationPack.Phase.READY && retried.add(next.text)) {
                delay(550L)
                translated.remove(next.text)
            }
            continue // read again before displaying, including when translation took several seconds
        }
        delay(if (stable.size < current.size) 350L else 550L)
    }
}

@Composable
internal fun LiveTranslationLayer(
    runtime: GameRuntime, settings: SettingsStore, live: LiveTranslationState,
    screens: Map<NdsScreen, ScreenRect?>? = null,
) {
    if (!live.enabled) return
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current.applicationContext
    val src by remember(settings) { settings.string(SettingKeys.assistSrcLang) }.collectAsState(initial = null)
    val dst by remember(settings) { settings.string(SettingKeys.assistDstLang) }.collectAsState(initial = null)
    val visible = screens?.filterValues { it != null }?.keys.orEmpty()
    val model by TranslationPack.status.collectAsState()
    val modelReady = model.phase == TranslationPack.Phase.READY
    var result by remember(runtime, src, dst, screens, modelReady) { mutableStateOf(emptyList<Replacement>()) }
    LaunchedEffect(owner, runtime, src, dst, screens, modelReady) {
        val from = src ?: return@LaunchedEffect
        val to = dst ?: return@LaunchedEffect
        if (from == to) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            live.gate.withLock {
                try {
                    val reader = FrameReader(context, runtime, screens != null, from, visible)
                    watch(context, reader, from, to) { result = it }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A failed reader must leave the original picture usable.
                } finally {
                    result = emptyList()
                }
            }
        }
    }
    // Comparison changes only visibility. Keep the current translation ready until the user closes it.
    if (!live.translated || result.isEmpty()) return
    val painter = remember(runtime, result) { LiveFramePainter(result) }
    val description = painter.visible.description
    if (description.isNotEmpty()) {
        Box(Modifier.fillMaxSize().testTag("liveReplacement")
            .semantics { contentDescription = description })
    }
    DisposableEffect(runtime, painter) {
        runtime.livePainter = painter
        onDispose { if (runtime.livePainter === painter) runtime.livePainter = null }
    }
}

// Both DS screens contribute to a single accessibility update. A rejected crop
// must disappear from the description immediately, even while OCR is busy.
internal class VisibleTranslations(private val text: List<String>) {
    private val painted = java.util.BitSet(text.size)
    private val previous = java.util.BitSet(text.size)
    var description by mutableStateOf("")
        private set

    fun mark(index: Int) = painted.set(index)

    fun finishFrame() {
        if (painted != previous) {
            description = text.filterIndexed { index, _ -> painted[index] }.joinToString("\n")
            previous.clear()
            previous.or(painted)
        }
        painted.clear()
    }
}

/** Immutable recognition results shared with the filter worker. */
class LiveCropSet internal constructor(internal val rows: List<Replacement>) {
    internal val size = rows.maxOf { it.reading.image.argb.size }
}

/** Reused per filter slot. A mask is valid only for the exact batch of OCR results it checked. */
class FilterTextMask internal constructor() {
    private var source: LiveCropSet? = null
    private val matched = java.util.BitSet()
    internal fun reset(set: LiveCropSet?) {
        source = set
        matched.clear()
    }
    internal fun check(frame: Bitmap, region: android.graphics.Rect, scratch: IntArray) {
        val rows = source?.rows ?: return
        for ((index, row) in rows.withIndex()) {
            val r = row.reading.region
            if (!r.fits(frame.width, frame.height) || !region.contains(r.crop.left, r.crop.top, r.crop.right, r.crop.bottom)) continue
            val box = r.crop
            frame.getPixels(scratch, 0, box.width, box.left, box.top, box.width, box.height)
            if (r.matchesCrop(row.reading.image, scratch)) matched.set(index)
        }
    }
    internal fun allows(set: LiveCropSet, index: Int) = source === set && matched[index]
}

// Run on the same canvas and bitmap as the game. Matching text in a later OCR
// sample cannot authorize drawing on a different page, even for a single draw.
internal class LiveFramePainter(private val rows: List<Replacement>) {
    val crops = LiveCropSet(rows)
    private val scratch = IntArray(crops.size)
    private val layouts = arrayOfNulls<Pair<ScreenRect, StaticLayout>>(rows.size)
    val visible = VisibleTranslations(rows.map { it.translation })
    private var generation = 0

    fun beginFrame(frame: Bitmap?) {
        generation = frame?.generationId ?: 0
    }

    @JvmOverloads
    fun draw(canvas: android.graphics.Canvas, frame: Bitmap, screen: NdsScreen?, target: ScreenRect,
             mask: FilterTextMask? = null) {
        for ((index, row) in rows.withIndex()) {
            if (mask != null && !mask.allows(crops, index)) continue
            val reading = row.reading
            val region = reading.region
            val r = region.crop
            if (region.screen != screen || !region.fits(frame.width, frame.height)) continue
            frame.getPixels(scratch, 0, r.width, r.left, r.top, r.width, r.height)
            // The core may have recycled the front buffer while the view was drawing.
            if (frame.generationId != generation) return
            if (!region.matchesCrop(reading.image, scratch)) continue
            val area = region.project(reading.colors.box, target)
            val layout = layouts[index]?.takeIf { it.first == area }?.second
                ?: fitParagraph(row.translation, area, reading.colors.ink)?.also { layouts[index] = area to it }
                ?: continue
            canvas.save()
            canvas.clipRect(area.left, area.top, area.right, area.bottom)
            canvas.drawColor(reading.colors.paper)
            canvas.translate(area.left + (area.width - layout.width) / 2, area.top + (area.height - layout.height) / 2)
            layout.draw(canvas)
            canvas.restore()
            visible.mark(index)
        }
    }
}

/** Fit the whole paragraph, allowing line wraps. If even a tiny layout would truncate, retain the original. */
private fun fitParagraph(text: String, area: ScreenRect, ink: Int): StaticLayout? {
    val width = area.width.toInt()
    if (width < 2 || area.height < 2) return null
    var lo = 2
    var hi = area.height.toInt()
    var best: StaticLayout? = null
    while (lo <= hi) {
        val size = (lo + hi) / 2
        val paint = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = size.toFloat() }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(ALIGN_CENTER).setIncludePad(false).build()
        if (layout.height <= area.height && (0 until layout.lineCount).all { layout.getLineWidth(it) <= width }) {
            best = layout
            lo = size + 1
        } else hi = size - 1
    }
    return best
}

private class LiveDrag {
    var placed = Offset.Zero
    var maxX = 0
    var maxY = 0
    var pointer = Offset.Zero
    var desired by mutableStateOf<LivePosition?>(null)
}

@Composable
internal fun LiveTranslationOverlay(
    live: LiveTranslationState, settings: SettingsStore, landscape: Boolean, startLive: () -> Unit,
    buttonAnimations: Boolean, opacity: Float,
    onBounds: (String, Rect) -> Unit, obstacles: () -> List<PerfObstacle>,
) {
    val enabled = live.enabled
    val label = stringResource(if (enabled) R.string.live_tr_stop else R.string.live_tr_start)
    val key = LivePosition.key(landscape)
    val saved by remember(key, settings) { settings.text(key) }.collectAsState(initial = null)
    val position = remember(saved, key) { LivePosition.decode(saved) }
    val drag = remember(key, enabled) { LiveDrag() }
    val scope = rememberCoroutineScope()
    var origin by remember { mutableStateOf(Offset.Zero) }
    fun chip(tag: String) = Modifier.onGloballyPositioned { onBounds(tag, it.boundsInRoot()) }
        .clip(CircleShape).background(Color(0xE622252B))
    Layout(
        modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(5.dp)
            .onGloballyPositioned { origin = it.positionInRoot() },
        content = {
            Box(chip("livePower").clickable { if (enabled) live.toggle() else startLive() }.semantics { contentDescription = label }
                .testTag(if (enabled) "liveTranslateOff" else "liveTranslateOn")
                .height(44.dp).widthIn(min = 44.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text(if (enabled) "×" else stringResource(R.string.live_tr_short), color = Color.White,
                    fontSize = if (enabled) 19.sp else 14.sp, maxLines = 1)
            }
            if (enabled) {
                val original = stringResource(R.string.live_tr_original)
                val translation = stringResource(R.string.live_tr_translation)
                val target = if (live.translated) original else translation
                val description = stringResource(if (live.translated) R.string.live_tr_showing_translation else R.string.live_tr_showing_original)
                val action = stringResource(R.string.live_tr_switch, target)
                val interaction = remember { MutableInteractionSource() }
                val pressed by interaction.collectIsPressedAsState()
                val motion = rememberPadMotion()
                val measurer = rememberTextMeasurer()
                val (width, height) = PadSizes.of(PadKey.START, landscape)
                val id = "liveCompare"
                LaunchedEffect(buttonAnimations, pressed) {
                    motion.animations(buttonAnimations)
                    if (pressed) motion.keyDown(id) else motion.keyUp(id)
                }
                // Use the same face as START/SELECT, with an independent hit area and no game input bit.
                Canvas(Modifier.onGloballyPositioned { onBounds(id, it.boundsInRoot()) }
                    .pointerInput(key, drag) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { drag.pointer = drag.placed },
                            onDragCancel = { drag.desired = null },
                            onDragEnd = {
                                val final = drag.desired
                                if (final != null) scope.launch {
                                    settings.setText(key, final.encode())
                                    if (drag.desired == final) drag.desired = null
                                }
                            },
                        ) { change, delta ->
                            change.consume()
                            drag.pointer += delta
                            drag.desired = LivePosition.fromPixels(drag.pointer.x, drag.pointer.y, drag.maxX, drag.maxY)
                        }
                    }
                    .clickable(interactionSource = interaction, indication = null, onClickLabel = action) { live.compare(!live.translated) }
                    .semantics { contentDescription = target; stateDescription = description }.testTag(id)
                    .height(44.dp).width(if (translation.length > 3) 112.dp else (width + 6f).dp),
                ) {
                    val face = size.copy(width = size.width - 6.dp.toPx(), height = height.dp.toPx())
                    // The comparison action must stay visible even with the pad set to transparent.
                    val alpha = opacity.coerceIn(0.45f, 1f)
                    val slot = KeySlot(id, null, null, center, face, alpha)
                    drawPill(slot, motion.depth(id), alpha, measurer, label = target)
                    if (!motion.animated && pressed) drawHeldOutline(slot, alpha)
                }
            }
        },
    ) { children, constraints ->
        val items = children.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val local = obstacles().map { obstacle ->
            val a = obstacle.area
            PerfObstacle(AvoidArea(a.l - origin.x, a.t - origin.y, a.r - origin.x, a.b - origin.y), obstacle.weight)
        }.toMutableList()
        val gap = 4.dp.roundToPx()
        // Compute the expensive automatic search on measurement only. Drag events change placement.
        val automatic = items.mapIndexed { i, item ->
            val bw = item.width
            val bh = item.height
            if (bw > w || bh > h) return@mapIndexed null
            val (x, y) = PerfAutoPlace.place(w.toFloat(), h.toFloat(), bw.toFloat(), bh.toFloat(),
                local, w.toFloat(), 0f, 32.dp.toPx(), gap.toFloat())
            val anchor = LivePosition.fromPixels(x, y, w - bw, h - bh)
            if (i == 0) {
                val (l, t) = anchor.place(w, h, bw, bh, local, gap) ?: return@mapIndexed null
                local.add(PerfObstacle(AvoidArea(l.toFloat(), t.toFloat(), (l + bw).toFloat(), (t + bh).toFloat()), PerfAutoPlace.KEY))
                l to t
            } else anchor.place(w, h, bw, bh, local, gap)
        }
        layout(w, h) {
            for ((i, item) in items.withIndex()) {
                val preferred = if (i == 1) drag.desired ?: position else null
                val (x, y) = preferred?.place(w, h, item.width, item.height, local, gap) ?: automatic[i] ?: continue
                item.place(x, y)
                if (i == 1) {
                    drag.placed = Offset(x.toFloat(), y.toFloat())
                    drag.maxX = w - item.width
                    drag.maxY = h - item.height
                }
            }
        }
    }
}
