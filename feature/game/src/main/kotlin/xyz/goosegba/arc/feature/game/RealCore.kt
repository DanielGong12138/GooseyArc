// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import android.net.Uri
import xyz.goosegba.arc.core.data.GbaSaveIds
import xyz.goosegba.arc.core.gamedata.GameDataStore
import xyz.goosegba.arc.core.gamedata.PrefsStore
import xyz.goosegba.arc.core.model.ImportRules
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.RomDigest
import xyz.goosegba.arc.core.model.RomIdentify
import android.os.ParcelFileDescriptor
import xyz.goosegba.arc.engine.api.CoreResult
import xyz.goosegba.arc.engine.runtime.NativeCoreSession
import java.io.File
import java.io.InputStream

private const val MAX_ROM = Platform.NDS_MAX_BYTES

/** Preserve the library's SAV identity even if a provider replaces a same-size file during launch. */
internal fun loadFc(input: InputStream, size: Long, id: String?, load: (ByteArray) -> Int): Int {
    if (id == null) return CoreResult.INVALID
    val image = RomIdentify.readFc(input, if (size == 0L) -1L else size) ?: return CoreResult.INVALID
    val digest = RomDigest.read(image.inputStream(), Platform.FC, image.size.toLong())
    return if (id == digest.full) load(image) else CoreResult.INVALID
}

/** An in-place patch may keep the same byte count but require a different save.
 * Only cartridges at or above the former prefix limit can have legacy keys. */
internal fun matchesLibraryRom(digest: RomDigest, id: String, legacy: (RomDigest) -> Boolean): Boolean =
    if (digest.exact64 || digest.legacy != null) legacy(digest) else digest.full == id

/** A zero library size means unknown. A supplied size must match the actual file or asset slice. */
internal fun validLaunchSize(platform: Platform, recorded: Long, actual: Long): Boolean =
    actual in ImportRules.MIN_BYTES..ImportRules.maxBytes(platform) && (recorded == 0L || recorded == actual)

/** Borrow regular descriptors only for the duration of the synchronous native load. */
internal fun loadRom(ctx: Context, source: String, core: NativeCoreSession, launch: GameLaunch? = null): Int = try {
    fun load(fd: ParcelFileDescriptor): Int {
        val size = fd.statSize
        if (launch == null) return core.loadGameFd(fd.fd, size)
        val id = launch.contentId ?: return CoreResult.INVALID
        if (!validLaunchSize(launch.platform, launch.romBytes, size)) return CoreResult.INVALID
        return core.loadCheckedGameFd(fd.fd, size, launch.platform) { image ->
            matchesLibraryRom(image, id) { GbaSaveIds.matchesLaunch(ctx, id, it) }
        }
    }
    val uriSource = source.startsWith("content:") || source.startsWith("file:")
    if (launch?.platform == Platform.FC) {
        val input = if (uriSource) ctx.contentResolver.openInputStream(Uri.parse(source))
            else File(source).inputStream()
        input?.use { loadFc(it, launch.romBytes, launch.contentId, core::loadGame) } ?: CoreResult.IO
    } else if (uriSource) {
        val uri = Uri.parse(source)
        ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { asset ->
            val descriptor = asset.parcelFileDescriptor
            val bytes = descriptor.statSize
            if (asset.startOffset == 0L && bytes > 0 &&
                (asset.declaredLength < 0 || asset.declaredLength == bytes)) {
                load(descriptor)
            } else {
                val recorded = launch?.romBytes ?: 0L
                val expected = if (asset.declaredLength < 0 && recorded > 0) recorded else asset.declaredLength
                if (launch != null && expected >= 0 && !validLaunchSize(launch.platform, recorded, expected))
                    return@use CoreResult.INVALID
                val limit = launch?.let { ImportRules.maxBytes(it.platform) } ?: MAX_ROM
                asset.createInputStream().use { loadStream(ctx, it, expected, limit, ::load) }
            }
        } ?: CoreResult.IO
    } else {
        ParcelFileDescriptor.open(File(source), ParcelFileDescriptor.MODE_READ_ONLY).use(::load)
    }
} catch (_: Exception) {
    CoreResult.IO
}

/** A pipe or an asset slice has no safe whole-file mapping. Use a bounded,
 * unlinked private file. Even process death leaves no ROM bytes in cache. */
private fun loadStream(
    ctx: Context, input: InputStream, expected: Long, limit: Long, load: (ParcelFileDescriptor) -> Int,
): Int {
    if (expected > limit || expected == 0L) return CoreResult.INVALID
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
                    if (n <= 0 || total > limit || (expected >= 0 && total > expected)) return CoreResult.IO
                    output.write(buffer, 0, n)
                }
                if (expected >= 0 && total != expected) return CoreResult.IO
            }
            load(fd)
        }
    } finally {
        if (file.exists()) file.delete()
    }
}

object RealCoreSaves {
    const val KEY = PrefsStore.SAV_CORE

    /**
     * Save isolation (owner request 2026-12-01 §11): a SAV written while MockCore ran this entry is test data. Before a
     * real core first uses the entry, such a SAV is renamed to `game.sav.mockcore-test` (kept, never loaded) and
     * the entry is marked as belonging to [coreId]. Save states carry their core in the header and are already
     * refused by another core (StateContainer compatibility check).
     */
    fun separateFromMockCore(data: GameDataStore, coreId: String) {
        data.prepareSavForCore(coreId)
    }
}
