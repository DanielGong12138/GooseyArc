// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/** Never load data into the native reader before its signed-in-app digest matches. */
internal class ModelFiles(private val dir: File, val sha: String, val size: Long) {
    val current = File(dir, "$sha.gam")
    private val part = File(dir, "incoming.part")
    internal val resume = File(dir, "$sha.partial")

    private fun checkedStream(input: InputStream, output: java.io.OutputStream?, tick: (Long) -> Unit): Boolean {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(128 * 1024)
        var n = 0L
        while (true) {
            tick(n)
            val count = input.read(buffer)
            if (count == -1) break
            n += count
            if (n > size || count == 0) return false
            hash.update(buffer, 0, count)
            output?.write(buffer, 0, count)
        }
        return n == size && hash.digest().joinToString("") { "%02x".format(it) } == sha
    }

    fun valid(tick: (Long) -> Unit): Boolean = current.isFile && current.length() == size &&
        current.inputStream().use { checkedStream(it, null, tick) }

    fun install(source: InputStream, tick: (Long) -> Unit) {
        try {
            part.outputStream().use {
                if (!checkedStream(source, it, tick)) throw InvalidPack()
                it.fd.sync()
            }
            tick(size)
            Files.move(part.toPath(), current.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            part.delete()
        }
    }

    fun clean(includeCurrent: Boolean) {
        part.delete()
        if (includeCurrent || current.isFile) resume.delete()
        for (file in dir.listFiles().orEmpty()) {
            if ((includeCurrent || file != current) && file.name.matches(Regex("[a-f0-9]{64}[.]gam")) && !file.delete())
                throw IOException()
        }
    }

    class InvalidPack : IOException()
}

// Fixed, uncompressed ZIP. Only ModelFiles.install/valid can make a file visible
// to the reader. No paths from the archive are interpreted or extracted.
internal object EnglishPack {
    const val BYTES = 80_722_722L
    const val DIGEST = "7e3881f2a6f21475eb57ce3d8b678ef3d45db266666b97246c5178104e262ad8"
    const val WEIGHTS_OFFSET = 64L
    const val WEIGHTS_SIZE = 79_585_600L
    private const val TOKEN_OFFSET = 79_585_722L
    const val TOKEN_BYTES = 1_124_360

    fun files(base: File) = ModelFiles(File(base, "optional-en-zh"), DIGEST, BYTES)

    fun tokens(file: File): OpusTokens = readTokens(file, false)

    // Preserve the original Apache notices in the pinned ZIP. The upstream
    // attribution travels separately so existing installations keep their digest.
    fun credits(file: File, attribution: String): String {
        if (DIGEST !in attribution) throw IOException("Mismatched model attribution")
        return attribution.trimEnd() + "\n\n" + readPackCredits(file, "NOTICE.txt", "LICENSE.txt")
    }

    // The two stored ZIP layouts have identical weight sizes and entry offsets.
    fun readTokens(file: File, fromChinese: Boolean): OpusTokens {
        require(file.length() == if (fromChinese) ChinesePack.BYTES else BYTES)
        val bytes = ByteArray(if (fromChinese) ChinesePack.TOKEN_BYTES else TOKEN_BYTES)
        file.inputStream().use { input ->
            input.channel.position(TOKEN_OFFSET)
            java.io.DataInputStream(input).readFully(bytes)
        }
        return OpusTokens(java.io.DataInputStream(bytes.inputStream()), fromChinese)
    }
}

// Optional local import only. Separate identity, vocabulary and licence from en-zh.
internal object ChinesePack {
    const val BYTES = 80_734_644L
    const val DIGEST = "53df2f121712e24a6a0a9b20a2a129b014b16ed1b13f1ed4c9cf1fa286bd28d3"
    const val TOKEN_BYTES = 1_124_769
    fun files(base: File) = ModelFiles(File(base, "optional-zh-en"), DIGEST, BYTES)
    fun tokens(file: File): OpusTokens = EnglishPack.readTokens(file, true)

    fun credits(file: File): String = readPackCredits(file, "NOTICE.txt", "LICENSE.txt", "MODEL-CARD.md")
}

// Only called with verified packs. Never extract paths or load model weights.
private fun readPackCredits(file: File, vararg names: String): String =
    java.util.zip.ZipFile(file).use { zip ->
        names.joinToString("\n\n") { name ->
            val entry = zip.getEntry(name) ?: throw IOException("Missing model notice")
            if (entry.size !in 1L..32768L || entry.method != java.util.zip.ZipEntry.STORED) {
                throw IOException("Invalid model notice")
            }
            val bytes = ByteArray(entry.size.toInt())
            java.io.DataInputStream(zip.getInputStream(entry)).use { it.readFully(bytes) }
            bytes.toString(Charsets.UTF_8)
        }
    }

object TranslationPack {
    internal const val BYTES = 486756480L
    internal const val DIGEST = "df94ff80014c801dbd53914c662d8735cdeb72f5088702944e8035856480aa9e"
    internal enum class Phase { EMPTY, CHECKING, TRANSFER, READY, INVALID, NO_SPACE, FAILED }
    internal data class Status(val phase: Phase, val bytes: Long = 0)
    private class Installation {
        private val state = MutableStateFlow(Status(Phase.EMPTY))
        internal val status = state.asStateFlow()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private var job: Job? = null
        var root: ModelFiles? = null
            private set

        @Synchronized fun check(files: ModelFiles) {
            if (root != null) return
            root = files
            if (files.current.parentFile?.isDirectory == true) run(Phase.CHECKING) { f, tick ->
                f.clean(false)
                if (!f.current.exists()) Phase.EMPTY
                else if (f.valid(tick)) Phase.READY
                else { f.clean(true); Phase.INVALID }
            }
        }

