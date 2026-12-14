// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import xyz.goosegba.arc.core.gamedata.AtomicFiles
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Custom emulator backgrounds (editor phase 3). A general local-image tool: the player picks a picture on the device,
 * GooseyArc keeps a private, re-encoded and size-limited copy, and draws it as the bottom layer of the game screen:
 *   1 background image, 2 the original machine frame / screen module, 3 game picture, 4 keys, 5 editor marks, 6 panel.
 * Nothing is uploaded, shared or downloaded; GooseyArc itself ships no third-party artwork. The original picture on the
 * device is never changed or deleted.
 */

enum class BgMode { FILL, FIT, CROP }

/** How one background is shown in one scope. [zoom] is relative to "fill"; [cx], [cy] are the image centre in the view. */
data class BgPlacement(
    val id: String,
    val mode: BgMode = BgMode.FILL,
    val cx: Float = 0.5f,
    val cy: Float = 0.5f,
    val zoom: Float = 1f,
    /** -1 (dark) … 0 … +1 (light); only the background. */
    val brightness: Float = 0f,
    /** 0 … 1; only the background. */
    val opacity: Float = 1f,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("mode", mode.name).put("cx", cx.toDouble()).put("cy", cy.toDouble())
        .put("zoom", zoom.toDouble()).put("brightness", brightness.toDouble()).put("opacity", opacity.toDouble())
    companion object {
        const val MIN_ZOOM = 0.5f
        const val MAX_ZOOM = 4f
        fun fromJson(o: JSONObject) = BgPlacement(
            o.getString("id"), BgMode.entries.firstOrNull { it.name == o.optString("mode") } ?: BgMode.FILL,
            o.optDouble("cx", 0.5).toFloat().coerceIn(0f, 1f), o.optDouble("cy", 0.5).toFloat().coerceIn(0f, 1f),
            o.optDouble("zoom", 1.0).toFloat().coerceIn(MIN_ZOOM, MAX_ZOOM),
            o.optDouble("brightness", 0.0).toFloat().coerceIn(-1f, 1f), o.optDouble("opacity", 1.0).toFloat().coerceIn(0f, 1f),
        )
    }
}

data class BgImage(val id: String, val name: String, val width: Int, val height: Int, val created: Long)

/**
 * Where a background applies. [family] null = all platforms (global); [landscape] null = both directions.
 * Priority when drawing (most specific first): platform + direction, platform, global + direction, global
 * (so changing the global background never overrides a platform the player set on its own).
 */
data class BgScope(val family: LayoutFamily?, val landscape: Boolean?) {
    val key: String get() = (family?.name ?: "global") + when (landscape) { true -> ".land"; false -> ".port"; null -> "" }
    companion object {
        fun chain(family: LayoutFamily, landscape: Boolean) = listOf(BgScope(family, landscape), BgScope(family, null), BgScope(null, landscape), BgScope(null, null))
        fun fromKey(k: String): BgScope {
            val (head, dir) = k.split('.').let { it[0] to it.getOrNull(1) }
            return BgScope(LayoutFamily.entries.firstOrNull { it.name == head }, when (dir) { "land" -> true; "port" -> false; else -> null })
        }
    }
}

data class BgState(val images: List<BgImage> = emptyList(), val assign: Map<String, BgPlacement> = emptyMap(), val version: Int = 0) {
    fun image(id: String) = images.firstOrNull { it.id == id }
    /** The background drawn for [family] in this direction, with the scope it comes from; null = default body. */
    fun resolve(family: LayoutFamily, landscape: Boolean): Pair<BgScope, BgPlacement>? =
        BgScope.chain(family, landscape).firstNotNullOfOrNull { s -> assign[s.key]?.takeIf { image(it.id) != null }?.let { s to it } }
    fun usedIn(id: String) = assign.filterValues { it.id == id }.keys
}

