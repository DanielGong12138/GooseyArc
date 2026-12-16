// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.library

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDimens
import xyz.goosegba.arc.core.designsystem.BrandGeometry
import xyz.goosegba.arc.core.designsystem.goosePainter
import xyz.goosegba.arc.core.designsystem.wordmarkPainter
import androidx.compose.ui.graphics.painter.Painter
import xyz.goosegba.arc.core.model.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/*
 * Slot well + original flat cartridge (F-CART-01, UI_VISUAL_REFERENCE §3.4), drawn procedurally in
 * Compose. Proportions follow the measured 1.6-rc5 baseline (well 1.16 : 1, narrow cartridge for
 * GB / GBC / NDS, wide cartridge for GBA); the shapes are a generic rounded shell with a header
 * strip, label and grip ridges and are not modelled on any real cartridge (EXCLUSION_LIST E-18).
 * No pixels are taken from the reference screenshots.
 */

/** Wide cartridge for GBA (incl. > 32 MiB), narrow for the others — as on the baseline (S02-08). */
private fun Platform.isWideCart() = filterGroup == Platform.GBA


@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CartridgeSlot(
    platform: Platform?,
    description: String,
    modifier: Modifier = Modifier,
    empty: Boolean = false,
    /** The cartridge has been lifted out (insert animation): the well shows empty, without the "+". */
    vacant: Boolean = false,
    favorite: Boolean = false,
    stacked: Boolean = false,
    selected: Boolean = false,
    cover: ImageBitmap? = null,
    /** Multi-select mode (S02-15): hollow circle top-left; checked = orange disc + black ✓, orange rim. */
    selectMode: Boolean = false,
    checked: Boolean = false,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // Press feedback: the cartridge sinks a little into the well (motion.fast 120 ms).
    val sink by animateFloatAsState(if (pressed) 1f else 0f, tween(120), label = "sink")
    val measurer = rememberTextMeasurer(cacheSize = 16)
    val brand = BrandPainters(goosePainter(), wordmarkPainter())
    Box(
        modifier
            .fillMaxWidth()
            .aspectRatio(GaDimens.SlotAspect)
            .semantics { contentDescription = description }
            .combinedClickable(interactionSource = interaction, indication = null, onClick = onClick, onLongClick = onLongClick),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawWellBase()
            if (!empty && !vacant && platform != null) {
                val cart = cartRect(platform, size)
                drawSeat(cart)
                translate(top = sink * size.height * 0.02f) {
                    // In multi-select, cartridges that are not ticked are slightly darker (ANIMATION_REFERENCE §4).
                    val base = if (selectMode && !checked) 0.78f else 1f
                    if (stacked) {
                        translate(size.width * 0.035f, -size.height * 0.03f) { drawCartridge(measurer, brand, platform, cart, dim = 0.82f * base, cover = null) }
                    }
                    drawCartridge(measurer, brand, platform, cart, dim = (if (pressed) 0.92f else 1f) * base, cover = cover)
                }
            } else if (empty) {
                drawPlus()
            }
            drawWellRimAndNotch(selected || (selectMode && checked))
        }
        if (selectMode && !empty) {
            Box(
                Modifier.align(Alignment.TopStart).padding(7.dp).size(23.dp).clip(CircleShape)
                    .then(if (checked) Modifier.background(GaColors.Accent) else Modifier.border(2.dp, Color(0xFFE9EAEC), CircleShape)),
                contentAlignment = Alignment.Center,
            ) { if (checked) Text("✓", color = Color.Black, fontSize = 15.sp, fontWeight = FontWeight.Black) }
        }
        if (favorite && !empty) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF1A2029)),
                contentAlignment = Alignment.Center,
            ) { Text("★", color = GaColors.Accent, fontSize = 14.sp) }
        }
    }
}

private fun DrawScope.wellCorner() = CornerRadius(GaDimens.RadiusSlot.toPx())

