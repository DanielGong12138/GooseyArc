// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.IOException
import java.text.Normalizer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume

// Independent idle-expiring workers. Never run OCR or inference on the emulation,
// audio or UI thread. Native compute workers inherit this thread's scheduling priority.
internal fun translationDispatcher(
    name: String, priority: Int = android.os.Process.THREAD_PRIORITY_BACKGROUND,
) =
    ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>()) { job ->
        Thread({
            android.os.Process.setThreadPriority(priority)
            job.run()
        }, name)
    }.asCoroutineDispatcher()

internal val translationWorker by lazy {
    translationDispatcher("GaTranslation", android.os.Process.THREAD_PRIORITY_DEFAULT + 2)
}

// Normalize contracted negatives at the model boundary. Do not rewrite
// names, a quoted token in isolation, or sentence-initial inverted questions.
internal object EnglishNegation {
    private val negative = Regex("""(?i)\b(is|are|was|were|do|does|did|ca|could|wo|would|sha|should|have|has|had|must|might|need)n['’]t\b""")
    private val expandedNegative = Regex("""(?i)\b(?:not|never|cannot|nothing|nobody|neither|nowhere|none|nor|without|no(?!\.))\b""")
    fun containsNegative(input: String): Boolean =
        expandedNegative.containsMatchIn(input) || negative.containsMatchIn(input)

    private val complex = Regex("""(?i)\b(?:unless|without|except|neither|nor|none|no|however|though|although|not (?:only|all|until)|never (?:too|enough))\b""")
    private val contrast = Regex("""(?i)\bbut\b""")
    private val questionTag = Regex(
        """(?i),\s*(?:is|are|was|were|do|does|did|ca|could|wo|would|should|have|has|had)n['’]t\s+(?:I|it|you|he|she|we|they|there|that)(?:\s+(?:think|agree|reckon|say|believe))?\s*\?[!"'”’\s]*$"""
    )
    private val translatedTag = Regex("""(?:不是吗|不是嗎|对不对|對不對|不对吗|不對嗎)[?？!！。."”’\s]*$""")
    private val digits = Regex("""\d+""")
    // A bare 未 or 别 inside a proper name, noun or adverb is weak evidence.
    private val polarity = Regex("""[没沒]有?|不(?!管|论|論|小心|经意|經意|知不觉|知不覺|得不)|未(?:曾|能|有)|勿|(?<!\p{L})[別别](?!人|的)|無法|无法|禁止""")
    private val split = Regex("""[\s,，。.!！?？;；:：、]+""")
    private val saving = Regex("""(?i)\bsav(?:e|ed|ing)\b""")
    private val particles = "。了啊呀吧呢嘛着著的"
    private val modal = Regex("""^(?:可以|能够|能夠|应该|應該|需要|已经|已經|能|会|會|要|可|该|該|得)""")

    // Preserve full context for multiple negatives, contrast and negation idioms.
    fun single(input: String): Boolean {
        if (complex.containsMatchIn(input) ||
            expandedNegative.findAll(input).count() + negative.findAll(input).count() != 1) return false
        // Sentence-initial "But" has no second predicate to reverse. A
        // confirmation tag is safe only if its counterpart survives as well.
        return contrast.findAll(input).none { it.range.first > 0 } || questionTag.containsMatchIn(input)
    }

    // Reject the whole candidate on polarity loss, a contradictory echo or
    // changed numbers. Never shorten a translation to make it pass.
    fun preserved(input: String, output: String): Boolean {
        if (questionTag.containsMatchIn(input) != translatedTag.containsMatchIn(output)) return false
        val mark = polarity.findAll(output).singleOrNull() ?: return false
        if (digits.findAll(input).map { it.value }.toList() !=
            digits.findAll(output).map { it.value }.toList()) return false
        if (saving.containsMatchIn(input) && "保存" !in output && "存档" !in output && "存檔" !in output)
            return false
        val clauses = split.split(output).filter(String::isNotEmpty)
        val negativePart = clauses.firstOrNull { polarity.containsMatchIn(it) } ?: return false
        val tail = split.split(output.substring(mark.range.last + 1), limit = 2).first().trimEnd { it in particles }
        val predicate = modal.replaceFirst(tail, "").ifEmpty { tail }
        if (predicate.none { it in '\u3400'..'\u9fff' }) return false
        return clauses.none { it != negativePart && it.trimEnd { c -> c in particles }.endsWith(predicate) }
    }

