// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import xyz.goosegba.arc.core.model.StickerLayer

/**
 * STUDIO-GAP-2: a drag / pinch / rotate step on the Studio preview applied to a body sticker. Same limits as the
 * sliders (position 0..1 of the body, size 0.2..3, rotation -180..180), so a gesture never makes a value the sliders
 * or the skin pack could not hold. A locked layer never changes.
 */
object StickerGesture {
    fun apply(l: StickerLayer, dxFrac: Float, dyFrac: Float, zoom: Float, rotDeg: Float): StickerLayer {
        if (l.locked) return l
        var r = l.rotation + rotDeg
        while (r > 180f) r -= 360f
        while (r < -180f) r += 360f
        return l.copy(
            x = (l.x + dxFrac).coerceIn(0f, 1f),
            y = (l.y + dyFrac).coerceIn(0f, 1f),
            scale = (l.scale * (if (zoom.isFinite() && zoom > 0f) zoom else 1f)).coerceIn(0.2f, 3f),
            rotation = r,
        )
    }
}
