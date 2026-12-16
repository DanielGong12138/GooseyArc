// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch

// A bad font or one unavailable model result must not stop the rest of the page.
internal suspend fun attempt(block: suspend () -> String?): String? = try {
    block()?.takeIf { it.isNotBlank() }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

// One instance per language pair and play session. The model worker also owns
// sentence keys, so repeated lines from a scrolling paragraph need no second JNI call.
internal class RecentTranslations {
    private val cache = object : LinkedHashMap<String, String>(128, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 128
    }
    operator fun get(text: String): String? = cache[text]
    operator fun set(text: String, result: String) {
        if (TranslationEcho.usable(result)) cache[text] = result
    }
}

// Keep sampling responsive behind the game thread. Font searches and native
// inference stay at background priority, including their own worker threads.
internal val frameWorker by lazy {
    translationDispatcher("GaFrameReader", android.os.Process.THREAD_PRIORITY_DEFAULT + 2)
}
internal val recognitionWorker by lazy { translationDispatcher("GaRecognition") }
// A cold font search for decoration can take longer than the next game frame.
// Keep all mutable glyph atlases serial, but let the separate pixel model handle
// a new panel while that search yields. Both workers expire when idle.
internal val fontWorker by lazy { translationDispatcher("GaFontSearch") }

internal fun prepareLiveRecognition() {
    GlyphReader.prepareCompact()
    MenuTerms
    GameEnglish
    GameItemStates
    TerrainDirections
    GameLanguage
    prepareLineRules()
    RpgPhrases
    DialogueRegions
    BrailleDots
}

/**
 * Confine the page, pending jobs and LRU to the caller's single dispatcher. The OCR
 * producer runs off-thread, and translate suspends for native work. A moving box or
 * identical text on the other DS screen can share the string, never the pixel mask.
 */
internal suspend fun watchPages(
    pages: Flow<List<Reading>>,
    source: String,
    worker: CoroutineDispatcher? = null,
    translate: suspend (String, String) -> String?,
    show: (List<Replacement>) -> Unit,
) = coroutineScope {
    suspend fun translateReading(text: String, detected: String): String? {
        val blocks = GameLanguage.scriptBlocks(text, source)
        if (blocks.size == 1) return translate(text, detected)
        return coroutineScope {
            val parts = blocks.map { block ->
                async { attempt { translate(block, GameLanguage.detect(block, source)) } }
            }.awaitAll()
            if (parts.all { it == null }) null
            else parts.mapIndexed { i, value -> value ?: blocks[i] }.joinToString("\n")
        }
    }
    val recent = RecentTranslations()
    val pending = mutableMapOf<String, Job>()
    val failed = mutableSetOf<String>()
    var page = emptyList<Reading>()
    var keys = emptyList<String>()
    fun publish() {
        show(page.mapIndexedNotNull { i, row -> recent[keys[i]]?.let { Replacement(row, it) } })
    }
    pages.collect { current ->
        if (page == current) return@collect
        // The painter sees only finished translations. A moving background
        // may supply fresh pixels while the first translation is still in
        // flight. Carry only the age of a continuously visible, identical
        // source at this position, never its old image or ink.
        page = if (pending.isEmpty() || current.isEmpty()) current else {
            val previous = page.associateBy { it.region }
            current.map { row ->
                val prior = previous[row.region]
                if (prior != null && prior.text == row.text && prior.seenNanos < row.seenNanos)
                    row.copy(seenNanos = prior.seenNanos)
                else row
            }
        }
        val languages = GameLanguage.sources(current, source)
        keys = current.mapIndexed { i, row -> "${languages[i]}:${row.text}" }
        val needed = keys.toMutableSet()
        failed.retainAll(needed)
        for (key in pending.keys - needed) pending.remove(key)?.cancel()
        publish()
        needed.removeAll { it in pending || it in failed || recent[it] != null }
        if (needed.isEmpty()) return@collect
        // Admit all siblings before the first one can schedule a JNI flush.
        // The gate runs behind their entries on the same FIFO worker. There is
        // no timer and cancellations remain per text on the caller's dispatcher.
        val admission = if (worker != null && needed.size > 1) CompletableDeferred<Unit>() else null
        for ((i, key) in keys.withIndex()) {
            if (!needed.remove(key)) continue
            // Publish the current geometry even if this request began on an earlier page.
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                val result = attempt {
                    if (worker == null) translateReading(current[i].text, languages[i])
                    else withContext(worker) {
                        admission?.await()
                        translateReading(current[i].text, languages[i])
                    }
                }
                ensureActive()
                pending.remove(key)
                if (result != null) {
                    recent[key] = result
                    publish()
                } else failed.add(key)
            }
            if (job.isActive) pending[key] = job
        }
        if (worker != null && admission != null) launch(worker) { admission.complete(Unit) }
    }
}

