// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

internal class InvalidUpdate : java.io.IOException()
internal const val ENROLL = "/api/store/update/enroll"
internal const val TICKET = "/api/store/update/ticket"
internal const val MAX_UPDATE_BYTES = 48L * 1024 * 1024
private val digest = Regex("[0-9a-f]{64}")

internal fun ReleaseInfo.wellFormed() = code > 0 && minimum in 1 until code &&
    name.matches(Regex("""[0-9]{1,7}\.[0-9]{1,7}\.[0-9]{1,7}""")) && size in 1..MAX_UPDATE_BYTES &&
    published > 0 && sha256.matches(digest) && signer == G2_SHA256

internal fun ReleaseInfo.permits(installed: PackageIdentity) =
    wellFormed() && installed.official && installed.code >= minimum && installed.code < code

internal fun ReleaseInfo.accepts(installed: PackageIdentity, archive: PackageIdentity, bytes: Long, hash: String) =
    permits(installed) && archive.official && archive.code == code.toLong() &&
        archive.name == name && bytes == size && sha256 == hash

internal fun ReleaseInfo.sameBinary(other: ReleaseInfo?) = other != null && code == other.code &&
    sha256 == other.sha256 && size == other.size && signer == other.signer && name == other.name

internal fun updateProof(path: String, device: String, keyId: String, time: Long, nonce: String,
                         current: Int, target: ReleaseInfo?): ByteArray {
    require(path == if (target == null) ENROLL else TICKET)
    require(device.matches(digest) && keyId.matches(digest) && nonce.matches(Regex("[A-Za-z0-9_-]{32}")))
    val lines = mutableListOf("$OFFICIAL_ID/web/update/v1", "POST", path, device, keyId, time.toString(), nonce)
    if (target != null) {
        require(target.wellFormed() && current in target.minimum until target.code)
        lines.addAll(listOf(current.toString(), target.code.toString(), target.sha256))
    }
    return lines.joinToString("\n").toByteArray(Charsets.UTF_8)
}

internal fun ReleaseInfo.chunkEnd(offset: Long) = minOf(size,offset + 4L*1024*1024) - 1

internal fun ReleaseInfo.acceptsResponse(status: Int, offset: Long, contentLength: Long, range: String?,
                                        encoding: String?, tag: String?, hash: String?) =
    offset in 0 until size && (encoding == null || encoding.equals("identity", true)) &&
    contentLength == chunkEnd(offset) + 1 - offset && tag == "\"$sha256\"" && hash == sha256 &&
    (status == 200 && offset == 0L && chunkEnd(offset) == size-1 && range == null ||
     status == 206 && range == "bytes $offset-" + chunkEnd(offset) + "/$size")

// DER signatures match Node's default verification format. Only the embedded public key
// leaves the keystore, and only when the user requests registration of the installation.
internal fun signProof(key: java.security.PrivateKey, message: ByteArray): String =
    java.security.Signature.getInstance("SHA256withECDSA").run {
        initSign(key)
        update(message)
        java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(sign())
    }
