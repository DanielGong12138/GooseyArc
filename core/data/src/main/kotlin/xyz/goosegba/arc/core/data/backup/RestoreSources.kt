// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data.backup

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import xyz.goosegba.arc.core.backup.Action
import xyz.goosegba.arc.core.backup.BackupRecord
import xyz.goosegba.arc.core.backup.Category
import xyz.goosegba.arc.core.backup.MiniJson
import xyz.goosegba.arc.core.backup.PlanItem
import xyz.goosegba.arc.core.backup.RecordSource
import xyz.goosegba.arc.core.backup.RestoreMode
import xyz.goosegba.arc.core.backup.RestoreOptions
import xyz.goosegba.arc.core.backup.RestorePart
import xyz.goosegba.arc.core.backup.RestoreTx
import xyz.goosegba.arc.core.backup.StagedBackup
import xyz.goosegba.arc.core.backup.canonical
import xyz.goosegba.arc.core.data.AlbumsHub
import xyz.goosegba.arc.core.data.NotesHub
import xyz.goosegba.arc.core.data.PlayStatsHub
import xyz.goosegba.arc.core.data.ScreenshotsHub
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.database.AlbumEntity
import xyz.goosegba.arc.core.database.AlbumGameEntity
import xyz.goosegba.arc.core.database.GameDao
import xyz.goosegba.arc.core.database.GamePrefsEntity
import xyz.goosegba.arc.core.database.LibraryExtrasDao
import xyz.goosegba.arc.core.database.NoteEntity
import xyz.goosegba.arc.core.database.PlayDayEntity
import xyz.goosegba.arc.core.database.PlaySessionEntity
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.storage.PublicChecks
import xyz.goosegba.arc.core.storage.SafeWrite
import xyz.goosegba.arc.core.storage.StorageCore
import java.io.File
import java.security.MessageDigest

private val ID = Regex("[0-9a-zA-Z-]{8,128}")

private fun obj(bytes: ByteArray): Map<*, *>? = runCatching { MiniJson.parse(bytes.toString(Charsets.UTF_8)) as? Map<*, *> }.getOrNull()
private fun Map<*, *>.s(k: String): String? = this[k] as? String
private fun Map<*, *>.l(k: String): Long? = (this[k] as? Number)?.toLong()
private fun Map<*, *>.b(k: String): Boolean? = this[k] as? Boolean
private fun Map<*, *>.arr(k: String): List<Map<*, *>>? = (this[k] as? List<*>)?.map { it as? Map<*, *> ?: return null }
private fun payload(text: String): Map<*, *> = MiniJson.parse(text) as Map<*, *>

/** Notes (E1 X-LIB notes): one record per note id; a note already here is never doubled. */
class NotesSource(private val dao: () -> LibraryExtrasDao) : RecordSource {
    override val id = "notes"
    override fun handles(path: String, category: Category) = category == Category.NOTES
    private val games = HashSet<String>()

    private fun enc(n: NoteEntity) = canonical(mapOf("gameId" to n.gameId, "title" to n.title, "body" to n.body, "kind" to n.kind, "createdAt" to n.createdAt, "updatedAt" to n.updatedAt))

    override suspend fun records(path: String, bytes: ByteArray): List<BackupRecord>? {
        val o = obj(bytes) ?: return null
        if (o.s("format") != NotesHub.FORMAT || (o.l("schema") ?: 0) > NotesHub.SCHEMA) return null
        val gameId = o.s("gameId")?.takeIf { it.matches(ID) } ?: return null
        return o.arr("notes")?.mapNotNull { n ->
            val nid = n.s("id")?.takeIf { it.isNotEmpty() && it.length <= 128 } ?: return@mapNotNull null
            val kind = n.s("kind")?.takeIf { k -> NotesHub.NoteKind.entries.any { it.name == k } } ?: NotesHub.NoteKind.NOTE.name
            val e = NoteEntity(nid, gameId, (n.s("title") ?: "").take(200), (n.s("body") ?: "").take(100_000), kind, n.l("createdAt") ?: 0, n.l("updatedAt") ?: 0)
            BackupRecord(nid, enc(e), e.title.ifBlank { e.body.take(30) }, gameId)
        }
    }

