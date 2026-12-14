// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.database.AlbumEntity
import xyz.goosegba.arc.core.database.AlbumGameEntity
import xyz.goosegba.arc.core.database.LibraryExtrasDao
import xyz.goosegba.arc.core.storage.RestoreReport
import java.util.UUID

/**
 * The player's own cartridge albums (X-LIB-03, owner choice A: own page behind a "收藏册" top-bar button). Independent of
 * the automatic series grouping and of the favourite star. Members are content ids, so a renamed, moved, re-imported or
 * temporarily missing game keeps its albums; deleting an album removes only the album and its memberships — never a
 * game, file, save or another album's membership. Public copy: `Collections/albums.json` (schema 1).
 */
object AlbumsHub {
    const val FILE = "Collections/albums.json"
    const val FORMAT = "gooseyarc-albums"
    const val SCHEMA = 1
    const val NAME_MAX = 40

    private var dao: LibraryExtrasDao? = null
    fun init(dao: LibraryExtrasDao) { this.dao = dao }
    private fun d() = checkNotNull(dao) { "AlbumsHub not initialised" }

    // One flow each (created on first use): a new flow per read would restart every collector with an empty list.
    val albums by lazy { d().observeAlbums() }
    val members by lazy { d().observeAlbumGames() }

    private fun clean(name: String) = name.trim().replace(Regex("\\s+"), " ").take(NAME_MAX)

    suspend fun create(name: String, now: Long = System.currentTimeMillis()): AlbumEntity = withContext(Dispatchers.IO) {
        val pos = (d().albums().maxOfOrNull { it.position } ?: -1) + 1
        AlbumEntity(UUID.randomUUID().toString(), clean(name).ifEmpty { "收藏册" }, null, pos, now, now).also { d().upsertAlbum(it); export() }
    }

    suspend fun rename(id: String, name: String) = withContext(Dispatchers.IO) {
        val a = d().album(id) ?: return@withContext
        val n = clean(name); if (n.isEmpty()) return@withContext
        d().upsertAlbum(a.copy(name = n, updatedAt = System.currentTimeMillis())); export()
    }

    /** The album's cover: one of its games (its cartridge cover is shown), or null for the first game. */
    suspend fun setCover(id: String, gameId: String?) = withContext(Dispatchers.IO) {
        val a = d().album(id) ?: return@withContext
        d().upsertAlbum(a.copy(coverGameId = gameId, updatedAt = System.currentTimeMillis())); export()
    }

    /** Moves an album one place up (-1) or down (+1) in the custom order. */
    suspend fun move(id: String, delta: Int) = withContext(Dispatchers.IO) {
        val list = d().albums().toMutableList()
        val i = list.indexOfFirst { it.id == id }; val j = i + delta
        if (i < 0 || j !in list.indices) return@withContext
        val x = list.removeAt(i); list.add(j, x)
        list.forEachIndexed { p, a -> if (a.position != p) d().upsertAlbum(a.copy(position = p)) }
        export()
    }

    /** Deletes the album and its memberships only (games, files, saves and other albums stay). */
    suspend fun delete(id: String) = withContext(Dispatchers.IO) { d().deleteAlbum(id); export() }

    /** Adds several games at once (already present ones are kept where they are). */
    suspend fun addGames(albumId: String, gameIds: Collection<String>, now: Long = System.currentTimeMillis()) = withContext(Dispatchers.IO) {
        val cur = d().albumGames().filter { it.albumId == albumId }
        var pos = (cur.maxOfOrNull { it.position } ?: -1) + 1
        for (g in gameIds) if (cur.none { it.gameId == g }) d().upsertAlbumGame(AlbumGameEntity(albumId, g, pos++, now))
        d().album(albumId)?.let { d().upsertAlbum(it.copy(updatedAt = now)) }
        export()
    }

    suspend fun removeGame(albumId: String, gameId: String) = withContext(Dispatchers.IO) {
        d().removeFromAlbum(albumId, gameId)
        d().album(albumId)?.let { a -> d().upsertAlbum(a.copy(coverGameId = a.coverGameId.takeIf { it != gameId }, updatedAt = System.currentTimeMillis())) }
        export()
    }

    /** "加入收藏册" sheet: the game ends up in exactly [albumIds]. */
    suspend fun setMembership(gameId: String, albumIds: Set<String>) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val cur = d().albumGames().filter { it.gameId == gameId }.map { it.albumId }.toSet()
        for (a in albumIds - cur) addGames(a, listOf(gameId), now)
        for (a in cur - albumIds) removeGame(a, gameId)
    }

    // ---- public copy ----

    suspend fun export() = withContext(Dispatchers.IO) {
        if (!StorageHub.initialized) return@withContext
        val members = d().albumGames().groupBy { it.albumId }
        val o = JSONObject().put("format", FORMAT).put("schema", SCHEMA).put("albums", JSONArray().apply {
            d().albums().forEach { a ->
                put(JSONObject().put("id", a.id).put("name", a.name).put("coverGameId", a.coverGameId ?: JSONObject.NULL).put("position", a.position)
                    .put("createdAt", a.createdAt).put("updatedAt", a.updatedAt)
                    .put("games", JSONArray().apply { members[a.id].orEmpty().sortedBy { it.position }.forEach { m -> put(JSONObject().put("gameId", m.gameId).put("position", m.position).put("addedAt", m.addedAt)) } }))
            }
        })
        StorageHub.export(FILE, o.toString(1).toByteArray())
    }

    /** Recovery: albums missing here come back with their members; an album already here is left as it is. */
    suspend fun restore(): RestoreReport = withContext(Dispatchers.IO) {
        val text = StorageHub.core.readPublicText(FILE) ?: return@withContext RestoreReport()
        val o = runCatching { JSONObject(text) }.getOrNull()
        if (o == null || o.optString("format") != FORMAT || o.optInt("schema") > SCHEMA) return@withContext RestoreReport(rejected = listOf(FILE to "not an albums file"))
        val arr = o.optJSONArray("albums") ?: JSONArray()
        var added = 0
        for (i in 0 until arr.length()) {
            val a = arr.getJSONObject(i)
            val id = a.optString("id").takeIf { it.isNotEmpty() } ?: continue
            if (d().album(id) != null) continue
            d().upsertAlbum(AlbumEntity(id, clean(a.optString("name")).ifEmpty { "收藏册" }, a.optString("coverGameId").takeIf { it.isNotEmpty() && it != "null" }, a.optInt("position"), a.optLong("createdAt"), a.optLong("updatedAt")))
            val gs = a.optJSONArray("games") ?: JSONArray()
            for (k in 0 until gs.length()) { val m = gs.getJSONObject(k); d().upsertAlbumGame(AlbumGameEntity(id, m.getString("gameId"), m.optInt("position"), m.optLong("addedAt"))) }
            added++
        }
        StorageHub.onEvents { StorageHub.core.adoptPublicText(FILE, text.toByteArray()) }
        if (added > 0) RestoreReport(restored = listOf("$FILE ($added)")) else RestoreReport(identical = listOf(FILE))
    }
}
