// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlin.math.roundToInt
import kotlinx.coroutines.withContext

/** Coordinates stay in the original stacked core frame until the last draw. */
internal data class LiveRegion(val screen: NdsScreen?, val frame: PxRect, val crop: PxRect) {
    fun fits(w: Int, h: Int): Boolean =
        frame.width == w && (if (screen == null) frame.height else frame.height * 2) == h &&
            crop.left >= 0 && crop.right <= w && crop.top >= frame.top && crop.bottom <= frame.bottom &&
            crop.width > 0 && crop.height > 0

    fun matchesCrop(original: AssistImage, current: IntArray): Boolean =
        original.width == crop.width && original.height == crop.height &&
            current.size >= original.argb.size && original.argb.indices.all { original.argb[it] == current[it] }

    fun unchanged(previous: AssistImage, pixels: IntArray, stride: Int): Boolean {
        if (previous.width != crop.width || previous.height != crop.height) return false
        var i = 0
        for (y in crop.top until crop.bottom) {
            var p = y * stride + crop.left
            repeat(crop.width) { if (previous.argb[i++] != pixels[p++]) return false }
        }
        return true
    }

    fun subregion(local: PxRect): LiveRegion = copy(crop = PxRect(
        crop.left + local.left, crop.top + local.top, crop.left + local.right, crop.top + local.bottom,
    ))

    fun project(box: PxRect, target: ScreenRect): ScreenRect {
        val r = AssistRegion.toView(box, target.width, target.height, frame)
        return ScreenRect(target.left + r.left, target.top + r.top, r.right - r.left, r.bottom - r.top)
    }

    companion object {
        /** The whole raw game picture, split at the NDS seam before detecting text blocks. */
        fun split(w: Int, h: Int, dual: Boolean): List<LiveRegion> {
            if (w < 1 || h < 1 || dual && h < 2) return emptyList()
            if (!dual) {
                val frame = PxRect(0, 0, w, h)
                return listOf(LiveRegion(null, frame, frame))
            }
            return listOf(NdsScreen.TOP, NdsScreen.BOTTOM).map { screen ->
                val part = if (screen == NdsScreen.TOP) AssistView.TOP else AssistView.BOTTOM
                val frame = AssistRegion.viewRect(w, h, true, part)
                LiveRegion(screen, frame, frame)
            }
        }
    }
}

/** Both live and one-shot recognition detect paragraphs from the entire raw screen. */
internal data class TextBlock(val bounds: PxRect, val braille: String? = null)

internal const val PINYIN_LABEL = "Pīnyīn · "

internal fun textBlocks(context: android.content.Context, image: AssistImage, language: String): List<TextBlock> {
    val dots = if (language in listOf("en", "es", "zh-CN", "ja", GameLanguage.AUTO)) {
        BrailleDots.detect(image, context).mapNotNull { line ->
            val text = when (language) {
                "en", "es" -> LatinBraille.decode(line.text, language == "es")
                // Braille dots alone do not identify the alphabet. Keep the
                // previous Japanese default, with explicit language choices above.
                "ja", GameLanguage.AUTO -> JapaneseBraille.decode(line.text)
                "zh-CN" -> ChineseBraille.decode(line.text)?.let { PINYIN_LABEL + it }
                else -> null
            }
            text?.let { TextBlock(line.bounds, it) }
        }
    } else emptyList()
    val ordinary = DialogueRegions.detect(image).filterNot { r ->
        dots.any { (b) -> r.left < b.right && b.left < r.right && r.top < b.bottom && b.top < r.bottom }
    }.map { TextBlock(it) }
    return (ordinary + dots).sortedBy { it.bounds.top }
        .ifEmpty { listOf(TextBlock(PxRect(0, 0, image.width, image.height))) }
}

internal suspend fun readBlock(image: AssistImage, language: String, reader: TextRecognizer = MenuReader, pixel: PixelOcr? = null): String? {
    val prepared = if (reader === MenuReader) GlyphReader.compactMask(image, language) else null
    if (prepared != null) GlyphReader.compact(prepared, language)?.let { return it }
    return readSystemBlock(image, language, reader, pixel, prepared)
}

private const val PIXEL_FIRST_WIDTH = 24

