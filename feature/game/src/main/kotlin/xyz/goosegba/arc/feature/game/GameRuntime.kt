// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.graphics.Bitmap
import android.os.Process
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import xyz.goosegba.arc.engine.api.CoreCapability
import xyz.goosegba.arc.engine.api.CoreDescriptor
import xyz.goosegba.arc.engine.api.CoreInfo
import xyz.goosegba.arc.engine.api.InputState
import xyz.goosegba.arc.engine.runtime.CoreOpenException
import xyz.goosegba.arc.engine.runtime.NativeCoreSession
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import xyz.goosegba.arc.core.gamedata.RewindBuffer
import xyz.goosegba.arc.core.gamedata.RewindPolicy
import xyz.goosegba.arc.core.gamedata.StateContainer
import xyz.goosegba.arc.engine.api.CoreSession
import xyz.goosegba.arc.engine.api.CoreResult
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Audio output interface (F-AUD). E5-C: the runtime hands the core's samples over after each run ([feed], core thread,
 * never waits) while [wanted]; [GameAudio] plays them. [None] (tests, no output): nothing is kept or handed over.
 */
interface AudioOutput {
    fun start(sampleRate: Int) {}
    fun pause() {}
    fun resume() {}
    fun stop() {}
    fun setVolume(percent: Int) {}
    /** True while an output is open and wants samples. */
    val wanted: Boolean get() = false
    /** [samples] interleaved stereo int16 from the last run of [speed] core frames (core thread; must not wait). */
    fun feed(pcm: ShortArray, samples: Int, speed: Int) {}
    /** Drops everything queued: reset, state load, rewind (F-AUD-04: no old sound after a jump). */
    fun flush() {}
    fun stats(): AudioStats? = null

    object None : AudioOutput
}

sealed interface RuntimeState {
    data object Loading : RuntimeState
    data object Running : RuntimeState
    data object Paused : RuntimeState
    data class Failed(val code: Int) : RuntimeState
    data object Closed : RuntimeState
}

/**
 * Game runtime (UI batch 3): owns one core session on its own thread, paces frames at the core's
 * frame rate (×[speed]), double-buffers the picture and exposes pause / resume / close for the game
 * screen lifecycle. Only one session may exist at a time (F-EMU-07).
 */
