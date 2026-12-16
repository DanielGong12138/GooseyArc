// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test
import xyz.goosegba.arc.core.datastore.GamepadMapping
import xyz.goosegba.arc.core.datastore.PadFunction
import xyz.goosegba.arc.engine.api.*
import java.lang.reflect.Proxy

class GameSpeedTest {
    @Test fun speedButtonsNeverTakeTouchLcdEvenInCrowdedLayouts() {
        fun hard(l: Float, t: Float, r: Float, b: Float) =
            PerfObstacle(AvoidArea(l, t, r, b), PerfAutoPlace.KEY)
        val column = listOf(hard(48f, 0f, 320f, 480f))
        val split = listOf(hard(48f, 0f, 272f, 48f), hard(0f, 48f, 320f, 480f))
        for (areas in listOf(column, split)) {
            val keys = speedPositions(320, 480, 48, 6, areas)
            assertEquals(2, keys.size)
            assertTrue(keys.all { k -> areas.none { it.area.hits(k.x.toFloat(), k.y.toFloat(), 48f, 48f) } })
            assertTrue(kotlin.math.abs(keys[0].x - keys[1].x) >= 48 || kotlin.math.abs(keys[0].y - keys[1].y) >= 48)
        }
        assertTrue(speedPositions(320, 480, 48, 6, listOf(hard(47.9f, 0f, 320f, 480f))).isEmpty())
        assertTrue(speedPositions(320, 480, 56, 6, column).isEmpty())
    }

    @Test fun allSelectableRatesHaveExactFrameCountsAndSliderRoundTrips() {
        val clock = SpeedClock()
        for (rate in SpeedConfig.MIN..SpeedConfig.MAX) {
            assertEquals(rate, SpeedConfig.fromSlider(SpeedConfig.slider(rate)))
            assertEquals(rate, SpeedConfig.parse(SpeedConfig.number(rate)))
            var total = 0
            repeat(100) {
                val batch = clock.batch(rate)
                assertTrue(batch in 0..16)
                total += batch
                assertEquals(((it + 1) * rate + 99) / 100, total)
                assertTrue(clock.credit in 0..99)
            }
            assertEquals(rate, total)
            assertEquals(0, clock.credit)
        }
    }

    @Test fun customEntryAndCorruptedSettingsAreBounded() {
        assertEquals(25, SpeedConfig.parse(" ,25 "))
        assertEquals(1600, SpeedConfig.parse("16.00"))
        for (invalid in listOf("", "-0.1", "0.09", "16.01", "10e3", "Infinity", "2.345", "1,2.1"))
            assertNull(SpeedConfig.parse(invalid))
        for (corrupt in listOf(null, "0,50,0,1", "300,120,1,0", "150,50,8,1", "1"))
            assertEquals(SpeedConfig(), SpeedConfig.decode(corrupt))
        assertTrue(SpeedConfig.presets.containsAll(listOf(10,20,25,50,75,90,100,150,200,300,400,500,600,800)))
    }

    @Test fun cartridgeChoicePersistsButTemporaryHoldsAndSteppingDoNot() {
        val writes = mutableListOf<String>()
        val runtime = GameRuntime(CoreRegistry.MELONDS)
        val controls = SpeedControls(runtime) { writes.add(it.encode()) }
        controls.select(37)
        controls.select(225)
        val selected = controls.config
        assertEquals(37, selected.effective(true, false, 5))
        assertEquals(500, selected.effective(false, true, 5))
        assertEquals(37, selected.effective(true, true, 5))
        assertEquals(225, selected.effective(false, false, 5))
        controls.restore(SpeedConfig())
        controls.padSlow = true
        controls.touchSlow = true
        controls.stepMode(true)
        assertFalse(controls.padSlow || controls.touchSlow)
        controls.step()
        assertTrue(runtime.frameAdvance.consume())
        assertFalse(runtime.frameAdvance.consume())
        controls.stepMode(false)
        assertEquals(2, writes.size)
        assertEquals(selected, SpeedConfig.decode(writes.last()))
        controls.slowToggle()
        assertEquals(37, controls.config.percent)
        controls.slowToggle()
        assertEquals(100, controls.config.percent)
    }

    @Test fun manualFramesAreExplicitAndCancelledOnPause() {
        val runtime = GameRuntime(CoreRegistry.MELONDS)
        runtime.requestFrame()
        runtime.requestFrame()
        assertTrue(runtime.frameAdvance.active)
        assertTrue(runtime.frameAdvance.consume())
        runtime.pause()
        runtime.resume()
        assertTrue(runtime.frameAdvance.active)
        assertFalse(runtime.frameAdvance.consume())
        runtime.setFrameMode(false)
        assertFalse(runtime.frameAdvance.active)
    }

    private fun recordButtons(seen: MutableList<Int>) =
        Proxy.newProxyInstance(CoreSession::class.java.classLoader, arrayOf(CoreSession::class.java)) { _, method, args ->
            when (method.name) {
                "runFrame" -> { seen.add((args!![0] as InputState).buttons); CoreResult.OK }
                "takeRumble" -> false
                else -> error(method.name)
            }
        } as CoreSession