internal fun shadowedPanel(image: AssistImage): Boolean =
    image.width >= PIXEL_FIRST_WIDTH && panelColors(image) >= 3

private fun panelColors(image: AssistImage): Int {
    if (image.width < 16 || image.height < 7) return 0
    val colors = IntArray(7)
    var count = 0
    for (c in image.argb) {
        if ((0 until count).any { colors[it] == c }) continue
        if (count == colors.size) return 0
        colors[count++] = c
    }
    return count
}

internal inline fun readPanelText(
    image: AssistImage, language: String, hasPixel: Boolean,
    bitmap: () -> String?, pixel: () -> String?, monospace: () -> String?,
): String? {
    // Two 8 px cells fit even without the optional pixel model. Keep its
    // original priority over monospace only on full-size shaded panels.
    val wide = WideGlyphs.usesVocabulary(language) && image.height >= 8
    val full = hasPixel && image.width >= PIXEL_FIRST_WIDTH
    val colors = if (wide || full) panelColors(image) else 0
    if (wide && colors == 3) bitmap()?.let { return it }
    if (!hasPixel) return monospace()
    return if (full && colors >= 3) pixel() ?: monospace() else monospace() ?: pixel()
}

@JvmOverloads
internal suspend fun readSystemBlock(
    image: AssistImage, language: String, reader: TextRecognizer = MenuReader, pixel: PixelOcr? = null,
    prepared: GlyphReader.PreparedMask? = null,
): String? {
    // A crop may reach four readers. Compute its ink once, scoped to this
    // attempt only. Another capture can reuse and mutate the input buffer.
    // Pure histogram work can overlap loading the optional line model.
    // Mutable font atlases and ONNX state stay on their own workers.
    val mask = when {
        reader !== MenuReader -> null
        prepared?.image === image -> prepared.bits
        else -> withContext(frameWorker) { GlyphReader.mask(image) }
    }
    if (mask != null) {
        readPanelText(image, language, pixel != null,
            bitmap = { withContext(fontWorker) { WideGlyphs.bitmap(image, mask) } },
            pixel = { pixel?.read(image, mask) },
            monospace = { GlyphReader.monospace(image, language, mask) },
        )?.let { return it }
        // Preserve the original exact and direct-model paths before resampling.
        pixel?.recover(image, mask)?.let { return it }
        GlyphReader.wide(image, language, mask)?.let { return it }
    }
    // The menu reader has its own lower contrast threshold.
    val menu = reader.recognize(image)
    val result = if (menu is AssistResult.Text || mask == null) menu
        else GlyphReader.system(image, language, tryWide = false, prepared = mask)
    // The generic glyph search can match borders or highlights as punctuation.
    // Keep explicit/custom readers intact, including accessibility labels.
    return (result as? AssistResult.Text)?.text?.trim()?.takeIf {
        it.isNotEmpty() && (reader !== MenuReader || it.any(Char::isLetterOrDigit))
    }
}

internal data class LiveInk(val box: PxRect, val paper: Int, val ink: Int) {
    fun relocate(from: PxRect, to: PxRect): LiveInk {
        val dx = to.left - from.left
        val dy = to.top - from.top
        return copy(box = PxRect(box.left + dx, box.top + dy, box.right + dx, box.bottom + dy))
    }

