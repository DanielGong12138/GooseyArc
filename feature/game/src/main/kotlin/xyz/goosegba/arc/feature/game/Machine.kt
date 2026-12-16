// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.designsystem.BrandGeometry
import xyz.goosegba.arc.core.designsystem.BrandLogo
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.wordmarkPainter
import xyz.goosegba.arc.core.model.Platform
import kotlin.random.Random

/*
 * Original GooseyArc machine (UI_VISUAL_REFERENCE §5.1, UI_SPEC §8.1): a full-screen frosted dark body
 * with a sunken screen, a bevel, a power LED and the debossed brand wordmark + platform name. Layout
 * and colours are measured on S04-01 / S04-02 / S04-06 / S04-07; the shapes are a generic original
 * design and do not follow any real handheld (EXCLUSION_LIST E-18 / E-19). The same drawing is used by
 * the insert animation, so the last animation frame and the game screen match exactly.
 */

/** Native screen aspect per platform. NDS shows one 4:3 screen until the dual-screen batch. */
fun screenAspect(p: Platform): Float = when (p.filterGroup) {
    Platform.GB, Platform.GBC -> 10f / 9f
    Platform.FC -> 256f / 240f
    Platform.NDS -> 4f / 3f
    else -> 3f / 2f
}

/** Where the screen module sits on a [w] x [h] px canvas. */
data class MachineGeometry(val screen: Rect, val module: Rect, val strip: Rect, val landscape: Boolean)

/**
 * [cutTop]: display-cutout safe inset at the top in px (batch 6, D-076). Portrait only: the screen glass starts at
 * or below it; without a cutout (or a small one) the rc5 geometry is unchanged. Landscape keeps rc5 (the screen is
 * centred, far from a side punch hole).
 */
fun machineGeometry(w: Float, h: Float, dp: Float, platform: Platform, landscape: Boolean, safeTop: Float = 0f, cutTop: Float = 0f, screen: NormScreen? = null): MachineGeometry {
    val aspect = screenAspect(platform)
    val bezel = 9f * dp
    if (screen != null) {
        // Placed in the layout editor (X-EDIT-06): the picture keeps the platform aspect; the bezel and the name strip
        // follow it. The centre stays inside the view and the picture is never larger than the view.
        val sw = (screen.w * w).coerceIn(48f * dp, minOf(w, h * aspect))
        val sh = sw / aspect
        val cx = (screen.cx * w).coerceIn(sw / 2f, w - sw / 2f)
        val cy = (screen.cy * h).coerceIn(sh / 2f, h - sh / 2f)
        val s = Rect(cx - sw / 2f, cy - sh / 2f, cx + sw / 2f, cy + sh / 2f)
        val stripH = (if (landscape) 27f else 31f) * dp
        val module = Rect(s.left - bezel, s.top - bezel, s.right + bezel, s.bottom + stripH)
        return MachineGeometry(s, module, Rect(module.left, s.bottom, module.right, module.bottom), landscape)
    }
    return if (landscape) {
        // S04-01: screen top 14 dp from the edge, a 27 dp strip under it, centred horizontally.
        val top = 14f * dp
        val stripH = 27f * dp
        var sh = h - top - stripH - 3f * dp
        var sw = sh * aspect
        if (sw > w - 2 * bezel) { sw = w - 2 * bezel; sh = sw / aspect }
        val left = (w - sw) / 2f
        val screen = Rect(left, top, left + sw, top + sh)
        val module = Rect(screen.left - bezel, screen.top - bezel, screen.right + bezel, screen.bottom + stripH)
        MachineGeometry(screen, module, Rect(module.left, screen.bottom, module.right, module.bottom), true)
    } else {
        // S04-02: module 8 dp from the sides, screen inset by the bezel, a 31 dp strip under it.
        val side = 8f * dp
        val top = maxOf(safeTop + 23f * dp, cutTop - bezel) // S04-02: module top ≈ 23 dp below the screen top; glass below a cutout
        val sw = w - 2 * (side + bezel)
        val sh = sw / aspect
        val screen = Rect(side + bezel, top + bezel, side + bezel + sw, top + bezel + sh)
        val module = Rect(side, top, w - side, screen.bottom + 31f * dp)
        MachineGeometry(screen, module, Rect(module.left, screen.bottom, module.right, module.bottom), false)
    }
}

private val bodyTop = Color(0xFF232931)
private val bodyMid = Color(0xFF1D2229)
private val bodyBottom = Color(0xFF161B21)
private val moduleFace = Color(0xFF20252B)
private val stripFace = Color(0xFF1E2329)
private val debossDark = Color(0xFF0E1216)
private val debossLight = Color(0xFF454B53)
private val ledRed = Color(0xFFD94646)