    @Test fun briefPressReachesExactlyOneSlowFrameAndOppositesStayExclusive() {
        val runtime = GameRuntime(CoreRegistry.MELONDS)
        val seen = mutableListOf<Int>()
        val session = recordButtons(seen)
        runtime.speedPercent = 10
        runtime.setButtons(Buttons.A or Buttons.LEFT or (Buttons.DOWN shl 16))
        runtime.setButtons(0)
        runtime.setButtons(Buttons.RIGHT or (Buttons.UP shl 16))
        runtime.setButtons(0)
        repeat(2) { assertTrue(runtime.runFrames(session, 1)) }
        assertEquals(listOf(Buttons.A or Buttons.RIGHT or (Buttons.UP shl 16), 0), seen)
    }

    @Test fun cancelledNdsPadGestureDropsUnseenAAndTurboButKeepsController() {
        for (step in listOf(false, true)) {
            val runtime = GameRuntime(CoreRegistry.MELONDS)
            val seen = mutableListOf<Int>()
            val session = recordButtons(seen)
            if (step) runtime.setFrameMode(true) else runtime.speedPercent = 10
            runtime.setPadButtons(Buttons.A, Buttons.LEFT)
            runtime.setTurbo(Buttons.B)
            runtime.cancelPadButtons()
            assertEquals(Buttons.LEFT, runtime.requestedButtons)
            assertTrue(runtime.runFrames(session, 1))
            runtime.setPadButtons(0, 0)
            assertTrue(runtime.runFrames(session, 1))
            assertEquals(listOf(Buttons.LEFT, 0), seen)
        }
    }

    @Test fun cancelledNdsPadPreservesFinishedTapsAndSameButtonOnPhysicalPad() {
        val runtime = GameRuntime(CoreRegistry.MELONDS)
        val seen = mutableListOf<Int>()
        val session = recordButtons(seen)
        runtime.speedPercent = 10
        runtime.setPadButtons(Buttons.A, 0)
        runtime.setTurbo(Buttons.B)
        runtime.setPadButtons(0, 0)
        runtime.setTurbo(0)
        // A second A is cancelled. The completed A and turbo B still belong to the next frame.
        runtime.setPadButtons(Buttons.A or Buttons.START, Buttons.START)
        runtime.setPadButtons(Buttons.A or Buttons.START, 0)
        runtime.cancelPadButtons()
        repeat(2) { assertTrue(runtime.runFrames(session, 1)) }
        assertEquals(listOf(Buttons.A or Buttons.B or Buttons.START, 0), seen)
    }

    @Test fun cancelledNdsPadDirectionCannotEraseQueuedControllerDirection() {
        val runtime = GameRuntime(CoreRegistry.MELONDS)
        val seen = mutableListOf<Int>()
        val session = recordButtons(seen)
        runtime.speedPercent = 25
        runtime.setPadButtons(0, Buttons.LEFT)
        runtime.setPadButtons(0, 0)
        runtime.setPadButtons(Buttons.RIGHT, 0)
        runtime.cancelPadButtons()
        assertTrue(runtime.runFrames(session, 1))
        runtime.setPadButtons(Buttons.LEFT, 0)
        runtime.setPadButtons(Buttons.RIGHT, 0)
        runtime.setPadButtons(0, 0)
        assertTrue(runtime.runFrames(session, 1))
        assertEquals(listOf(Buttons.LEFT, Buttons.RIGHT), seen)
    }

    @Test fun fcReleaseOfSlowHoldKeepsBothPlayersTapsForOnlyOneGuestFrame() {
        for (batch in listOf(1, 3, 16)) {
            val runtime = GameRuntime(CoreRegistry.FC)
            val seen = mutableListOf<Int>()
            val session = recordButtons(seen)
            val taps = Buttons.A or (Buttons.B shl 16)
            runtime.speedPercent = 10
            runtime.setButtons(taps)
            runtime.setButtons(0)
            runtime.speedPercent = batch * 100
            runtime.setButtons(Buttons.START)
            assertTrue(runtime.runFrames(session, batch))
            assertTrue(runtime.runFrames(session, 1))
            assertEquals(listOf(taps or Buttons.START) + List(batch) { Buttons.START }, seen)
        }
    }

    @Test fun fcFastReturnKeepsLatestDirectionAndDoesNotLatchNormalTaps() {
        val runtime = GameRuntime(CoreRegistry.FC)
        val seen = mutableListOf<Int>()
        val session = recordButtons(seen)
        runtime.speedPercent = 25
        runtime.setButtons(Buttons.RIGHT or (Buttons.DOWN shl 16))
        runtime.setButtons(0)
        runtime.speedPercent = 100
        val latest = Buttons.LEFT or (Buttons.UP shl 16)
        runtime.setButtons(latest)
        assertTrue(runtime.runFrames(session, 1))
        runtime.setButtons(0)
        runtime.setButtons(Buttons.B)
        runtime.setButtons(0)
        runtime.setTurbo(Buttons.A)
        runtime.setTurbo(0)
        assertTrue(runtime.runFrames(session, 1))
        assertEquals(listOf(latest, 0), seen)
    }

