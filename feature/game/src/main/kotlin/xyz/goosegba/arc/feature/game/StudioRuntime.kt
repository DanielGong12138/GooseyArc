// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.model.SkinScheme
import xyz.goosegba.arc.core.model.StickerLayer
import kotlin.math.min
import kotlin.math.roundToInt

/** What the game screen draws from the current skin scheme: key stickers by key id and the body sticker layer. */
class StudioLook(val scheme: SkinScheme?, val keyStickers: Map<String, KeySticker>, val body: List<Pair<StickerLayer, ImageBitmap>>) {
    val decor: (@Composable () -> Unit)? = if (body.isEmpty()) null else { { Canvas(Modifier.fillMaxSize().testTag("bodyStickers")) { drawBodyStickers(body) } } }
}

/**
 * Body stickers bottom first: placed by fractions of the area, sized from its short side, turned and faded. The area's
 * own shape picks the place (D-124 STUDIO-GAP-PORTRAIT): taller than wide = the portrait place, so the game screen and
 * the Studio preview (which draws the same area at the device's size) put a sticker at the same spot.
 */
fun DrawScope.drawBodyStickers(body: List<Pair<StickerLayer, ImageBitmap>>) {
    val portrait = size.height > size.width
    for ((l, img) in body) {
        if (l.hidden) continue
        val p = l.pose(portrait)
        val side = min(size.width, size.height) * 0.25f * p.scale
        val k = side / maxOf(img.width, img.height).toFloat()
        val dw = img.width * k; val dh = img.height * k
        val c = Offset(p.x * size.width, p.y * size.height)
        rotate(p.rotation, pivot = c) {
            drawImage(img, IntOffset.Zero, IntSize(img.width, img.height), IntOffset((c.x - dw / 2).roundToInt(), (c.y - dh / 2).roundToInt()),
                IntSize(dw.roundToInt().coerceAtLeast(1), dh.roundToInt().coerceAtLeast(1)), alpha = l.alpha.coerceIn(0f, 1f))
        }
    }
}

/** Reads the stored skin scheme and loads its sticker pictures off the main thread. */
@Composable
fun rememberStudioLook(settings: SettingsStore): StudioLook {
    val ctx = LocalContext.current
    val store = remember { StudioStore(ctx) }
    val text by remember(settings) { settings.text(SKIN_KEY) }.collectAsState(initial = null)
    val look by produceState(StudioLook(null, emptyMap(), emptyList()), text) {
        value = withContext(Dispatchers.IO) { lookOf(store, text) }
    }
    return look
}

fun lookOf(store: StudioStore, text: String?): StudioLook =
    lookOf(store, runCatching { text?.let { SkinScheme.parse(it) } }.getOrNull())

/** The same look from a scheme in memory (the Studio draft): one rule for the game and its preview. */
fun lookOf(store: StudioStore, s: SkinScheme?): StudioLook {
    if (s == null) return StudioLook(null, emptyMap(), emptyList())
    val keys = LinkedHashMap<String, KeySticker>(); val body = ArrayList<Pair<StickerLayer, ImageBitmap>>()
    for (l in s.layers) {
        val img = store.sticker(l.file) ?: continue
        if (l.target == StickerLayer.BODY) body += l to img else keys[l.target] = KeySticker(img, l) // the top-most layer of a key wins
    }
    return StudioLook(s, keys, body)
}