private fun DrawScope.drawWellBase() {
    drawRoundRect(GaColors.Well, cornerRadius = wellCorner())
    // Recess: darker towards the top edge (inner shadow), no outer drop shadow.
    drawRoundRect(
        Brush.verticalGradient(0f to Color(0x9907090C), 0.25f to Color(0x0007090C), startY = 0f, endY = size.height),
        cornerRadius = wellCorner(),
    )
}

private fun DrawScope.drawWellRimAndNotch(selected: Boolean) {
    val rimW = 1.5.dp.toPx()
    val notchW = 2.dp.toPx()
    val notchR = size.width * 0.12f
    val c = Offset(size.width / 2f, size.height)
    // Finger notch at the bottom centre: same recess colour, its arch outlined by the cut edge.
    clipRect(0f, 0f, size.width, size.height) {
        drawCircle(Color(0xFF0B0E12), radius = notchR, center = c)
        drawArc(
            GaColors.WellRim, startAngle = 180f, sweepAngle = 180f, useCenter = false,
            topLeft = Offset(c.x - notchR, c.y - notchR), size = Size(notchR * 2, notchR * 2), style = Stroke(notchW),
        )
    }
    drawRoundRect(
        if (selected) GaColors.Accent else GaColors.WellRim,
        topLeft = Offset(rimW / 2, rimW / 2), size = Size(size.width - rimW, size.height - rimW),
        cornerRadius = wellCorner(), style = Stroke(if (selected) 2.dp.toPx() else rimW),
    )
}

private fun DrawScope.drawPlus() {
    val len = size.width * 0.06f
    val c = Offset(size.width / 2f, size.height * 0.5f)
    val w = 1.5.dp.toPx()
    val col = Color(0xFFA9AAAD)
    drawLine(col, Offset(c.x - len, c.y), Offset(c.x + len, c.y), w)
    drawLine(col, Offset(c.x, c.y - len), Offset(c.x, c.y + len), w)
}

/** The cartridge rectangle inside a slot of size [s] (also used by the insert animation). */
fun cartRect(p: Platform, s: Size): Rect {
    if (p == Platform.FC) {
        val w = s.width * 0.74f
        val h = s.height * 0.78f
        val x = (s.width - w) / 2f
        return Rect(x, s.height * 0.09f, x + w, s.height * 0.09f + h)
    }
    val wide = p.isWideCart()
    val w = s.width * (if (wide) 0.82f else 0.58f)
    val h = s.height * (if (wide) 0.74f else 0.79f)
    val top = s.height * (if (wide) 0.10f else 0.085f)
    val left = (s.width - w) / 2f
    return Rect(left, top, left + w, top + h)
}

/** Darker moulded seat the cartridge rests in. */
private fun DrawScope.drawSeat(cart: Rect) {
    val padX = size.width * 0.028f
    drawRoundRect(
        GaColors.WellSeat, topLeft = Offset(cart.left - padX, cart.top - size.height * 0.025f),
        size = Size(cart.width + 2 * padX, cart.height + size.height * 0.075f), cornerRadius = CornerRadius(cart.width * 0.07f),
    )
}

private fun Color.dim(k: Float) = if (k >= 1f) this else Color(red * k, green * k, blue * k, alpha)

/** Brand vectors used inside cartridge drawings. */
class BrandPainters(val goose: Painter, val wordmark: Painter)

