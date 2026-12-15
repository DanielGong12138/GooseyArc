// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.io.IOException
import java.io.RandomAccessFile
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*

// Only fixed public paths. No session, game, or text is included in a request.
internal suspend fun downloadSegments(
    files: ModelFiles, hashes: List<String>, block: Int, tick: (Long) -> Unit,
    connect: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
) = coroutineScope {
    require(block > 0 && hashes.size.toLong() == (files.size + block - 1) / block)
    val completed = AtomicLong()
    val lanes = minOf(3, hashes.size)
    val previousLength = files.resume.length()
    if (previousLength > files.size) files.resume.delete()
    val progressLock = Any()
    List(lanes) { lane ->
        launch(Dispatchers.IO) {
            val bytes = ByteArray(128 * 1024)
            RandomAccessFile(files.resume, "rw").use { file ->
                for (i in lane until hashes.size step lanes) {
                    ensureActive()
                    val offset = i.toLong() * block
                    val length = minOf(files.size - offset, block.toLong()).toInt()
                    fun transfer(input: java.io.InputStream?): Boolean {
                        file.seek(offset)
                        val hash = MessageDigest.getInstance("SHA-256")
                        var left = length
                        while (left > 0) {
                            ensureActive()
                            val size = minOf(bytes.size, left)
                            val n = if (input == null) file.read(bytes, 0, size) else input.read(bytes, 0, size)
                            if (n <= 0) return false
                            if (input != null) file.write(bytes, 0, n)
                            hash.update(bytes, 0, n)
                            left -= n
                        }
                        return (input == null || input.read() < 0) &&
                            hash.digest().joinToString("") { "%02x".format(it) } == hashes[i]
                    }
                    if (offset + length > previousLength || !transfer(null)) {
                        for (attempt in 0..2) {
                            ensureActive()
                            val url = URL("https://gooseyarc.com/models/m2m100-df94ff80014c/$i.gam")
                            val c = connect(url)
                            try {
                                c.instanceFollowRedirects = false
                                c.useCaches = false
                                c.connectTimeout = 10000
                                c.readTimeout = 20000
                                c.setRequestProperty("Accept-Encoding", "identity")
                                if (c.responseCode != 200 || c.contentLengthLong !in listOf(-1L, length.toLong())) throw IOException()
                                if (!c.inputStream.use { transfer(it) }) throw ModelFiles.InvalidPack()
                                break
                            } catch (e: IOException) {
                                if (attempt == 2) throw e
                            } finally { c.disconnect() }
                            delay(500L * (attempt + 1))
                        }
                    }
                    synchronized(progressLock) { tick(completed.addAndGet(length.toLong())) }
                }
                file.fd.sync()
            }
        }
    }.joinAll()
    ensureActive()
    val context = currentCoroutineContext()
    val digest = MessageDigest.getInstance("SHA-256")
    files.resume.inputStream().use { input ->
        val bytes = ByteArray(128 * 1024)
        while (true) {
            context.ensureActive()
            val n = input.read(bytes)
            if (n < 0) break
            digest.update(bytes, 0, n)
        }
    }
    if (files.resume.length() != files.size || digest.digest().joinToString("") { "%02x".format(it) } != files.sha) {
        files.resume.delete()
        throw ModelFiles.InvalidPack()
    }
    ensureActive()
    Files.move(files.resume.toPath(), files.current.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    Unit
}
