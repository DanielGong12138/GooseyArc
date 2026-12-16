// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import xyz.goosegba.arc.core.gamedata.WriteStep
import xyz.goosegba.arc.feature.saves.SaveWriteGate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.gamedata.CoreStamp
import xyz.goosegba.arc.core.gamedata.GameDataStore
import xyz.goosegba.arc.core.gamedata.StateFile
import xyz.goosegba.arc.core.gamedata.newStateHeader
import xyz.goosegba.arc.core.gamedata.RewindBuffer
import xyz.goosegba.arc.core.gamedata.RewindPolicy
import xyz.goosegba.arc.core.gamedata.StateContainer
import xyz.goosegba.arc.core.gamedata.StateProblem
import xyz.goosegba.arc.engine.api.*
import java.lang.reflect.Proxy

/** Fail on any unanticipated core call, including a save read after a failed flush. */
class CoreFailureTest {
    private fun core(block: (String, Array<out Any?>?) -> Any?) = Proxy.newProxyInstance(
        CoreSession::class.java.classLoader, arrayOf(CoreSession::class.java),
    ) { _, method, args -> block(method.name, args) } as CoreSession

    private fun runtime(output: AudioOutput = AudioOutput.None) = GameRuntime(
        CoreDescriptor("fixture", "unused", emptySet(), "GPL-3.0-only", CoreApproval.TEST_ONLY), output,
    )

    @get:Rule val files = TemporaryFolder()

    @Test fun fcLoadsBatteryOnlyAndNeverRequestsSnapshots() = runBlocking {
        for (battery in listOf(false, true)) {
            val runtime = GameRuntime(CoreRegistry.FC)
            val data = GameDataStore(files.newFolder(), "a".repeat(64))
            val game = GameSession(runtime, data, "test", Platform.FC, null, false)
            val info = CoreInfo("fc", "binjnes", "test", "MIT", setOf(CoreCapability.SAVE_RAM), false)
            val image = if (battery) ByteArray(8192) { it.toByte() } else null
            var loaded: ByteArray? = null
            try {
                if (image != null) assertTrue(data.importSav(image, "fc"))
                game.prepare("fc")
                runtime.bindLoaded(core { method, args ->
                    when (method) {
                        "getInfo" -> info
                        "loadSaveRam" -> { loaded = args!![0] as ByteArray; CoreResult.OK }
                        "saveRam" -> image
                        else -> error(method)
                    }
                })
                assertEquals(battery, game.hasBatteryRam)
                assertEquals(image?.size, data.sav.reportedSize())
                assertArrayEquals(image, loaded)
                assertFalse(game.canSaveStates)
                assertEquals(SaveEvent.Unsupported, game.checkLoad(0))
                assertNull(game.cheatKind)
            } finally {
                game.close()
                runtime.close()
            }
        }
    }

    @Test fun fcCanResumeWithoutBatteryAndProtectsBatteryOnStateLoads() = runBlocking {
        for (battery in listOf(false, true)) {
            val runtime = GameRuntime(CoreRegistry.FC)
            val data = GameDataStore(files.newFolder(), "b".repeat(64))
            val game = GameSession(runtime, data, "test", Platform.FC, null, false)
            val info = CoreInfo("fc", "binjnes", "test", "MIT", setOf(CoreCapability.SAVE_RAM,
                CoreCapability.SAVESTATE, CoreCapability.CHEATS, CoreCapability.MEMORY_READ), false)
            val image = if (battery) ByteArray(8192) else null
            try {
                game.prepare("fc")
                runtime.bindLoaded(core { method, _ ->
                    when (method) {
                        "getInfo" -> info
                        "saveRam" -> image
                        "saveState" -> null
                        "clearCheats" -> CoreResult.OK
                        else -> error(method)
                    }
                })
                assertEquals(battery, game.statesCarrySav)
                assertTrue(game.canSaveStates)
                assertEquals(xyz.goosegba.arc.core.gamedata.CheatLines.Kind.FC_GAME_GENIE, game.cheatKind)
            } finally {
                game.close()
                runtime.close()
            }
        }
    }