    fun expand(input: String): String = negative.replace(input) { match ->
        val before = input.substring(0, match.range.first).trimEnd().lastOrNull()
        if (before == null || !before.isLetterOrDigit()) return@replace match.value
        val verb = match.groupValues[1].lowercase()
        val expanded = when (verb) {
            "ca" -> "cannot"
            "wo" -> "will not"
            "sha" -> "shall not"
            else -> "$verb not"
        }
        if (match.value.last().isUpperCase()) expanded.uppercase() else expanded
    }
}

// Uncontract Korean past tense for the tokenizer only. Do not touch a known
// word or substitute guessed glyphs in the OCR text.
internal fun expandKoreanPast(text: String, missing: (Char) -> Boolean) = buildString {
    for ((i, c) in text.withIndex()) {
        val index = c - '가'
        if (c !in '가'..'힣' || index % 28 != 20 || !missing(c)) {
            append(c)
            continue
        }
        val vowel = index / 28 % 21
        val stem = when (vowel) {
            6 -> 20 // ㅕ -> ㅣ + 었
            9 -> 8  // ㅘ -> ㅗ + 았
            10 -> 11 // ㅙ -> ㅚ + 었
            14 -> 13 // ㅝ -> ㅜ + 었
            else -> null
        }
        when {
            stem != null -> {
                append('가' + (index / 588 * 588 + stem * 28))
                append(if (vowel == 9) '았' else '었')
            }
            c == '땠' && text.getOrNull(i - 1) == '어' -> append("떠했")
            else -> append(c)
        }
    }
}

// Localized nouns for compounds missing from the fixed tokenizer. Substitute
// only in model input, and only if doing so actually reduces unknown tokens.
internal object RareItems {
    private val nouns = listOf(
        "drawer|引き出し|抽屉|抽屜|cajón|tiroir|Schublade|서랍",
        "anvil|金床|铁砧|鐵砧|yunque|enclume|Amboss|모루",
        "door bolt|かんぬき|门闩|門閂|pestillo|verrou|Türriegel|빗장",
    ).map { it.split('|') }

    fun forTarget(text: String, dst: String): String {
        val target = MenuTerms.languages.indexOf(dst)
        if (target < 0 || dst.startsWith("zh")) return text
        var input = text
        for (row in nouns) {
            val name = " " + row[target] + " "
            input = input.replace(row[2], name).replace(row[3], name)
        }
        return input
    }
}

internal class PieceTable(stream: DataInputStream) {
    private val languages = listOf("en", "ja", "es", "zh")
    private val whitespace = Regex("[\\p{Z}\\s]+")
    private val ids = HashMap<String, Int>(180000)
    private val languageIds: IntArray
    private val words: Array<String>
    private val scores: FloatArray
    private val vocabSize: Int

    init {
        require(stream.readInt() == 0x47414231)
        vocabSize = stream.readInt()
        val count = stream.readInt()
        require(vocabSize == 128004 && count in vocabSize..130000)
        languageIds = IntArray(4) { stream.readInt() }
        scores = FloatArray(count)
        words = Array(count) { i ->
            scores[i] = stream.readFloat()
            val bytes = ByteArray(stream.readUnsignedShort())
            stream.readFully(bytes)
            String(bytes, Charsets.UTF_8).also { ids[it] = i }
        }
        WideGlyphs.useVocabulary(words)
    }

    // GAB1 stores only the original four IDs. The pinned weights already
    // include the rest: 128004 + index in special_tokens_map.json.
    fun language(code: String): Int? = when (val tag = code.substringBefore('-')) {
        "de" -> 128020
        "fr" -> 128028
        "ko" -> 128052
        else -> languageIds.getOrNull(languages.indexOf(tag))
    }

