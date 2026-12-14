// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Custom covers (F-COV-02 / F-COV-03): the user's own picture from the system photo picker, saved as a
 * PNG whose longest edge is at most 640 px in the app's private `covers/` directory, keyed by the
 * game's content id (so it survives removal and comes back on re-import). Nothing is downloaded and
 * no cover is bundled with the app.
 */
class CoverStore(context: Context) {
    val dir: File = File(context.filesDir, "covers").apply { mkdirs() }
    private val resolver = context.contentResolver

    /** Returns the file name inside [dir], or null when the image cannot be decoded. */
    suspend fun save(gameId: String, image: Uri): String? = withContext(Dispatchers.IO) {
        val bmp = decode(image) ?: return@withContext null
        val scaled = scale(bmp, MAX_EDGE)
        val name = "$gameId.png"
        // "删除全部数据" (E2-G) removes the whole folder while the app keeps running (E4-F ag3): create it again
        dir.mkdirs()
        val tmp = File(dir, "$name.tmp")
        FileOutputStream(tmp).use { scaled.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (scaled !== bmp) scaled.recycle()
        bmp.recycle()
        val dst = File(dir, name)
        if (!tmp.renameTo(dst)) { tmp.copyTo(dst, overwrite = true); tmp.delete() }
        xyz.goosegba.arc.core.gamedata.DataEvents.changed(dst) // E0-S: Covers/<id>.png
        name
    }

    fun delete(gameId: String) { File(dir, "$gameId.png").also { it.delete(); xyz.goosegba.arc.core.gamedata.DataEvents.changed(it) } }

    private fun decode(uri: Uri): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { dec, info, _ ->
                val s = info.size
                val longest = max(s.width, s.height)
                if (longest > MAX_EDGE * 2) {
                    val k = (MAX_EDGE * 2).toFloat() / longest
                    dec.setTargetSize((s.width * k).roundToInt().coerceAtLeast(1), (s.height * k).roundToInt().coerceAtLeast(1))
                }
                dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_EDGE) sample *= 2
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        }
    }.getOrNull()

    private fun scale(b: Bitmap, maxEdge: Int): Bitmap {
        val longest = max(b.width, b.height)
        if (longest <= maxEdge) return b
        val k = maxEdge.toFloat() / longest
        return Bitmap.createScaledBitmap(b, (b.width * k).roundToInt().coerceAtLeast(1), (b.height * k).roundToInt().coerceAtLeast(1), true)
    }

    companion object {
        const val MAX_EDGE = 640
    }
}
