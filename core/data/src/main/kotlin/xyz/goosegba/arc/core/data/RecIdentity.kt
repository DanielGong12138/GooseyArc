// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteBuffer

/**
 * P6 §7.1: GooseyArc's own mark inside each recording, written as a one-sample metadata track ([MIME]). After a
 * reinstall (the private index is gone) a video in `Recordings/` of the granted folder is taken back as GooseyArc's
 * only when it carries this record — never by its file name, title or folder alone, and never from the system gallery.
 * Text, one `key=value` per line after the version line; no personal data (recording id, game content id, platform,
 * start time).
 */
data class RecIdentity(val recId: String, val gameId: String, val platform: String, val takenAt: Long) {
    fun encode(): ByteArray = buildString {
        append(VERSION).append('\n')
        append("id=").append(recId).append('\n')
        append("game=").append(gameId).append('\n')
        append("platform=").append(platform).append('\n')
        append("taken=").append(takenAt).append('\n')
    }.toByteArray(Charsets.UTF_8)

    companion object {
        const val MIME = "application/x-gooseyarc-rec"
        const val VERSION = "GooseyArcRec1"
        private val ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val GAME = Regex("[A-Za-z0-9_.:-]{1,128}")
        private val PLATFORM = Regex("[A-Z0-9_]{1,32}")

        /** Null unless every field is present and well formed. */
        fun decode(b: ByteArray): RecIdentity? {
            if (b.size > 4096) return null
            val lines = String(b, Charsets.UTF_8).split('\n')
            if (lines.firstOrNull() != VERSION) return null
            val kv = lines.drop(1).filter { it.isNotEmpty() }.mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }.toMap()
            val id = kv["id"]?.takeIf { ID.matches(it) } ?: return null
            val game = kv["game"]?.takeIf { GAME.matches(it) } ?: return null
            val platform = kv["platform"]?.takeIf { PLATFORM.matches(it) } ?: return null
            val taken = kv["taken"]?.toLongOrNull()?.takeIf { it > 0 } ?: return null
            return RecIdentity(id, game, platform, taken)
        }

        /** Reads the mark of the video at [uri]; null when it has none or cannot be read. */
        fun read(ctx: Context, uri: Uri): RecIdentity? {
            val ex = MediaExtractor()
            return try {
                ex.setDataSource(ctx, uri, null)
                val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MIME } ?: return null
                ex.selectTrack(track)
                val size = ex.sampleSize.takeIf { it in 1..4096 } ?: return null
                val buf = ByteBuffer.allocate(size.toInt())
                val n = ex.readSampleData(buf, 0)
                if (n <= 0) return null
                decode(ByteArray(n).also { buf.get(it, 0, n) })
            } catch (_: Exception) { null } finally { runCatching { ex.release() } }
        }
    }
}
