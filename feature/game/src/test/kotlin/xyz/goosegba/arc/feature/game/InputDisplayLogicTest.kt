// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.engine.api.Buttons

/** E3-H live input display (X-INPUT-03): configuration, sources kept apart, core row, placement. */
class InputDisplayLogicTest {
    private val place = Placement(0.5f, 0.5f)
    private val combo = CustomKey("c1", CustomKind.COMBO, Buttons.A or Buttons.B, "A+B", place)
    private val turbo = CustomKey("t1", CustomKind.TURBO, Buttons.A, "连A", place)
    private val slots = listOf(PadKey.DPAD, PadKey.A, PadKey.B, PadKey.L, PadKey.START, PadKey.MENU, PadKey.REWIND, PadKey.FF)
        .map { KeySlotRef(it.name, it, null) } + listOf(combo, turbo).map { KeySlotRef(it.id, null, it) }

    @Test fun configDefaultsRoundTripAndRanges() {
        val d = InputDisplayConfig()
        assertFalse("off by default", d.enabled)
        assertEquals(d, InputDisplayConfig.fromJson(null)); assertEquals(d, InputDisplayConfig.fromJson("{bad"))
        val c = InputDisplayConfig(enabled = true, x = 0.4f, y = 0.7f, scale = 1.3f, alpha = 0.5f, sources = false)
        assertEquals(c, InputDisplayConfig.fromJson(c.toJson()))
        val wild = InputDisplayConfig.fromJson("""{"on":true,"x":4,"y":-1,"scale":9,"alpha":0.01,"sources":true}""")
        assertEquals(1f, wild.x); assertEquals(0f, wild.y); assertEquals(1.6f, wild.scale); assertEquals(0.3f, wild.alpha)
        assertEquals("inputDisplay.NDS.port", InputDisplayConfig.key(LayoutFamily.NDS, false))
        assertEquals("inputDisplay.GBA.land", InputDisplayConfig.key(LayoutFamily.GBA, true))
    }

    @Test fun touchSourcesKeepFingerLockAndKind() {
        val e = touchEntries(slots, fingers = setOf("B", "c1", "MENU", "FF"), fingerDirs = Buttons.RIGHT, locks = setOf("t1", KeyLocks.DPAD_UP, "B"))
        val byId = e.associateBy { it.id }
        assertEquals(setOf("DPAD_UP", "DPAD_RIGHT", "B", "c1", "t1"), byId.keys) // function keys are not game input
        assertEquals(TouchKind.DIRECTION, byId.getValue("DPAD_RIGHT").kind); assertTrue(byId.getValue("DPAD_RIGHT").finger)
        assertTrue(byId.getValue("DPAD_UP").locked); assertFalse(byId.getValue("DPAD_UP").finger)
        assertTrue(byId.getValue("B").finger && byId.getValue("B").locked)
        assertEquals(TouchKind.COMBO, byId.getValue("c1").kind); assertEquals(Buttons.A or Buttons.B, byId.getValue("c1").bits)
        assertEquals(TouchKind.TURBO, byId.getValue("t1").kind); assertEquals("连A", byId.getValue("t1").label)
        assertTrue(touchEntries(slots, emptySet(), 0, emptySet()).isEmpty())
    }

    @Test fun snapshotSeparatesSources() {
        val s = InputSnapshot(
            touch = listOf(TouchEntry("c1", "A+B", TouchKind.COMBO, Buttons.A or Buttons.B, true, false)),
            pad = listOf(PadEntry(7, "BUTTON_L1", Buttons.L), PadEntry(7, "摇杆 →", Buttons.RIGHT)),
            core = Buttons.A or Buttons.B or Buttons.L or Buttons.RIGHT,
        )
        assertEquals(Buttons.A or Buttons.B, s.touchBits)
        assertEquals(Buttons.L or Buttons.RIGHT, s.padBits)
        assertEquals(s.core, s.mappedBits)
        // paused: sources may still be listed, the core receives nothing
        assertEquals(0, s.copy(core = 0).core)
    }