    @Test fun refusedFcBatteryStopsBeforeAnyFrameOrWriteAndPreservesTheFile() = runBlocking {
        for (size in listOf(0, 8191, 8192, 8193)) {
            val runtime = GameRuntime(CoreRegistry.FC)
            val data = GameDataStore(files.newFolder(), "c".repeat(64))
            val game = GameSession(runtime, data, "test", Platform.FC, null, false)
            val info = CoreInfo("fc", "binjnes", "test", "MIT", setOf(CoreCapability.SAVE_RAM), false)
            // A previously stored file is either damaged or belongs to a cart without a battery.
            val original = ByteArray(size) { (it * 17).toByte() }
            val result = if (size == 8192) CoreResult.UNSUPPORTED else CoreResult.INVALID
            try {
                data.prepareSavForCore("fc")
                data.sav.write(original)
                game.prepare("fc")
                val session = runtime.bindLoaded(core { method, args ->
                    when (method) {
                        "getInfo" -> info
                        "loadSaveRam" -> { assertArrayEquals(original, args!![0] as ByteArray); result }
                        else -> error(method)
                    }
                })
                assertEquals(RuntimeState.Failed(result), runtime.state.value)
                assertFalse(runtime.runFrames(session, 1))
                assertFalse(game.flushSav())
                assertArrayEquals(original, data.sav.read())
            } finally {
                game.close()
                runtime.close()
            }
        }
    }

    @Test fun explicitLeaveRequiresSuccessfulFlushAndCanRetryWithoutLosingTheSav() = runBlocking {
        val rt = runtime()
        val data = GameDataStore(files.newFolder(), "f".repeat(64))
        val original = ByteArray(512) { 1 }
        val updated = ByteArray(512) { 2 }
        data.sav.write(original)
        val game = GameSession(rt, data, "test", Platform.GBA, null, true)
        val drain = GameRuntime::class.java.getDeclaredMethod("drain", CoreSession::class.java).apply { isAccessible = true }
        var status = CoreResult.IO
        var clean = false
        val fixture = core { method, _ ->
            when (method) {
                "flushSave" -> status
                "saveRamDirty" -> !clean
                "saveRam" -> updated
                "markSaveRamClean" -> { clean = true; Unit }
                else -> error(method)
            }
        }
        suspend fun attempt(): Boolean {
            val result = async(start = CoroutineStart.UNDISPATCHED) { game.saveAndLeave() }
            drain.invoke(rt, fixture)
            return withTimeout(2000) { result.await() }
        }
        try {
            assertFalse(attempt())
            assertFalse(clean)
            assertArrayEquals(original, data.sav.read())
            status = CoreResult.OK
            assertTrue(attempt())
            assertTrue(clean)
            assertArrayEquals(updated, data.sav.read())
        } finally {
            rt.close()
            game.closeAndDrain()
        }
    }

    @Test fun disposedOrFailedSessionNeverStartsOrTouchesSaveFiles() {
        for (failed in listOf(true, false)) {
            val rt = runtime()
            if (failed) rt.fail(CoreResult.IO) else assertTrue(rt.close())
            val expected = rt.state.value
            var loaded = false
            rt.onLoaded = { loaded = true }
            rt.startWithLoader { error("worker started after disposal") }
            rt.bindLoaded(core { method, _ -> error(method) })
            assertNotSame(rt, GameRuntime.active)
            assertFalse(loaded)
            assertEquals(expected, rt.state.value)
            assertTrue(rt.close())
        }
    }

