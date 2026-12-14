// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.AtomicFile
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import xyz.goosegba.arc.engine.runtime.LocalLinkSession

internal data class LinkGame(val uri: Uri, val name: String, val platform: String) {
    companion object {
        fun select(context: Context, uri: Uri): LinkGame {
            require(uri.scheme == "content")
            val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: error("No filename")
            val platform = when (name.substringAfterLast('.', "").lowercase()) {
                "gb", "gbc" -> "GB"
                "gba" -> "GBA"
                "nds" -> "NDS"
                else -> error("Unknown cartridge")
            }
            return LinkGame(uri, name, platform)
        }
    }
}

/** The room never opens a normal library save, a user directory or a writable URI. */
internal class LinkSlot private constructor(private val file: AtomicFile) {
    private fun restore(): ByteArray? {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return null
        val data = file.openRead().use { stream ->
            require(stream.channel.size() in 33L..(32L * 1024 * 1024 + 32))
            stream.readBytes()
        }
        val save = data.copyOfRange(32, data.size)
        check(MessageDigest.isEqual(data.copyOfRange(0,32), sha().digest(save)))
        return save
    }

    fun persist(pair: LocalLinkSession, side: Int) {
        if (!pair.dirty(side)) return
        val save = checkNotNull(pair.save(side))
        require(save.size in 1..(32 * 1024 * 1024))
        val output = file.startWrite()
        try {
            output.write(sha().digest(save))
            output.write(save)
            output.fd.sync()
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
        check(save.contentEquals(restore()))
        pair.markSaved(side)
    }

    companion object {
        private fun sha() = MessageDigest.getInstance("SHA-256")

        fun open(context: Context, game: LinkGame, side: Int, pair: LocalLinkSession): LinkSlot {
            val rom = File.createTempFile("link-", ".tmp", context.cacheDir)
            try {
                RandomAccessFile(rom, "rw").use { tmp ->
                    check(rom.delete()) // descriptor only, including on process death
                    val hash = sha()
                    val max = (if (game.platform == "NDS") 512L else 32L) * 1024 * 1024
                    checkNotNull(context.contentResolver.openInputStream(game.uri)).use { stream ->
                        val block = ByteArray(65536)
                        while (true) {
                            val n = stream.read(block)
                            if (n < 0) break
                            require(n > 0 && tmp.filePointer + n <= max)
                            hash.update(block, 0, n)
                            tmp.write(block, 0, n)
                        }
                    }
                    val mem = ActivityManager.MemoryInfo()
                    context.getSystemService(ActivityManager::class.java)?.let { manager ->
                        manager.getMemoryInfo(mem)
                        require(!mem.lowMemory && tmp.length() < mem.availMem - mem.threshold)
                    }
                    val id = hash.digest().joinToString("") { "%02x".format(it) }
                    val directory = File(context.noBackupFilesDir, "local-link/$id")
                    check(directory.isDirectory || directory.mkdirs())
                    val slot = LinkSlot(AtomicFile(File(directory, "player-$side.sav")))
                    ParcelFileDescriptor.dup(tmp.fd).use { pair.load(side, it.fd, tmp.length(), slot.restore()) }
                    return slot
                }
            } finally {
                if (rom.exists()) rom.delete()
            }
        }
    }
}