    fun encode(source: Int, text: String): IntArray? {
        val inputText = when (source) {
            languageIds[0] -> GameEnglish.multilingualInput(text)
            languageIds[1] -> JapaneseDates.normalize(text)
            else -> text
        }
        val clean = Normalizer.normalize(inputText, Normalizer.Form.NFKC).trim()
            .replace(whitespace, "▁")
        if (clean.isBlank() || clean.length > 512) return null
        val parts = mutableListOf("▁")
        var at = 0
        while (at < clean.length) {
            val next = at + Character.charCount(clean.codePointAt(at))
            parts.add(clean.substring(at, next))
            at = next
        }
        // Higher scores merge first. Preserve the leftmost pair on ties.
        fun score(i: Int) = ids[parts[i] + parts[i + 1]]?.let { scores[it] } ?: Float.NEGATIVE_INFINITY
        val pairs = MutableList(parts.size - 1) { score(it) }
        while (pairs.isNotEmpty()) {
            val best = pairs.indices.maxBy { pairs[it] }
            if (!pairs[best].isFinite()) break
            parts[best] = parts[best] + parts.removeAt(best + 1)
            pairs.removeAt(best)
            if (best > 0) pairs[best - 1] = score(best - 1)
            if (best < pairs.size) pairs[best] = score(best)
        }
        if (parts.size > 254) return null
        val input = IntArray(parts.size + 2)
        input[0] = source
        for ((i, token) in parts.withIndex()) {
            input[i + 1] = ids[token]?.takeIf { it < vocabSize } ?: 3
        }
        input[input.lastIndex] = 2
        return input
    }

    // These unambiguous compound nouns contain a missing glyph in GAB1.
    // Never replace the standalone character, a partially matched word or the OCR.
    fun sourceTokens(text: String, tag: String, source: Int, dst: String): IntArray? {
        if (tag == "ko") {
            val original = encode(source, text) ?: return null
            if (3 !in original) return original
            val expanded = expandKoreanPast(text) { it.toString() !in ids }
            val retry = if (expanded != text) encode(source, expanded) else null
            return if (retry != null && retry.count { it == 3 } < original.count { it == 3 }) retry else original
        }
        if (!tag.startsWith("zh")) return encode(source, text)
        val normalized = if (tag == "zh-TW") OfflineModel.chinese(text, "zh-CN") ?: text else text
        val original = encode(source, normalized) ?: return null
        if (3 !in original) return original
        val readable = RareItems.forTarget(normalized, dst).replace("铠甲", "盔甲").replace("鎧甲", "盔甲")
            .replace("铃铛", "铃").replace("鈴鐺", "铃")
            .replace("栅栏", "围栏").replace("柵欄", "围栏")
            .replace("匕首", "短刀")
        val candidate = if (readable == normalized) null else encode(source, readable)
        if (candidate != null && candidate.count { it == 3 } < original.count { it == 3 }) return candidate
        if (normalized != text) {
            val unchanged = encode(source, text)
            if (unchanged != null && unchanged.count { it == 3 } < original.count { it == 3 }) return unchanged
        }
        return original
    }

    fun decode(output: IntArray): String? {
        if (output.any { it !in 4 until vocabSize }) return null
        return output.joinToString("") { words[it] }.replace('▁', ' ').trim().ifBlank { null }
    }
}

// Confined to one inference worker. A queue turn collects the other ready
// clauses without a timer. Each row retains its own input, result and lifetime.
internal class TranslationBatch @JvmOverloads constructor(
    private val worker: CoroutineDispatcher,
    private val dense: Boolean = Runtime.getRuntime().run {
        availableProcessors() >= 8 && maxMemory() >= 192L * 1024 * 1024 &&
            System.getProperty("os.arch").orEmpty() in listOf("aarch64", "arm64")
    },
    private val compute: (Array<IntArray>, AtomicBoolean) -> Array<IntArray?>?,
) {
    private class Request(val input: IntArray, val reply: CancellableContinuation<IntArray?>) {
        var lane = 0
    }
    private val queue = ArrayDeque<Request>()

    suspend fun translate(tokens: OpusTokens, text: String): String? {
        val request = EnglishInput(text)
        val input = tokens.encode(request.source)?.takeUnless { 1 in it } ?: return null
        val output = submit(input) ?: return null
        return tokens.decode(output)?.let(request::restore)?.takeIf(TranslationEcho::usable)
    }

    suspend fun translate(table: PieceTable, input: IntArray, target: String): String? {
        val result = submit(input)?.let(table::decode) ?: return null
        return when (target) {
            "zh-TW" -> OfflineModel.chinese(result, target)
            "zh-CN" -> OfflineModel.chinese(result, target) ?: result
            else -> result
        }
    }

    suspend fun submit(input: IntArray): IntArray? = suspendCancellableCoroutine { reply ->
        queue.addLast(Request(input, reply))
        if (queue.size == 1) schedule()
    }

    private fun schedule(): Unit = worker.dispatch(EmptyCoroutineContext) {
        val batch = ArrayList<Request>(8)
        // Large pages share weight reads when all rows are short. Never hold
        // a ready job waiting for more text, and never reorder a long sentence.
        var compact = dense && queue.size > 8
        var tokens = 0
        while (queue.isNotEmpty() && batch.size < 24) {
            val request = queue.first()
            if (!request.reply.isActive) {
                queue.removeFirst()
                continue
            }
            tokens += request.input.size
            compact = compact && request.input.size <= 16 && tokens <= 160
            if (!compact && batch.size >= 8) break
            batch.add(queue.removeFirst())
        }
        if (queue.isNotEmpty()) schedule()
        if (batch.isEmpty()) return@dispatch
        val stop = AtomicBoolean()
        for (request in batch) request.reply.invokeOnCancellation {
            if (batch.none { it.reply.isActive }) stop.set(true)
        }
        // A target-specific queue can receive the same clause from several blocks
        // before the first reply is cached. Coalesce only inside the selected FIFO
        // batch, retaining every caller's cancellation and post-processing.
        val inputs = Array(batch.size) { batch[it].input }
        var lanes = 1
        for (i in 1 until batch.size) {
            val request = batch[i]
            var lane = 0
            while (lane < lanes && !inputs[lane].contentEquals(request.input)) lane++
            if (lane == lanes) inputs[lanes++] = request.input
            request.lane = lane
        }
        val shared = lanes != batch.size
        val results = try {
            if (stop.get()) null else compute(if (shared) Array(lanes) { inputs[it] } else inputs, stop)
        } catch (_: UnsatisfiedLinkError) {
            null
        } catch (_: Exception) {
            null
        }
        for (request in batch) {
            val output = results?.getOrNull(request.lane)
            request.reply.resume(if (shared) output?.copyOf() else output)
        }
    }
}

