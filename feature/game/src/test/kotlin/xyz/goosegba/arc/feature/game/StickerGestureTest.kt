// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import xyz.goosegba.arc.core.model.StickerLayer

class StickerGestureTest {
    private val l = StickerLayer("a", "f.png", StickerLayer.BODY, x = 0.5f, y = 0.5f, scale = 1f)

    @Test fun dragMovesByFractionOfTheBody() {
        val n = StickerGesture.apply(l, 0.1f, -0.2f, 1f, 0f)
        assertEquals(0.6f, n.x, 1e-5f); assertEquals(0.3f, n.y, 1e-5f); assertEquals(1f, n.scale, 0f)
    }
    @Test fun staysInsideTheSameLimitsAsTheSliders() {
        val n = StickerGesture.apply(l, 5f, -5f, 10f, 0f)
        assertEquals(1f, n.x, 0f); assertEquals(0f, n.y, 0f); assertEquals(3f, n.scale, 0f)
        assertEquals(0.2f, StickerGesture.apply(l, 0f, 0f, 0.01f, 0f).scale, 0f)
    }
    @Test fun rotationWrapsToPlusMinus180() {
        assertEquals(-170f, StickerGesture.apply(l.copy(rotation = 170f), 0f, 0f, 1f, 20f).rotation, 1e-4f)
        assertEquals(170f, StickerGesture.apply(l.copy(rotation = -170f), 0f, 0f, 1f, -20f).rotation, 1e-4f)
    }
    @Test fun badZoomIsIgnored() {
        assertEquals(1f, StickerGesture.apply(l, 0f, 0f, Float.NaN, 0f).scale, 0f)
        assertEquals(1f, StickerGesture.apply(l, 0f, 0f, 0f, 0f).scale, 0f)
    }
    @Test fun lockedLayerNeverChanges() {
        val k = l.copy(locked = true)
        assertSame(k, StickerGesture.apply(k, 0.3f, 0.3f, 2f, 45f))
    }
}
