// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.model.StickerLayer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** X-STUDIO-01: one key's sticker: the transparent picture and how it sits on the key. */
data class KeySticker(val image: ImageBitmap, val layer: StickerLayer)

/** The letter a key normally shows (kept on top of a sticker when the player chose to keep it). */
fun keyLabelOf(k: KeySlot, swapLabel: String): String = when {
    k.custom != null -> k.custom.shown
    k.key == PadKey.MENU -> "☰"
    k.key == PadKey.SWAP -> swapLabel
    k.key == PadKey.DPAD || k.key == PadKey.FF -> ""
    else -> k.key?.label ?: ""
}

/**
 * The outline a sticker is cut to: the key's own cap (round keys and the D-pad: the circle the cap is drawn in, moving
 * down with the press; pills: a full stadium; shoulders and flat keys: their rounded rectangle). Never a plain
 * rectangle, so no square corner shows outside a round key.
 */
fun keyStickerOutline(k: KeySlot, p: Float): Path {
    val pc = p.coerceIn(-0.25f, 1f)
    return Path().apply {
        if (k.round) {
            val r = min(k.size.width, k.size.height) / 2f
            val capR = r * (if (k.key == PadKey.DPAD) 0.9f else 0.90f - 0.04f * pc)
            val cc = k.center + Offset(0f, if (k.key == PadKey.DPAD) 0f else r * 0.05f * pc)
            addOval(androidx.compose.ui.geometry.Rect(cc.x - capR, cc.y - capR, cc.x + capR, cc.y + capR))
        } else {
            val rr = k.rect.deflate(min(k.size.width, k.size.height) * 0.04f).translate(Offset(0f, k.size.height * 0.03f * pc.coerceAtLeast(0f)))
            val pill = k.key == PadKey.SELECT || k.key == PadKey.START || k.key == PadKey.SWAP
            val c = if (pill) rr.height / 2f else min(rr.width, rr.height) * 0.35f
            addRoundRect(RoundRect(rr, CornerRadius(c, c)))
        }
    }
}

/**
 * Draws [st] on key [k] at press depth [p] and key opacity [a]: cut to [keyStickerOutline], placed / scaled / turned
 * by its layer, pressed down and darkened with the key, and faded with the key's opacity and its own. The kept letter
 * is drawn last with a soft shadow so it stays readable on any picture.
 */
fun DrawScope.drawKeySticker(k: KeySlot, p: Float, a: Float, st: KeySticker, m: TextMeasurer, label: String) {
    val l = st.layer
    if (l.hidden) return
    val outline = keyStickerOutline(k, p)
    val b = outline.getBounds()
    val pc = p.coerceIn(0f, 1f)
    clipPath(outline) {
        val side = max(b.width, b.height) * l.scale
        val img = st.image
        val fit = side / max(img.width, img.height).toFloat()
        val dw = img.width * fit; val dh = img.height * fit
        val c = b.center + Offset((l.x - 0.5f) * b.width, (l.y - 0.5f) * b.height)
        rotate(l.rotation, pivot = c) {
            drawImage(img, IntOffset.Zero, IntSize(img.width, img.height), IntOffset((c.x - dw / 2).roundToInt(), (c.y - dh / 2).roundToInt()), IntSize(dw.roundToInt().coerceAtLeast(1), dh.roundToInt().coerceAtLeast(1)),
                alpha = (a * l.alpha).coerceIn(0f, 1f))
        }
        if (pc > 0f) drawRect(Color.Black.copy(alpha = 0.22f * pc * a), topLeft = b.topLeft, size = Size(b.width, b.height))
    }
    if (l.keepLabel && label.isNotEmpty()) {
        val fs = (min(b.width, b.height) * 0.42f / density / fontScale).coerceIn(8f, 40f)
        val t = m.measure(label, TextStyle(color = Color.White.copy(alpha = a), fontSize = fs.sp, fontWeight = FontWeight.Bold, shadow = Shadow(Color.Black.copy(alpha = 0.8f * a), Offset(0f, 1.5f), 4f)))
        drawText(t, topLeft = b.center - Offset(t.size.width / 2f, t.size.height / 2f))
    }
}
