// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.data.storage.SafTree
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.data.storage.StorageStatus
import xyz.goosegba.arc.core.model.Game
import java.io.File

/**
 * Where a game's file lives and whether GooseyArc may delete it (E1-D, owner supplement 十): only a copy GooseyArc made —
 * in the public GooseyArc ROMs folder or inside the app — and only after the player confirmed. A file in a folder of the
 * player's own choosing is never deleted. Deleting the file never removes the library entry, saves, notes, screenshots or
 * album memberships; the game then shows as needing to be linked again.
 */
object RomFiles {
    enum class Place { GOOSEYARC_FOLDER, APP_COPY, PLAYERS_OWN, NONE }

    data class Location(val place: Place, val fileName: String, val shown: String, val available: Boolean, val needsGrant: Boolean)

    /** Path below the channel root for a document of the granted GooseyArc tree, else null. */
    private fun publicPath(uri: Uri): String? {
        val t = StorageHub.tree() ?: return null
        val doc = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
        return if (uri.authority == SafTree.AUTHORITY && doc.startsWith(t.rootDocId + "/")) doc.removePrefix(t.rootDocId + "/") else null
    }

    private fun isOursByPath(uri: Uri): Boolean = runCatching {
        uri.authority == SafTree.AUTHORITY && DocumentsContract.getDocumentId(uri).startsWith(StorageHub.channelDocId + "/")
    }.getOrDefault(false)

    suspend fun locate(ctx: Context, g: Game): Location = withContext(Dispatchers.IO) {
        val src = g.source ?: return@withContext Location(Place.NONE, "", "", false, false)
        if (!src.startsWith("content://")) {
            val f = File(src)
            return@withContext Location(Place.APP_COPY, f.name, f.name, f.isFile, false)
        }
        val uri = Uri.parse(src)
        val readable = runCatching { ctx.contentResolver.openInputStream(uri)?.use { true } ?: false }.getOrDefault(false)
        if (isOursByPath(uri)) {
            val rel = publicPath(uri) ?: runCatching { DocumentsContract.getDocumentId(uri).removePrefix(StorageHub.channelDocId + "/") }.getOrDefault("")
            val grantLost = StorageHub.refreshStatus() != StorageStatus.GRANTED
            return@withContext Location(Place.GOOSEYARC_FOLDER, rel.substringAfterLast('/'), StorageHub.shownPath + "/" + rel, readable, grantLost)
        }
        val name = runCatching { DocumentsContract.getDocumentId(uri).substringAfterLast('/') }.getOrDefault(g.title)
        Location(Place.PLAYERS_OWN, name, name, readable, false)
    }

    /** After the player confirmed. Returns false when the file could not be deleted (or may not be). */
    suspend fun delete(ctx: Context, g: Game): Boolean = withContext(Dispatchers.IO) {
        val src = g.source ?: return@withContext false
        if (!src.startsWith("content://")) {
            val f = File(src)
            val romDir = File(ctx.filesDir, "roms")
            if (!f.canonicalPath.startsWith(romDir.canonicalPath + File.separator)) return@withContext false
            return@withContext f.delete() || !f.exists()
        }
        val uri = Uri.parse(src)
        val rel = publicPath(uri) ?: return@withContext false
        val t = StorageHub.tree() ?: return@withContext false
        runCatching { t.delete(rel) || !t.exists(rel) }.getOrDefault(false)
    }
}