/** Fine grain on the body (1.6-rc5 "细颗粒噪点"), generated once — not taken from any image. */
private fun noiseBitmap(): ImageBitmap {
    val n = 96
    val r = Random(0x6A)
    val px = IntArray(n * n) { val a = r.nextInt(0, 14); (a shl 24) or (if (r.nextBoolean()) 0xFFFFFF else 0x000000) }
    return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888).asImageBitmap()
}

class MachineArt(val measurer: TextMeasurer, val wordmark: Painter, val noise: ImageBitmap)

@Composable
fun rememberMachineArt(): MachineArt {
    val m = rememberTextMeasurer(8)
    val w = wordmarkPainter()
    val noise = remember { noiseBitmap() }
    return remember(m, w) { MachineArt(m, w, noise) }
}

/**
 * Body + screen module. [ledOn] (0–1) lights the power LED with a glow (insert animation ⑤).
 * Editor phase 3: [body] / [module] draw only one part, so a custom background can go between them
 * (body = default colour under the picture, e.g. the free area in "适应" mode; module = frame, glass, strip above it).
 */
fun DrawScope.drawMachine(art: MachineArt, g: MachineGeometry, platform: Platform, ledOn: Float = 1f, body: Boolean = true, module: Boolean = true) {
    val dp = density
    // Body: vertical gradient + grain.
    if (body) {
        drawRect(Brush.verticalGradient(0f to bodyTop, 0.45f to bodyMid, 1f to bodyBottom))
        drawRect(ShaderBrush(ImageShader(art.noise, TileMode.Repeated, TileMode.Repeated)))
    }
    if (!module) return
    // Screen module: outer chamfer, face, strip.
    val r = CornerRadius(14f * dp)
    drawRoundRect(Color(0xFF0B0E12), topLeft = g.module.topLeft + Offset(0f, 2f * dp), size = g.module.size, cornerRadius = r)
    drawRoundRect(Brush.verticalGradient(listOf(Color(0xFF2A3139), moduleFace), startY = g.module.top, endY = g.module.bottom), topLeft = g.module.topLeft, size = g.module.size, cornerRadius = r)
    drawRoundRect(Color(0x33FFFFFF), topLeft = g.module.topLeft, size = g.module.size, cornerRadius = r, style = Stroke(1f * dp))
    // Strip under the screen.
    drawRect(Brush.verticalGradient(listOf(stripFace, Color(0xFF15191F)), startY = g.strip.top, endY = g.strip.bottom), topLeft = Offset(g.strip.left + 3f * dp, g.strip.top), size = Size(g.strip.width - 6f * dp, g.strip.height - 4f * dp))
    // Sunken screen: slope (dark top, light bottom) then the glass.
    val s = g.screen
    val slope = 4f * dp
    drawRect(Color(0xFF080B0F), topLeft = Offset(s.left - slope, s.top - slope), size = Size(s.width + 2 * slope, s.height + 2 * slope))
    drawRect(Brush.verticalGradient(listOf(Color(0xFF05080B), Color(0xFF2A3038)), startY = s.top - slope, endY = s.bottom + slope), topLeft = Offset(s.left - slope, s.bottom), size = Size(s.width + 2 * slope, slope))
    drawRect(Color.Black, topLeft = s.topLeft, size = s.size)
    // Power LED in a small pit.
    val led = Offset(g.strip.left + 22f * dp, g.strip.center.y)
    drawCircle(Color(0xFF0A0D10), radius = 4.5f * dp, center = led)
    drawCircle(lerpColor(Color(0xFF4A2525), ledRed, ledOn), radius = 2.6f * dp, center = led)
    if (ledOn > 0f) drawCircle(Brush.radialGradient(listOf(ledRed.copy(alpha = 0.45f * ledOn), Color.Transparent), center = led, radius = 11f * dp), radius = 11f * dp, center = led)
    // Debossed brand wordmark + platform name (平台色).
    val name = art.measurer.measure(
        platform.shortName,
        TextStyle(color = GaColors.platformAccent(platform), fontSize = 12.sp, fontWeight = FontWeight.Black, letterSpacing = 0.06.em),
    )
    val wh = 12.5f * dp
    val ww = wh * (BrandGeometry.WORD_W / BrandGeometry.WORD_H)
    val gap = 8f * dp
    val total = ww + gap + name.size.width
    val x0 = g.strip.center.x - total / 2f
    val cy = g.strip.center.y
    // Debossed: a dark upper edge, then the mid-grey letters (as read on S04-01: clearly visible, not bright).
    translate(x0, cy - wh / 2f - 0.8f * dp) { with(art.wordmark) { draw(Size(ww, wh), colorFilter = ColorFilter.tint(debossDark)) } }
    translate(x0, cy - wh / 2f) { with(art.wordmark) { draw(Size(ww, wh), colorFilter = ColorFilter.tint(debossLight)) } }
    drawText(name, topLeft = Offset(x0 + ww + gap, cy - name.size.height / 2f))
}