/**
 * Only the live painter waits for the typewriter to settle. Decode and translate
 * concurrently with that interval. A game can stop emitting frames on its final
 * letter, so wake once for the next ready block, independently of the frame clock.
 * Confined to the same UI scope as watchPages.
 */
internal class SettledSubtitles(
    private val scope: CoroutineScope,
    private val show: (List<Replacement>) -> Unit,
    private val clock: () -> Long = System::nanoTime,
) {
    private var timer: Job? = null
    private var seen = emptyMap<Pair<LiveRegion, String>, Long>()

    fun replace(rows: List<Replacement>) {
        timer?.cancel()
        // Animated backgrounds may regenerate an identical text crop. Preserve
        // its age, but never carry it across a blank, new text or another screen.
        seen = rows.associate { row ->
            val key = row.reading.region to row.reading.text
            key to (seen[key] ?: row.reading.seenNanos)
        }
        present(rows)
    }

    private fun present(rows: List<Replacement>) {
        val now = clock()
        var next = Long.MAX_VALUE
        val ready = rows.filter { row ->
            val since = seen.getValue(row.reading.region to row.reading.text)
            val remaining = 110_000_000L - (now - since)
            if (remaining > 0) next = minOf(next, remaining)
            remaining <= 0
        }
        timer = if (next == Long.MAX_VALUE) null else scope.launch {
            delay((next + 999_999L) / 1_000_000L)
            present(rows)
        }
        show(ready)
    }
}

