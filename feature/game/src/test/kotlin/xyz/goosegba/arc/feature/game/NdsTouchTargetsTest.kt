// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.*
import org.junit.Test

class NdsTouchTargetsTest {
    @Test fun finalPointBeforeLiftIsDeliveredOnlyWhenMissing() {
        val pen = NdsPen()
        pen.point(10,10,true)
        repeat(150) { pen.point(it+11,it+11,true) }
        pen.point(0,0,false)
        assertEquals(NdsPen.Sample(10,10,true), pen.sample())
        assertEquals(NdsPen.Sample(160,160,true), pen.sample())
        assertFalse(pen.sample().down)
        pen.point(100,100,true); pen.sample()
        pen.point(190,190,true); pen.sample()
        pen.point(0,0,false)
        assertFalse(pen.sample().down)
    }

    @Test fun transparentDpadAndHitPaddingDoNotStealThePen() {
        val p = Offset(70f,70f)
        val key = KeySlot("DPAD",PadKey.DPAD,null,p,Size(40f,40f),0.8f)
        assertFalse(preferLowerTouch(listOf(key),p,false))
        assertTrue(preferLowerTouch(listOf(key),p,true))
        assertTrue(preferLowerTouch(listOf(key),p,false,dpadTouch=false))
        assertTrue(preferLowerTouch(listOf(key.copy(alpha=0f)),p,false))
        assertTrue(preferLowerTouch(listOf(key),Offset(91f,70f),false))
        assertTrue(preferLowerTouch(listOf(key),Offset(89f,89f),false))
    }

    @Test fun shoulderCornersTrackTheDrawnShapeInBothOrientations() {
        for (kind in listOf(PadKey.L, PadKey.R)) {
            val key = KeySlot(kind.name, kind, null, Offset(100f, 70f), Size(120f, 50f), .7f)
            for (side in listOf(-1f, 1f)) {
                fun touch(x: Float, y: Float, landscape: Boolean) = preferLowerTouch(
                    listOf(key), key.center + Offset(side * x, y), priority = false, landscape = landscape)
                for (landscape in listOf(false, true)) {
                    assertTrue(touch(59f, 24f, landscape))
                    assertTrue(touch(59f, -24f, landscape))
                    assertFalse(touch(55f, 20f, landscape))
                    assertFalse(touch(59f, 0f, landscape))
                    assertFalse(touch(0f, 0f, landscape))
                    assertTrue(touch(61f, 0f, landscape))
                }
                // A squarer upper edge in landscape still belongs to the button.
                assertTrue(touch(57f, -22f, false))
                assertFalse(touch(57f, -22f, true))
            }
        }
    }

    @Test fun transparentCornersOfSwapStartAndSelectDoNotInterceptTheLowerLcd() {
        for (kind in listOf(PadKey.SWAP, PadKey.START, PadKey.SELECT)) {
            val key = KeySlot(kind.name, kind, null, Offset(120f,80f), Size(100f,40f), .55f)
            val keys = listOf(key)
            for (dx in listOf(-49f, 49f)) for (dy in listOf(-19f, 19f)) {
                val corner = key.center + Offset(dx, dy)
                assertTrue(key.rect.contains(corner))
                assertTrue(preferLowerTouch(keys, corner, false))
            }
            // Keep the middle, both end caps and the user's touch-first override.
            for (dx in listOf(-49f, 0f, 49f)) {
                val visible = key.center + Offset(dx, 0f)
                assertFalse(preferLowerTouch(keys, visible, false))
                assertTrue(preferLowerTouch(keys, visible, true))
            }
        }
    }

    @Test fun heldFaceKeyKeepsItsOwnerButDoesNotTakeAnotherFingerFromTheTouchScreen() {
        val center = Offset(160f, 120f)
        val a = KeySlot("A", PadKey.A, null, center, Size(84f,84f), .55f)
        val b = a.copy(id="B", key=PadKey.B, center=Offset(260f,120f))
        val keys = listOf(a,b)
        assertFalse(preferLowerTouch(stylusBlockers(keys,emptySet()),center,false))
        val other = stylusBlockers(keys,setOf("A"))
        assertTrue(preferLowerTouch(other,center,false))
        assertFalse(preferLowerTouch(other,b.center,false))
        assertEquals(a, hitTest(keys,center,1f).single())
        val swap = a.copy(id="SWAP",key=PadKey.SWAP)
        assertEquals(listOf(swap),stylusBlockers(listOf(swap),setOf("SWAP")))
    }