private fun lerpColor(a: Color, b: Color, t: Float) = Color(
    a.red + (b.red - a.red) * t, a.green + (b.green - a.green) * t, a.blue + (b.blue - a.blue) * t, a.alpha + (b.alpha - a.alpha) * t,
)

/**
 * The machine as a composable: body drawing plus [screenContent] clipped into the screen rectangle.
 * [boot] shows the brand boot screen (goose + wordmark + platform name in platform colour, ANIMATION_REFERENCE §3.1 ⑤).
 */
@Composable
fun Machine(
    platform: Platform,
    landscape: Boolean,
    modifier: Modifier = Modifier,
    ledOn: Float = 1f,
    safeTop: Float = 0f,
    /** Picture placed in the layout editor (PadLayout.screen); null = default place. */
    screen: NormScreen? = null,
    /** Custom background (editor phase 3), drawn between the default body and the screen module; null = default body only. */
    background: Pair<BgPlacement, ImageBitmap>? = null,
    /**
     * E4-B dynamic ambient layer, given the machine geometry. [ambientReplacesBody]: drawn instead of the body (and of
     * a custom background, which stays saved); otherwise between the body / background and the screen module.
     */
    ambient: (@Composable (MachineGeometry) -> Unit)? = null,
    ambientReplacesBody: Boolean = false,
    /**
     * Phase 6 STUDIO (X-STUDIO-04 / 05): the skin material, drawn instead of the default body. Below the custom
     * background and the ambient layer; hidden (not removed) while an ambient mode replaces the body.
     */
    skin: (@Composable () -> Unit)? = null,
    /** X-STUDIO-02: the player's body stickers, above every body layer and under the screen module (never on the picture). */
    decor: (@Composable () -> Unit)? = null,
    /** D-124 Studio preview: the top cutout of the direction being previewed (px), instead of this window's own. */
    cutTopOverride: Float? = null,
    screenContent: @Composable () -> Unit,
) {
    val art = rememberMachineArt()
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val wPx = constraints.maxWidth.toFloat()
        val hPx = constraints.maxHeight.toFloat()
        val cutTop = cutTopOverride ?: androidx.compose.foundation.layout.WindowInsets.displayCutout.getTop(density).toFloat()
        val g = remember(wPx, hPx, platform, landscape, safeTop, cutTop, screen) { machineGeometry(wPx, hPx, density.density, platform, landscape, safeTop, cutTop, screen) }
        when {
            ambient != null && ambientReplacesBody -> {
                ambient(g)
                decor?.invoke()
                Canvas(Modifier.fillMaxSize()) { drawMachine(art, g, platform, ledOn, body = false) }
            }
            skin != null -> {
                skin()
                BackgroundLayer(background)
                ambient?.invoke(g)
                decor?.invoke()
                Canvas(Modifier.fillMaxSize()) { drawMachine(art, g, platform, ledOn, body = false) }
            }
            background == null && ambient == null && decor == null -> Canvas(Modifier.fillMaxSize()) { drawMachine(art, g, platform, ledOn) }
            else -> {
                Canvas(Modifier.fillMaxSize()) { drawMachine(art, g, platform, ledOn, module = false) }
                BackgroundLayer(background)
                ambient?.invoke(g)
                decor?.invoke()
                Canvas(Modifier.fillMaxSize()) { drawMachine(art, g, platform, ledOn, body = false) }
            }
        }
        with(density) {
            Box(Modifier.offset(g.screen.left.toDp(), g.screen.top.toDp()).size(g.screen.width.toDp(), g.screen.height.toDp()).clipToBounds()) {
                screenContent()
            }
        }
    }
}

/** Brand boot screen shown inside the machine screen. */
@Composable
fun BootScreen(platform: Platform, modifier: Modifier = Modifier) {
    val m = rememberTextMeasurer(4)
    BrandLogo(modifier.fillMaxSize()) { s, ox, oy ->
        Canvas(Modifier.fillMaxSize()) {
            val t = m.measure(
                platform.shortName,
                TextStyle(color = GaColors.platformAccent(platform), fontSize = (30f * s / fontScale).sp, fontWeight = FontWeight.Black, letterSpacing = 0.1.em),
            )
            val cx = ox.toPx() + BrandGeometry.REF_W / 2f * s * density
            val y = oy.toPx() + (BrandGeometry.WORD_Y + BrandGeometry.WORD_H + 18f) * s * density
            drawText(t, topLeft = Offset(cx - t.size.width / 2f, y))
        }
    }
}
