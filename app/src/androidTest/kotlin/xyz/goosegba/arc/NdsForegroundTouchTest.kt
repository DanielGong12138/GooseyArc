// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.content.res.Configuration
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import xyz.goosegba.arc.core.designsystem.GooseyArcTheme
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.RomDigest
import xyz.goosegba.arc.engine.api.MemoryRegion
import xyz.goosegba.arc.feature.game.DisplayConfig
import xyz.goosegba.arc.feature.game.DisplayFit
import xyz.goosegba.arc.feature.game.AutoPauseConfig
import xyz.goosegba.arc.feature.game.LayoutFamily
import xyz.goosegba.arc.feature.game.ResumeMode
import xyz.goosegba.arc.feature.game.resolveSlots
import xyz.goosegba.arc.feature.game.DualScreenView
import xyz.goosegba.arc.feature.game.GameLaunch
import xyz.goosegba.arc.feature.game.GameRuntime
import xyz.goosegba.arc.feature.game.GameScreen
import xyz.goosegba.arc.feature.game.NdsLayoutKind
import xyz.goosegba.arc.feature.game.NdsScreen
import xyz.goosegba.arc.feature.game.NdsScreens
import xyz.goosegba.arc.feature.game.NormScreen
import xyz.goosegba.arc.feature.game.PadKey
import xyz.goosegba.arc.feature.game.PadTestHook
import xyz.goosegba.arc.feature.game.RuntimeState
import xyz.goosegba.arc.feature.game.ScreenRect
import xyz.goosegba.arc.feature.saves.SaveWriteGate
import xyz.goosegba.arc.feature.saves.gameData
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.abs

/**
 * Foreground window -> GameScreen -> VirtualPad -> melonDS -> ARM7 SPI -> ARM9 mailbox.
 * Run the class alone on an isolated debug install with GaTestRunner, once per orientation.
 * The existing generateNdsTestRoms task builds the self-authored tools/make_nds_test_rom.py.
 */
@RunWith(AndroidJUnit4::class)
class NdsForegroundTouchTest {
    private val instr get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var display: Map<Boolean, DisplayConfig>
    private enum class Layout { DEFAULT, SWAPPED, SMALL_LOWER, CUSTOM }
    private enum class Input(val tool: Int, val source: Int) {
        FINGER(MotionEvent.TOOL_TYPE_FINGER, InputDevice.SOURCE_TOUCHSCREEN),
        STYLUS(MotionEvent.TOOL_TYPE_STYLUS, InputDevice.SOURCE_STYLUS),
        MOUSE(MotionEvent.TOOL_TYPE_MOUSE, InputDevice.SOURCE_MOUSE),
    }

    @Test fun defaultStroke() = exercise(Layout.DEFAULT)
    @Test fun swappedLargeSmallStroke() = exercise(Layout.SWAPPED)
    @Test fun customScaledStroke() = exercise(Layout.CUSTOM)
    @Test fun holdVirtualAWhileDrawing() = exercise(Layout.DEFAULT, withA = true)
    @Test fun stylusStroke() = exercise(Layout.DEFAULT, Input.STYLUS)
    @Test fun primaryMouseStroke() = exercise(Layout.DEFAULT, Input.MOUSE)

    @Test fun swapDuringGame() = exercise(Layout.SWAPPED, liveSwap = true)
    @Test fun backgroundWhileDrawing() = exercise(Layout.DEFAULT, background = true)
    @Test fun cancelPenAndVirtualA() = exercise(Layout.DEFAULT, withA = true, interrupt = Interrupt.CANCEL)
    @Test fun windowFocusLossDuringPenAndA() = exercise(Layout.DEFAULT, withA = true, interrupt = Interrupt.FOCUS)

    private enum class Interrupt { CANCEL, FOCUS }

