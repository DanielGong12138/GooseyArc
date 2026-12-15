// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.URL
import java.security.cert.Certificate
import java.util.concurrent.CancellationException
import javax.net.ssl.HttpsURLConnection
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Exercise the production download and atomic install path without DNS or a published release. */
class ModelDownloadTest {
    @get:Rule val tmp = TemporaryFolder()
    private val start = URL("https://github.com/example/product/releases/download/v1/weights.gam")
    private val files by lazy {
        ModelFiles(tmp.root, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", 3)
    }

    private class Reply(
        url: URL,
        val code: Int,
        val location: String? = null,
        val length: Long = 3,
        val body: InputStream = "abc".byteInputStream(),
    ) : HttpsURLConnection(url) {
        var closed = false
        var readBody = false
        override fun getResponseCode(): Int {
            assertFalse(instanceFollowRedirects)
            assertFalse(useCaches)
            assertTrue(connectTimeout > 0 && readTimeout > 0)
            assertEquals("identity", getRequestProperty("Accept-Encoding"))
            return code
        }
        override fun getHeaderField(name: String) = if (name == "Location") location else null
        override fun getContentLengthLong() = length
        override fun getInputStream() = body.also { readBody = true }
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun connect() = Unit
        override fun getCipherSuite() = error("unused")
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = error("unused")
    }

    private fun assertInstalled() {
        assertTrue(files.valid {})
        assertEquals(listOf(files.current), tmp.root.listFiles()!!.toList())
    }

    @Test fun followsApprovedRedirectsAndVerifiesEvenWithoutContentLength() {
        val replies = mutableListOf<Reply>()
        val progress = mutableListOf<Long>()
        TranslationPack.download(files, start, { progress.add(it) }) { url ->
            when (url.host) {
                "github.com" -> Reply(url, 302, "https://release-assets.githubusercontent.com/weights.gam?asset=1")
                "release-assets.githubusercontent.com" -> Reply(url, 200, length = -1)
                else -> error("unexpected host")
            }.also { replies.add(it) }
        }
        assertEquals(2, replies.size)
        assertTrue(replies.all { it.closed })
        assertFalse(replies.first().readBody)
        assertEquals(3L, progress.last())
        assertInstalled()
    }

    @Test fun rejectsRedirectsOutsideTheDownloadPolicyBeforeConnecting() {
        for (target in listOf(null, "http://github.com/x", "https://other.invalid/x",
            "https://user@github.com/x", "https://github.com:444/x")) {
            val reply = Reply(start, 307, target)
            val failure = runCatching {
                TranslationPack.download(files, start, {}) {
                    assertFalse(reply.closed)
                    reply
                }
            }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertTrue(reply.closed && !reply.readBody)
            assertFalse(files.current.exists())
        }
    }

    @Test fun capsRedirectsAndClosesEveryResponse() {
        val replies = mutableListOf<Reply>()
        val failure = runCatching {
            TranslationPack.download(files, start, {}) {
                Reply(it, 308, "/loop").also { reply -> replies.add(reply) }
            }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals(4, replies.size)
        assertTrue(replies.all { it.closed && !it.readBody })
    }

    @Test fun serverErrorsTimeoutAndWrongDataNeverReplaceInstalledPack() {
        files.install("abc".byteInputStream()) {}
        val broken = object : InputStream() {
            var first = true
            override fun read(): Int {
                if (first) { first = false; return 97 }
                throw SocketTimeoutException()
            }
        }
        for (reply in listOf(Reply(start, 503), Reply(start, 200, length = 4),
            Reply(start, 200, body = broken), Reply(start, 200, body = "abd".byteInputStream()))) {
            val failure = runCatching { TranslationPack.download(files, start, {}) { reply } }.exceptionOrNull()
            assertTrue(failure is IOException)
            if (reply.code != 200 || reply.length != 3L) assertFalse(reply.readBody)
            if (reply.body === broken) assertTrue(failure is SocketTimeoutException)
            assertTrue(reply.closed)
            assertInstalled()
        }
    }

    @Test fun cancellingTransferCleansPartialAndAllowsRetry() {
        val reply = Reply(start, 200)
        val failure = runCatching {
            TranslationPack.download(files, start, { if (it > 0) throw CancellationException() }) { reply }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertTrue(reply.closed && reply.readBody)
        assertTrue(tmp.root.listFiles()!!.isEmpty())
        TranslationPack.download(files, start, {}) { Reply(it, 200) }
        assertInstalled()
    }

    @Test fun resumeRevalidatesEveryBlockAndSkipsOnlyGoodBytes() = kotlinx.coroutines.runBlocking {
        fun digest(s: String) = java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }
        files.resume.writeText("axc")
        val good = listOf("a","b","c").map(::digest)
        downloadSegments(files, good, 1, {}) { url ->
            assertEquals("https://gooseyarc.com/models/m2m100-df94ff80014c/1.gam", url.toString())
            Reply(url, 200, length = 1, body = "b".byteInputStream())
        }
        assertInstalled()
        assertFalse(files.resume.exists())
        try {
            downloadSegments(files, listOf(digest("abd")), 3, {}) { url ->
                Reply(url, 200, body = "abd".byteInputStream())
            }
            fail("Full model hash mismatch")
        } catch (_: ModelFiles.InvalidPack) {}
        assertInstalled()
    }
}