    override suspend fun local(key: String) = dao().note(key)?.let(::enc)

    override suspend fun put(key: String, payload: String) {
        val p = payload(payload)
        val e = NoteEntity(key, p.s("gameId")!!, p.s("title") ?: "", p.s("body") ?: "", p.s("kind") ?: "NOTE", p.l("createdAt") ?: 0, p.l("updatedAt") ?: 0)
        dao().upsertNote(e); games += e.gameId
    }

    override suspend fun delete(key: String) { dao().note(key)?.let { games += it.gameId }; dao().deleteNote(key) }

    override suspend fun afterApply(keys: Set<String>) { val g = games.toList(); games.clear(); g.forEach { NotesHub.export(it) } }
}

/** Albums (E1-B): one record per album with its members. */
class AlbumsSource(private val dao: () -> LibraryExtrasDao) : RecordSource {
    override val id = "albums"
    override fun handles(path: String, category: Category) = category == Category.ALBUMS

    private fun enc(a: AlbumEntity, members: List<AlbumGameEntity>) = canonical(mapOf(
        "name" to a.name, "coverGameId" to a.coverGameId, "position" to a.position.toLong(), "createdAt" to a.createdAt, "updatedAt" to a.updatedAt,
        "games" to members.sortedBy { it.gameId }.map { mapOf("gameId" to it.gameId, "position" to it.position.toLong(), "addedAt" to it.addedAt) },
    ))

    override suspend fun records(path: String, bytes: ByteArray): List<BackupRecord>? {
        val o = obj(bytes) ?: return null
        if (o.s("format") != AlbumsHub.FORMAT || (o.l("schema") ?: 0) > AlbumsHub.SCHEMA) return null
        return o.arr("albums")?.mapNotNull { a ->
            val aid = a.s("id")?.takeIf { it.isNotEmpty() && it.length <= 128 } ?: return@mapNotNull null
            val name = (a.s("name") ?: "").trim().take(AlbumsHub.NAME_MAX).ifEmpty { "收藏册" }
            val members = a.arr("games").orEmpty().mapNotNull { m -> m.s("gameId")?.takeIf { it.matches(ID) }?.let { AlbumGameEntity(aid, it, (m.l("position") ?: 0).toInt(), m.l("addedAt") ?: 0) } }.distinctBy { it.gameId }
            val e = AlbumEntity(aid, name, a.s("coverGameId")?.takeIf { it.matches(ID) }, (a.l("position") ?: 0).toInt(), a.l("createdAt") ?: 0, a.l("updatedAt") ?: 0)
            BackupRecord(aid, enc(e, members), name)
        }
    }

    override suspend fun local(key: String): String? {
        val a = dao().album(key) ?: return null
        return enc(a, dao().albumGames().filter { it.albumId == key })
    }

    override suspend fun put(key: String, payload: String) {
        val p = payload(payload)
        dao().upsertAlbum(AlbumEntity(key, p.s("name") ?: "收藏册", p.s("coverGameId"), (p.l("position") ?: 0).toInt(), p.l("createdAt") ?: 0, p.l("updatedAt") ?: 0))
        dao().deleteAlbumMembers(key)
        for (m in p.arr("games").orEmpty()) dao().upsertAlbumGame(AlbumGameEntity(key, m.s("gameId")!!, (m.l("position") ?: 0).toInt(), m.l("addedAt") ?: 0))
    }

    override suspend fun delete(key: String) = dao().deleteAlbum(key)

    override suspend fun afterApply(keys: Set<String>) = AlbumsHub.export()
}

/**
 * Play history: sessions are added by id and never replaced; a day total only grows (the larger value counts). Restoring
 * the same backup twice adds no time.
 */