    companion object {
        private fun grey(c: Int) = ((c shr 16 and 255) * 3 + (c shr 8 and 255) * 6 + (c and 255)) / 10

        /** Use the readers’ two-tone split. Estimate paper beside the letters, not from the whole screen. */
        fun detect(image: AssistImage, crop: PxRect): LiveInk? {
            val pixels = image.argb
            if (image.width != crop.width || image.height != crop.height || pixels.isEmpty() ||
                pixels.size != crop.width * crop.height) return null
            var low = 255
            var high = 0
            for (c in pixels) {
                val g = grey(c)
                low = minOf(low, g)
                high = maxOf(high, g)
            }
            if (high - low < 64) return null
            val mid = (low + high) / 2
            val lightInk = pixels.count { grey(it) > mid } * 2 < pixels.size
            var left = crop.width
            var right = -1
            var top = crop.height
            var bottom = -1
            for (i in pixels.indices) {
                if ((grey(pixels[i]) > mid) != lightInk) continue
                val x = i % crop.width
                val y = i / crop.width
                left = minOf(left, x)
                right = maxOf(right, x)
                top = minOf(top, y)
                bottom = maxOf(bottom, y)
            }
            if (left > right || top > bottom) return null
            // Include the antialiased edges. The OCR result represents this whole paragraph.
            val l = maxOf(0, left - 1)
            val t = maxOf(0, top - 1)
            val r = minOf(crop.width, right + 2)
            val b = minOf(crop.height, bottom + 2)
            val paper = Rgb()
            val ink = Rgb()
            for (y in t until b) for (x in l until r) {
                val c = pixels[y * crop.width + x]
                if ((grey(c) > mid) == lightInk) ink.add(c) else paper.add(c)
            }
            val background = paper.color() ?: return null
            val foreground = ink.color() ?: return null
            val contrast = if (kotlin.math.abs(grey(background) - grey(foreground)) >= 120) foreground
                else if (grey(background) >= 128) 0xff000000.toInt() else 0xffffffff.toInt()
            return LiveInk(PxRect(crop.left + l, crop.top + t, crop.left + r, crop.top + b), background, contrast)
        }
    }

    private class Rgb {
        private var n = 0
        private var red = 0
        private var green = 0
        private var blue = 0
        fun add(c: Int) {
            red += c shr 16 and 255
            green += c shr 8 and 255
            blue += c and 255
            n++
        }
        fun color(): Int? = if (n == 0) null else
            0xff000000.toInt() or (red / n shl 16) or (green / n shl 8) or (blue / n)
    }
}

/** Top-left as a fraction of the safe area remaining after the button size. */
internal data class LivePosition(val x: Float, val y: Float) {
    fun encode() = "$x,$y"

    companion object {
        fun key(landscape: Boolean) = if (landscape) "liveCompare.landscape" else "liveCompare.portrait"

        fun decode(raw: String?): LivePosition? {
            val values = raw?.split(',') ?: return null
            if (values.size != 2) return null
            val x = values[0].toFloatOrNull() ?: return null
            val y = values[1].toFloatOrNull() ?: return null
            return if (x in 0f..1f && y in 0f..1f) LivePosition(x, y) else null
        }

        fun fromPixels(left: Float, top: Float, maxX: Int, maxY: Int) = LivePosition(
            (left / maxOf(1, maxX)).coerceIn(0f, 1f), (top / maxOf(1, maxY)).coerceIn(0f, 1f),
        )
    }

    /** An explicit position may cover the picture, but never a key, stylus target or another panel. */
    fun place(w: Int, h: Int, bw: Int, bh: Int, obstacles: List<PerfObstacle>, gap: Int): Pair<Int, Int>? {
        if (w < bw || h < bh) return null
        val px = (x * (w - bw)).roundToInt()
        val py = (y * (h - bh)).roundToInt()
        val hard = obstacles.filter { it.weight >= PerfAutoPlace.KEY }
        fun free(l: Int, t: Int) = hard.none {
            l < it.area.r && l + bw > it.area.l && t < it.area.b && t + bh > it.area.t
        }
        if (free(px, py)) return px to py
        // Search only the edges of obstacles, preserving the player's preferred coordinate on either axis.
        val xs = mutableSetOf(px, 0, w - bw)
        val ys = mutableSetOf(py, 0, h - bh)
        for ((area, _) in hard) {
            xs.add((kotlin.math.floor(area.l).toInt() - gap - bw).coerceIn(0, w - bw))
            xs.add((kotlin.math.ceil(area.r).toInt() + gap).coerceIn(0, w - bw))
            ys.add((kotlin.math.floor(area.t).toInt() - gap - bh).coerceIn(0, h - bh))
            ys.add((kotlin.math.ceil(area.b).toInt() + gap).coerceIn(0, h - bh))
        }
        var best: Pair<Int, Int>? = null
        var score = Int.MAX_VALUE
        for (l in xs) for (t in ys) {
            val distance = (l - px) * (l - px) + (t - py) * (t - py)
            if (distance < score && free(l, t)) {
                score = distance
                best = l to t
            }
        }
        return best
    }
}
