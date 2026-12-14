// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import xyz.goosegba.arc.core.model.Argb
import xyz.goosegba.arc.core.model.SkinLibrary
import xyz.goosegba.arc.core.model.SkinPack
import xyz.goosegba.arc.core.model.SkinScheme
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * X-STUDIO-01..03 / 06 private storage (`files/studio/`, not in the full backup, see UNIFIED_STORAGE "Studio"):
 *  - `originals/<id>.img`: a safe copy of what the player picked (their own file is only read, never changed);
 *  - `stickers/<id>.png`: the processed transparent sticker the skin uses.
 * Pictures come from the system picker (no gallery permission); decoding is bounded (long side ≤ [MAX_SIDE], files up
 * to [MAX_BYTES]) and follows the EXIF orientation. Packs are exported / imported through the system picker as well.
 */
class StudioStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "studio")
    private val originals = File(dir, "originals")
    private val stickers = File(dir, "stickers")
    private val resolver = context.applicationContext.contentResolver

    sealed interface Import { data class Ok(val id: String, val image: Argb) : Import; data class Failed(val reason: String) : Import }

    /** Copies the picked picture (bounded), decodes a bounded version for editing. */
    fun importPicture(uri: Uri): Import {
        val bytes = try {
            resolver.openInputStream(uri)?.use { readMax(it, MAX_BYTES) } ?: return Import.Failed("unreadable")
        } catch (_: TooLarge) { return Import.Failed("too_large") } catch (_: Exception) { return Import.Failed("unreadable") }
        val img = decode(bytes) ?: return Import.Failed("not_image")
        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        originals.mkdirs()
        atomicWrite(File(originals, "$id.img"), bytes)
        return Import.Ok(id, img)
    }

    /** The safe copy of an imported picture, decoded again (the editor's "start over"). */
    fun original(id: String): Argb? = File(originals, "$id.img").takeIf { it.isFile }?.readBytes()?.let { decode(it) }

    fun saveSticker(id: String, img: Argb): String {
        stickers.mkdirs()
        val name = "$id.png"
        atomicWrite(File(stickers, name), png(img))
        cache.remove(name)
        return name
    }

    /**
     * Stickers as drawn (X-GPQ-07): decoded at display size (long side at most [DISPLAY_EDGE], the stored PNG keeps
     * its full size) and kept in the shared byte-bounded cache, emptied when the UI is hidden.
     */
    fun sticker(name: String): ImageBitmap? = cache[name] ?: File(stickers, name).takeIf { it.isFile && SkinScheme.FILE.matches(name) }?.let { f ->
        decodeForDisplay(f, DISPLAY_EDGE)?.asImageBitmap()?.also { cache.put(name, it) }
    }
    fun stickerBytes(name: String): ByteArray? = File(stickers, name).takeIf { it.isFile }?.readBytes()
    fun stickerNames(): List<String> = stickers.listFiles()?.map { it.name }?.filter { SkinScheme.FILE.matches(it) }?.sorted() ?: emptyList()
    fun delete(name: String) { File(stickers, name).delete(); cache.remove(name); File(originals, name.removeSuffix(".png") + ".img").delete() }

    /** Writes a ".gaskin" pack of [scheme] with its stickers to [out]. */
    fun exportPack(scheme: SkinScheme, out: OutputStream) {
        val files = scheme.layers.map { it.file }.distinct().associateWith { stickerBytes(it) ?: error("missing ${it}") }
        SkinPack.write(scheme, files, out)
    }

    /**
     * Imports a pack: checked as a whole first ([SkinPack.read]); only then are its stickers written, under new names
     * when a name is already used by a different picture (conflict protection), and the returned scheme points at them.
     */
    fun importPack(uri: Uri): Pair<SkinScheme?, String?> {
        val size = runCatching { resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1L
        val bytes = try { resolver.openInputStream(uri)?.use { readMax(it, SkinPack.MAX_TOTAL) } ?: return null to "unreadable" } catch (_: TooLarge) { return null to "pack_size" } catch (_: Exception) { return null to "unreadable" }
        val pack = try { SkinPack.read(ByteArrayInputStream(bytes), if (size > 0) size else bytes.size.toLong()) } catch (x: SkinPack.Rejected) { return null to x.reason }
        stickers.mkdirs()
        val rename = HashMap<String, String>()
        for ((name, b) in pack.files) {
            val existing = File(stickers, name)
            val target = if (!existing.exists() || existing.readBytes().contentEquals(b)) name else "${UUID.randomUUID().toString().replace("-", "").take(12)}.png"
            if (!File(stickers, target).exists()) atomicWrite(File(stickers, target), b)
            rename[name] = target
        }
        return pack.scheme.copy(layers = pack.scheme.layers.map { it.copy(file = rename[it.file] ?: it.file) }) to null
    }

    /**
     * D-123 §7 skin-asset backup: every sticker in the library (also unused ones) and the saved skin (layers, key / body
     * targets, material and parameters) through [SkinLibrary]. The picked originals stay on the device (they are the
     * player's own files; the backup holds the processed stickers the skins use). Returns the number of stickers.
     */
    fun exportLibrary(saved: SkinScheme?, out: OutputStream): Int =
        SkinLibrary.write(saved?.takeIf { it.layers.isNotEmpty() || it.material != xyz.goosegba.arc.core.model.SkinMaterial.NONE }, stickerNames(), { stickerBytes(it) }, out)

    /**
     * Restores a backup safely: read as a stream into a private staging folder, every check (names, sizes, PNG,
     * hashes, scheme) passes before anything is added; existing stickers are never overwritten or deleted (a name used
     * by a different picture gets a new name, as in [importPack]). Nothing is saved: the returned scheme goes into the
     * draft for the player to check and save. Needs free space for twice the backup.
     */
    fun importLibrary(uri: Uri): Triple<SkinScheme?, Int, String?> {
        val size = runCatching { resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1L
        if (size <= 0) return Triple(null, 0, "unreadable")
        if (size > SkinLibrary.MAX_TOTAL) return Triple(null, 0, "pack_size")
        dir.mkdirs()
        if (dir.usableSpace < size * 2 + 16L * 1024 * 1024) return Triple(null, 0, "no_space")
        val staging = File(dir, ".restore-" + UUID.randomUUID().toString().take(8))
        try {
            staging.mkdirs()
            val r = try {
                resolver.openInputStream(uri)?.use { input -> SkinLibrary.read(input, size) { n, b -> atomicWrite(File(staging, n), b) } } ?: return Triple(null, 0, "unreadable")
            } catch (x: SkinPack.Rejected) { return Triple(null, 0, x.reason) } catch (_: Exception) { return Triple(null, 0, "unreadable") }
            stickers.mkdirs()
            val rename = HashMap<String, String>()
            for (name in r.names) {
                val src = File(staging, name); val b = src.readBytes()
                val existing = File(stickers, name)
                val target = if (!existing.exists() || existing.readBytes().contentEquals(b)) name else "${UUID.randomUUID().toString().replace("-", "").take(12)}.png"
                if (!File(stickers, target).exists()) atomicWrite(File(stickers, target), b)
                rename[name] = target
            }
            val scheme = r.scheme?.let { s -> s.copy(layers = s.layers.map { it.copy(file = rename[it.file] ?: it.file) }) }
            return Triple(scheme, r.names.size, null)
        } finally { staging.deleteRecursively() }
    }

    /** Removes everything the Studio keeps (data cleaner "delete all"). */
    fun clearAll() { dir.deleteRecursively(); cache.clear() }

    private class TooLarge : Exception()

    companion object {
        /** Long side of a sticker as drawn on keys and the body (candidate; X-GPQ-07, owner suggestion 1024 × 1024). */
        const val DISPLAY_EDGE = 1024
        /** All stickers of all StudioStore instances share one byte budget. */
        private val cache = xyz.goosegba.arc.core.designsystem.ImageMemory.cache<String>("sticker", 16 * 1024 * 1024)

        /** Decodes with a power-of-two sample size so that the long side is at most [edge] (never decodes the full image first). */
        fun decodeForDisplay(f: File, edge: Int): android.graphics.Bitmap? {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, o)
            if (o.outWidth <= 0 || o.outHeight <= 0) return null
            var s = 1
            while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= edge) s *= 2
            val b = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s }) ?: return null
            val long = maxOf(b.width, b.height)
            if (long <= edge) return b
            val k = edge.toFloat() / long
            return android.graphics.Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true).also { if (it !== b) b.recycle() }
        }
        const val MAX_SIDE = 2048
        const val MAX_BYTES = 30L * 1024 * 1024

        private fun readMax(i: InputStream, max: Long): ByteArray {
            val out = ByteArrayOutputStream(); val buf = ByteArray(64 * 1024)
            while (true) { val r = i.read(buf); if (r < 0) break; out.write(buf, 0, r); if (out.size() > max) throw TooLarge() }
            return out.toByteArray()
        }

        private fun atomicWrite(f: File, b: ByteArray) {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.outputStream().use { it.write(b); it.fd.sync() }
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }

        /**
         * Bounded decode with EXIF orientation; null when it is not a picture the system can decode.
         * X-GPQ-08 (run gpq-stressA2r-opt, s05): every intermediate Bitmap here is private to this call and only its
         * pixels are copied out, so each is recycled as soon as the next one exists; before, up to three full-size
         * native pixel buffers per import waited for a garbage collection the small Java heap did not trigger.
         */
        fun decode(bytes: ByteArray): Argb? = runCatching {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            if (o.outWidth <= 0 || o.outHeight <= 0) return null
            var sample = 1
            while (maxOf(o.outWidth, o.outHeight) / sample > MAX_SIDE) sample *= 2
            var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }) ?: return null
            val rot = runCatching { android.media.ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)
            val m = Matrix()
            when (rot) {
                3 -> m.postRotate(180f); 6 -> m.postRotate(90f); 8 -> m.postRotate(270f)
                2 -> m.postScale(-1f, 1f); 4 -> m.postScale(1f, -1f)
            }
            if (!m.isIdentity) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true).also { if (it !== bmp) bmp.recycle() }
            if (maxOf(bmp.width, bmp.height) > MAX_SIDE) {
                val k = MAX_SIDE.toFloat() / maxOf(bmp.width, bmp.height)
                bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt().coerceAtLeast(1), (bmp.height * k).toInt().coerceAtLeast(1), true).also { if (it !== bmp) bmp.recycle() }
            }
            try {
                val px = IntArray(bmp.width * bmp.height); bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                Argb(bmp.width, bmp.height, px)
            } finally { bmp.recycle() }
        }.getOrNull()

        fun png(img: Argb): ByteArray {
            val bmp = Bitmap.createBitmap(img.px, img.w, img.h, Bitmap.Config.ARGB_8888)
            try { return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() } finally { bmp.recycle() } // private, encoded only
        }

        fun bitmap(img: Argb): ImageBitmap = Bitmap.createBitmap(img.px, img.w, img.h, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
}