class GameRuntime(
    private val descriptor: CoreDescriptor,
    private val audio: AudioOutput = AudioOutput.None,
    /** Core options applied before the game is loaded (e.g. MockCore "mock.screens" = "2" for NDS). */
    private val options: Map<String, String> = emptyMap(),
) {
    // Read on the core thread only. Never queue haptics across pauses or block the frame loop on Binder.
    internal val cartridgePulses = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val _state = MutableStateFlow<RuntimeState>(RuntimeState.Loading)
    val state: StateFlow<RuntimeState> = _state.asStateFlow()

    /** Incremented whenever [frame] holds a new picture. */
    private val _frameNo = MutableStateFlow(0L)
    val frameNo: StateFlow<Long> = _frameNo.asStateFlow()
    // frameNo remains monotonic across loads. A history filter must start with the first
    // newly published picture, even when reset/load/rewind happened while paused.
    private var nextFilterTimeline = 0
    @Volatile internal var filterTimeline = 0
        private set

    @Volatile var info: CoreInfo? = null
        private set
    @Volatile var capabilities: Set<CoreCapability> = emptySet()
        private set
    /** Time to open the core and load the game, measured separately from the insert animation. */
    @Volatile var loadMillis: Long = -1
        private set
    @Volatile var measuredFps: Double = 0.0
        private set
    @Volatile var framesRun: Long = 0
        private set
    /** The core's own frame rate (AvInfo.fps; 0 until the game is loaded). E5-A: 100 % speed. */
    @Volatile var nominalFps: Double = 0.0
        private set
    /** E5-A: snapshot budget and bytes in use of the rewind buffer (0 when rewind is off). */
    val rewindUsedBytes: Long get() = rewind?.buffer?.usedBytes ?: 0L
    val rewindBudgetBytes: Long get() = rewind?.buffer?.budgetBytes ?: 0L
    /** E5-C: the audio output's state, buffer, latency and underruns (null without an output). */
    val audioStats: AudioStats? get() = audio.stats()
    /** E5-C: this runtime's own output (tests: a switched-to game has a new one; the old one is released). */
    val audioOutput: AudioOutput get() = audio
    /** E5-C: stereo frames the bridge dropped because nobody took them in time (core thread counter). */
    @Volatile var audioBridgeDropped: Long = 0; private set

    private val buttons = AtomicInteger(0)
    // Guarded by buttonTaps. Keep the physical controller independent of pointer cancellation.
    private var virtualButtons = 0
    private var controllerButtons = 0
    private val batchSizes = Array(17) { it.toString() }
    internal val frameAdvance = FrameAdvance()
    private val buttonTaps = SpeedTaps()
    private val clock = SpeedClock()
    private val scaledPcm = SpeedPcm()
    @Volatile internal var muteSlow = true
    @Volatile internal var speedPercent: Int = SpeedConfig.NORMAL
        set(value) {
            field = value.coerceIn(SpeedConfig.MIN, SpeedConfig.MAX)
            // A temporary slowdown can end between the tap and the next real guest frame.
            // Only a discontinuity (pause, state jump or stepping mode switch) cancels taps.
        }
    /** Compatibility for integer-only callers. The scheduler uses hundredths of normal speed. */
    var speed: Int
        get() = (speedPercent / 100).coerceAtLeast(1)
        set(value) { speedPercent = value.coerceIn(1, 16) * 100 }

    internal fun setFrameMode(active: Boolean) {
        if (active == frameAdvance.active) return
        // Clear released taps before waking the worker, not after it can sample them.
        if (descriptor.id == "melonds") touch.changeFrameMode()
        buttonTaps.clear()
        if (active) frameAdvance.enter() else frameAdvance.leave()
        audio.flush()
        lock.withLock { wake.signalAll() }
    }

    internal fun requestFrame() {
        if (!paused && !closing) {
            setFrameMode(true)
            frameAdvance.request()
            lock.withLock { wake.signalAll() }
        }
    }

    /** E5-B (X-PERF-02): performance mode; the core thread applies a change at its next loop. Never changes [speed]. */
    @Volatile var powerMode: PowerMode = PowerMode.DEFAULT
    /** Opens the system performance hint session for the core thread (set by the game screen; none in plain tests). */
    @Volatile var powerHints: PowerHints? = null
    /** The mode the core thread has applied, its thread id and whether it reports to a hint session (tests, status line). */
    @Volatile var appliedPowerMode: PowerMode? = null; private set
    @Volatile var coreTid: Int = 0; private set
    /** The core thread priority the system accepted for [appliedPowerMode] (may be a fallback); null = none accepted. */
    @Volatile var appliedPriority: Int? = null; private set
    @Volatile var hintState: HintState = HintState.OFF; private set
    @Volatile var hintReports: Long = 0; private set
    /** How late the core thread woke after each frame's time. */
    val pacing = PacingStats()
    @Volatile private var paused = false
    @Volatile private var closing = false
    private val lock = ReentrantLock()
    private val wake = lock.newCondition()
    private var front: Bitmap? = null
    private var back: Bitmap? = null
    private var thread: Thread? = null

    // Set and consumed exclusively by the UI thread, never by the recorder or core.
    internal var onLiveChange: (() -> Unit)? = null
    internal var livePainter: LiveFramePainter? = null
        set(value) {
            if (field === value) return
            field = value
            liveCrops = value?.crops
            onLiveChange?.invoke()
        }
    // Only immutable OCR data crosses to the filter worker, never the painter or its Compose state.
    @Volatile internal var liveCrops: LiveCropSet? = null
        private set
    /** Called on the core thread after every new frame (FrameView invalidates itself). */
    @Volatile var onFrame: (() -> Unit)? = null

    fun setButtons(mask: Int) = setPadButtons(0, mask)
    private fun latchPress() = !paused && (speedPercent < 100 || frameAdvance.active)
    // Latch rising edges together with the held mask. Sampling a new mask before its edge
    // was recorded would deliver a second press on the next frame.
    internal fun setPadButtons(pad: Int, gamepad: Int) = synchronized(buttonTaps) {
        val latch = latchPress()
        val tm = turbo.get()
        buttonTaps.pad(virtualButtons or tm, pad or tm, latch)
        buttonTaps.press(gamepad and controllerButtons.inv(), latch)
        virtualButtons = pad
        controllerButtons = gamepad
        buttons.set(pad or gamepad)
    }

    internal fun cancelPadButtons() = synchronized(buttonTaps) {
        buttonTaps.cancelPad()
        virtualButtons = 0
        buttons.set(controllerButtons)
        turbo.set(0)
    }
    /**
     * P6: the game buttons of held / locked turbo keys. The core thread presses them in the pressed half of each cycle
     * of the emulated frame clock ([TurboClock]); 0 = no turbo. Kept apart from [setButtons]: a button held steadily
     * by another source stays pressed throughout.
     */
    fun setTurbo(mask: Int) = synchronized(buttonTaps) {
        buttonTaps.pad(virtualButtons or turbo.getAndSet(mask), virtualButtons or mask, latchPress())
    }
    /**
     * SENSOR-1 / MOTION: the direction buttons asked for by tilting (Motion input), another source kept apart from the
     * touch pad and gamepads ([setButtons]) and merged with them on the core thread. 0 = none; the Motion feature sets 0
     * whenever its tilt data is not valid, the game pauses, the app leaves the foreground or the game is left.
     */
    fun setMotion(mask: Int) = motion.set(mask)
    val motionButtons: Int get() = motion.get()
    private val motion = AtomicInteger(0)
    /**
     * X-MOTION-01 (STUDIO_MOTION_PLAN §3.2): tilt directions join the other inputs only while no touch / controller
     * direction is held. A held direction from anywhere else replaces the tilt directions completely, so tilt and
     * another source can never give opposite directions at once (and mixed mode's "touch first" follows from this).
     */
    private fun withMotion(b: Int): Int = mergeMotion(b, motion.get())
    /** P6: turbo full press cycles per second of emulated time (5 / 10 / 15 / 20 / 30). */
    @Volatile var turboRate: Int = TurboClock.DEFAULT_RATE
    /** The game keys currently held, the turbo buttons only in their pressed phase (tests: nothing left pressed after a menu closes). */
    val heldButtons: Int get() { val tm = turbo.get(); return withMotion(buttons.get()) or (if (tm != 0 && turboPhase) tm else 0) }
    /** What the sources ask for: steady buttons and every turbo button (the input display's core row). */
    val requestedButtons: Int get() = withMotion(buttons.get()) or turbo.get()
    private val turbo = AtomicInteger(0)
    @Volatile private var turboPhase = false
    /** Emulated frames since the turbo started (core thread only); -1 = no turbo. */
    private var turboFrame = -1L
    private fun frameButtons(steady: Int, tm: Int): Int {
        if (tm == 0) { turboFrame = -1; turboPhase = false; return steady }
        if (turboFrame < 0) turboFrame = 0
        val on = TurboClock.pressed(turboFrame++, turboRate, nominalFps)
        turboPhase = on
        return if (on) steady or tm else steady
    }

    // NDS lower-screen stylus (core coordinates 0..255 x 0..191), microphone blow and lid (F-NDS-04/05/06).
    internal val touch = NdsPen()
    internal val micSamples = MicSamples()
    @Volatile var micBlow = false
    @Volatile var lidClosed = false

    /** Sets the stylus; [x] / [y] are already in core coordinates (see NdsScreens.toCore). */
    fun setTouch(x: Int, y: Int, down: Boolean) { touch.point(x, y, down) }
    internal fun finishTouch(x: Int, y: Int) { touch.finish(x, y) }
    /** Lifts the stylus (menu opened, app to background, finger gone): never leave a touch held. */
    fun releaseTouch() { touch.cancel() }
    val touchDown: Boolean get() = touch.down

    /**
     * D-126: the motion sensors of the loaded game's cartridge (AvInfo.SENSOR_*: GBA tilt / gyro cartridges, GB MBC7),
     * known after start; 0 = none (then no sensor is listened to). Only a core with CoreCapability.MOTION reports them.
     */
    private val _cartSensors = MutableStateFlow(0)
    val cartSensors: StateFlow<Int> = _cartSensors.asStateFlow()
    /** D-126: the phone's motion for the cartridge, written by [CartMotionFeed]; null = no fresh reading. */
    @Volatile var cartMotion: xyz.goosegba.arc.engine.api.MotionInput? = null

    /** Number of screens the core reported (2 for NDS), known after start. */
    @Volatile var screens: Int = 1
        private set
    /** The buttons the core receives now (turbo buttons only in their pressed phase), as [heldButtons]. */
    fun buttons(): Int = heldButtons

    /** Latest complete frame (do not keep it across frames). */
    fun frame(): Bitmap? = lock.withLock { front }

    /**
     * E5-E: copies the latest complete frame into [dst] under the frame lock (the core thread only writes the other
     * buffer meanwhile). Returns (width, height) or null when there is no frame yet or [dst] is too small.
     */
    fun copyFrame(dst: IntArray): Pair<Int, Int>? = lock.withLock {
        val f = front ?: return@withLock null
        if (dst.size < f.width * f.height) return@withLock null
        f.getPixels(dst, 0, f.width, 0, 0, f.width, f.height)
        f.width to f.height
    }

    /** Size of the latest frame (E5-E plans the video from it). */
    fun frameSize(): Pair<Int, Int>? = lock.withLock { front?.let { it.width to it.height } }

    /** E5-E: the game's sample rate (0 before start or without sound). */
    @Volatile var sampleRate: Int = 0
        private set

    /** True while the game is paused (menu, background): a recording pauses with it. */
    val isPaused: Boolean get() = paused

    // ---- work that must run on the core thread (the session is not thread-safe) -------------------
    private class Command(val block: (CoreSession) -> Any?, val done: CompletableDeferred<Any?>)
    private val commands = ConcurrentLinkedQueue<Command>()

    /**
     * Runs [block] on the core thread between frames (also while paused) and returns its result;
     * null if the session is not running (failed or closed).
     */
    @Suppress("UNCHECKED_CAST")
    suspend fun <T> onCore(block: (CoreSession) -> T): T? {
        val c = Command(block, CompletableDeferred())
        lock.withLock {
            if (closing || _state.value is RuntimeState.Failed || _state.value == RuntimeState.Closed) return null
            commands.add(c)
            wake.signalAll()
        }
        return c.done.await() as T?
    }

    private fun drain(session: CoreSession?) {
        while (true) {
            val c = commands.poll() ?: return
            if (session == null || closing) { c.done.complete(null); continue }
            try { c.done.complete(c.block(session)) } catch (e: Throwable) { c.done.completeExceptionally(e) }
        }
    }

    /** Runs on the core thread right after the game is loaded and before the first frame (load SAV / resume point). */
    @Volatile var onLoaded: ((CoreSession) -> Unit)? = null

    /**
     * Called on the core thread with a copy of the save RAM whenever the game changed it (checked at
     * least every [SAV_CHECK_FRAMES] display batches). The core is marked clean right after the copy; the
     * receiver owns writing and retrying.
     */
    @Volatile var onSaveRamChanged: ((ByteArray) -> Unit)? = null

    /** Optional rewind recorder (F-SPD-05), driven on the core thread. */
    @Volatile var rewind: RewindRecorder? = null

    /** Set when a command makes a new picture available without resuming the frame loop. */
    @Volatile var redrawWhilePaused = false

    /** Copies the save RAM if the game changed it (core thread only). */
    fun collectSaveRam(session: CoreSession): ByteArray? {
        if (!session.saveRamDirty()) return null
        val data = session.saveRam() ?: return null
        session.markSaveRamClean()
        return data
    }

    /** The game could not be prepared (e.g. the game file is unreadable): shown like a failed load. */
    fun fail(code: Int) = lock.withLock { if (thread == null) failCore(code) }

    /** Core thread only after start, including load-time rejection before the first frame. */
    internal fun failCore(code: Int) {
        // Close admission before the last drain. No caller can enqueue behind a dead worker.
        lock.withLock {
            if (!closing) _state.value = RuntimeState.Failed(code)
            closing = true
            wake.signalAll()
        }
        drain(null)
    }

    fun start(rom: ByteArray = ByteArray(0)) = startWithLoader { it.loadGame(rom) }

    /** Open on the core thread after acquiring the gate. No FD survives cancellation or a skipped start. */
    internal fun startWithLoader(loader: (NativeCoreSession) -> Int) {
        lock.withLock {
            if (closing || thread != null) return
            val box = java.util.concurrent.atomic.AtomicReference<((NativeCoreSession) -> Int)?>(loader)
            val worker = Thread({ loop(box) }, "ga-core")
            // Publish and start together, so close cannot miss a worker or join an unstarted one.
            thread = worker
            current.set(this)
            try {
                worker.start()
            } catch (_: OutOfMemoryError) {
                thread = null
                current.compareAndSet(this, null)
                failCore(CoreResult.NO_MEMORY)
            }
        }
    }

    fun pause() {
        paused = true
        touch.cancel()
        frameAdvance.cancelPending()
        buttonTaps.clear()
        lock.withLock { wake.signalAll() }
        _state.compareAndSet(RuntimeState.Running, RuntimeState.Paused)
        audio.pause()
    }

    fun resume() {
        lock.withLock { paused = false; wake.signalAll() }
        _state.compareAndSet(RuntimeState.Paused, RuntimeState.Running)
        audio.resume()
    }

    /** Returns true when the core thread really ended (E3-I: a switch goes on only then). */
    fun close(): Boolean {
        val t = lock.withLock {
            closing = true
            paused = false
            wake.signalAll()
            thread
        }
        drain(null)
        try {
            t?.join(2_000)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        val ended = t == null || !t.isAlive
        if (ended) lock.withLock { thread = null }
        // E3-I (F-EMU-07): a core thread that did not end may still use its audio and core; nothing of it is torn down
        // here and it keeps the single-session gate. It is remembered, so no other game starts until it really ends.
        if (!ended) stuck = t
        current.compareAndSet(this, null)
        _state.value = RuntimeState.Closed
        return ended
    }

    /** After a timed-out close, only the background owner may wait for the worker's actual exit. */
    internal fun awaitWorkerExit() {
        val worker = lock.withLock { thread }
        worker?.join()
    }

    private fun loop(rom: java.util.concurrent.atomic.AtomicReference<((NativeCoreSession) -> Int)?>) {
        try {
            runCore(rom)
        } catch (_: OutOfMemoryError) {
            failCore(CoreResult.NO_MEMORY)
        } catch (_: LinkageError) {
            failCore(CoreResult.LOAD_FAILED)
        } catch (_: java.io.IOException) {
            failCore(CoreResult.IO)
        } catch (_: Exception) {
            failCore(CoreResult.BAD_STATE)
        } finally {
            rom.set(null)
            drain(null)
        }
    }

    private fun runCore(rom: java.util.concurrent.atomic.AtomicReference<((NativeCoreSession) -> Int)?>) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
        // Only one core session per process (F-EMU-07): a new game waits here until the previous session
        // has written its saves and closed (it may still be finishing in the background).
        // E3-I: an earlier core thread that never ended (failed release) keeps the gate: this game does not start and
        // says the app must be restarted, instead of waiting for ever. The gate itself is never forced open.
        while (!SESSION_GATE.tryAcquire(200, java.util.concurrent.TimeUnit.MILLISECONDS)) {
            if (closing) return
            if (releaseBlocked) { failCore(RELEASE_BLOCKED); return }
        }
        try { loopGated(rom) } finally { SESSION_GATE.release() }
    }

    private fun loopGated(rom: java.util.concurrent.atomic.AtomicReference<((NativeCoreSession) -> Int)?>) {
        val t0 = System.nanoTime()
        if (closing) return
        val session = try {
            NativeCoreSession.open(descriptor).also { s ->
                val r = try {
                    for ((k, v) in options) s.setOption(k, v)
                    checkNotNull(rom.getAndSet(null)).invoke(s)
                } catch (e: Throwable) {
                    s.close()
                    throw e
                }
                if (r != CoreResult.OK) { s.close(); failCore(r); return }
            }
        } catch (e: CoreOpenException) {
            failCore(e.code); return
        }
        // The worker owns the resources, even when a failed frame or a late close ends the loop.
        try {
            runLoaded(session, t0)
        } finally {
            try { session.close() } finally { audio.stop() }
        }
    }

    internal fun commandSession(session: CoreSession) = object : CoreSession by session {
        private fun jumped(result: Int, afterRestore: Boolean = false): Int {
            if (result == CoreResult.OK) {
                nextFilterTimeline++
                touch.cancel(afterRestore)
                micSamples.clear()
                frameAdvance.cancelPending()
                buttonTaps.clear()
                clock.reset()
                scaledPcm.reset()
                session.clearAudio()
                audio.flush()
                // melonDS doesn't restore the LCD buffers. Reading JNI now would seed the
                // new filter history with the pre-load picture. Wait for a real frame.
                redrawWhilePaused = descriptor.id != "melonds" && (paused || frameAdvance.active)
            } else if (result == CoreResult.BAD_STATE) {
                // A failed native rollback cannot safely supply the next SAV.
                failCore(result)
            }
            return result
        }
        override fun reset(): Int = jumped(session.reset())
        override fun loadState(state: ByteArray): Int =
            jumped(session.loadState(state), afterRestore = descriptor.id == "melonds")
        override fun loadSaveRam(data: ByteArray): Int = session.loadSaveRam(data).also {
            // FC has no alternate SAV format. A refused file must not be overwritten by a fresh cart.
            if (it == CoreResult.NO_MEMORY || it == CoreResult.BAD_STATE ||
                (descriptor.id == "fc" && it != CoreResult.OK)) failCore(it)
        }
        override fun runFrame(input: InputState): Int = session.runFrame(input).also {
            if (it != CoreResult.OK) failCore(it)
            // resetGame explicitly draws its first frame after restoring the battery save.
            else if (descriptor.id == "melonds") redrawWhilePaused = paused || frameAdvance.active
        }
    }

    internal fun bindLoaded(session: CoreSession): CoreSession {
        val command = commandSession(session)
        if (closing) return command
        info = session.info
        capabilities = session.info.capabilities
        if (!closing) onLoaded?.invoke(command)
        return command
    }

    private fun runLoaded(session: NativeCoreSession, t0: Long) {
        val cmdSession = bindLoaded(session)
        if (closing) return
        loadMillis = (System.nanoTime() - t0) / 1_000_000
        val av = session.avInfo()
        screens = av.screens.coerceAtLeast(1)
        _cartSensors.value = if (CoreCapability.MOTION in session.info.capabilities) av.sensors else 0
        sampleRate = av.sampleRate
        audio.start(av.sampleRate)
        // E5-C: the bridge keeps up to 0.5 s of the core's samples for the hand-over after each run (more than 16
        // frames at 60 Hz); without an output nothing is kept.
        val audioCap = av.sampleRate.coerceAtLeast(8_000) / 2
        val pcm = if (audio.wanted) ShortArray(audioCap * 2) else null
        session.audioCapture(pcm != null, audioCap)
        val w = av.width
        val h = av.height
        val pixels = IntArray(w * h)
        front = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        back = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        nominalFps = if (av.fps > 1) av.fps else 60.0
        val period = (1_000_000_000.0 / nominalFps).toLong()
        coreTid = Process.myTid()
        var hint: PowerHintSession? = null
        fun applyPower(m: PowerMode) {
            appliedPriority = m.applyPriority { Process.setThreadPriority(it) }
            if (appliedPriority != m.corePriority) android.util.Log.w("GA-power", "priority ${m.corePriority} refused, using $appliedPriority")
            if (m.performanceHint) {
                if (hint == null) hint = powerHints?.open(coreTid, period)
                hintState = if (hint != null) HintState.ON else HintState.UNAVAILABLE
            } else {
                hint?.close(); hint = null; hintState = HintState.OFF
            }
            pacing.reset()
            appliedPowerMode = m
        }
        lock.withLock {
            if (closing) return
            _state.value = if (paused) RuntimeState.Paused else RuntimeState.Running
        }
        var next = System.nanoTime()
        var windowStart = next
        var windowFrames = 0
        val savPoll = SavPollSchedule(session.info.id == "melonds", next)
        val output = audio as? GameAudio
        val musicOutput = output?.takeIf { pcm != null && session.info.id == "mgba" }
        var lastRate = 100
        var musicActive = false
        fun showFrame() {
            if (session.readFrame(pixels) > 0) {
                val b = back!!
                b.setPixels(pixels, 0, w, 0, 0, w, h)
                lock.withLock {
                    back = front; front = b
                    if (filterTimeline != nextFilterTimeline) filterTimeline = nextFilterTimeline
                }
                _frameNo.value = _frameNo.value + 1
                onFrame?.invoke()
            }
        }
        try {
            applyPower(powerMode)
            while (!closing) {
                drain(cmdSession)
                if (closing) break
                if (paused) {
                    clock.reset()
                    scaledPcm.reset()
                    lock.withLock { while (paused && !closing && commands.isEmpty()) wake.await() }
                    drain(cmdSession)
                    if (closing) break
                    if (redrawWhilePaused) { redrawWhilePaused = false; showFrame() }
                    next = System.nanoTime(); windowStart = next; windowFrames = 0
                    continue
                }
                val pm = powerMode
                if (pm !== appliedPowerMode) applyPower(pm)
                val workStart = System.nanoTime()
                val loopStart = if (PerfProbe.active) workStart else 0L
                val manual = frameAdvance.active
                if (manual && redrawWhilePaused) { redrawWhilePaused = false; showFrame() }
                val rate = if (manual) 0 else speedPercent
                val enteringManual = manual && lastRate != 0
                if (enteringManual) { scaledPcm.reset(); clock.reset() }
                lastRate = rate
                if (manual && !enteringManual && frameAdvance.waiting) {
                    // Sleep between requests, but still drain save/load/close commands and redraw their results.
                    lock.withLock {
                        while (frameAdvance.waiting && !paused && !closing && commands.isEmpty()) wake.await()
                    }
                    next = System.nanoTime(); windowStart = next; windowFrames = 0
                    continue
                }
                val n = if (manual) { if (frameAdvance.consume()) 1 else 0 } else clock.batch(rate)
                val fractional = rate % 100 != 0
                // Drain the normal mix first so an unrecognized track can fall back in this very batch.
                // Continue the independent clock after a speed change, including a return to 1x.
                val musicWanted = !manual && !fractional && musicOutput != null && musicOutput.normalAudio && musicOutput.gbaMusic &&
                    audio.wanted && (n > 1 || musicActive)
                if (!musicWanted && musicActive) session.setOption("gba.musicBatch", "stop")
                val captureMusic = musicWanted && session.setOption("gba.musicBatch", batchSizes[n]) == CoreResult.OK
                if (n > 0 && !runFrames(session, n)) return
                if (pcm != null) {
                    val k = if (n > 0) session.readAudio(pcm).coerceAtLeast(0) else 0
                    musicActive = captureMusic && session.setOption("gba.musicBatch", "mix") == CoreResult.OK
                    val mixed = if (musicActive) session.readAudio(pcm) else 0
                    if (audio.wanted && !manual) {
                        if (fractional) {
                            val mode = when {
                                rate < 100 -> if (muteSlow) SpeedPcm.Mode.MUTE else SpeedPcm.Mode.RESAMPLE
                                output?.normalAudio == true -> SpeedPcm.Mode.KEEP_PITCH
                                output != null && rate >= output.quietAt * 100 -> SpeedPcm.Mode.MUTE
                                else -> SpeedPcm.Mode.RESAMPLE
                            }
                            val length = scaledPcm.tick(pcm, k, rate, clock.credit, mode)
                            if (length > 0) audio.feed(scaledPcm.pcm, length, 1)
                        } else if (mixed > 0 || k > 0) {
                            val length = if (mixed > 0) mixed else k
                            scaledPcm.normal(pcm, length)
                            audio.feed(pcm, length, if (mixed > 0) 1 else n)
                        }
                    }
                    audioBridgeDropped = session.audioDropped()
                }
                if (n > 0) showFrame()
                if (enteringManual || (manual && n > 0) || (!manual && savPoll.due(workStart, n))) {
                    onSaveRamChanged?.let { cb ->
                        collectSaveRam(session)?.let { bytes ->
                            cb(bytes)
                            savPoll.captured(workStart)
                        }
                    }
                }
                if (n > 0) rewind?.tick(session)
                if (loopStart != 0L) PerfProbe.onCoreLoop(System.nanoTime() - loopStart)
                if (n > 0) windowFrames++
                val now = System.nanoTime()
                if (now - windowStart >= 1_000_000_000L) {
                    measuredFps = windowFrames * 1e9 / (now - windowStart); windowStart = now; windowFrames = 0
                }
                hint?.let { it.report(System.nanoTime() - workStart); hintReports++ }
                next += period
                val sleep = next - System.nanoTime()
                if (sleep > 0) {
                    // E5-B: performance mode sleeps to [PowerMode.spinNanos] before the frame's time and yields the rest
                    val s = sleep - pm.spinNanos
                    if (s > 0) Thread.sleep(s / 1_000_000, (s % 1_000_000).toInt())
                    if (pm.spinNanos > 0) while (System.nanoTime() < next && !closing) Thread.yield()
                    pacing.record(System.nanoTime() - next)
                } else if (sleep < -period * 4) next = System.nanoTime()
            }
        } finally {
            hint?.close(); hint = null; hintState = HintState.OFF
        }
    }

    /** Publish a batch only if every frame completed, including at fast-forward speeds. */
    internal fun runFrames(session: CoreSession, n: Int): Boolean {
        if (closing) return false
        // showFrame consumes only the last pair of screens. Older adapters can still send every frame.
        if (descriptor.id == "melonds" && n in 2..16) session.setOption("nds.videoBatch", batchSizes[n])
        micSamples.deliver(session)
        val pen = touch.takeIf { descriptor.id == "melonds" }
        val held: Int
        val taps: Int
        var tm: Int
        synchronized(buttonTaps) {
            held = buttons.get()
            tm = turbo.get()
            taps = buttonTaps.take()
        }
        var steady = withMotion(held or taps)
        repeat(n) { frame ->
            // The two LCDs can share a presentation batch, but the DS reads both
            // keys and pen every guest frame. Consume buffered slow taps only once.
            if (pen != null && frame > 0) {
                steady = withMotion(buttons.get())
                tm = turbo.get()
            } else if (frame == 1 && taps != 0) {
                // A slow tap belongs to one frame even if the next batch is fast-forwarded.
                steady = withMotion(held)
            }
            val t = pen?.sample()
            val b = frameButtons(steady, tm)
            TurboProbe.record(b)
            val result = session.runFrame(InputState(buttons = b, touchX = t?.x ?: 0, touchY = t?.y ?: 0, touchDown = t?.down == true, micBlow = micBlow, lidClosed = lidClosed,
                motion = if (_cartSensors.value != 0) cartMotion else null))
            if (result != CoreResult.OK) {
                failCore(result)
                return false
            }
            framesRun++
            if (session.takeRumble()) cartridgePulses.tryEmit(Unit)
        }
        return true
    }

    companion object {
        const val DIRS = xyz.goosegba.arc.engine.api.Buttons.UP or xyz.goosegba.arc.engine.api.Buttons.DOWN or xyz.goosegba.arc.engine.api.Buttons.LEFT or xyz.goosegba.arc.engine.api.Buttons.RIGHT
        const val SAV_CHECK_FRAMES = 30

        /** The running session (only one exists, F-EMU-07). Read by device tests to observe the core; not used by the UI. */
        private val current = java.util.concurrent.atomic.AtomicReference<GameRuntime?>()
        val active: GameRuntime? get() = current.get()
        private val SESSION_GATE = java.util.concurrent.Semaphore(1, true)

        /** [RuntimeState.Failed] code: an earlier core never ended, so this game cannot start until the app restarts. */
        const val RELEASE_BLOCKED = -97
        @Volatile private var stuck: Thread? = null
        @Volatile private var probeHeld = false

        /** True while a closed core's thread is still alive (E3-I): no other game may start (F-EMU-07). */
        val releaseBlocked: Boolean get() = probeHeld || stuck?.isAlive == true

        /**
         * Device tests only (GameSwitchProbe.failRelease): stands for a core thread that does not end, by really holding
         * the single-session gate, so the protection of the next start is proven. Released by the test's cleanup.
         */
        fun probeHoldGate(hold: Boolean) = synchronized(this) {
            if (hold && !probeHeld) { SESSION_GATE.acquireUninterruptibly(); probeHeld = true }
            else if (!hold && probeHeld) { probeHeld = false; SESSION_GATE.release() }
        }
    }
}

