// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
