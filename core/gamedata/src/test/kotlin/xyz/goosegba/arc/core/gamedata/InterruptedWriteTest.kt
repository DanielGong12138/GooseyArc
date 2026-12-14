// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InterruptedWriteTest {
    @get:Rule val root = TemporaryFolder()

    @Test fun wholeEepromSurvivesEachHostFault() {
        for (size in listOf(512, 8192)) for (step in WriteStep.entries) for (crash in listOf(true, false)) {
            val dir = root.newFolder()
            val target = dir.resolve("game.sav")
            val old = ByteArray(size) { it.toByte() }
            val next = ByteArray(size) { it.inv().toByte() }
            AtomicFiles.write(target, old)
            val failure = runCatching {
                AtomicFiles.write(target, next, FaultInjector { at, _ ->
                    if (at == step) throw if (crash) SimulatedCrash(at) else NoSpaceException()
                })
            }.exceptionOrNull()
            assertTrue(if (crash) failure is SimulatedCrash else failure is NoSpaceException)
            assertArrayEquals(old, target.readBytes())
            assertEquals(if (crash && step != WriteStep.WRITE) 1 else 0, AtomicFiles.cleanTemps(dir))
            assertArrayEquals(old, target.readBytes())
            AtomicFiles.write(target, next)
            assertArrayEquals(next, target.readBytes())
        }
    }

    @Test fun replacementFailureAfterRotationKeepsMainReadable() {
        val target = root.root.resolve("slot")
        val previous = root.root.resolve("slot.prev")
        val good = byteArrayOf(1, 2, 3)
        AtomicFiles.write(target, good)
        try {
            AtomicFiles.write(target, byteArrayOf(4), FaultInjector { at, file ->
                if (at == WriteStep.RENAME && file == target) throw SimulatedCrash(at)
            }, previous)
            fail()
        } catch (_: SimulatedCrash) {
            assertArrayEquals(good, previous.readBytes())
            assertArrayEquals(good, target.readBytes())
        }
    }
}
