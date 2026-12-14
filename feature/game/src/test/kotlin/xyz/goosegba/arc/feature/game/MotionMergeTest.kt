// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.goosegba.arc.core.model.MotionDir
import xyz.goosegba.arc.engine.api.Buttons

/** X-MOTION-01 merge rule: tilt joins only without other directions; never opposite directions at once. */
class MotionMergeTest {
    @Test fun merge() {
        val R = Buttons.RIGHT; val L = Buttons.LEFT; val U = Buttons.UP; val D = Buttons.DOWN
        assertEquals(Buttons.A or R, mergeMotion(Buttons.A, R))          // other keys keep the tilt
        assertEquals(L, mergeMotion(L, R))                                // a held LEFT replaces tilt RIGHT
        assertEquals(U, mergeMotion(U, R or D))                           // any held direction replaces all tilt directions
        assertEquals(R or D, mergeMotion(0, R or D))
        for (b in 0 until 256) for (m in listOf(0, U, D, L, R, U or L, U or R, D or L, D or R)) {
            val out = mergeMotion(b and GameRuntime.DIRS.inv() or (b and GameRuntime.DIRS), m)
            val fromTilt = out and GameRuntime.DIRS and (b and GameRuntime.DIRS).inv()
            if (b and GameRuntime.DIRS != 0) assertEquals(0, fromTilt)
        }
        assertEquals(Buttons.UP, MotionController.toButtons(MotionDir.UP))
        assertEquals(Buttons.DOWN or Buttons.LEFT, MotionController.toButtons(MotionDir.DOWN or MotionDir.LEFT))
    }
}