    @Test fun openingWaitsForPreviousRenameAndImportsRealSaveVerbatim() = runBlocking {
        val rt = runtime()
        val data = GameDataStore(files.newFolder(), "c".repeat(64))
        val game = GameSession(rt, data, "test", Platform.NDS, null, true)
        val expected = ByteArray(8192) { it.toByte() }
        val done = SaveWriteGate.begin(data.contentId)
        val info = CoreInfo("melonds", "melonDS", "1", "GPL-3.0-or-later", setOf(CoreCapability.SAVE_RAM), false)
        var received: ByteArray? = null
        try {
            val task = async(start = CoroutineStart.UNDISPATCHED) {
                assertTrue(GameSessions.awaitPreviousWriter(rt, data.contentId))
                game.prepare(info.id)
                rt.bindLoaded(core { method, args ->
                    when (method) {
                        "getInfo" -> info
                        "loadSaveRam" -> { received = args!![0] as ByteArray; CoreResult.OK }
                        "saveRam", "saveState" -> null
                        else -> error(method)
                    }
                })
            }
            assertFalse(task.isCompleted)
            assertTrue(data.importSav(expected, info.id))
            done()
            withTimeout(2000) { task.await() }
            assertArrayEquals(expected, received)
            assertArrayEquals(expected, data.sav.read())
        } finally {
            done()
            rt.close()
            game.closeAndDrain()
        }
    }

    @Test fun failedExitFlushStillClosesAndReleasesTheSaveGate() = runBlocking {
        val rt = runtime()
        val data = GameDataStore(files.newFolder(), "d".repeat(64))
        val game = GameSession(rt, data, "test", Platform.GBA, null, true)
        // Deliver the actual background command without launching Android or a native core.
        val drain = GameRuntime::class.java.getDeclaredMethod("drain", CoreSession::class.java).apply { isAccessible = true }
        var attempted = false
        val fixture = core { method, _ ->
            assertEquals("flushSave", method)
            attempted = true
            throw IllegalStateException("fixture failure")
        }
        GameSessions.finishInBackground(rt, game, true)
        withTimeout(2000) {
            while (!attempted) {
                drain.invoke(rt, fixture)
                if (!attempted) delay(5)
            }
            SaveWriteGate.await(data.contentId)
        }
        assertEquals(RuntimeState.Closed, rt.state.value)
        assertFalse(SaveWriteGate.isBusy(data.contentId))
        assertFalse(data.sav.file.exists())
    }

    @Test fun shutdownProtectsInFlightAtomicRenameUntilItsThreadReturns() = runBlocking {
        val rt = runtime()
        val writing = CountDownLatch(1)
        val allowRename = CountDownLatch(1)
        val data = GameDataStore(files.newFolder(), "e".repeat(64), faults = { step, file ->
            if (step == WriteStep.RENAME && file.name == "game.sav") {
                writing.countDown()
                check(allowRename.await(5, TimeUnit.SECONDS))
            }
        })
        val game = GameSession(rt, data, "test", Platform.GBA, null, true)
        val expected = ByteArray(512) { it.toByte() }
        game.prepare()
        try {
            rt.onSaveRamChanged!!(expected)
            assertTrue(writing.await(2, TimeUnit.SECONDS))
            GameSessions.finishInBackground(rt, game, false)
            withTimeout(2000) { while (rt.state.value != RuntimeState.Closed) delay(5) }
            assertTrue(SaveWriteGate.isBusy(data.contentId))
            val next = async(start = CoroutineStart.UNDISPATCHED) {
                GameSessions.awaitPreviousWriter(runtime(), data.contentId)
            }
            assertFalse(next.isCompleted)
            allowRename.countDown()
            assertTrue(withTimeout(2000) { next.await() })
            assertArrayEquals(expected, data.sav.read())
        } finally {
            allowRename.countDown()
            game.closeAndDrain()
        }
    }

    @Test fun refusedContinuePointSurvivesAnAttemptToSaveOnBackground() = runBlocking {
        val runtime = runtime()
        val data = GameDataStore(files.newFolder(), "a".repeat(64))
        val stamp = CoreStamp("fixture", "fixture", "1", CORE_ABI_VERSION, true)
        val info = CoreInfo(stamp.id, stamp.name, stamp.version, "GPL-3.0-only", setOf(CoreCapability.SAVESTATE), true)
        val header = newStateHeader(data.contentId, "test", Platform.NDS, stamp)
        data.resume.write(StateFile(header, byteArrayOf(7, 2, 9), ByteArray(0)))
        val original = data.resume.file.readBytes()
        val game = GameSession(runtime, data, "test", Platform.NDS, null, false)
        var attempts = 0
        try {
            game.prepare()
            runtime.bindLoaded(core { method, _ ->
                when (method) {
                    "getInfo" -> info
                    "saveRam", "saveState" -> null
                    "loadState" -> { attempts++; CoreResult.INVALID }
                    else -> error(method)
                }
            })
            assertEquals(1, attempts)
            assertTrue(game.events.value is SaveEvent.ResumeFailed)
            assertTrue(game.canSaveStates)
            assertFalse(game.resumedFromContinue)
            withTimeout(2000) { assertFalse(game.writeResume()) }
            assertArrayEquals(original, data.resume.file.readBytes())
        } finally {
            game.close()
            runtime.close()
        }
    }