        @Synchronized fun run(initial: Phase, action: suspend (ModelFiles, (Long) -> Unit) -> Phase) {
            val files = root ?: return
            if (job?.isCompleted == false) return
            state.value = Status(initial)
            job = scope.launch {
                try {
                    ensureActive()
                    val dir = files.current.parentFile ?: throw IOException()
                    if (!dir.isDirectory && !dir.mkdirs()) throw IOException()
                    val phase = action(files) { n ->
                        ensureActive()
                        if (n - state.value.bytes >= 1024 * 1024) state.value = Status(initial, n)
                    }
                    state.value = Status(phase)
                } catch (_: CancellationException) {
                    state.value = Status(Phase.EMPTY)
                } catch (_: ModelFiles.InvalidPack) {
                    state.value = Status(Phase.INVALID)
                } catch (_: Exception) {
                    state.value = Status(if (isActive) Phase.FAILED else Phase.EMPTY)
                }
            }.also { task ->
                task.invokeOnCompletion { cause ->
                    // Cancellation may win before the worker enters its try block.
                    synchronized(this@Installation) {
                        if (job === task && cause is CancellationException && state.value.phase == Phase.TRANSFER)
                            state.value = Status(Phase.EMPTY)
                    }
                }
            }
        }

        @Synchronized internal fun cancel() {
            if (state.value.phase == Phase.TRANSFER) job?.cancel()
        }

        @Synchronized fun verified(): File? =
            root?.current?.takeIf { state.value.phase == Phase.READY }
    }

    private val main = Installation()
    private val english = Installation()
    private val chinese = Installation()
    internal val chineseStatus = chinese.status
    private fun bilingual(fromChinese: Boolean) = if (fromChinese) chinese else english
    internal val status = main.status
    internal val englishStatus = english.status
    internal val available get() = main.root != null
    internal var downloadUrl = ""
        private set

    @Synchronized fun configure(context: Context, url: String) {
        if (main.root != null) return
        val digest = try {
            context.assets.open("translation/weights.sha256").bufferedReader(Charsets.US_ASCII).use { it.readText() }
        } catch (_: IOException) { return }
        if (digest != "$DIGEST\n") return
        downloadUrl = url
        main.check(ModelFiles(File(context.noBackupFilesDir, "optional-m2m"), DIGEST, BYTES))
        english.check(EnglishPack.files(context.noBackupFilesDir))
        chinese.check(ChinesePack.files(context.noBackupFilesDir))
    }

    internal fun obtain(context: Context, uri: Uri?, github: Boolean = false) {
        val app = context.applicationContext
        main.run(Phase.TRANSFER) { files, tick ->
            val segmented = uri == null && !github
            if (!segmented) files.resume.delete()
            val existing = if (segmented) files.resume.length().coerceAtMost(BYTES) else 0L
            if (app.noBackupFilesDir.usableSpace < BYTES - existing + 16L * 1024 * 1024) return@run Phase.NO_SPACE
            if (uri != null) {
                if (uri.scheme != "content") throw IOException()
                (app.contentResolver.openInputStream(uri) ?: throw IOException()).use { files.install(it, tick) }
            } else if (segmented) downloadSegments(files, modelSegments, 16 * 1024 * 1024, tick)
            else download(files, URL(downloadUrl), tick)
            Phase.READY
        }
    }

    // Only the versioned public file is requested. No game, text, language or device ID is sent.
    internal fun download(
        files: ModelFiles,
        start: URL,
        tick: (Long) -> Unit,
        connect: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
    ) {
        var url = start
        repeat(4) {
            if (url.protocol != "https" || url.userInfo != null || url.port !in listOf(-1, 443) ||
                url.host !in setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com"))
                throw IOException()
            val conn = connect(url)
            try {
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.connectTimeout = 10000
                conn.readTimeout = 15000
                conn.setRequestProperty("Accept-Encoding", "identity")
                tick(0)
                when (conn.responseCode) {
                    301, 302, 303, 307, 308 -> url = URL(url, conn.getHeaderField("Location") ?: throw IOException())
                    200 -> {
                        if (conn.contentLengthLong !in listOf(-1L, files.size)) throw ModelFiles.InvalidPack()
                        conn.inputStream.use { files.install(it, tick) }
                        return
                    }
                    else -> throw IOException()
                }
            } finally {
                conn.disconnect()
            }
        }
        throw IOException()
    }

    internal fun cancel() = main.cancel()
    internal fun cancelPack(fromChinese: Boolean) = bilingual(fromChinese).cancel()
    internal fun removePack(fromChinese: Boolean) = bilingual(fromChinese).run(Phase.CHECKING) { files, _ ->
        files.clean(true)
        Phase.EMPTY
    }

    internal fun obtainPack(context: Context, uri: Uri, fromChinese: Boolean) {
        val app = context.applicationContext
        val pack = bilingual(fromChinese)
        if (status.value.phase != Phase.READY || pack.status.value.phase == Phase.READY) return
        pack.run(Phase.TRANSFER) { files, tick ->
            if (uri.scheme != "content") throw IOException()
            if (app.noBackupFilesDir.usableSpace < files.size + 8L * 1024 * 1024) return@run Phase.NO_SPACE
            (app.contentResolver.openInputStream(uri) ?: throw IOException()).use { files.install(it, tick) }
            Phase.READY
        }
    }

    internal fun englishFile(): File? = english.verified()
    internal fun chineseFile(): File? = chinese.verified()

    internal fun remove() = main.run(Phase.CHECKING) { files, _ -> files.clean(true); Phase.EMPTY }

    internal fun open(): ParcelFileDescriptor? {
        val file = main.verified() ?: return null
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }
}