    @Test fun coreRowsAndNames() {
        // ASSERTION-CHANGE (D-133 UI-D12): old standard "SEL" / "STA"; the owner's defect ledger lists these abbreviations
        // as raw / unclear names, so the core row now uses the names printed on the pad keys (SELECT / START). Evidence:
        // ph-d132c-121520 port-game-input-display.png (before) and the D-133 tour shot (after). Reverse proof: the old
        // abbreviations are asserted absent below.
        assertEquals(listOf("B", "A", "SELECT", "START"), coreButtons(LayoutFamily.GB).map { it.first })
        assertTrue(LayoutFamily.entries.all { f -> coreButtons(f).none { it.first == "SEL" || it.first == "STA" } })
        assertTrue(coreButtons(LayoutFamily.GBA).none { it.second == Buttons.X })
        assertEquals(8, coreButtons(LayoutFamily.NDS).size)
        assertEquals("→+A+B", buttonNames(Buttons.A or Buttons.B or Buttons.RIGHT))
        assertEquals("", buttonNames(0))
        assertEquals("BUTTON_A", rawKeyName("KEYCODE_BUTTON_A"))
    }

    @Test fun panelStaysOnScreen() {
        assertEquals(20f to 30f, placePanel(InputDisplayConfig(x = 0.02f, y = 0.03f), 1000f, 1000f, 300f, 100f))
        assertEquals(700f to 900f, placePanel(InputDisplayConfig(x = 1f, y = 1f), 1000f, 1000f, 300f, 100f))
        assertEquals(0f to 0f, placePanel(InputDisplayConfig(x = 0.5f, y = 0.5f), 200f, 50f, 300f, 100f))
    }

    @Test fun avoidsBarsWithoutChangingTheSavedPlace() {
        val cfg = InputDisplayConfig(x = 0.3f, y = 0f)
        val bar = AvoidArea(250f, 0f, 750f, 60f)
        // overlaps the bar: moved just below it (plus the gap); the saved place is untouched
        assertEquals(300f to 70f, placePanel(cfg, 1000f, 1000f, 300f, 100f, listOf(bar), gap = 10f))
        assertEquals(0.3f to 0f, cfg.x to cfg.y)
        // no overlap (left of the bar): not moved
        assertEquals(0f to 0f, placePanel(InputDisplayConfig(x = 0f, y = 0f), 1000f, 1000f, 200f, 100f, listOf(bar)))
        // bar + undo chip stacked: below both
        val undo = AvoidArea(400f, 64f, 600f, 110f)
        assertEquals(300f to 110f, placePanel(cfg, 1000f, 1000f, 300f, 100f, listOf(bar, undo)))
        // a bottom hint under a panel at the bottom: moved above it
        val hint = AvoidArea(200f, 900f, 800f, 980f)
        assertEquals(300f to 800f, placePanel(InputDisplayConfig(x = 0.3f, y = 1f), 1000f, 1000f, 300f, 100f, listOf(hint)))
    }

    /** D-133 UI-D12: controller keys are shown under their printed names, never as Android key-code constants. */
    @Test fun padKeyLabelsAreReadable() {
        assertEquals("L1", padKeyLabel("BUTTON_L1"))
        assertEquals("Start", padKeyLabel("BUTTON_START"))
        assertEquals("A", padKeyLabel("KEYCODE_BUTTON_A"))
        assertEquals("↑", padKeyLabel("DPAD_UP"))
        assertEquals("L3", padKeyLabel("BUTTON_THUMBL"))
        assertEquals("Media Play", padKeyLabel("MEDIA_PLAY"))
        assertEquals("摇杆 →", padKeyLabel("摇杆 →")) // stick text built by the game screen stays as it is
        assertTrue(listOf("BUTTON_L1", "BUTTON_R2", "BUTTON_SELECT", "BUTTON_MODE", "BUTTON_16").none { padKeyLabel(it).contains("BUTTON") || padKeyLabel(it).contains('_') })
    }
}
