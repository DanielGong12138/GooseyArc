// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/** E3-I (X-PLAY-06, D-097): the order of the switch steps, the stop at each failure and one switch at a time. */
class GameSwitchLogicTest {

    private class Steps(var saveOk: Boolean = true, var releaseOk: Boolean = true, var why: SwitchSave = SwitchSave.SAV_FAILED) : SwitchSteps {
        val log = mutableListOf<String>()
        override fun releaseInput() { log += "input" }
        override suspend fun save(): SwitchSave { log += "save"; return if (saveOk) SwitchSave.OK else why }
        override fun endPlay() { log += "play" }
        override suspend fun release(): Boolean { log += "release"; return releaseOk }
    }

    @Test fun s1_order_saveThenPlayTimeThenReleaseThenInsert() = runBlocking {
        val sw = GameSwitcher(); val st = Steps(); val phases = mutableListOf<SwitchPhase>()
        assertTrue(sw.begin())
        assertEquals(SwitchPhase.INSERTING, sw.run(st) { phases += it })
        assertEquals(listOf("input", "save", "play", "release"), st.log)
        assertEquals(listOf(SwitchPhase.SAVING, SwitchPhase.RELEASING, SwitchPhase.INSERTING), phases)
        // still busy until the screen is replaced: no second switch, and it cannot be cancelled any more
        assertTrue(sw.busy); assertFalse(sw.begin()); assertFalse(sw.cancel())
    }

    @Test fun s2_saveFails_stopsBeforePlayTimeAndRelease_retryOrContinue() = runBlocking {
        val sw = GameSwitcher(); val st = Steps(saveOk = false)
        assertTrue(sw.begin())
        assertEquals(SwitchPhase.SAVE_FAILED, sw.run(st))
        assertEquals("nothing ended or released after a failed save", listOf("input", "save"), st.log)
        assertFalse("no second switch while the failure is shown", sw.begin())
        // retry: runs again from the start; this time the save works
        st.saveOk = true; st.log.clear()
        assertEquals(SwitchPhase.INSERTING, sw.run(st))
        assertEquals(listOf("input", "save", "play", "release"), st.log)

        // "继续游戏" after a failure: the switch is over and a new one may begin
        val sw2 = GameSwitcher()
        assertTrue(sw2.begin()); assertEquals(SwitchPhase.SAVE_FAILED, sw2.run(Steps(saveOk = false)))
        assertTrue(sw2.cancel()); assertFalse(sw2.busy); assertEquals(null, sw2.phase)
        assertTrue(sw2.begin())
    }

    @Test fun s3_releaseFails_stopsForGood_noInsert() = runBlocking {
        val sw = GameSwitcher(); val st = Steps(releaseOk = false); val phases = mutableListOf<SwitchPhase>()
        assertTrue(sw.begin())
        assertEquals(SwitchPhase.RELEASE_FAILED, sw.run(st) { phases += it })
        assertFalse(SwitchPhase.INSERTING in phases)
        assertFalse("the old core may still run: never cancelled back into the game", sw.cancel())
        assertFalse(sw.begin())
        assertTrue(runCatching { sw.run(Steps()) }.isFailure)
    }

    @Test fun s4_rapidTaps_onlyOneSwitchBegins() {
        val sw = GameSwitcher(); val wins = AtomicInteger(); val go = CountDownLatch(1)
        val threads = (1..32).map { Thread { go.await(); if (sw.begin()) wins.incrementAndGet() } }
        threads.forEach { it.start() }; go.countDown(); threads.forEach { it.join() }
        assertEquals(1, wins.get())
    }

    @Test fun s6_everySaveProblemStops_andIsKept() = runBlocking {
        for (why in listOf(SwitchSave.SAV_FAILED, SwitchSave.RESUME_FAILED, SwitchSave.TIMEOUT, SwitchSave.STILL_SAVING)) {
            val sw = GameSwitcher(); val st = Steps(saveOk = false, why = why)
            assertTrue(sw.begin())
            assertEquals(SwitchPhase.SAVE_FAILED, sw.run(st))
            assertEquals(why, sw.saveResult)
            assertEquals("$why: play time and release untouched", listOf("input", "save"), st.log)
        }
    }

    @Test fun s5_runNeedsBegin() = runBlocking {
        val sw = GameSwitcher()
        assertTrue(runCatching { sw.run(Steps()) }.isFailure)
        assertFalse(sw.cancel())
    }
}