    private fun exercise(
        layout: Layout, input: Input = Input.FINGER, withA: Boolean = false,
        liveSwap: Boolean = false, background: Boolean = false,
        interrupt: Interrupt? = null,
    ) {
        val ctx = instr.targetContext
        assumeTrue(BuildConfig.DEBUG && BuildConfig.BUILD_TYPE == "debug" && ctx.packageName == "xyz.goosegba.arc.debug")
        check(!System.getProperty("gooseyarc.storageRun").isNullOrBlank()) { "GaTestRunner isolated storage required" }
        check(GameRuntime.active == null) { "Another game is running" }
        val container = (ctx.applicationContext as GooseyArcApp).container
        val rom = instr.context.assets.open("ga-test-nds.nds").use { it.readBytes() }
        // Randomise unused padding only. GameScreen verifies the actual digest on load.
        val nonce = UUID.randomUUID()
        val used = ByteBuffer.wrap(rom).order(ByteOrder.LITTLE_ENDIAN).getInt(0x80)
        check(used in 0x4000..rom.size - 16 && rom.takeLast(16).all { it == 0.toByte() })
        ByteBuffer.wrap(rom, rom.size - 16, 16).putLong(nonce.mostSignificantBits).putLong(nonce.leastSignificantBits)
        val id = RomDigest.read(ByteBuffer.wrap(rom), Platform.NDS).full
        val data = gameData(ctx, id)
        check(data.dir.mkdirs()) { "Refusing to reuse an existing save directory" }
        val file = File.createTempFile("nds-pen-", ".nds", ctx.cacheDir).apply { writeBytes(rom) }
        val launch = GameLaunch(id, "NDS Pen", Platform.NDS, file.path, skipResume = true, romBytes = file.length())
        for (land in listOf(false, true)) {
            when (layout) {
                Layout.DEFAULT -> Unit
                Layout.SMALL_LOWER, Layout.SWAPPED -> {
                    val kind = NdsLayoutKind.BIG_SMALL
                    data.prefs.set(NdsScreens.kindKey(land), kind.name)
                    data.prefs.set(NdsScreens.swapKey(land, kind), (layout == Layout.SWAPPED).toString())
                }
                Layout.CUSTOM -> {
                    val kind = NdsLayoutKind.STACKED
                    data.prefs.set(NdsScreens.kindKey(land), kind.name)
                    data.prefs.set(NdsScreens.posKey(land, kind, NdsScreen.BOTTOM), custom(land).encode())
                }
            }
        }
        val settings = container.settings
        display = runBlocking {
            listOf(false, true).associateWith {
                DisplayConfig.fromJson(settings.text(DisplayConfig.key(LayoutFamily.NDS, it)).first())
            }
        }
        val savedPause = if (background) runBlocking { settings.text(AutoPauseConfig.KEY).first() } else null
        try {
            // Only the debug app has this setting changed. Restore its exact previous value in finally.
            if (background) runBlocking {
                settings.setText(AutoPauseConfig.KEY, AutoPauseConfig(resume = ResumeMode.AUTO).toJson())
            }
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                lateinit var host: ComponentActivity
                scenario.onActivity { activity ->
                    host = activity
                    activity.enableEdgeToEdge()
                    WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
                        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                        hide(WindowInsetsCompat.Type.systemBars())
                    }
                    activity.setContent {
                        GooseyArcTheme {
                            GameScreen(launch, container.settings, container.layouts, {}, { activity.finish() }, cores = container.cores)
                        }
                    }
                }
                try {
                    val rt = runningCore()
                    if (interrupt != null) interruptBoth(host, rt, interrupt)
                    // A fresh DOWN must still draw, hold A concurrently, and release both after recovery.
                    stroke(host, rt, layout, input, withA)
                    if (liveSwap) swapAndDraw(host, rt)
                    if (background) {
                        val held = holdInWindow(host, rt)
                        try {
                            scenario.moveToState(Lifecycle.State.CREATED)
                            runBlocking { withTimeout(5_000) { while (!rt.isPaused) delay(20) } }
                            // Ignore held frames produced between the last observation and ON_STOP.
                            val stopped = checkNotNull(read(rt)).frame
                            check(stopped >= held.frame)
                            scenario.moveToState(Lifecycle.State.RESUMED)
                            val original = host
                            scenario.onActivity { host = it }
                            check(original === host) { "Test Activity was recreated during backgrounding" }
                            check(runningCore() === rt) { "Game restarted instead of resuming" }
                            ready(host, layout)
                            stable(rt, stopped, null)
                        } finally {
                            held.cancel()
                        }
                        stroke(host, rt, layout, input, withA)
                    }
                } finally {
                    // Dispose the game before ActivityScenario waits for an idle main thread.
                    instr.runOnMainSync { if (!host.isDestroyed) host.setContentView(View(host)) }
                }
            }
        } finally {
            runBlocking {
                if (background) settings.setText(AutoPauseConfig.KEY, savedPause)
                withTimeout(10_000) { SaveWriteGate.await(id) }
            }
        }
    }

    private fun custom(land: Boolean) = NormScreen(.48f, .62f, if (land) .27f else .60f)

    private fun View.findDisplay(): DualScreenView? {
        if (this is DualScreenView) return this
        if (this is ViewGroup) for (i in 0 until childCount) getChildAt(i).findDisplay()?.let { return it }
        return null
    }

    private fun runningCore(): GameRuntime = runBlocking {
        withTimeout(20_000) {
            while (GameRuntime.active?.state?.value != RuntimeState.Running) delay(25)
            checkNotNull(GameRuntime.active).also {
                check(it.info?.id == "melonds" && it.info?.isTestCore == false)
            }
        }
    }

    private data class Targets(
        val lcd: ScreenRect, val upper: ScreenRect, val a: Pair<Float, Float>?, val swap: Pair<Float, Float>?,
    )

    private fun ready(host: ComponentActivity, layout: Layout): Targets {
        val until = SystemClock.uptimeMillis() + 5_000
        var last: Targets? = null
        do {
            val target = screen(host, layout)
            if (target != null && target == last) return target
            last = target
            SystemClock.sleep(32)
        } while (SystemClock.uptimeMillis() < until)
        error("No stable focused $layout lower LCD")
    }

    // Use actual renderer bounds, including insets. Never duplicate the production coordinate transform.
    private fun screen(host: ComponentActivity, layout: Layout): Targets? {
        var result: Targets? = null
        instr.runOnMainSync {
            val v = host.window.decorView.findDisplay() ?: return@runOnMainSync
            if (!v.isShown || !v.hasWindowFocus() || !v.drawFrames || v.width == 0) return@runOnMainSync
            val r = v.bottom ?: return@runOnMainSync
            val top = v.top ?: return@runOnMainSync
            val land = host.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val valid = when (layout) {
                Layout.DEFAULT -> if (land) r.cx > top.cx else r.cy > top.cy
                Layout.SWAPPED -> r.width > top.width
                Layout.SMALL_LOWER -> r.width < top.width
                Layout.CUSTOM -> {
                    val config = display.getValue(land)
                    val area = NdsScreens.fromNorm(custom(land), v.width.toFloat(), v.height.toFloat())
                    val expected = checkNotNull(DisplayFit.ndsRects(mapOf(NdsScreen.BOTTOM to area),
                        config.scale, config.maxMultiple)[NdsScreen.BOTTOM])
                    abs(r.width - expected.width) <= 1f && abs(r.height - expected.height) <= 1f &&
                        abs(r.cx - expected.cx) <= 1f && abs(r.cy - expected.cy) <= 1f
                }
            }
            if (!valid) return@runOnMainSync
            val origin = IntArray(2)
            v.getLocationOnScreen(origin)
            val pad = PadTestHook.shown ?: return@runOnMainSync
            val keys = resolveSlots(pad, LayoutFamily.NDS, land, v.width.toFloat(), v.height.toFloat(),
                v.resources.displayMetrics.density, 1f)
            fun key(k: PadKey) = keys.firstOrNull { it.key == k }?.center?.let { (origin[0] + it.x) to (origin[1] + it.y) }
            fun absRect(b: ScreenRect) = b.copy(left = b.left + origin[0], top = b.top + origin[1])
            result = Targets(absRect(r), absRect(top), key(PadKey.A), key(PadKey.SWAP))
        }
        return result
    }

    private data class Sample(val frame: Int, val keys: Int, val pen: Int, val tx: Int, val ty: Int)

    // The game publishes this block at 0x02200100 after sampling EXTKEYIN and the touch ADC.
    private fun read(rt: GameRuntime): Sample? = runBlocking {
        val bytes = withTimeout(2_000) { rt.onCore { it.readMemory(MemoryRegion.WORK_RAM, 0x200100, 40) } }
        val b = ByteBuffer.wrap(checkNotNull(bytes)).order(ByteOrder.LITTLE_ENDIAN)
        if (b.getInt(0) != 0x39544147) null else Sample(b.getInt(4), b.getInt(8), b.getInt(28), b.getInt(32), b.getInt(36))
    }

    private fun Sample.matches(point: Pair<Int, Int>?, pressedA: Boolean, tolerance: Int) =
        keys == (if (pressedA) 1 else 0) && if (point == null) pen == 0 else pen == 1 &&
            abs(tx - 16 * point.first) <= tolerance && abs(ty - 16 * point.second) <= tolerance

    // Check every observed new sample, even while waiting for a moved pen to reach its new position.
    // The ARM9 mailbox contains the latest frame, so gaps in observations do not count as measurements.
    private fun expect(
        rt: GameRuntime, after: Int, point: Pair<Int, Int>?, a: Boolean = false,
        held: Boolean = false, tolerance: Int = 0,
    ): Int {
        val until = SystemClock.uptimeMillis() + 4_000
        var s: Sample?
        do {
            s = read(rt)
            if (s != null && s.frame > after) {
                check(!held || s.pen == 1) { "Unexpected lift during stroke at $s" }
                if (s.matches(point, a, tolerance)) {
                    Log.i("GA-nds-pen", "ARM9 expected=$point observed=$s")
                    return s.frame
                }
            }
            SystemClock.sleep(8)
        } while (SystemClock.uptimeMillis() < until)
        error("ARM9 expected=$point A=$a after frame $after, last=$s")
    }

    private fun stable(rt: GameRuntime, after: Int, point: Pair<Int, Int>?, tolerance: Int = 0): Int {
        val until = SystemClock.uptimeMillis() + 4_000
        var frame = after
        var count = 0
        do {
            val s = read(rt)
            if (s != null && s.frame > frame) {
                check(s.matches(point, false, tolerance)) { "Unstable input, expected $point at $s" }
                frame = s.frame
                if (++count >= 4 && frame - after >= 6) return frame
            }
            SystemClock.sleep(8)
        } while (SystemClock.uptimeMillis() < until)
        error("Only $count fresh samples after $after")
    }

    private data class Held(val frame: Int, val moveAfterFocus: () -> Int, val cancel: () -> Unit)

    // Dispatch to this window only. Never leave an injected system finger on a different app.
    private fun holdInWindow(host: ComponentActivity, rt: GameRuntime, withA: Boolean = false): Held {
        val targets = ready(host, Layout.DEFAULT)
        val lcd = targets.lcd
        val start = SystemClock.uptimeMillis()
        var count = 1
        fun send(action: Int) = instr.runOnMainSync {
            if (host.isDestroyed && action == MotionEvent.ACTION_CANCEL) return@runOnMainSync
            check(!host.isDestroyed)
            val offset = IntArray(2)
            host.window.decorView.getLocationOnScreen(offset)
            val props = Array(count) { i -> MotionEvent.PointerProperties().apply {
                id = i; toolType = MotionEvent.TOOL_TYPE_FINGER
            } }
            val coords = Array(count) { i -> MotionEvent.PointerCoords().apply {
                x = (if (i == 0) lcd.left + 104.5f * lcd.width / 256 else checkNotNull(targets.a).first) - offset[0]
                y = (if (i == 0) lcd.top + 78.5f * lcd.height / 192 else checkNotNull(targets.a).second) - offset[1]
                if (action == MotionEvent.ACTION_MOVE) {
                    // Change both positions so neither MOVE can be coalesced as stationary.
                    // Keep the second finger well inside the original virtual A.
                    x += if (i == 0) 12f * lcd.width / 256 else 1f
                }
                pressure = if (action == MotionEvent.ACTION_CANCEL) 0f else 1f
                size = 1f
            } }
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, count, props, coords,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try {
                val handled = host.dispatchTouchEvent(event)
                check(action != MotionEvent.ACTION_MOVE || handled) { "Window dropped the stale MOVE before dispatch" }
            } finally { event.recycle() }
        }
        val before = expect(rt, 20, null)
        send(MotionEvent.ACTION_DOWN)
        try {
            val pen = expect(rt, before, 104 to 78)
            if (withA) {
                checkNotNull(targets.a)
                count = 2
                send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT))
            }
            val frame = if (withA) expect(rt, pen, 104 to 78, a = true, held = true) else pen
            return Held(frame, moveAfterFocus = {
                check(ready(host, Layout.DEFAULT) == targets) { "Focus recovery changed the original touch targets" }
                val beforeMove = checkNotNull(read(rt))
                check(beforeMove.keys == 0 && beforeMove.pen == 0) { "Input revived on focus gain: $beforeMove" }
                // Same downTime, pointer count and IDs. No new DOWN and no intervening explicit CANCEL.
                send(MotionEvent.ACTION_MOVE)
                beforeMove.frame
            }) { send(MotionEvent.ACTION_CANCEL) }
        } catch (failure: Throwable) {
            send(MotionEvent.ACTION_CANCEL)
            throw failure
        }
    }

    private fun interruptBoth(host: ComponentActivity, rt: GameRuntime, interrupt: Interrupt) {
        val held = holdInWindow(host, rt, withA = true)
        if (interrupt == Interrupt.CANCEL) {
            held.cancel()
            stable(rt, expect(rt, held.frame, null), null)
            return
        }
        // A dialog in our test Activity takes focus without pausing or stopping it.
        // Observe the guest before sending any explicit CANCEL to the original window.
        var dialog: android.app.Dialog? = null
        val neutralFrame: Int
        try {
            instr.runOnMainSync {
                dialog = android.app.Dialog(host).apply { setContentView(View(host)); show() }
            }
            runBlocking {
                withTimeout(5_000) {
                    var focused = true
                    while (focused) {
                        instr.runOnMainSync {
                            check(host.lifecycle.currentState == Lifecycle.State.RESUMED)
                            focused = host.window.decorView.hasWindowFocus()
                        }
                        if (focused) delay(16)
                    }
                }
            }
            stable(rt, expect(rt, held.frame, null), null)
            instr.runOnMainSync {
                check(!host.window.decorView.hasWindowFocus() && host.lifecycle.currentState == Lifecycle.State.RESUMED)
                dialog?.dismiss()
                dialog = null
            }
            // Do not wait for an unexpected press to clear. Fail on the first observed dirty frame.
            neutralFrame = stable(rt, held.moveAfterFocus(), null)
            Log.i("GA-nds-pen", "ARM9 neutral after old two-finger MOVE through frame $neutralFrame")
        } finally {
            instr.runOnMainSync { dialog?.dismiss() }
            held.cancel()
        }
        stable(rt, neutralFrame, null)
    }

    private fun swapAndDraw(host: ComponentActivity, rt: GameRuntime) {
        val before = ready(host, Layout.SWAPPED)
        val swap = checkNotNull(before.swap) { "No swap button in large/small layout" }
        fun press(x: Float, y: Float, held: () -> Unit = {}) {
            val start = SystemClock.uptimeMillis()
            fun send(action: Int) {
                check(host.hasWindowFocus()) { "Lost the isolated test window" }
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { instr.sendPointerSync(event) } finally { event.recycle() }
            }
            send(MotionEvent.ACTION_DOWN)
            try { held() } finally { send(MotionEvent.ACTION_UP) }
        }
        press(swap.first, swap.second)
        val after = ready(host, Layout.SMALL_LOWER)
        check(after.upper.contains(before.lcd.cx, before.lcd.cy) && !after.lcd.contains(before.lcd.cx, before.lcd.cy))
        val frame = expect(rt, 20, null)
        press(before.lcd.cx, before.lcd.cy) { stable(rt, frame, null) }
        stroke(host, rt, Layout.SMALL_LOWER, Input.STYLUS, false)
    }

    private fun stroke(host: ComponentActivity, rt: GameRuntime, layout: Layout, input: Input, withA: Boolean) {
        var frame = expect(rt, 20, null)
        val targets = ready(host, layout)
        val tolerance = if (input == Input.FINGER) 16 else 0
        val lcd = targets.lcd
        if (withA) checkNotNull(targets.a) { "Missing virtual A" }
        val start = SystemClock.uptimeMillis()
        var point = 104 to 78
        fun send(action: Int, second: Boolean = false) {
            check(screen(host, layout) == targets) { "Window or layout changed during stroke" }
            val n = if (second) 2 else 1
            val props = Array(n) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = input.tool } }
            val coords = Array(n) { i ->
                MotionEvent.PointerCoords().apply {
                    x = if (i == 0) lcd.left + (point.first + .5f) * lcd.width / 256 else targets.a!!.first
                    y = if (i == 0) lcd.top + (point.second + .5f) * lcd.height / 192 else targets.a!!.second
                    pressure = if (action == MotionEvent.ACTION_UP || i == 1 && action == MotionEvent.ACTION_POINTER_UP) 0f else 1f
                    size = 1f
                }
            }
            val index = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) 1 else 0
            val button = if (input == Input.MOUSE && action != MotionEvent.ACTION_UP) MotionEvent.BUTTON_PRIMARY else 0
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                n, props, coords, 0, button, 1f, 1f, 0, 0, input.source, 0)
            try { instr.sendPointerSync(event) } finally { event.recycle() }
        }
        Log.i("GA-nds-pen", "layout=$layout input=$input withA=$withA targets=$targets")
        send(MotionEvent.ACTION_DOWN)
        var released = false
        try {
            frame = expect(rt, frame, point, tolerance = tolerance)
            frame = stable(rt, frame, point, tolerance)
            if (withA) {
                send(MotionEvent.ACTION_POINTER_DOWN, true)
                frame = expect(rt, frame, point, true, held = true, tolerance = tolerance)
            }
            for (step in 1..8) {
                point = 104 + step * 6 to 78 + step * 4
                send(MotionEvent.ACTION_MOVE, withA)
                frame = expect(rt, frame, point, withA, held = true, tolerance = tolerance)
            }
            if (withA) {
                send(MotionEvent.ACTION_POINTER_UP, true)
                frame = expect(rt, frame, point, held = true, tolerance = tolerance)
            }
            send(MotionEvent.ACTION_UP)
            released = true
        } finally {
            if (!released && screen(host, layout) == targets) send(MotionEvent.ACTION_CANCEL)
        }
        frame = expect(rt, frame, null)
        stable(rt, frame, null)
    }
}