/**
 * A slow or fast-forwarded DS frame can take much longer than one display interval. Poll after
 * six emulated frames or 100 ms, whichever comes first. Coalesce continuous page writes into
 * at most one snapshot per 250 ms, retaining the original 30-batch ceiling. Explicit lifecycle
 * flushes bypass this schedule entirely. Other cores keep their original dirty-check cadence.
 */
internal class SavPollSchedule(private val nds: Boolean, startNanos: Long) {
    private var batches = 0
    private var frames = 0
    private var lastPoll = startNanos
    private var coalescing = false

    fun due(nowNanos: Long, speed: Int): Boolean {
        batches++
        frames += speed
        if (batches < GameRuntime.SAV_CHECK_FRAMES) {
            if (!nds) return false
            val elapsed = nowNanos - lastPoll
            if (coalescing) {
                if (elapsed < 250_000_000L) return false
            } else if (frames < 6 && elapsed < 100_000_000L) return false
        }
        batches = 0
        frames = 0
        coalescing = false
        lastPoll = nowNanos
        return true
    }

    fun captured(nowNanos: Long) {
        coalescing = true
        lastPoll = nowNanos
    }
}

/**
 * Rewind recorder (F-SPD-05): keeps core snapshots in a [RewindBuffer] at the policy's interval.
 * Lives on the core thread only. Proves the mechanism with MockCore; real games need an approved core.
 *
 * D-133 round 2: a snapshot of at least [StateContainer.COMPRESS_FROM] bytes (NDS, ~19.2 MB) is deflated on one
 * low-priority packer thread and kept deflated; while one is still being packed the next tick is skipped, so at most
 * one raw large snapshot is alive besides the buffer. [lastSnapshotBytes] is what one snapshot takes in the buffer
 * (deflated size for packed ones), so the "回溯评估" estimate stays right. A rewind or [clear] makes a snapshot still
 * being packed stale (generation check), so it can never come back as "newer" history.
 */
