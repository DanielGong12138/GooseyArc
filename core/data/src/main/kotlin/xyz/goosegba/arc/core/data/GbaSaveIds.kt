// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import xyz.goosegba.arc.core.database.GameEntity
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.RomDigest
import java.io.File
import java.io.IOException

/** Keep old save keys in place. Never transfer them by name, size or a shared prefix alone. */
object GbaSaveIds {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("gba-legacy-sha256", Context.MODE_PRIVATE)
    internal fun owner(ctx: Context, id: String) = prefs(ctx).getString(id, null)

    @Synchronized private fun bind(ctx: Context, id: String, full: String): Boolean {
        val existing = owner(ctx, id)
        if (existing != null) return existing == full
        return prefs(ctx).edit().putString(id, full).commit()
    }

    /** Only the library's existing source may establish a previously unknown legacy binding. */
    internal fun remember(ctx: Context, game: GameEntity, removing: Boolean, check: () -> Unit = {}) {
        if (game.platform != Platform.GBA_EXTENDED.name || game.sizeBytes < RomDigest.PREFIX ||
            owner(ctx, game.id) != null) return
        if (game.sizeBytes == RomDigest.PREFIX) {
            bind(ctx, game.id, game.id)
            return
        }
        val source = game.sourceUri
        val digest = try {
            val stream = when {
                source == null -> null
                source.startsWith("content:") || source.startsWith("file:") -> ctx.contentResolver.openInputStream(Uri.parse(source))
                else -> File(source).inputStream()
            }
            stream?.use { RomDigest.read(it, Platform.GBA_EXTENDED, game.sizeBytes, check) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
        if (digest?.legacy == game.id) bind(ctx, game.id, digest.full)
        else if (removing && digest == null) bind(ctx, game.id, "") // reserve inaccessible old data
    }

    /** Called only for the original library entry, never for a newly selected replacement. */
    fun matchesLaunch(ctx: Context, id: String, digest: RomDigest): Boolean {
        if (digest.legacy == id) return bind(ctx, id, digest.full)
        if (digest.exact64) return id == digest.storageId("") || id == digest.storageId(owner(ctx, digest.full))
        return id == digest.full
    }
}