class BackgroundStore(private val dir: File) {
    companion object {
        /** Stored copies are at most this long on their long edge (enough for a 1440p phone, ~15 MB decoded). */
        const val MAX_EDGE = 2560
        const val THUMB_EDGE = 320
        /** Picked files larger than this are refused before decoding. */
        const val MAX_FILE_BYTES = 40L * 1024 * 1024
        /** Decompression-bomb guard: refuse images with more pixels than this. */
        const val MAX_PIXELS = 120_000_000L
        const val MIN_EDGE = 16
        val SUPPORTED = setOf("image/png", "image/jpeg", "image/webp")
        private const val INDEX = "index.json"
    }

    sealed interface ImportResult {
        data class Ok(val image: BgImage) : ImportResult
        data object Unsupported : ImportResult
        data object TooLarge : ImportResult
        data object Corrupt : ImportResult
    }

    private val lock = Any()
    private val _state = MutableStateFlow(load())
    val state: StateFlow<BgState> = _state.asStateFlow()

    private fun imageFile(id: String) = File(dir, "$id.img")
    private fun thumbFile(id: String) = File(dir, "$id.thumb")

    private fun load(): BgState = runCatching {
        val o = JSONObject(File(dir, INDEX).readText())
        val images = o.optJSONArray("images")?.let { a -> (0 until a.length()).map { i -> a.getJSONObject(i) } }.orEmpty()
            .map { BgImage(it.getString("id"), it.getString("name"), it.getInt("w"), it.getInt("h"), it.optLong("created")) }
            .filter { imageFile(it.id).isFile }
        val assign = o.optJSONObject("assign")?.let { a -> a.keys().asSequence().associateWith { k -> BgPlacement.fromJson(a.getJSONObject(k)) } }.orEmpty()
            .filterValues { p -> images.any { it.id == p.id } }
        BgState(images, assign)
    }.getOrDefault(BgState())