class PlayHistorySource(private val dao: () -> LibraryExtrasDao) : RecordSource {
    override val id = "play-history"
    override fun handles(path: String, category: Category) = category == Category.PLAY_HISTORY
    private val real = "REAL"

    override suspend fun records(path: String, bytes: ByteArray): List<BackupRecord>? {
        val o = obj(bytes) ?: return null
        if (o.s("format") != PlayStatsHub.FORMAT || (o.l("schema") ?: 0) > PlayStatsHub.SCHEMA) return null
        val out = ArrayList<BackupRecord>()
        for (s in o.arr("sessions").orEmpty()) {
            val sid = s.s("id")?.takeIf { it.isNotEmpty() && it.length <= 128 } ?: continue
            val gameId = s.s("gameId")?.takeIf { it.matches(ID) } ?: continue
            val active = (s.l("activeMs") ?: 0).coerceAtLeast(0)
            out += BackupRecord("s:$sid", canonical(mapOf("gameId" to gameId, "platform" to (s.s("platform") ?: ""), "coreId" to (s.s("coreId") ?: ""),
                "startedAt" to (s.l("startedAt") ?: 0), "endedAt" to s.l("endedAt"), "activeMs" to active, "longestRunMs" to (s.l("longestRunMs") ?: 0).coerceIn(0, active))), "session $sid", gameId)
        }
        for (d in o.arr("days").orEmpty()) {
            val gameId = d.s("gameId")?.takeIf { it.matches(ID) } ?: continue
            val day = d.s("day")?.takeIf { it.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) } ?: continue
            out += BackupRecord("d:$gameId|$day", canonical(mapOf("ms" to (d.l("ms") ?: 0).coerceAtLeast(0))), "$day", gameId)
        }
        return out
    }

    override fun decide(local: String?, incoming: String, mode: RestoreMode): Action {
        if (local == null) return Action.ADD
        if (!incoming.startsWith("{\"ms\"")) return Action.SAME // a session already here is never replaced
        val a = payload(local).l("ms") ?: 0; val b = payload(incoming).l("ms") ?: 0
        return if (b > a) Action.OVERWRITE else Action.SAME
    }

    override suspend fun local(key: String): String? = if (key.startsWith("s:")) dao().session(key.substring(2))?.takeIf { it.kind == real }?.let { s ->
        canonical(mapOf("gameId" to s.gameId, "platform" to s.platform, "coreId" to s.coreId, "startedAt" to s.startedAt, "endedAt" to s.endedAt, "activeMs" to s.activeMs, "longestRunMs" to s.longestRunMs))
    } else {
        val (g, day) = key.substring(2).split('|', limit = 2)
        dao().day(g, day, real)?.let { canonical(mapOf("ms" to it.ms)) }
    }

    override suspend fun put(key: String, payload: String) {
        val p = payload(payload)
        if (key.startsWith("s:")) dao().upsertSession(PlaySessionEntity(key.substring(2), p.s("gameId")!!, p.s("platform") ?: "", p.s("coreId") ?: "", real,
            p.l("startedAt") ?: 0, p.l("endedAt"), p.l("activeMs") ?: 0, p.l("longestRunMs") ?: 0, false, System.currentTimeMillis()))
        else { val (g, day) = key.substring(2).split('|', limit = 2); dao().upsertDay(PlayDayEntity(g, day, real, p.l("ms") ?: 0)) }
    }

    override suspend fun delete(key: String) {
        if (key.startsWith("s:")) dao().deleteSession(key.substring(2))
        else { val (g, day) = key.substring(2).split('|', limit = 2); dao().deleteDay(g, day, real) }
    }

    override suspend fun afterApply(keys: Set<String>) = PlayStatsHub.export()
}

/**
 * Favourites and per-game library choices from `Collections/library.json`. Stored for every game in the file, also games
 * whose ROM is not here yet: they apply as soon as the game is linked again. [favorites] picks which half this source is.
 */
