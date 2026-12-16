// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.goosegba.arc.engine.api.*
import java.lang.reflect.Proxy

class NdsFrameBatchTest {
    @Test fun onlyFastNdsBatchesRequestOneTransferAndAllInputsStillRun() {
        for (support in listOf(CoreResult.OK, CoreResult.UNSUPPORTED)) {
            val runtime = GameRuntime(CoreRegistry.MELONDS)
            val batches = mutableListOf<Pair<Int, String>>()
            val frames = mutableListOf<InputState>()
            val session = Proxy.newProxyInstance(
                CoreSession::class.java.classLoader, arrayOf(CoreSession::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "setOption" -> {
                        assertEquals("nds.videoBatch", args!![0])
                        batches.add(frames.size to (args[1] as String))
                        support
                    }
                    "runFrame" -> { frames.add(args!![0] as InputState); CoreResult.OK }
                    "takeRumble" -> false
                    else -> error(method.name)
                }
            } as CoreSession
            runtime.setTouch(24, 83, true)
            runtime.setButtons(Buttons.RIGHT)
            for (n in listOf(1, 3, 16, 1)) assertTrue(runtime.runFrames(session, n))
            assertEquals(listOf(1 to "3", 4 to "16"), batches)
            assertEquals(21, frames.size)
            assertTrue(frames.all { it.buttons == Buttons.RIGHT && it.touchDown && it.touchX == 24 && it.touchY == 83 })
        }
    }
}