    @Test fun resetFrameErrorCannotHandOffAnotherSave() = runBlocking {
        val runtime = runtime()
        val session = runtime.commandSession(core { method, _ ->
            when (method) {
                "reset", "clearAudio" -> CoreResult.OK
                "runFrame" -> CoreResult.NO_MEMORY
                else -> error(method)
            }
        })
        assertEquals(CoreResult.OK, session.reset())
        assertEquals(CoreResult.NO_MEMORY, session.runFrame(InputState()))
        assertEquals(RuntimeState.Failed(CoreResult.NO_MEMORY), runtime.state.value)
        assertNull(runtime.onCore { it.saveRam() })
    }

    @Test fun allocationFailureAtLaunchDoesNotRetryAsAnEmptyCartridge() = runBlocking {
        val runtime = runtime()
        val data = GameDataStore(files.newFolder(), "b".repeat(64))
        val bytes = ByteArray(8192) { it.toByte() }
        data.sav.write(bytes)
        val game = GameSession(runtime, data, "test", Platform.NDS, null, false)
        val info = CoreInfo("fixture", "fixture", "1", "GPL-3.0-only", setOf(CoreCapability.SAVE_RAM), true)
        var loads = 0
        try {
            game.prepare()
            runtime.bindLoaded(core { method, args ->
                when (method) {
                    "getInfo" -> info
                    "loadSaveRam" -> { loads++; assertArrayEquals(bytes, args!![0] as ByteArray); CoreResult.NO_MEMORY }
                    else -> error(method)
                }
            })
            assertEquals(1, loads)
            assertEquals(RuntimeState.Failed(CoreResult.NO_MEMORY), runtime.state.value)
            assertFalse(game.flushSav())
            assertArrayEquals(bytes, data.sav.read())
        } finally {
            game.close()
            runtime.close()
        }
    }

    @Test fun failedFrameStopsTheBatchAndReleasesQueuedCommands() = runBlocking {
        val runtime = runtime()
        var frames = 0
        var pulses = 0
        val session = core { method, _ ->
            when (method) {
                "runFrame" -> if (++frames == 2) CoreResult.NO_MEMORY else CoreResult.OK
                "takeRumble" -> { pulses++; false }
                else -> error(method)
            }
        }
        val queued = async(start = CoroutineStart.UNDISPATCHED) { runtime.onCore { 123 } }
        assertFalse(queued.isCompleted)
        assertFalse(runtime.runFrames(session, 8))
        assertFalse(runtime.runFrames(session, 1))
        assertEquals(2, frames)
        assertEquals(1L, runtime.framesRun)
        assertEquals(1, pulses)
        assertEquals(RuntimeState.Failed(CoreResult.NO_MEMORY), runtime.state.value)
        runtime.pause()
        runtime.resume()
        assertEquals(RuntimeState.Failed(CoreResult.NO_MEMORY), runtime.state.value)
        withTimeout(2000) {
            assertNull(queued.await())
            assertNull(runtime.onCore { 456 })
        }
    }

    @Test fun fullBatchAndSuccessfulSlotAreStillAccepted() {
        val runtime = runtime()
        val session = core { method, _ ->
            when (method) {
                "runFrame", "loadState" -> CoreResult.OK
                "takeRumble" -> false
                else -> error(method)
            }
        }
        assertTrue(runtime.runFrames(session, 8))
        assertEquals(8L, runtime.framesRun)
        assertEquals(SaveEvent.Loaded(2, true), session.loadStartingSlot(2, byteArrayOf(1), true))
    }

