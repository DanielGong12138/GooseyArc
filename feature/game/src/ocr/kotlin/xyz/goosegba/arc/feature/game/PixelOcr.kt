// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.Closeable
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Optional CPU-only line recognizer. One session per active game translation or manual scan.
 * All native work, including closing, is confined to recognitionWorker. */
internal class PixelOcr(private val context: Context) : Closeable {
    private val roundHistory = PixelLines.RoundHistory()
    private var attempted = false
    private var session: OrtSession? = null
    private var alphabet = ""
    private var workspace: FloatBuffer? = null
    private var scoreBuffer: FloatBuffer? = null
    private val scoreLimit = minOf(8L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 32) / 4

    private fun checkedAsset(name: String, length: Int, hash: String): ByteArray {
        val bytes = ByteArray(length)
        DataInputStream(context.assets.open("ocr/$name")).use {
            it.readFully(bytes)
            require(it.read() == -1)
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        require(digest.indices.all { i -> digest[i] == hash.substring(i * 2, i * 2 + 2).toInt(16).toByte() })
        return bytes
    }

    private fun open(): OrtSession? {
        if (attempted) return session
        attempted = true
        alphabet = checkedAsset("dictionary.utf8", 20253,
            "061517630bdd33508d90f4f67314e73a8ed16cba88260595fc8a00f640c82678").decodeToString()
        require(alphabet.length == 6905 && alphabet.last() == ' ' && '�' !in alphabet)
        val bytes = checkedAsset("tiny.onnx", 4462498,
            "fff25839546894a94a6cf417b8cc3079065cfbb859e7c67c3b01d627c1f447f8")
        val env = OrtEnvironment.getEnvironment()
        env.setTelemetry(false)
        return OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(if (Runtime.getRuntime().availableProcessors() >= 8) 4 else 2)
            options.setInterOpNumThreads(1)
            // A text box can disappear between frames. Do not spin during idle gameplay.
            options.addConfigEntry("session.intra_op.allow_spinning", "0")
            env.createSession(bytes, options).also { session = it }
        }
    }

    suspend fun prepare() = withContext(recognitionWorker) {
        try {
            open()
            Unit
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A missing optional asset leaves the existing readers available.
        } catch (_: LinkageError) {
            // No matching native runtime on this device.
        }
    }

    suspend fun read(image: AssistImage): String? =
        withContext(recognitionWorker) { GlyphReader.mask(image)?.let { read(image, it) } }

    suspend fun read(image: AssistImage, mask: BooleanArray): String? = withContext(recognitionWorker) {
        try {
            val first = infer(image.width, mask)
            if (first != null) return@withContext first
            ensureActive()
            val alternate = PixelLines.shadowInk(image.argb, image.width, mask)
                ?: PixelLines.withoutPrompt(image.argb, image.width, mask)
                ?: return@withContext null
            infer(image.width, alternate)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }
    }

    suspend fun recover(image: AssistImage, mask: BooleanArray): String? = withContext(recognitionWorker) {
        if (session == null) return@withContext null
        try {
            PixelLines.recover(image.argb, image.width, mask) { width, bits ->
                ensureActive()
                infer(width, bits, learn = false)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }
    }

    private suspend fun infer(stride: Int, mask: BooleanArray, learn: Boolean = true): String? {
        val lines = PixelLines.scan(mask, stride) ?: return null
        val model = open() ?: return null
        val result = ArrayList<String>()
        val round = PixelLines.RoundLetters(roundHistory)
        var offset = 0
        for (chunk in lines.chunked(4)) {
            currentCoroutineContext().ensureActive()
            val width = chunk.maxOf { it.scaledWidth }.coerceAtLeast(160).let { (it + 7) and -8 }
            val count = chunk.size * 3 * 48 * width
            val buffer = workspace?.takeIf { it.capacity() >= count }
                ?: ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
                    .also { workspace = it }
            buffer.clear()
            buffer.limit(count)
            for (row in chunk) row.write(mask, stride, width, buffer)
            buffer.flip()
            val dims = longArrayOf(chunk.size.toLong(), 3, 48, width.toLong())
            OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), buffer, dims).use { tensor ->
                // For the pinned model each 8 input columns yield one
                // vocabulary distribution. Avoid a second multi-MB copy on
                // ART. Let ORT own unusually large outputs to bound retention.
                val steps = width / 8
                val classes = alphabet.length + 1
                val size = chunk.size * steps * classes
                val target = if (size > scoreLimit) null else {
                    (scoreBuffer?.takeIf { it.capacity() >= size }
                        ?: ByteBuffer.allocateDirect(size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
                            .also { scoreBuffer = it }).apply { clear(); limit(size) }
                }
                val input = mapOf("x" to tensor)
                val shape = longArrayOf(dims[0], steps.toLong(), classes.toLong())
                val pinned = target?.let { OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), it, shape) }
                pinned.use {
                    val run = if (pinned == null) model.run(input)
                        else model.run(input, mapOf(model.outputNames.single() to pinned))
                    run.use { output ->
                        val data = output[0] as OnnxTensor
                        require(data.info.shape.contentEquals(shape))
                        val scores = target ?: data.floatBuffer
                        for (row in chunk) {
                            val text = PixelLines.decode(scores, steps, alphabet, row, mask, stride, round, offset) ?: return null
                            offset += text.length + 1
                            result.add(row.punctuation(text, mask, stride))
                        }
                    }
                }
            }
        }
        return round.resolve(result.joinToString("\n"), learn)
    }

    fun clearWorkspace() {
        roundHistory.clear()
        workspace = null
        scoreBuffer = null
    }

    override fun close() {
        attempted = true
        val old = session
        session = null
        clearWorkspace()
        old?.close()
    }
}