fun DrawScope.drawCartridge(measurer: TextMeasurer, brand: BrandPainters, p: Platform, r: Rect, dim: Float, cover: ImageBitmap?) {
    val w = r.width
    val h = r.height
    val accent = GaColors.platformAccent(p)
    // Shell.
    drawRoundRect(GaColors.CartShell.dim(dim), topLeft = r.topLeft, size = r.size, cornerRadius = CornerRadius(w * 0.055f))
    // Top edge highlight strip.
    drawRoundRect(
        Color(0xFF5A616C).dim(dim), topLeft = Offset(r.left + w * 0.06f, r.top + h * 0.012f),
        size = Size(w * 0.88f, maxOf(1f, h * 0.011f)), cornerRadius = CornerRadius(h * 0.01f),
    )
    // Header: short platform-colour bar + "PLATFORM / GooseyArc".
    drawRoundRect(
        accent.dim(dim), topLeft = Offset(r.left + w * 0.065f, r.top + h * 0.055f),
        size = Size(maxOf(2f, w * 0.022f), h * 0.135f), cornerRadius = CornerRadius(w * 0.011f),
    )
    val headerPx = h * 0.08f
    val header = measurer.measure(
        "${p.shortName} / ",
        TextStyle(color = Color.White.copy(alpha = 0.92f * dim), fontSize = headerPx.toSp(), fontWeight = FontWeight.Bold),
        softWrap = false, maxLines = 1,
    )
    val hx = r.left + w * 0.115f
    val hy = r.top + h * 0.122f
    drawText(header, topLeft = Offset(hx, hy - header.size.height / 2f))
    // Brand wordmark vector (D-036) instead of a system-font "GooseyArc".
    val wh = headerPx * 1.08f
    val ww = wh * (BrandGeometry.WORD_W / BrandGeometry.WORD_H)
    val maxW = r.right - w * 0.05f - (hx + header.size.width)
    val k = if (ww > maxW && maxW > 0f) maxW / ww else 1f
    translate(hx + header.size.width, hy - wh * k * 0.52f) {
        with(brand.wordmark) { draw(Size(ww * k, wh * k), alpha = 0.92f * dim) }
    }
    // Label (default cover artwork).
    val label = Rect(r.left + w * 0.085f, r.top + h * 0.205f, r.right - w * 0.085f, r.top + h * 0.835f)
    drawCoverArt(measurer, brand, p, label, CornerRadius(w * 0.045f), dim, cover)
    if (p == Platform.FC) {
        // Paired side vents and a recessed contact rail. Shares the same silhouette in the slot and in flight.
        for (edge in listOf(0.042f, 0.958f)) for (i in 0..4) {
            val pt = Offset(r.left + w * edge, r.top + h * (.36f + i * .074f))
            drawRoundRect(Color(0xff14181f).dim(dim), pt - Offset(.011f * w, 0f), Size(.022f * w, .048f * h), CornerRadius(.01f * w))
        }
        drawRoundRect(Color(0xff101319).dim(dim), Offset(r.left + w * .19f, r.top + h * .882f),
            Size(w * .62f, h * .089f), CornerRadius(w * .022f))
        for (i in 0..11) drawRect(accent.dim(dim), Offset(r.left + (.218f + i * .049f) * w, r.top + .907f * h),
            Size(.025f * w, .04f * h))
        return
    }
    // Grip ridges.
    val gripCol = Color(0xFF5E6672).dim(dim)
    for (i in 0 until 3) {
        val y = r.top + h * (0.885f + i * 0.025f)
        drawLine(gripCol, Offset(r.left + w * 0.3f, y), Offset(r.left + w * 0.7f, y), strokeWidth = maxOf(1f, h * 0.007f))
    }
}

/**
 * Default cover (F-COV-04, UI_VISUAL_REFERENCE §3.4): dark platform base, a large lighter arc
 * rising to the top-right, the goose head bottom-right and the platform name top-left.
 */