    @Test fun refusedSlotAndRewindPreserveSoundInputAndTimelineUntilRetry() {
        var flushes = 0
        val runtime = runtime(object : AudioOutput { override fun flush() { flushes++ } })
        val samples = mutableListOf<Int>()
        var cleared = 0
        var outcome = CoreResult.INVALID
        val raw = ByteArray(16384) { it.toByte() }
        val session = runtime.commandSession(core { method, args ->
            when (method) {
                "loadState" -> { assertArrayEquals(raw, args!![0] as ByteArray); outcome }
                "clearAudio" -> { cleared++; Unit }
                "micInput" -> { samples.add(args!![1] as Int); CoreResult.OK }
                else -> error(method)
            }
        })
        runtime.pause()
        runtime.micSamples.append(shortArrayOf(12, 34), 2)
        assertEquals(SaveEvent.LoadFailed(StateProblem.UNSUPPORTED_FORMAT), session.loadStartingSlot(3, raw, false))
        val rec = RewindRecorder(RewindPolicy(1_000_000)) { 3000L }
        val packed = StateContainer.deflate(raw)
        rec.buffer.pushPacked(1000, packed, raw.size)
        rec.buffer.push(2000, byteArrayOf(99))
        val bytes = rec.buffer.usedBytes
        assertEquals(RewindBuffer.Result.Rejected, rec.rewind(session, 2))
        assertEquals(2, rec.buffer.count)
        assertEquals(bytes, rec.buffer.usedBytes)
        assertEquals(0, flushes)
        assertEquals(0, cleared)
        assertFalse(runtime.redrawWhilePaused)
        runtime.micSamples.deliver(session)
        assertEquals(listOf(2), samples)
        runtime.micSamples.append(shortArrayOf(56), 1)
        outcome = CoreResult.OK
        val ok = rec.rewind(session, 2) as RewindBuffer.Result.Ok
        assertArrayEquals(raw, ok.snapshot)
        assertEquals(2000L, ok.wentBackMillis)
        assertEquals(1, rec.buffer.count)
        assertEquals(packed.size.toLong(), rec.buffer.usedBytes)
        assertEquals(1, flushes)
        assertEquals(1, cleared)
        assertTrue(runtime.redrawWhilePaused)
        runtime.micSamples.deliver(session)
        assertEquals(listOf(2, 0), samples)
    }

    @Test fun nativeRollbackFailureBlocksSubsequentSaveRequests() = runBlocking {
        val runtime = runtime()
        val session = runtime.commandSession(core { method, _ ->
            check(method == "loadState")
            CoreResult.BAD_STATE
        })
        assertEquals(CoreResult.BAD_STATE, session.loadState(byteArrayOf(1)))
        assertEquals(RuntimeState.Failed(CoreResult.BAD_STATE), runtime.state.value)
        assertFalse(runtime.redrawWhilePaused)
        assertNull(runtime.onCore { it.saveRam() })
    }

    @Test fun failedFlushOrMissingBytesNeverReportDurableProgress() {
        var result = CoreResult.IO
        var force = true
        var data: ByteArray? = null
        val acknowledged = mutableListOf<String>()
        val session = core { method, _ ->
            when (method) {
                "getInfo" -> CoreInfo("f", "f", "1", "GPL-3.0-only",
                    if (force) setOf(CoreCapability.FORCE_FLUSH) else emptySet(), true)
                "flushSave" -> result
                "saveRamDirty" -> true
                "saveRam" -> data
                "markSaveRamClean" -> { acknowledged += "clean"; Unit }
                else -> error(method)
            }
        }
        fun capture() = session.captureSavForFlush { acknowledged += "save" }
        assertFalse(capture())
        result = CoreResult.OK
        assertFalse(capture())
        result = CoreResult.UNSUPPORTED
        data = byteArrayOf(5)
        assertFalse(capture())
        assertTrue(acknowledged.isEmpty())
        force = false
        assertTrue(capture())
        assertEquals(listOf("save", "clean"), acknowledged)
    }
}
