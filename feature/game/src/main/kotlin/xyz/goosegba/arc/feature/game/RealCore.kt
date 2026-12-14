// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import android.net.Uri
import xyz.goosegba.arc.core.gamedata.GameDataStore
import android.os.ParcelFileDescriptor
import xyz.goosegba.arc.engine.api.CoreResult
import xyz.goosegba.arc.engine.runtime.NativeCoreSession
import java.io.File
import java.io.InputStream

private const val MAX_ROM = 512L * 1024 * 1024

/** Borrow regular descriptors only for the duration of the synchronous native load. */
internal fun loadRom(ctx: Context, source: String, core: NativeCoreSession): Int = try {
    if (source.startsWith("content:")) {
        val uri = Uri.parse(source)
        ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { asset ->
            val descriptor = asset.parcelFileDescriptor
            val bytes = descriptor.statSize
            if (asset.startOffset == 0L && bytes > 0 &&
                (asset.declaredLength < 0 || asset.declaredLength == bytes)) {
                core.loadGameFd(descriptor.fd, bytes)
            } else {
                asset.createInputStream().use { loadStream(ctx, it, asset.declaredLength, core) }
            }
        } ?: CoreResult.IO
    } else {
        ParcelFileDescriptor.open(File(source), ParcelFileDescriptor.MODE_READ_ONLY).use {
            core.loadGameFd(it.fd, it.statSize)
        }
    }
} catch (_: Exception) {
    CoreResult.IO
}

/** A pipe or an asset slice has no safe whole-file mapping. Use a bounded,
 * unlinked private file. Even process death leaves no ROM bytes in cache. */
private fun loadStream(ctx: Context, input: InputStream, expected: Long, core: NativeCoreSession): Int {
    if (expected > MAX_ROM || expected == 0L) return CoreResult.INVALID
    val file = File.createTempFile("ga-stream-", ".tmp", ctx.cacheDir)
    try {
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE).use { fd ->
            if (!file.delete()) return CoreResult.IO
            ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(fd.fileDescriptor)).use { output ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n == -1) break
                    total += n
                    if (n <= 0 || total > MAX_ROM || (expected >= 0 && total > expected)) return CoreResult.IO
                    output.write(buffer, 0, n)
                }
                if (expected >= 0 && total != expected) return CoreResult.IO
            }
            core.loadGameFd(fd.fd, fd.statSize)
        }
    } finally {
        if (file.exists()) file.delete()
    }
}

object RealCoreSaves {
    const val KEY = "savCore"

    /**
     * Save isolation (owner request 2026-12-01 §11): a SAV written while MockCore ran this entry is test data. Before a
     * real core first uses the entry, such a SAV is renamed to `game.sav.mockcore-test` (kept, never loaded) and
     * the entry is marked as belonging to [coreId]. Save states carry their core in the header and are already
     * refused by another core (StateContainer compatibility check).
     */
    fun separateFromMockCore(data: GameDataStore, coreId: String) {
        val owner = data.prefs[KEY]
        if (owner == coreId) return
        val sav = data.sav.file
        if (sav.isFile) sav.renameTo(File(sav.parentFile, sav.name + ".mockcore-test"))
        data.prefs.set(KEY, coreId)
    }
}