class LibraryPrefsSource(private val dao: () -> GameDao, private val coversDir: File, private val favorites: Boolean, private val changed: suspend () -> Unit) : RecordSource {
    override val id = if (favorites) "favorites" else "library-prefs"
    override fun handles(path: String, category: Category) = path == StorageHub.LIBRARY_JSON && category == Category.LIBRARY
    override fun wanted(chosen: Set<Category>) = (if (favorites) Category.FAVORITES else Category.LIBRARY) in chosen

    private fun enc(p: GamePrefsEntity?): String = if (favorites) canonical(mapOf("favorite" to (p?.favorite ?: false)))
        else canonical(mapOf("excludeFromSeries" to (p?.excludeFromSeries ?: false), "cover" to p?.coverPath))

    override suspend fun records(path: String, bytes: ByteArray): List<BackupRecord>? {
        val o = obj(bytes) ?: return null
        if (o.s("format") != "gooseyarc-library") return null
        return o.arr("games")?.mapNotNull { g ->
            val gid = g.s("id")?.takeIf { it.matches(ID) } ?: return@mapNotNull null
            val cover = g.s("cover")?.takeIf { it.endsWith(".png") && '/' !in it && File(coversDir, it).isFile }
            val p = GamePrefsEntity(gid, favorite = g.b("favorite") ?: false, excludeFromSeries = g.b("excludeFromSeries") ?: false, coverPath = cover)
            BackupRecord(gid, enc(p), g.s("title") ?: gid, gid)
        }
    }

    // the defaults (no row, not a favourite …) count as nothing chosen here: a backup's choice is then added, not a conflict
    override suspend fun local(key: String): String? = enc(dao().prefs(key)).takeIf { it != enc(null) }

    override fun decide(local: String?, incoming: String, mode: RestoreMode): Action =
        if (local == null && incoming == enc(null)) Action.SAME else super.decide(local, incoming, mode)

    override suspend fun put(key: String, payload: String) {
        val p = payload(payload)
        val cur = dao().prefs(key) ?: GamePrefsEntity(key)
        dao().upsertPrefs(if (favorites) cur.copy(favorite = p.b("favorite") ?: false) else cur.copy(excludeFromSeries = p.b("excludeFromSeries") ?: false, coverPath = p.s("cover")))
    }

    override suspend fun delete(key: String) = put(key, enc(null))

    override suspend fun afterApply(keys: Set<String>) = changed()
}

/** The deletion record (owner supplement 3.2): entries are taken only where no data of that path exists here. */
class DeletionsSource(private val core: () -> StorageCore) : RecordSource {
    override val id = "deletions"
    override fun handles(path: String, category: Category) = category == Category.DELETIONS

    override suspend fun records(path: String, bytes: ByteArray): List<BackupRecord>? {
        val o = obj(bytes) ?: return null
        if (o.s("format") != "gooseyarc-deletions") return null
        val tree = StorageHub.tree()?.takeIf { it.available() }
        return o.arr("entries")?.mapNotNull { e ->
            val p = e.s("path")?.takeIf { it.isNotEmpty() && !it.startsWith("/") && it.split('/').none { s -> s.isEmpty() || s == ".." } } ?: return@mapNotNull null
            val sha = e.s("sha256")?.takeIf { it.matches(Regex("[0-9a-f]{64}")) } ?: return@mapNotNull null
            // data written on this device is never marked deleted by an older record
            if (core().mappings.privateFile(p)?.exists() == true) return@mapNotNull null
            // a record whose public file is already gone is dropped by the storage layer at once (pruneDeletions): not restored,
            // so restoring the same backup twice changes nothing
            if (tree != null && runCatching { !tree.exists(p) }.getOrDefault(false)) return@mapNotNull null
            BackupRecord(p, "$sha|${e.l("deletedAt") ?: 0}", p)
        }
    }

    override suspend fun local(key: String) = StorageHub.onEvents { core().deletionEntry(key) }
    override suspend fun put(key: String, payload: String) { StorageHub.onEvents { core().putDeletionEntry(key, payload) } }
    override suspend fun delete(key: String) = StorageHub.onEvents { core().removeDeletionEntry(key) }
}

