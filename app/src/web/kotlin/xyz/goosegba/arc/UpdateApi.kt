// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.content.Context
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

internal const val WEBSITE = "https://gooseyarc.com"
internal class UpdateHttp(val status: Int) : IOException()

internal fun JSONObject.release(): ReleaseInfo {
    if (getInt("schema") != 1 || getString("packageName") != OFFICIAL_ID ||
        getString("channel") != "web") throw InvalidUpdate()
    val logs = getJSONObject("changelog")
    return ReleaseInfo(getInt("versionCode"), getString("versionName"), getLong("size"),
        getLong("publishedAt"), logs.optString("zh-CN"), logs.optString("en"),
        getString("sha256"), getString("signerSha256"), getInt("minVersionCode")).also {
        if (!it.wellFormed() || it.published > System.currentTimeMillis()/1000 + 300) throw InvalidUpdate()
    }
}

/** Production endpoint is fixed. No URL, certificate or installer intent comes from a manifest. */
internal class UpdateApi(private val context: Context) {
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val device by lazy {
        val id = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        require(id != null && id.matches(Regex("[a-fA-F0-9]{1,16}")))
        ("$OFFICIAL_ID/web-device/v1/" + id.lowercase(Locale.ROOT)).toByteArray().hexDigest()
    }
    private val key by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = "gooseyarc.web.update.p256.v1"
        if (!store.containsAlias(alias)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256).build())
            }.generateKeyPair()
        }
        store.getEntry(alias, null) as KeyStore.PrivateKeyEntry
    }
    private val publicKey get() = key.certificate.publicKey.encoded
    private val keyId get() = publicKey.hexDigest()
    fun reference() = (device.takeLast(8) + " · " + keyId.take(8)).uppercase(Locale.ROOT)

    private fun connection(path: String) = (URL(WEBSITE + path).openConnection() as HttpsURLConnection).apply {
        connectTimeout = 12000
        readTimeout = 20000
        useCaches = false
        instanceFollowRedirects = false
        setRequestProperty("Accept-Encoding","identity")
        setRequestProperty("User-Agent", "GooseyArc-Website/" + BuildConfig.VERSION_NAME)
    }

    private fun json(path: String, body: JSONObject? = null): JSONObject? {
        val c = connection(path)
        try {
            c.setRequestProperty("Accept","application/json")
            if (body != null) {
                c.requestMethod = "POST"
                c.setRequestProperty("Content-Type","application/json")
                c.setRequestProperty("Origin", WEBSITE)
                c.doOutput = true
                val request = body.toString().toByteArray()
                c.setFixedLengthStreamingMode(request.size)
                c.outputStream.use { it.write(request) }
            }
            if (c.responseCode == 204 && body == null) return null
            if (c.responseCode != 200) throw UpdateHttp(c.responseCode)
            if (c.contentType?.substringBefore(';')?.trim() != "application/json") throw InvalidUpdate()
            val out = ByteArrayOutputStream()
            c.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (out.size() + n > 1024 * 1024) throw InvalidUpdate()
                    out.write(buffer,0,n)
                }
            }
            return JSONObject(out.toString("UTF-8"))
        } finally { c.disconnect() }
    }
    fun manifest() = json("/api/store/update/manifest")
    fun history(): List<ReleaseInfo> {
        val data = json("/api/store/update/history") ?: return emptyList()
        if (data.getInt("schema") != 1) throw InvalidUpdate()
        val rows = data.getJSONArray("releases")
        return List(minOf(rows.length(),20)) { rows.getJSONObject(it).release() }
    }

    fun authorize(target: ReleaseInfo?): String {
        val identity = context.installedIdentity()
        if (!identity.official || target?.permits(identity) == false) throw InvalidUpdate()
        val time = System.currentTimeMillis() / 1000L
        val nonce = encoder.encodeToString(ByteArray(24).also { SecureRandom().nextBytes(it) })
        val path = if (target == null) ENROLL else TICKET
        val proof = updateProof(path,device,keyId,time,nonce,identity.code.toInt(),target)
        val signature = signProof(key.privateKey,proof)
        val body = JSONObject().put("device",device).put("keyId",keyId).put("timestamp",time)
            .put("nonce",nonce).put("signature",signature)
        if (target == null) body.put("publicKey",encoder.encodeToString(publicKey))
        else body.put("versionCode",target.code).put("currentVersionCode",identity.code).put("sha256",target.sha256)
        val response = json(path,body) ?: throw InvalidUpdate()
        val result = response.getString(if (target == null) "requestId" else "token")
        if (!result.matches(Regex("[A-Za-z0-9_-]{32}")) ||
            response.getLong("expiresAt") !in (time+1)..(time+1200)) throw InvalidUpdate()
        return result
    }

    suspend fun read(release: ReleaseInfo, offset: Long, token: String, write: suspend (InputStream) -> Unit) {
        val c = connection("/api/store/update/file")
        try {
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Range", "bytes=$offset-" + release.chunkEnd(offset))
            c.setRequestProperty("If-Range", "\"" + release.sha256 + "\"")
            val status = c.responseCode
            if (status != 206 && status != 200) throw UpdateHttp(status)
            if (!release.acceptsResponse(status,offset,c.contentLengthLong,c.getHeaderField("Content-Range"),
                c.contentEncoding,c.getHeaderField("ETag"),c.getHeaderField("X-GooseyArc-SHA256"))) throw InvalidUpdate()
            c.inputStream.use { write(it) }
        } finally { c.disconnect() }
    }
}