// Keep the immutable pixels with their OCR, even when the panel scrolls. Only the
// frame worker mutates a tile. Slow system font matching runs on fontWorker.
internal class TextTile @JvmOverloads constructor(
    val image: AssistImage, text: String?, private val seenNanos: Long = System.nanoTime(),
    prepared: GlyphReader.PreparedMask? = null,
) {
    var pendingMask = prepared?.takeIf { it.image === image && text == null }
        private set
    private val bounds = PxRect(0, 0, image.width, image.height)
    private var ink = text?.let { LiveInk.detect(image, bounds) }
    private var value = text
    private var recovered: List<Pair<PxRect, TextTile>> = emptyList()
    var resolved = text != null
        private set

    fun resolve(text: String?) {
        pendingMask = null
        resolved = true
        value = text
        ink = text?.let { LiveInk.detect(image, bounds) }
    }

    /** Only after the whole paragraph has failed. Never cover an unread line
     * with a neighbour's translation. Each fragment keeps its own original pixels. */
    suspend fun recoverRows(fallback: suspend (AssistImage) -> String?): Boolean {
        if (value != null || image.width !in 12..1024 || image.height !in 15..512 ||
            image.argb.size != image.width * image.height) return false
        val prepared = pendingMask
        val mask = (if (prepared != null) prepared.bits else GlyphReader.mask(image)) ?: return false
        val bands = GlyphReader.joinDots(GlyphReader.spans(image.height) { y ->
            val start = y * image.width
            (start until start + image.width).any { mask[it] }
        })
        if (bands.size !in 2..12 || bands.any { it.count() !in 7..36 }) return false
        val fragments = mutableListOf<Pair<PxRect, TextTile>>()
        for (band in bands) {
            val width = image.width
            var l = width
            var r = 0
            for (y in band) for (x in 0 until width) if (mask[y * width + x]) {
                l = minOf(l, x)
                r = maxOf(r, x + 1)
            }
            val box = PxRect(maxOf(0, l - 1), maxOf(0, band.first - 1),
                minOf(width, r + 1), minOf(image.height, band.last + 2))
            val row = AssistImage(box.width, box.height, AssistRegion.crop(image.argb, width, image.height, box))
            val text = attempt { fallback(row) } ?: continue
            fragments.add(box to TextTile(row, text, seenNanos))
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        recovered = fragments
        return fragments.isNotEmpty()
    }

    fun appendTo(out: MutableList<Reading>, region: LiveRegion) {
        if (recovered.isEmpty()) at(region)?.let(out::add)
        else for ((local, row) in recovered) row.at(region.subregion(local))?.let(out::add)
    }

    fun at(region: LiveRegion): Reading? {
        val colors = ink ?: return null
        return Reading(region, colors.relocate(bounds, region.crop), value ?: return null, image, seenNanos)
    }
}

internal data class TileAt(val region: LiveRegion, val tile: TextTile)

internal fun readPages(
    frames: Flow<List<TileAt>>,
    fallback: suspend (AssistImage) -> String?,
): Flow<List<Reading>> = readPreparedPages(frames) { image, _ -> fallback(image) }

internal fun readPreparedPages(
    frames: Flow<List<TileAt>>,
    fallback: suspend (AssistImage, GlyphReader.PreparedMask?) -> String?,
): Flow<List<Reading>> = channelFlow {
    var page = emptyList<TileAt>()
    val pending = mutableMapOf<TextTile, Job>()
    val deferred = mutableSetOf<TileAt>()
    val timers = mutableMapOf<NdsScreen?, Job>()
    fun publish() {
        trySend(buildList {
            for (entry in page) if (entry !in deferred) entry.tile.appendTo(this, entry.region)
        })
    }
    fun flush(screen: NdsScreen?) {
        timers.remove(screen)?.cancel()
        deferred.removeAll { it.region.screen == screen }
        publish()
    }
    frames.collect { next ->
        if (next == page) return@collect
        timers.values.forEach { it.cancel() }
        timers.clear()
        deferred.clear()
        page = next
        val visible = next.mapTo(mutableSetOf()) { it.tile }
        for (old in pending.keys - visible) pending.remove(old)?.cancel()
        // Do not wait for unrelated icons or another DS screen to finish OCR.
        publish()
        // Keep a sprite fragment from occupying the OCR queue ahead of the
        // dialogue. Stable ties retain reading order, as does publish().
        for (tile in visible.sortedByDescending { it.image.argb.size }) {
            if (tile.resolved || tile in pending) continue
            val job = launch(start = CoroutineStart.LAZY) {
                val value = attempt { fallback(tile.image, tile.pendingMask) }
                ensureActive()
                // A recovered line is a new crop and cannot share the paragraph mask.
                val readable = value != null || tile.recoverRows { row -> fallback(row, null) }
                ensureActive()
                pending.remove(tile)
                tile.resolve(value)
                // Collect adjacent font matches for at most one 60 Hz frame.
                // The last sibling (even a miss) releases the batch immediately.
                val affected = page.filter { it.tile === tile }
                if (readable) deferred.addAll(affected)
                for (screen in affected.map { it.region.screen }.distinct()) {
                    if (!readable && screen !in timers) continue
                    val pendingSibling = page.any {
                        it.region.screen == screen && !it.tile.resolved &&
                            (it.tile.image.width >= 12 || tile.image.width < 12)
                    }
                    if (!pendingSibling) flush(screen)
                    else if (screen !in timers) timers[screen] = launch {
                        delay(16)
                        timers.remove(screen)
                        flush(screen)
                    }
                }
            }
            pending[tile] = job
            job.start()
        }
    }
}.conflate()

// Keep separate source languages and sentence boundaries on dual screens.
// A failed block stays readable in the source script.
internal suspend fun translateBlocks(
    blocks: List<String>, target: String, selected: String = GameLanguage.AUTO,
    fallback: (suspend (String, String) -> String?)? = null,
    infer: suspend (String, String) -> String?,
): String? = coroutineScope {
    val sources = blocks.map { GameLanguage.detect(it, selected) }
    val results = blocks.mapIndexed { i, block ->
        async {
            val lang = sources[i]
            if (block.isBlank()) listOf(TranslationPart(block, lang, null))
            else if (lang == target) listOf(TranslationPart(block, lang, block))
            else {
                val parts = translatePageParts(block, lang, target) { infer(it, lang) }
                // Preserve the original panel as a unit when nothing translated.
                if (parts.none { !it.translated.isNullOrBlank() }) listOf(TranslationPart(block, lang, null))
                else parts
            }
        }
    }.awaitAll().flatten()
    if (fallback == null) results.renderTranslation() else results.fillTranslationGaps(fallback)
}

// Only called for explicit manual translation. Keep the original language
// and line boundaries of each missing group, even inside a successful panel.
internal suspend fun List<TranslationPart>.fillTranslationGaps(
    fallback: suspend (String, String) -> String?,
): String? = coroutineScope {
    val parts = this@fillTranslationGaps
    val output = parts.toMutableList()
    val missing = parts.indices.filter { parts[it].translated == null && parts[it].source.isNotBlank() }
    missing.groupBy { parts[it].language }.map { (lang, indices) ->
        async {
            val rows = indices.map { parts[it].source.lines() }
            val input = rows.flatten().joinToString("\n")
            val translated = attempt { fallback(input, lang) }?.lines() ?: return@async
            if (translated.size != rows.sumOf { it.size }) return@async
            var start = 0
            for ((i, index) in indices.withIndex()) {
                val end = start + rows[i].size
                val lines = translated.subList(start, end)
                if (lines.indices.all { lines[it].isNotBlank() || rows[i][it].isBlank() })
                    output[index] = parts[index].copy(translated = lines.joinToString("\n"))
                start = end
            }
        }
    }.awaitAll()
    output.renderTranslation()
}