class RewindRecorder(val policy: RewindPolicy, private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }) {
    val buffer = RewindBuffer(policy.budgetBytes)
    private var last = 0L
    @Volatile var lastSnapshotBytes = 0
        private set
    /** Large snapshots skipped because the previous one was still being packed (diagnostics). */
    @Volatile var skippedWhilePacking = 0
        private set
    private val packing = java.util.concurrent.atomic.AtomicBoolean(false)
    private val generation = java.util.concurrent.atomic.AtomicInteger(0)
    private val packer by lazy {
        java.util.concurrent.ThreadPoolExecutor(0, 1, 2, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue()) { r ->
            Thread(r, "ga-rewind-pack").apply { isDaemon = true; priority = Thread.MIN_PRIORITY + 1 }
        }
    }

    fun tick(session: CoreSession) {
        val now = clock()
        if (now - last < policy.intervalMillis) return
        last = now
        if (packing.get()) { skippedWhilePacking++; return }
        val t = System.nanoTime()
        val snap = session.saveState() ?: return
        policy.recordCost(System.nanoTime() - t)
        if (snap.size < StateContainer.COMPRESS_FROM) {
            lastSnapshotBytes = snap.size
            buffer.push(now, snap)
            return
        }
        val gen = generation.get()
        packing.set(true)
        try {
            packer.execute {
                try {
                    val packed = StateContainer.deflate(snap)
                    synchronized(buffer) {
                        if (generation.get() == gen) {
                            lastSnapshotBytes = packed.size
                            buffer.pushPacked(now, packed, snap.size)
                        }
                    }
                } finally { packing.set(false) }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            packing.set(false)
        }
    }

    /** Goes back [seconds]; loads the snapshot into [session]. */
    fun rewind(session: CoreSession, seconds: Int): RewindBuffer.Result = synchronized(buffer) {
        val result = buffer.rewind(seconds * 1000L, now = clock()) { session.loadState(it) == CoreResult.OK }
        if (result is RewindBuffer.Result.Ok) {
            generation.incrementAndGet()
            last = clock()
        }
        result
    }

    fun clear() = synchronized(buffer) { generation.incrementAndGet(); buffer.clear() }
}

/**
 * Device tests only: extra MockCore options for the next game started (e.g. "mock.scene" = "1", the E4-B ambient scene
 * pictures). Empty in normal use; MockCore is a development core and runs no game.
 */
object MockTestOptions { @Volatile var extra: Map<String, String> = emptyMap() }