    private fun commit(s: BgState) {
        val o = JSONObject()
        o.put("images", JSONArray().apply { s.images.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("w", it.width).put("h", it.height).put("created", it.created)) } })
        o.put("assign", JSONObject().apply { s.assign.forEach { (k, v) -> put(k, v.toJson()) } })
        dir.mkdirs()
        AtomicFiles.write(File(dir, INDEX), o.toString().toByteArray())
        _state.value = s.copy(version = _state.value.version + 1)
    }

    /**
     * Copies the picked picture: bounded read into a private temp file, header check (PNG / JPEG / WebP only, size and
     * pixel limits), down-sampled decode, EXIF orientation, re-encode (PNG keeps transparency, otherwise JPEG 92), atomic
     * write, thumbnail. The source is only read.
     */
    suspend fun import(ctx: Context, uri: Uri, name: String, now: Long = System.currentTimeMillis()): ImportResult = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val tmp = File(dir, ".import-${now}.tmp")
        try {
            val copied = runCatching {
                ctx.contentResolver.openInputStream(uri)!!.use { ins ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024); var total = 0L
                        while (true) { val n = ins.read(buf); if (n < 0) break; total += n; if (total > MAX_FILE_BYTES) return@runCatching -1L; out.write(buf, 0, n) }
                        total
                    }
                }
            }.getOrNull() ?: return@withContext ImportResult.Corrupt
            if (copied < 0) return@withContext ImportResult.TooLarge
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tmp.path, bounds)
            if (bounds.outMimeType == null || bounds.outWidth <= 0) return@withContext ImportResult.Corrupt
            if (bounds.outMimeType !in SUPPORTED) return@withContext ImportResult.Unsupported
            if (bounds.outWidth.toLong() * bounds.outHeight > MAX_PIXELS) return@withContext ImportResult.TooLarge
            if (min(bounds.outWidth, bounds.outHeight) < MIN_EDGE) return@withContext ImportResult.Unsupported
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_EDGE) sample *= 2
            val decoded = runCatching { BitmapFactory.decodeFile(tmp.path, BitmapFactory.Options().apply { inSampleSize = sample }) }.getOrNull()
                ?: return@withContext ImportResult.Corrupt
            val oriented = applyExif(decoded, tmp)
            val scaled = fitInside(oriented, MAX_EDGE)
            val id = "bg" + now.toString(36)
            val alpha = scaled.hasAlpha() && bounds.outMimeType != "image/jpeg"
            AtomicFiles.write(imageFile(id), encode(scaled, alpha, 92))
            fitInside(scaled, THUMB_EDGE).let { t -> try { AtomicFiles.write(thumbFile(id), encode(t, alpha, 85)) } finally { if (t !== scaled) t.recycle() } } // X-GPQ-08: private temporary
            val img = BgImage(id, name.ifBlank { id }, scaled.width, scaled.height, now)
            if (scaled !== decoded) scaled.recycle()
            if (oriented !== decoded && oriented !== scaled) oriented.recycle()
            decoded.recycle()
            synchronized(lock) { commit(_state.value.let { it.copy(images = it.images + img) }) }
            ImportResult.Ok(img)
        } catch (e: OutOfMemoryError) {
            ImportResult.TooLarge
        } catch (e: Exception) {
            ImportResult.Corrupt
        } finally {
            tmp.delete()
        }
    }

    fun rename(id: String, name: String) = synchronized(lock) {
        val s = _state.value
        commit(s.copy(images = s.images.map { if (it.id == id) it.copy(name = name.trim().take(40).ifBlank { it.name }) else it }))
    }

    /** Deletes GooseyArc's own copy (never the player's original); every scope that used it falls back to the default. */
    fun delete(id: String) = synchronized(lock) {
        val s = _state.value
        commit(s.copy(images = s.images.filterNot { it.id == id }, assign = s.assign.filterValues { it.id != id }))
        imageFile(id).delete(); thumbFile(id).delete()
        xyz.goosegba.arc.core.gamedata.DataEvents.changed(imageFile(id)) // E0-S: Backgrounds/<id>.<ext>
        Cache.evict(id)
    }

    /** [p] null = this scope uses the default body again. */
    fun assign(scope: BgScope, p: BgPlacement?) = synchronized(lock) {
        val s = _state.value
        commit(s.copy(assign = if (p == null) s.assign - scope.key else s.assign + (scope.key to p)))
    }

    /** A copy that can no longer be decoded is removed and its scopes fall back to the default body. */
    fun dropBroken(id: String) = delete(id)

    /** Decoded once per image and kept in a tiny cache; never read again per frame. */
    suspend fun bitmap(id: String, thumb: Boolean = false): ImageBitmap? = withContext(Dispatchers.IO) {
        val key = if (thumb) "$id#t" else id
        Cache.get(key) ?: runCatching { BitmapFactory.decodeFile((if (thumb) thumbFile(id) else imageFile(id)).path)?.asImageBitmap() }.getOrNull()?.also { Cache.put(key, it) }
    }

    fun imageFileForTest(id: String) = imageFile(id)

    private object Cache {
        // Full images (current + the one being switched to) and the thumbnails of the list, bounded by bytes and
        // emptied when the UI is hidden (X-GPQ-03, ImageMemory).
        private val full = xyz.goosegba.arc.core.designsystem.ImageMemory.cache<String>("background", 24 * 1024 * 1024)
        private val thumbs = xyz.goosegba.arc.core.designsystem.ImageMemory.cache<String>("backgroundThumb", 6 * 1024 * 1024)
        fun get(k: String): ImageBitmap? = if (k.endsWith("#t")) thumbs.get(k) else full.get(k)
        fun put(k: String, b: ImageBitmap) { if (k.endsWith("#t")) thumbs.put(k, b) else full.put(k, b) }
        fun evict(id: String) { full.remove(id); thumbs.remove("$id#t") }
    }

    private fun encode(b: Bitmap, png: Boolean, q: Int): ByteArray = java.io.ByteArrayOutputStream().also {
        b.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, q, it)
    }.toByteArray()

    private fun fitInside(b: Bitmap, edge: Int): Bitmap {
        val long = max(b.width, b.height)
        if (long <= edge) return b
        val f = edge.toFloat() / long
        return Bitmap.createScaledBitmap(b, max(1, (b.width * f).roundToInt()), max(1, (b.height * f).roundToInt()), true)
    }

    private fun applyExif(b: Bitmap, f: File): Bitmap {
        val o = runCatching { android.media.ExifInterface(f.path).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL) }
            .getOrDefault(android.media.ExifInterface.ORIENTATION_NORMAL)
        val m = Matrix()
        when (o) {
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            android.media.ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            android.media.ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            else -> return b
        }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }
}

