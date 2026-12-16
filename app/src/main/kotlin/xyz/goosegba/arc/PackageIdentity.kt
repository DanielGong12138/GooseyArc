// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

internal fun ByteArray.hexDigest(): String =
    MessageDigest.getInstance("SHA-256").digest(this).lowerHex()

internal fun ByteArray.lowerHex(): String = buildString(size * 2) {
    val hex = "0123456789abcdef"
    for (b in this@lowerHex) {
        append(hex[b.toInt().ushr(4) and 15])
        append(hex[b.toInt() and 15])
    }
}

@Suppress("DEPRECATION")
internal fun signatureFlags() = if (Build.VERSION.SDK_INT >= 28)
    PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

@Suppress("DEPRECATION")
internal fun PackageInfo.identity(): PackageIdentity {
    // Compare the current signer only. A certificate from the signing history or
    // one member of an unrelated multi-signer set cannot stand in for G2.
    val current = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
    val code = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()
    return PackageIdentity(packageName, code, versionName.orEmpty(), current?.singleOrNull()?.toByteArray()?.hexDigest())
}

internal fun Context.installedIdentity(): PackageIdentity =
    packageManager.getPackageInfo(packageName, signatureFlags()).identity()