    @Test fun heldStartSelectAndCustomKeysLetTheNextPointerWriteOnTheLowerLcd() {
        val center = Offset(128f, 90f)
        val start = KeySlot("START", PadKey.START, null, center, Size(80f, 28f), .7f)
        val select = start.copy(id = "SELECT", key = PadKey.SELECT)
        val combo = CustomKey("combo", CustomKind.COMBO, 3, "A+B", Placement(.5f, .5f))
        val extra = start.copy(id = combo.id, key = null, custom = combo, size = Size(48f, 48f))
        for (target in listOf(start, select, extra)) {
            val buttons = listOf(target)
            assertFalse(preferLowerTouch(stylusBlockers(buttons, setOf("A")), center, false))
            assertTrue(preferLowerTouch(stylusBlockers(buttons, setOf(target.id)), center, false))
            assertEquals(target, hitTest(buttons, center, 1f).single())
        }
    }

    @Test fun transparentStripBeyondTheSpeedKnobAllowsPenInBothDirections() {
        for (scale in listOf(.68f, 1f, 2.5f)) for (vertical in listOf(false, true)) {
            val size = if (vertical) Size(40f, 130f) else Size(130f, 40f)
            val dial = KeySlot("FF", PadKey.FF, null, Offset(220f, 220f), size * scale, .55f, vertical)
            fun touch(depth: Float): Boolean {
                val offset = if (vertical) Offset(depth, 0f) else Offset(0f, depth)
                return preferLowerTouch(listOf(dial), dial.center + offset * scale, false)
            }
            assertTrue(touch(17f))
            assertFalse(touch(15.25f))
            assertFalse(touch(3f))
            assertFalse(touch(-12f))
        }
    }

    @Test fun dialGapsFollowTheDrawnKnobAndTickLocations() {
        for (vertical in listOf(false, true)) for (scale in listOf(.6f, 1f, 3f)) {
            val size = if (vertical) Size(40f, 130f) else Size(130f, 40f)
            val dial = KeySlot("FF", PadKey.FF, null, Offset(230f, 240f), size * scale, .55f, vertical)
            fun gap(x: Float, y: Float, knob: Float = 0f): Boolean {
                val delta = if (vertical) Offset(y, -x) else Offset(x, y)
                return ffGap(dial, dial.center + delta * scale, dial.center.x + knob * scale)
            }
            assertTrue(gap(13f, 13.3f))
            assertTrue(gap(26f, 10f))
            assertTrue(gap(-7f, 15f))
            assertFalse(gap(13f, 13.3f, knob = 13f))
            assertFalse(gap(-26f, 13.3f))
            assertFalse(gap(0f, 15f))
            assertFalse(gap(13f, 8.75f))
            assertFalse(gap(26f, -12f))
        }
    }

    @Test fun directionAndSpeedControlsOnlyYieldToThePenWhenAlreadyHeld() {
        val pad = KeySlot("DPAD", PadKey.DPAD, null, Offset(120f, 100f), Size(160f, 160f), .55f)
        val dial = KeySlot("FF", PadKey.FF, null, Offset(320f, 100f), Size(128f, 48f), .55f)
        val keys = listOf(pad, dial)
        for (dpadHeld in listOf(false, true)) for (dialHeld in listOf(false, true)) {
            val blockers = stylusBlockers(keys, emptySet(), dpadHeld, dialHeld)
            assertEquals(dpadHeld, preferLowerTouch(blockers, pad.center, false))
            assertEquals(dialHeld, preferLowerTouch(blockers, dial.center, false))
        }
        assertEquals(keys, stylusBlockers(keys, emptySet()))
    }

    @Test fun presetPillHitSlopFollowsMovedLowerLcd() {
        val c = NdsPortraitPresets.Chip("menu",Offset(160f,80f),68f,30f)
        val g = NdsPortraitPresets.Geometry(emptyMap(),emptyMap(),null,listOf(c),banner=Offset.Zero)
        fun fit(b: ScreenRect) = fitNdsChips(g,false,b,emptyList(),320,520,1f,48f)
        val shifted = fit(ScreenRect(0f,98f,320f,240f)).single()
        assertTrue(shifted.center.y + 24f <= 98f)
        assertEquals(c, fit(ScreenRect(0f,120f,320f,240f)).single())
        assertTrue(fit(ScreenRect(0f,0f,320f,520f)).isEmpty())
    }
}