    @Test fun fcShortTurboTapSurvivesFastReturnWithoutStretchingOrRestartingHeldTurbo() {
        val runtime = GameRuntime(CoreRegistry.FC)
        val seen = mutableListOf<Int>()
        val session = recordButtons(seen)
        runtime.speedPercent = 10
        runtime.setTurbo(Buttons.A)
        assertTrue(runtime.runFrames(session, 1))
        // Tap B while A is held. The next emulated frame is the released phase of A.
        runtime.setTurbo(Buttons.A or Buttons.B)
        runtime.setTurbo(Buttons.A)
        runtime.speedPercent = 300
        assertTrue(runtime.runFrames(session, 3))
        runtime.setTurbo(0)
        runtime.speedPercent = 50
        runtime.setTurbo(Buttons.A)
        runtime.setTurbo(0)
        assertTrue(runtime.runFrames(session, 1))
        assertTrue(runtime.runFrames(session, 1))
        assertEquals(listOf(Buttons.A, Buttons.B, Buttons.A, 0, Buttons.A, 0), seen)
    }

    @Test fun pausedOrCancelledStepDropsBothKindsOfTapsButExplicitStepSamplesThemOnce() {
        val runtime = GameRuntime(CoreRegistry.FC)
        val seen = mutableListOf<Int>()
        val session = recordButtons(seen)
        fun tap() {
            runtime.setButtons(Buttons.A)
            runtime.setButtons(0)
            runtime.setTurbo(Buttons.B)
            runtime.setTurbo(0)
        }
        runtime.speedPercent = 10
        tap()
        runtime.pause()
        runtime.resume()
        assertTrue(runtime.runFrames(session, 1))
        runtime.speedPercent = 100
        runtime.setFrameMode(true)
        tap()
        runtime.setFrameMode(false)
        assertTrue(runtime.runFrames(session, 1))
        runtime.setFrameMode(true)
        tap()
        repeat(2) {
            runtime.requestFrame()
            assertTrue(runtime.frameAdvance.consume())
            assertTrue(runtime.runFrames(session, 1))
        }
        assertEquals(listOf(0, 0, Buttons.A or Buttons.B, 0), seen)
    }

    @Test fun everySpeedShortcutSurvivesControllerMapping() {
        val keys = mapOf(
            KeyEvent.KEYCODE_BUTTON_L2 to PadFunction.HOLD_SLOW,
            KeyEvent.KEYCODE_BUTTON_R2 to PadFunction.TOGGLE_SLOW,
            KeyEvent.KEYCODE_BUTTON_THUMBL to PadFunction.NORMAL_SPEED,
            KeyEvent.KEYCODE_BUTTON_THUMBR to PadFunction.STEP_FRAME,
        )
        val decoded = GamepadMapping.decode(GamepadMapping.encode(keys))
        for ((key, action) in keys) for (nds in listOf(false, true))
            assertEquals(action, GamepadMapping.resolve(key, decoded, nds))
    }

    @Test fun fractionalPcmIsStereoAndEvenlyPacedIncludingHolds() {
        for (rate in listOf(10, 20, 25, 37, 50, 75, 90, 99, 101, 150, 225, 1599)) {
            val clock = SpeedClock()
            val audio = SpeedPcm()
            var played = 0
            repeat(100) {
                val batch = clock.batch(rate)
                val input = ShortArray(400 * batch) { i -> (if (i % 2 == 0) 24000 else -24000).toShort() }
                val n = audio.tick(input, input.size, rate, clock.credit, SpeedPcm.Mode.RESAMPLE)
                assertTrue("$rate produced $n", n in 396..404)
                for (i in 0 until n step 2) assertEquals(audio.pcm[i].toInt(), -audio.pcm[i+1].toInt())
                played += n
            }
            assertEquals(40000, played)
        }
    }

    @Test fun fractionalFastPitchPreservingGrainsNeverOverrun() {
        for (rate in listOf(101, 120, 150, 170, 259, 1599)) {
            val clock = SpeedClock()
            val audio = SpeedPcm()
            repeat(100) {
                val input = ShortArray(400 * clock.batch(rate)) { 400 }
                val n = audio.tick(input, input.size, rate, clock.credit, SpeedPcm.Mode.KEEP_PITCH)
                assertTrue(n in 396..404)
            }
        }
    }

    @Test fun mutedTailDoesNotReplayAndNormalPlaybackIsBitExact() {
        val audio = SpeedPcm()
        val input = ShortArray(800) { 27000 }
        val original = input.copyOf()
        audio.normal(input, input.size)
        assertArrayEquals(original, input)
        audio.tick(input, input.size, 10, 90, SpeedPcm.Mode.RESAMPLE)
        audio.tick(input, 0, 10, 80, SpeedPcm.Mode.MUTE)
        val n = audio.tick(input, input.size, 10, 90, SpeedPcm.Mode.MUTE)
        assertTrue(audio.pcm.take(n).drop(128).all { it.toInt() == 0 })
        audio.reset()
        audio.normal(input, input.size)
        assertArrayEquals(original, input)
    }
}
