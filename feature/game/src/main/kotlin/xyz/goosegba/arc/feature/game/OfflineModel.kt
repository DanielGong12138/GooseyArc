// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.IOException
import java.text.Normalizer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

// One idle-expiring, low-priority worker. Never run OCR or inference on the emulation,
// audio or UI thread. Native compute workers inherit this thread's scheduling priority.
internal val translationWorker by lazy {
    ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>()) { job ->
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            job.run()
        }, "GaTranslation")
    }.asCoroutineDispatcher()
}

private class PieceTable(stream: DataInputStream) {
    private val languages = listOf("en", "ja", "es", "zh")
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
    }

    fun language(code: String): Int? = languageIds.getOrNull(languages.indexOf(code))

    fun encode(source: Int, text: String): IntArray? {
        val clean = Normalizer.normalize(text, Normalizer.Form.NFKC).trim()
            .replace(Regex("[\\p{Z}\\s]+"), "▁")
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

    fun decode(output: IntArray): String? {
        if (output.any { it !in 4 until vocabSize }) return null
        return output.joinToString("") { words[it] }.replace('▁', ' ').trim().ifBlank { null }
    }
}

/** Only verified local resources. Never send a game frame, text or model query over the network. */
object OfflineModel {
    private val lock = Mutex()
    private var table: PieceTable? = null

    private external fun generate(fd: Int, offset: Long, length: Long, tokens: IntArray, target: Int): IntArray?

    suspend fun translate(context: Context, text: String, src: String, dst: String): String? =
        withContext(translationWorker) {
            if (text.isBlank() || text.length > 512) return@withContext null
            lock.withLock {
                try {
                    if (TranslationPack.status.value.phase != TranslationPack.Phase.READY) return@withLock null
                    val assets = context.assets
                    val pieces = table ?: assets.open("translation/bpe.gam").buffered(65536).use {
                        PieceTable(DataInputStream(it)).also { parsed -> table = parsed }
                    }
                    val source = pieces.language(src.substringBefore('-')) ?: return@withLock null
                    // This model has no dedicated Traditional Chinese target.
                    val target = pieces.language(if (dst == "zh-CN") "zh" else dst) ?: return@withLock null
                    if (source == target) return@withLock null
                    val input = pieces.encode(source, text) ?: return@withLock null
                    ensureActive()
                    System.loadLibrary("ga_runtime")
                    val output = TranslationPack.open()?.use {
                        generate(it.fd, 0L, TranslationPack.BYTES, input, target)
                    }
                    ensureActive()
                    output?.let { pieces.decode(it) }
                } catch (_: IOException) {
                    null
                } catch (_: UnsatisfiedLinkError) {
                    null
                }
            }
        }
}

internal suspend fun translateOffline(context: Context, text: String, src: String, dst: String) =
    OfflineModel.translate(context, text, src, dst)