/**
 * Screenshots go back into the public `Screenshots/` folder (granted folder, or MediaStore on Android 10+) and into the
 * album index. A screenshot of the same name that differs is never replaced.
 */
class ScreenshotsPart(private val app: Context) : RestorePart {
    override val id = "screenshots"
    override fun handles(path: String, category: Category) = category == Category.SCREENSHOTS

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    override suspend fun plan(staged: StagedBackup, paths: List<String>, options: RestoreOptions): List<PlanItem> = paths.mapNotNull { path ->
        val e = staged.entry(path) ?: return@mapNotNull null
        val bytes = staged.bytes(path) ?: return@mapNotNull null
        PublicChecks.image(bytes)?.let { return@mapNotNull PlanItem(path, e.category, e.contentId, Action.REJECTED, it, id) }
        val t = StorageHub.tree()?.takeIf { it.available() }
        val action = when {
            t != null -> when (val h = runCatching { SafeWrite.hashOf(t, path) }.getOrNull()) {
                null -> Action.ADD
                else -> if (h.sha == sha(bytes)) Action.SAME else Action.CONFLICT
            }
            Build.VERSION.SDK_INT >= 29 -> if (mediaUri(path) != null) Action.SAME else Action.ADD
            else -> return@mapNotNull PlanItem(path, e.category, e.contentId, Action.REJECTED, "needs the public folder", id)
        }
        PlanItem(path, e.category, e.contentId, action, if (action == Action.CONFLICT) "a different screenshot of this name is kept" else null, id, label = path.substringAfterLast('/'))
    }

    private fun mediaUri(path: String): android.net.Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        val rel = StorageHub.shownPath + "/" + path.substringBeforeLast('/') + "/"
        return runCatching {
            app.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?", arrayOf(rel, path.substringAfterLast('/')), null)?.use { c ->
                if (c.moveToFirst()) android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0)) else null
            }
        }.getOrNull()
    }

    override suspend fun apply(staged: StagedBackup, items: List<PlanItem>, options: RestoreOptions, tx: RestoreTx) {
        for (it in items) {
            if (it.action != Action.ADD) continue
            val bytes = staged.bytes(it.path) ?: continue
            val seg = it.path.split('/')
            val platform = runCatching { Platform.valueOf(seg[1]) }.getOrNull() ?: continue
            val gameId = it.contentId?.takeIf { c -> c.matches(ID) } ?: continue
            val t = StorageHub.tree()?.takeIf { x -> x.available() }
            tx.snapshot(id, it.path, null)
            if (t != null) {
                if (runCatching { t.exists(it.path) }.getOrDefault(true)) continue
                SafeWrite.write(t, it.path, bytes)
                ScreenshotsHub.record(it.path, "saf", gameId, platform, seg.last(), bytes.size.toLong())
            } else if (Build.VERSION.SDK_INT >= 29) {
                val r = app.contentResolver
                val v = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, seg.last())
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, StorageHub.shownPath + "/" + it.path.substringBeforeLast('/') + "/")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: throw java.io.IOException("MediaStore refused ${it.path}")
                try {
                    (r.openOutputStream(uri) ?: throw java.io.IOException("cannot write ${it.path}")).use { o -> o.write(bytes) }
                    r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                } catch (e: Exception) { r.delete(uri, null, null); throw e }
                ScreenshotsHub.record(uri.toString(), "mediastore", gameId, platform, seg.last(), bytes.size.toLong())
            }
        }
    }

    override suspend fun undo(key: String, before: ByteArray?) {
        // only screenshots this restore added are undone (before is always null): the file and its index row go
        val t = StorageHub.tree()?.takeIf { it.available() }
        if (t != null) { runCatching { t.delete(key) }; ScreenshotsHub.forget(key) }
        else mediaUri(key)?.let { u -> runCatching { app.contentResolver.delete(u, null, null) }; ScreenshotsHub.forget(u.toString()) }
    }
}
