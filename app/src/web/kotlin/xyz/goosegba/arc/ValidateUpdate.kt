// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import java.io.File
import java.security.MessageDigest

internal fun validateUpdate(app: android.content.Context, file: File, release: ReleaseInfo, installed: PackageIdentity) {
    if (!file.isFile || file.length()!=release.size) throw InvalidUpdate()
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use {
        val b = ByteArray(128*1024)
        while (true) {
            val n=it.read(b)
            if(n<0) break
            digest.update(b,0,n)
        }
    }
    val info = app.packageManager.getPackageArchiveInfo(file.absolutePath,signatureFlags()) ?: throw InvalidUpdate()
    if (info.splitNames?.isNotEmpty()==true ||
        !release.accepts(installed,info.identity(),file.length(),digest.digest().lowerHex()))
        throw InvalidUpdate()
}
