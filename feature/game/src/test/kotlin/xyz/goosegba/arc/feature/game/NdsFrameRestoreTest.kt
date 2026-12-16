// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test
import xyz.goosegba.arc.engine.api.*

class NdsFrameRestoreTest {
    private val inputs = mutableListOf<InputState>()
    private val core = Proxy.newProxyInstance(
        CoreSession::class.java.classLoader, arrayOf(CoreSession::class.java),
    ) { _, method, args ->
        when (method.name) {
            "loadState", "reset", "setOption" -> CoreResult.OK
            "clearAudio" -> Unit
            "runFrame" -> { inputs += args!![0] as InputState; CoreResult.OK }
            "takeRumble" -> false
            else -> error(method.name)
        }
    } as CoreSession

    @Test fun pausedResetNeedsItsExplicitFrameAndALaterLoadInvalidatesThatRedraw() {
        val runtime = GameRuntime(CoreRegistry.MELONDS)
        runtime.pause()
        val commands = runtime.commandSession(core)
        assertEquals(CoreResult.OK, commands.reset())
        assertFalse(runtime.redrawWhilePaused)
        assertTrue(inputs.isEmpty())
        assertEquals(CoreResult.OK, commands.runFrame(InputState()))
        assertTrue(runtime.redrawWhilePaused)
        assertEquals(CoreResult.OK, commands.loadState(byteArrayOf(1)))
        assertFalse(runtime.redrawWhilePaused)
        assertEquals(1, inputs.size)
        assertEquals(0, runtime.filterTimeline)
    }

    @Test fun manualRestoreDiscardsQueuedStepAndPenAndWaitsForANewRequest() {
        val runtime = GameRuntime(CoreRegistry.MELONDS)
        runtime.requestFrame()
        runtime.setTouch(77, 84, true)
        val commands = runtime.commandSession(core)
        assertEquals(CoreResult.OK, commands.loadState(byteArrayOf(1)))
        assertFalse(runtime.redrawWhilePaused)
        assertTrue(runtime.frameAdvance.waiting)
        assertFalse(runtime.touchDown)
        assertTrue(inputs.isEmpty())
        assertEquals(0, runtime.filterTimeline)
        runtime.requestFrame()
        assertTrue(runtime.frameAdvance.consume())
        assertTrue(runtime.runFrames(core, 1))
        assertFalse(inputs.single().touchDown)
        assertTrue(runtime.frameAdvance.waiting)
    }

    @Test fun restoreSeparatesSavedInkFromAnImmediateNewTapEvenIfHostWasIdle() {
        val runtime = GameRuntime(CoreRegistry.MELONDS)
        val commands = runtime.commandSession(core)
        assertEquals(CoreResult.OK, commands.loadState(byteArrayOf(1)))
        runtime.releaseTouch()
        runtime.setTouch(205, 51, true)
        runtime.setTouch(205, 51, false)
        assertTrue(runtime.runFrames(core, 3))
        assertEquals(listOf(false, true, false), inputs.map { it.touchDown })
        assertEquals(205, inputs[1].touchX)
        assertEquals(51, inputs[1].touchY)
    }

    @Test fun leavingSteppingDropsStaleTapsButKeepsHeldStrokesAndReleaseEdges() {
        val runtime = GameRuntime(CoreRegistry.MELONDS)
        fun tap(x: Int) {
            runtime.setTouch(x, 20, true)
            runtime.setTouch(x, 20, false)
        }
        runtime.setFrameMode(true)
        tap(10)
        runtime.setFrameMode(false)
        assertTrue(runtime.runFrames(core, 1))
        runtime.setFrameMode(true)
        tap(15)
        runtime.setTouch(20, 20, true)
        runtime.setTouch(25, 20, true)
        runtime.setFrameMode(false)
        assertTrue(runtime.runFrames(core, 1))
        runtime.setFrameMode(true)
        runtime.setTouch(25, 20, false)
        runtime.setTouch(30, 20, true)
        runtime.setFrameMode(false)
        assertTrue(runtime.runFrames(core, 2))
        runtime.setTouch(30, 20, false)
        assertTrue(runtime.runFrames(core, 1))
        assertEquals(listOf(null, 25, null, 30, null), inputs.map { if (it.touchDown) it.touchX else null })
    }

    @Test fun pausedLoadsKeepOtherCoresImmediateRedraw() {
        for (descriptor in listOf(CoreRegistry.MGBA, CoreRegistry.FC)) {
            val runtime = GameRuntime(descriptor)
            runtime.pause()
            assertEquals(CoreResult.OK, runtime.commandSession(core).loadState(byteArrayOf(1)))
            assertTrue(runtime.redrawWhilePaused)
            assertTrue(inputs.isEmpty())
        }
    }
}
