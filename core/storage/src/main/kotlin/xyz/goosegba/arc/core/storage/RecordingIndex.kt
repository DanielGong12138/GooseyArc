// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.storage

/**
 * E5-E: the index of GooseyArc's own game recordings (X-PLAY-09). Kept in the app's private storage as one line per
 * recording (no database change); the video files themselves stay the player's, in `Recordings/` of the unified
 * storage. Like the screenshot album it never scans the system gallery and only lists what GooseyArc recorded.
 *
 * [source]: "saf" (inside the granted folder, [path] is the public path), "mediastore" ([path] is the uri) or "private"
 * (the public folder could not be written when the recording ended: [path] is the file inside the app, kept until it
 * is copied out — a finished recording is never lost because a grant was withdrawn).
 */
data class RecordingEntry(
    val path: String,
    val gameId: String,
    val platform: String,
    val name: String,
    val takenAt: Long,
    val sizeBytes: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val hasAudio: Boolean,
    val source: String,
    val missing: Boolean = false,
    /** P6 §7.1: the id in the file's GooseyArc mark ("" for recordings made before it, or without one). */
    val recId: String = "",
)

object RecordingIndex {
    private const val VERSION = "GaRec1"

    fun encode(list: List<RecordingEntry>): String = buildString {
        append(VERSION).append('\n')
        for (e in list) {
            append(listOf(e.path, e.gameId, e.platform, e.name, e.takenAt, e.sizeBytes, e.durationMs, e.width, e.height,
                if (e.hasAudio) 1 else 0, e.source, if (e.missing) 1 else 0, e.recId).joinToString("\t") { esc(it.toString()) })
            append('\n')
        }
    }

    /** Lines that cannot be read are skipped (never the whole index). */
    fun decode(text: String): List<RecordingEntry> {
        val lines = text.split('\n')
        if (lines.firstOrNull()?.trim() != VERSION) return emptyList()
        return lines.drop(1).filter { it.isNotBlank() }.mapNotNull { line ->
            val f = line.split('\t').map(::unesc)
            if (f.size < 12) return@mapNotNull null
            runCatching {
                RecordingEntry(f[0], f[1], f[2], f[3], f[4].toLong(), f[5].toLong(), f[6].toLong(), f[7].toInt(), f[8].toInt(),
                    f[9] == "1", f[10], f[11] == "1", f.getOrNull(12).orEmpty())
            }.getOrNull()
        }
    }

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r")

    private fun unesc(s: String): String {
        val b = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                b.append(when (s[i + 1]) { 't' -> '\t'; 'n' -> '\n'; 'r' -> '\r'; else -> s[i + 1] }); i += 2
            } else { b.append(c); i++ }
        }
        return b.toString()
    }

    /** A new name for a recording: the player's text made safe, the extension kept. Null when nothing usable is left. */
    fun renamed(oldName: String, newBase: String): String? {
        val ext = oldName.substringAfterLast('.', "mp4")
        if (newBase.trim().trim('.', ' ').isEmpty()) return null // safeName would turn nothing into "game"
        val base = StoragePaths.safeName(newBase.trim(), 80).trim('.', ' ')
        if (base.isEmpty()) return null
        return "$base.$ext"
    }
}
