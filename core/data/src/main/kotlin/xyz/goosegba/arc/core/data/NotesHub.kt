// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import xyz.goosegba.arc.core.data.storage.StorageHub
import xyz.goosegba.arc.core.database.LibraryExtrasDao
import xyz.goosegba.arc.core.database.NoteEntity
import xyz.goosegba.arc.core.storage.Kind
import xyz.goosegba.arc.core.storage.RestoreReport
import xyz.goosegba.arc.core.storage.StoragePaths
import xyz.goosegba.arc.core.storage.joinPath
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Local game notes (X-LIB-04), keyed by content id. Public copy per game: `Notes/<平台>/<名称>_<id>/notes.json`
 * (schema 1) through the unified storage; a note is never fetched from or sent to anywhere else.
 */
object NotesHub {
    const val FORMAT = "gooseyarc-notes"
    const val SCHEMA = 1
    const val FILE = "notes.json"
    enum class NoteKind { NOTE, GUIDE, PROGRESS, CHECKLIST, CHEAT }

    private var dao: LibraryExtrasDao? = null
    fun init(dao: LibraryExtrasDao) { this.dao = dao }
    private fun d() = checkNotNull(dao) { "NotesHub not initialised" }

    val notes by lazy { d().observeNotes() }

    suspend fun notesFor(gameId: String) = withContext(Dispatchers.IO) { d().notesFor(gameId) }

    suspend fun save(gameId: String, id: String?, title: String, body: String, kind: NoteKind, now: Long = System.currentTimeMillis()): NoteEntity = withContext(Dispatchers.IO) {
        val old = id?.let { d().note(it) }
        val n = NoteEntity(old?.id ?: UUID.randomUUID().toString(), gameId, title.trim(), body, kind.name, old?.createdAt ?: now, now)
        d().upsertNote(n)
        export(gameId)
        n
    }

    /** After the player confirmed: removes the note here and (through the export) from the public notes.json. */
    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        val n = d().note(id) ?: return@withContext
        d().deleteNote(id)
        export(n.gameId)
    }

    /** Search title and body (case-insensitive), optionally within one game. */
    suspend fun search(q: String, gameId: String? = null): List<NoteEntity> = withContext(Dispatchers.IO) {
        val all = if (gameId != null) d().notesFor(gameId) else d().notes()
        if (q.isBlank()) all else all.filter { it.title.contains(q, true) || it.body.contains(q, true) }
    }

    /** Toggles line [index] of a checklist note ("[ ] …" ↔ "[x] …"). */
    suspend fun toggleChecklistLine(id: String, index: Int) = withContext(Dispatchers.IO) {
        val n = d().note(id) ?: return@withContext
        val lines = n.body.lines().toMutableList()
        val l = lines.getOrNull(index) ?: return@withContext
        lines[index] = when {
            l.startsWith("[ ] ") -> "[x] " + l.removePrefix("[ ] ")
            l.startsWith("[x] ") -> "[ ] " + l.removePrefix("[x] ")
            else -> return@withContext
        }
        d().upsertNote(n.copy(body = lines.joinToString("\n"), updatedAt = System.currentTimeMillis()))
        export(n.gameId)
    }

    /** Public folder of a game's notes; a game no longer in the library keeps its fixed folder name. */
    private fun dirFor(gameId: String): String {
        // a game not in the library (ROM missing, restored from a backup or recovered) keeps its platform folder
        val ref = StorageHub.gameRef(gameId) ?: StorageHub.core.knownGame(gameId)
        return if (ref != null) StoragePaths.gameDir(Kind.NOTES, StorageHub.refFor(gameId, ref.title, ref.platform))
        else joinPath(Kind.NOTES.folder, "_Other", StorageHub.core.folders.folderFor(gameId) { "game_" + gameId.take(StoragePaths.ID_CHARS) })
    }

    private fun json(gameId: String, list: List<NoteEntity>): String = JSONObject().put("format", FORMAT).put("schema", SCHEMA).put("gameId", gameId)
        .put("notes", JSONArray().apply {
            list.sortedBy { it.createdAt }.forEach { n ->
                put(JSONObject().put("id", n.id).put("title", n.title).put("body", n.body).put("kind", n.kind).put("createdAt", n.createdAt).put("updatedAt", n.updatedAt))
            }
        }).toString(1)

    suspend fun export(gameId: String) = withContext(Dispatchers.IO) {
        if (!StorageHub.initialized) return@withContext
        if (StorageHub.isLocalOnly(gameId)) return@withContext   // D-110: a demo card's notes stay on this device
        StorageHub.export(joinPath(dirFor(gameId), FILE), json(gameId, d().notesFor(gameId)).toByteArray())
    }

    /** Every game's notes file again (before a backup, so the private copy is current). */
    suspend fun exportAll() = withContext(Dispatchers.IO) { d().notes().map { it.gameId }.toSet().forEach { export(it) } }

    /** "导出": one game's notes as a readable Markdown file in Exports/; returns the public path. */
    suspend fun exportMarkdown(gameId: String, title: String, now: Long = System.currentTimeMillis()): String = withContext(Dispatchers.IO) {
        val sb = StringBuilder("# ").append(title).append("\n\n")
        for (n in d().notesFor(gameId).sortedBy { it.createdAt }) {
            sb.append("## ").append(n.title.ifBlank { "—" }).append("\n\n").append(n.body).append("\n\n")
        }
        val path = joinPath(Kind.EXPORTS.folder, "notes", StoragePaths.safeName(title) + "_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(now)) + ".md")
        StorageHub.export(path, sb.toString().toByteArray())
        path
    }

    /** Recovery: every Notes/**/notes.json; notes are merged by id and a note already here is never replaced. */
    suspend fun restore(): RestoreReport = withContext(Dispatchers.IO) {
        val t = StorageHub.tree() ?: return@withContext RestoreReport()
        var rep = RestoreReport()
        val files = ArrayList<String>()
        fun walk(dir: String, depth: Int) {
            if (depth > 4) return
            for (e in runCatching { t.list(dir) }.getOrNull().orEmpty()) {
                val p = joinPath(dir, e.name)
                if (e.isDir) walk(p, depth + 1) else if (e.name == FILE) files += p
            }
        }
        walk(Kind.NOTES.folder, 0)
        for (path in files) {
            val text = StorageHub.core.readPublicText(path) ?: continue
            val o = runCatching { JSONObject(text) }.getOrNull()
            if (o == null || o.optString("format") != FORMAT || o.optInt("schema") > SCHEMA) { rep += RestoreReport(rejected = listOf(path to "not a notes file")); continue }
            val gameId = o.optString("gameId").takeIf { it.matches(Regex("[0-9a-zA-Z-]{8,128}")) } ?: continue
            val arr = o.optJSONArray("notes") ?: JSONArray()
            var added = 0
            for (i in 0 until arr.length()) {
                val n = arr.getJSONObject(i)
                val id = n.optString("id").takeIf { it.isNotEmpty() } ?: continue
                if (d().note(id) != null) continue
                val kind = n.optString("kind").takeIf { k -> NoteKind.entries.any { it.name == k } } ?: NoteKind.NOTE.name
                d().upsertNote(NoteEntity(id, gameId, n.optString("title").take(200), n.optString("body").take(100_000), kind, n.optLong("createdAt"), n.optLong("updatedAt")))
                added++
            }
            StorageHub.onEvents { StorageHub.core.adoptPublicText(path, text.toByteArray()) }
            rep += if (added > 0) RestoreReport(restored = listOf("$path ($added)")) else RestoreReport(identical = listOf(path))
        }
        rep
    }
}