/** One store per process (app-private files/backgrounds). */
object Backgrounds {
    @Volatile private var store: BackgroundStore? = null
    fun get(ctx: Context): BackgroundStore = store ?: synchronized(this) {
        store ?: BackgroundStore(File(ctx.applicationContext.filesDir, "backgrounds")).also { store = it }
    }
}

/** Device tests only: replaces the photo picker (the picker itself is a system component). */
object BackgroundTestHook {
    @Volatile var pickUri: Uri? = null
}

/** Where the image goes in a [w] × [h] view (px), with the image [iw] × [ih]. */
fun bgDest(p: BgPlacement, iw: Int, ih: Int, w: Float, h: Float): androidx.compose.ui.geometry.Rect {
    val fill = max(w / iw, h / ih)
    val fit = min(w / iw, h / ih)
    val (scale, cx, cy) = when (p.mode) {
        BgMode.FILL -> Triple(fill, 0.5f, 0.5f)
        BgMode.FIT -> Triple(fit, 0.5f, 0.5f)
        BgMode.CROP -> Triple(fill * p.zoom, p.cx, p.cy)
    }
    val dw = iw * scale; val dh = ih * scale
    return androidx.compose.ui.geometry.Rect(cx * w - dw / 2f, cy * h - dh / 2f, cx * w + dw / 2f, cy * h + dh / 2f)
}

/** Brightness as a colour matrix on the background only (-1 darker … +1 lighter). */
fun bgFilter(b: Float): ColorFilter? {
    if (kotlin.math.abs(b) < 0.005f) return null
    val (s, t) = if (b < 0f) (1f + b * 0.85f) to 0f else (1f - b * 0.6f) to (255f * b * 0.6f)
    return ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(s, 0f, 0f, 0f, t, 0f, s, 0f, 0f, t, 0f, 0f, s, 0f, t, 0f, 0f, 0f, 1f, 0f)))
}

fun DrawScope.drawBackground(img: ImageBitmap, p: BgPlacement) {
    val r = bgDest(p, img.width, img.height, size.width, size.height)
    drawImage(
        img, srcOffset = IntOffset.Zero, srcSize = IntSize(img.width, img.height),
        dstOffset = IntOffset(r.left.roundToInt(), r.top.roundToInt()), dstSize = IntSize(r.width.roundToInt().coerceAtLeast(1), r.height.roundToInt().coerceAtLeast(1)),
        alpha = p.opacity, colorFilter = bgFilter(p.brightness),
    )
}

/** The background in effect for [family] in this direction, decoded off the main thread; null = default body. */
@Composable
fun rememberBackground(family: LayoutFamily, landscape: Boolean): Pair<BgPlacement, ImageBitmap>? {
    val ctx = LocalContext.current
    val store = remember { Backgrounds.get(ctx) }
    val st by store.state.collectAsState()
    val p = st.resolve(family, landscape)?.second
    var img by remember { mutableStateOf<Pair<String, ImageBitmap>?>(null) }
    LaunchedEffect(p?.id) {
        val id = p?.id ?: run { img = null; return@LaunchedEffect }
        val b = store.bitmap(id)
        if (b == null) store.dropBroken(id) else img = id to b
    }
    return if (p != null && img?.first == p.id) p to img!!.second else null
}

/** Layer 1: the custom background (own cached layer, drawn only when it or its settings change). */
@Composable
fun BackgroundLayer(bg: Pair<BgPlacement, ImageBitmap>?, modifier: Modifier = Modifier) {
    if (bg == null) return
    Canvas(modifier.fillMaxSize().graphicsLayer().testTag("customBackground")) { drawBackground(bg.second, bg.first) }
}
