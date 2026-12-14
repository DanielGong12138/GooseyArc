// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.engine.api.Buttons

/** Pad geometry and input rules (INPUT_SPEC §2, §3, §5) on the JVM. */
class PadLogicTest {
    private val w = 2400f
    private val h = 1080f
    private val dp = 2.625f

    private fun slots(f: LayoutFamily = LayoutFamily.GBA, land: Boolean = true, l: PadLayout = PadLayout.default(f, land)) =
        resolveSlots(l, f, land, if (land) w else h, if (land) h else w, dp, 0.85f)

    @Test fun dpadFourWayByDefault() {
        val r = 100f
        assertEquals(Buttons.RIGHT, dpadBits(80f, 0f, r, false))
        assertEquals(Buttons.UP, dpadBits(0f, -80f, r, false))
        // A diagonal finger still gives only one direction when diagonals are off (F-INP-10).
        val d = dpadBits(60f, -55f, r, false)
        assertTrue(d == Buttons.RIGHT || d == Buttons.UP)
        assertEquals(0, dpadBits(10f, 5f, r, false)) // dead zone in the middle
    }

    @Test fun dpadEightWayWhenDiagonalOn() {
        val r = 100f
        assertEquals(Buttons.RIGHT or Buttons.UP, dpadBits(60f, -60f, r, true))
        assertEquals(Buttons.LEFT or Buttons.DOWN, dpadBits(-60f, 60f, r, true))
        assertEquals(Buttons.LEFT, dpadBits(-90f, 5f, r, true))
    }

    @Test fun hitZonesNearestAndAB() {
        val s = slots()
        val a = s.first { it.key == PadKey.A }
        val b = s.first { it.key == PadKey.B }
        assertEquals(listOf("A"), hitTest(s, a.center, dp).map { it.id })
        // Slightly outside the drawn key still counts (enlarged zone, INPUT_SPEC §3.1).
        assertEquals(listOf("A"), hitTest(s, a.center + Offset(a.size.width / 2f + 8f * dp, 0f), dp).map { it.id })
        // Between A and B: both (INPUT_SPEC §3.3).
        val mid = Offset((a.center.x + b.center.x) / 2f, (a.center.y + b.center.y) / 2f)
        assertEquals(setOf("A", "B"), hitTest(s, mid, dp).map { it.id }.toSet())
        // Empty space: nothing.
        assertTrue(hitTest(s, Offset(w / 2f, h / 2f), dp).isEmpty())
    }

    @Test fun gbHasNoShoulderKeysAndNdsHasXY() {
        assertTrue(slots(LayoutFamily.GB).none { it.key == PadKey.L || it.key == PadKey.R })
        assertTrue(slots(LayoutFamily.GBA).none { it.key == PadKey.X })
        assertTrue(slots(LayoutFamily.NDS).any { it.key == PadKey.X } && slots(LayoutFamily.NDS).any { it.key == PadKey.Y })
    }

    @Test fun defaultsStayOnScreen() {
        for (f in LayoutFamily.entries) for (land in listOf(true, false)) {
            val sw = if (land) w else h
            val sh = if (land) h else w
            for (k in slots(f, land)) {
                assertTrue("$f $land ${k.id} ${k.rect}", k.rect.left >= -1f && k.rect.top >= -1f && k.rect.right <= sw + 1f && k.rect.bottom <= sh + 1f)
            }
        }
    }

    @Test fun spacingMovesFaceButtonsApart() {
        val d = PadLayout.default(LayoutFamily.GBA, true)
        // Spacing moves the face buttons apart around their common centre.
        val wide = slots(l = d.copy(faceSpacing = 1.4f))
        val norm = slots()
        fun dist(s: List<KeySlot>) = (s.first { it.key == PadKey.A }.center - s.first { it.key == PadKey.B }.center).getDistance()
        assertTrue(dist(wide) > dist(norm) * 1.3f)
    }

    @Test fun fastForwardStops() {
        val ff = slots().first { it.key == PadKey.FF }
        for (i in FF_STOPS.indices) assertEquals(i, ffStopIndex(ff, ffStopX(ff, i)))
        assertEquals(0, ffStopIndex(ff, ff.rect.left - 100f))
        assertEquals(FF_STOPS.size - 1, ffStopIndex(ff, ff.rect.right + 100f))
        assertEquals(listOf(1, 2, 3, 5, 8), FF_STOPS.toList())
    }
}