/** Only verified local resources. Never send a game frame, text or model query over the network. */
object OfflineModel {
    // All access to the vocabulary and native sessions is confined to translationWorker.
    // Only used on translationWorker. M2M has one Chinese token for both scripts.
    private val converters = mutableMapOf<String, android.icu.text.Transliterator>()
    internal fun chinese(text: String, dst: String): String? {
        if (android.os.Build.VERSION.SDK_INT < 29) return null
        val id = if (dst == "zh-TW") "Simplified-Traditional" else "Traditional-Simplified"
        return try {
            converters.getOrPut(id) { android.icu.text.Transliterator.getInstance(id) }.transliterate(text)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private var table: PieceTable? = null
    private var englishTable: OpusTokens? = null
    // Worker-confined. A single pinned digest is accepted. A removed pack
    // cannot serve a new session, even if its vocabulary is still in memory.
    private var chineseTable: OpusTokens? = null
    private fun chinesePieces(file: java.io.File) =
        chineseTable ?: ChinesePack.tokens(file).also { chineseTable = it }
    private external fun openHandle(fd: Int, length: Long): Long
    private external fun openEnglishHandle(fd: Int, offset: Long, length: Long): Long
    private external fun generateBatch(
        handle: Long, target: Int, inputs: Array<IntArray>, cancelled: AtomicBoolean,
    ): Array<IntArray?>?
    private external fun closeHandle(handle: Long)
    private external fun generate(
        handle: Long, tokens: IntArray, target: Int, cancelled: AtomicBoolean,
    ): IntArray?

    private fun pieces(context: Context): PieceTable =
        table ?: context.assets.open("translation/bpe.gam").buffered(65536).use {
            PieceTable(DataInputStream(it)).also { parsed -> table = parsed }
        }

    private fun englishPieces(context: Context): OpusTokens =
        englishTable ?: (TranslationPack.englishFile()?.let(EnglishPack::tokens) ?: context.assets.open("translation/en-zh/tokens.gam").use {
            val bytes = ByteArray(EnglishPack.TOKEN_BYTES)
            DataInputStream(it).readFully(bytes)
            require(it.read() == -1)
            OpusTokens(DataInputStream(bytes.inputStream()))
        }).also { englishTable = it }

    private val ready get() = TranslationPack.status.value.phase == TranslationPack.Phase.READY

    private fun englishTarget(dst: String) =
        dst == "zh-CN" || dst == "zh-TW" && android.os.Build.VERSION.SDK_INT >= 29

    internal suspend fun prepareTables(context: Context, src: String, dst: String) = withContext(translationWorker) {
        if (!ready || src == dst) return@withContext
        if (dst.startsWith("zh")) chinese("漢字", dst)
        if (dst != "zh-CN" && (src == GameLanguage.AUTO || src == "zh-TW")) chinese("漢字", "zh-CN")
        if (englishTarget(dst) && (src == "en" || src == GameLanguage.AUTO || src == "ja")) {
            try {
                englishPieces(context)
                if (src == "en") return@withContext
            } catch (_: IOException) {
                // Optional development pack absent.
            } catch (_: IllegalArgumentException) {
                // Fall through to the installed model.
            }
        }
        // WideGlyphs needs the multilingual vocabulary even when the first
        // sentence is translated by a smaller bilingual model.
        prepareVocabulary(context)
        if (dst == "en" && (src == GameLanguage.AUTO || src.startsWith("zh"))) {
            val file = TranslationPack.chineseFile()
            if (file == null) chineseTable = null
            else try {
                chinesePieces(file)
            } catch (_: IOException) {
                // Pack removal can race prewarming. The base model remains available.
            } catch (_: IllegalArgumentException) {
                // A damaged optional table must not prevent recognition.
            }
        }
        Unit
    }

    internal suspend fun prepareVocabulary(context: Context) = withContext(translationWorker) {
        if (table == null && ready) {
            try {
                pieces(context)
            } catch (_: IOException) {
                // Retry on demand if the asset could not be opened.
            }
        }
        Unit
    }

    internal class Session(private val context: Context) {
        // Pause menus may remove and recreate the overlay while this session
        // is still resumed. Retain the native reader, never its image buffer.
        val lineReader = PixelOcr(context)
        private var handle = 0L
        private var englishHandle = 0L
        private var chineseHandle = 0L
        private var closed = false

        private fun openEnglish(fd: Int, offset: Long, length: Long): OpusTokens? {
            require(length == EnglishPack.WEIGHTS_SIZE)
            val tokens = englishPieces(context)
            if (closed || !ready) return null
            System.loadLibrary("ga_runtime")
            englishHandle = openEnglishHandle(fd, offset, length)
            return tokens.takeIf { englishHandle != 0L }
        }

        // Both the pinned import and optional development assets use the same vocabulary.
        private val english: OpusTokens? by lazy(LazyThreadSafetyMode.NONE) {
            try {
                val file = TranslationPack.englishFile()
                if (file != null) {
                    android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use {
                        openEnglish(it.fd, EnglishPack.WEIGHTS_OFFSET, EnglishPack.WEIGHTS_SIZE)
                    }
                } else context.assets.openFd("translation/en-zh/weights-opus.gam").use {
                    openEnglish(it.parcelFileDescriptor.fd, it.startOffset, it.length)
                }
            } catch (_: IOException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: UnsatisfiedLinkError) {
                null
            }
        }

        // Unlike en-zh this single-target Marian model has no language prefix.
        // Keep it session-local and map it only for English output.
        private val chineseTokens: OpusTokens? by lazy(LazyThreadSafetyMode.NONE) {
            val file = TranslationPack.chineseFile() ?: return@lazy null
            try {
                val tokens = chinesePieces(file)
                if (closed || !ready) return@lazy null
                System.loadLibrary("ga_runtime")
                android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use {
                    chineseHandle = openEnglishHandle(it.fd, EnglishPack.WEIGHTS_OFFSET, EnglishPack.WEIGHTS_SIZE)
                }
                tokens.takeIf { chineseHandle != 0L }
            } catch (_: IOException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: UnsatisfiedLinkError) {
                null
            }
        }

        private fun model(): Long {
            if (handle == 0L && !closed && ready) {
                System.loadLibrary("ga_runtime")
                handle = TranslationPack.open()?.use { openHandle(it.fd, TranslationPack.BYTES) } ?: 0L
            }
            return handle
        }

        suspend fun prepare(src: String, dst: String) = withContext(translationWorker) {
            if (closed || !ready) return@withContext
            // Automatic mode can switch models as soon as the next block arrives.
            if (dst == "en" && (src == GameLanguage.AUTO || src.substringBefore('-') == "zh")) {
                val prepared = chineseTokens
                // Do not block the small decoder on opening a second 464 MiB
                // model. Other source languages still open it on first use.
                if (prepared != null) return@withContext
            }
            if (englishTarget(dst) && (src == "en" || src == GameLanguage.AUTO || src == "ja")) {
                val prepared = english
                if (src == "en" && prepared != null) return@withContext
            }
            prepareVocabulary(context)
            ensureActive()
            try {
                model()
            } catch (_: IOException) {
                // The pack may have been removed since the layer opened.
            } catch (_: UnsatisfiedLinkError) {
                // Local menu translation still works without a native runtime.
            }
            Unit
        }

        // Rows in one batch share a decoder prefix, never attention or token histories.
        private val queues = mutableMapOf<Int, TranslationBatch>()
        private fun queue(target: Int) = queues.getOrPut(target) {
            TranslationBatch(translationWorker) { inputs, cancelled ->
                val active = when (target) {
                    0 -> chineseHandle
                    5 -> englishHandle
                    else -> handle
                }
                when {
                    closed || !ready || active == 0L -> null
                    inputs.size == 1 -> arrayOf(generate(active, inputs[0], target, cancelled))
                    else -> generateBatch(active, target, inputs, cancelled)
                }
            }
        }

        private suspend fun translateChinese(text: String): String? {
            val tokens = chineseTokens ?: return null
            val input = tokens.encode(text)?.takeUnless { 1 in it } ?: return null
            val output = queue(0).submit(input) ?: return null
            return tokens.decode(output)?.takeIf { result ->
                !closed && ready && result.any { it in 'a'..'z' || it in 'A'..'Z' } &&
                    TranslationEcho.usable(result)
            }
        }

        private suspend fun translateEnglish(text: String): String? {
            if (!GameEnglish.bilingualAlphabet(text)) return null
            val tokens = english ?: return null
            return queue(5).translate(tokens, text)?.takeIf { !closed && ready }
        }

        suspend fun translate(text: String, src: String, dst: String): String? = withContext(translationWorker) {
            if (closed || !ready || text.isBlank() || text.length > 512) return@withContext null
            try {
                // The stream also sends independent sentences extracted from a
                // longer line. Match only complete clauses before tokenization.
                MenuTerms.reply(text, src, dst)?.let { return@withContext it }
                if (src == "ko") KoreanWeather.translate(text, dst)?.let { return@withContext it }
                if (dst == "en" && src.substringBefore('-') == "zh") {
                    translateChinese(text)?.let { return@withContext it }
                    if (closed || !ready) return@withContext null
                }
                val sentence = if (src == "en") EnglishNegation.expand(text) else text
                val negative = src == "en" && EnglishNegation.containsNegative(sentence)
                if (src == "en" && englishTarget(dst) && (!negative || EnglishNegation.single(sentence))) {
                    translateEnglish(sentence)?.takeIf { !negative || EnglishNegation.preserved(sentence, it) }?.let { raw ->
                        val converted = chinese(raw, dst)
                        if (converted != null || dst == "zh-CN")
                            return@withContext TranslationEcho.clean(text, converted ?: raw)
                    }
                    if (closed || !ready) return@withContext null
                }
                val pieces = pieces(context)
                val source = pieces.language(src.substringBefore('-')) ?: return@withContext null
                val target = pieces.language(dst) ?: return@withContext null
                if (source == target) return@withContext if (src != dst && dst.startsWith("zh")) chinese(text, dst) else null
                val input = pieces.sourceTokens(sentence, src, source, dst)
                    ?: if (sentence != text) pieces.sourceTokens(text, src, source, dst) ?: return@withContext null
                    else return@withContext null
                ensureActive()
                if (model() == 0L) return@withContext null
                queue(target).translate(pieces, input, dst)?.takeIf { !closed && ready && TranslationEcho.usable(it) }?.let {
                    if (dst.startsWith("zh")) TranslationEcho.clean(text, it) else it
                }
            } catch (_: IOException) {
                null
            } catch (_: UnsatisfiedLinkError) {
                null
            }
        }

        suspend fun close() = withContext(NonCancellable + translationWorker) {
            closed = true
            if (handle != 0L) closeHandle(handle)
            if (englishHandle != 0L) closeHandle(englishHandle)
            if (chineseHandle != 0L) closeHandle(chineseHandle)
            chineseHandle = 0L
            handle = 0L
            englishHandle = 0L
            withContext(recognitionWorker) { lineReader.close() }
        }
    }

    internal suspend fun <T> withSession(context: Context, block: suspend (Session) -> T): T {
        val session = Session(context)
        try {
            return block(session)
        } finally {
            session.close()
        }
    }

    suspend fun translate(context: Context, text: String, src: String, dst: String): String? =
        withSession(context) { it.translate(text, src, dst) }
}

internal suspend fun translateOffline(context: Context, text: String, src: String, dst: String) =
    OfflineModel.translate(context, text, src, dst)