fun DrawScope.drawCoverArt(measurer: TextMeasurer, brand: BrandPainters, p: Platform, r: Rect, corner: CornerRadius, dim: Float = 1f, cover: ImageBitmap? = null) {
    val clip = Path().apply { addRoundRect(RoundRect(r, corner)) }
    if (cover != null) {
        // F-COV-02: the user's picture, centre-cropped to the label.
        clipPath(clip) {
            val k = maxOf(r.width / cover.width, r.height / cover.height)
            val sw = r.width / k
            val sh = r.height / k
            drawImage(
                cover, srcOffset = IntOffset(((cover.width - sw) / 2).toInt(), ((cover.height - sh) / 2).toInt()),
                srcSize = IntSize(sw.toInt().coerceAtLeast(1), sh.toInt().coerceAtLeast(1)),
                dstOffset = IntOffset(r.left.toInt(), r.top.toInt()), dstSize = IntSize(r.width.toInt(), r.height.toInt()),
                colorFilter = if (dim < 1f) ColorFilter.tint(Color.Black.copy(alpha = 1f - dim), BlendMode.SrcAtop) else null,
            )
        }
        drawRoundRect(Color(0xFF2B2F38), topLeft = r.topLeft, size = r.size, cornerRadius = corner, style = Stroke(maxOf(1f, r.height * 0.012f)))
        return
    }
    clipPath(clip) {
        drawRect(GaColors.platformLabel(p).dim(dim), topLeft = r.topLeft, size = r.size)
        val cx = r.left + r.width * 1.05f
        val cy = r.top + r.height * 1.15f
        val dx = r.width * 0.95f
        val dy = r.height * 0.15f
        drawCircle(GaColors.platformLabelArc(p).dim(dim), radius = kotlin.math.sqrt(dx * dx + dy * dy), center = Offset(cx, cy))
        if (p == Platform.FC) {
            // A small original pixel pad emblem; never draw over a player's custom cover.
            val unit = minOf(r.width / 26f, r.height / 16f)
            val x = r.left + r.width * .09f
            val y = r.top + r.height * .59f
            val ink = Color.White.copy(alpha = dim * .91f)
            drawRect(ink, Offset(x, y + unit), Size(3 * unit, unit))
            drawRect(ink, Offset(x + unit, y), Size(unit, 3 * unit))
            drawCircle(ink, unit * .68f, Offset(x + unit * 6, y + unit * 2))
            drawCircle(ink, unit * .68f, Offset(x + unit * 8, y + unit))
        }
        // Brand goose head (original proportions), standing on the label's bottom edge.
        val gh = r.height * 0.56f
        val gw = gh * (BrandGeometry.GOOSE_W / BrandGeometry.GOOSE_H)
        translate(r.right - r.width * 0.10f - gw, r.bottom - gh) {
            with(brand.goose) { draw(Size(gw, gh), alpha = dim) }
        }
        val name = measurer.measure(
            if (p == Platform.FC) "FC / NES" else p.shortName,
            TextStyle(color = Color.White.copy(alpha = dim), fontSize = (r.height * 0.13f).toSp(), fontWeight = FontWeight.Bold),
            softWrap = false, maxLines = 1,
        )
        drawText(name, topLeft = Offset(r.left + r.width * 0.077f, r.top + r.height * 0.23f - name.size.height / 2f))
    }
    drawRoundRect(Color(0xFF2B2F38), topLeft = r.topLeft, size = r.size, cornerRadius = corner, style = Stroke(maxOf(1f, r.height * 0.012f)))
}

/** Cover as a stand-alone thumbnail (list view): the custom picture or the default cover. */
@Composable
fun DefaultCover(platform: Platform, modifier: Modifier = Modifier, cover: ImageBitmap? = null) {
    val measurer = rememberTextMeasurer(cacheSize = 4)
    val brand = BrandPainters(goosePainter(), wordmarkPainter())
    Canvas(modifier.aspectRatio(1.15f)) {
        drawCoverArt(measurer, brand, platform, Rect(Offset.Zero, size), CornerRadius(8.dp.toPx()), cover = cover)
    }
}

// bounded by bytes, emptied when the UI is hidden (X-GPQ-03)
private val coverCache = xyz.goosegba.arc.core.designsystem.ImageMemory.cache<String>("cover", 12 * 1024 * 1024)

/** Loads a custom cover file off the main thread; the key includes the file time so a new cover shows at once. */
@Composable
fun rememberCover(path: String?): ImageBitmap? {
    if (path == null) return null
    val key = remember(path) { path + ":" + File(path).lastModified() }
    var bmp by remember(key) { mutableStateOf(coverCache.get(key)) }
    LaunchedEffect(key) {
        if (bmp == null) {
            bmp = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(path)?.asImageBitmap() }?.also { coverCache.put(key, it) }
        }
    }
    return bmp
}
