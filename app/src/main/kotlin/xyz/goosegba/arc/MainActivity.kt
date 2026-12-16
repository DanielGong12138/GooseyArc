// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.designsystem.GooseyArcTheme
import xyz.goosegba.arc.core.model.SettingKeys

class MainActivity : AppCompatActivity() {
    // Batch 6: controllers (INPUT_SPEC §6). Key / joystick events go to the game screen's handler first;
    // a removed or changed device releases its keys at once.
    private val deviceListener = object : android.hardware.input.InputManager.InputDeviceListener {
        // E3-D: the hub also keeps which physical controllers are connected (auto pause when the last one goes).
        override fun onInputDeviceAdded(deviceId: Int) { padLog("added", deviceId); if (hub.isPad(android.view.InputDevice.getDevice(deviceId))) hub.padAdded(deviceId) }
        override fun onInputDeviceRemoved(deviceId: Int) { padLog("removed", deviceId); hub.onDeviceGone(deviceId); hub.padRemoved(deviceId) }
        override fun onInputDeviceChanged(deviceId: Int) {
            padLog("changed", deviceId)
            val stillPad = hub.isPad(android.view.InputDevice.getDevice(deviceId))
            hub.onDeviceGone(deviceId, keepPort = stillPad)
            if (stillPad) hub.padAdded(deviceId) else hub.padRemoved(deviceId)
        }
    }
    private val hub = xyz.goosegba.arc.core.datastore.GamepadHub

    /** E3-J: debug builds log every input-device event (MuMu's short-lived "controller"); release builds log nothing. */
    private fun padLog(what: String, id: Int) {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val d = android.view.InputDevice.getDevice(id)
        android.util.Log.i("GA-pad", "$what id=$id name=${d?.name} sources=0x${Integer.toHexString(d?.sources ?: 0)} virtual=${d?.isVirtual} " +
            "vendor=${d?.vendorId} product=${d?.productId} pad=${hub.isPad(d)}")
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
        xyz.goosegba.arc.core.datastore.GamepadHub.onKey(event) || super.dispatchKeyEvent(event)

    override fun dispatchGenericMotionEvent(ev: android.view.MotionEvent): Boolean =
        xyz.goosegba.arc.core.datastore.GamepadHub.onMotion(ev) || super.dispatchGenericMotionEvent(ev)

    // E0-S: leaving the app gives pending public copies a moment; whatever is left stays in the journal for the next start.
    override fun onStop() {
        super.onStop()
        Thread({ runCatching { xyz.goosegba.arc.core.data.storage.StorageHub.flush(3_000) } }, "GaStorageFlush").start()
        // X-GPQ-03: this single activity is the whole UI, so its stop (not a rotation) means the UI is hidden. The
        // system's onTrimMemory(UI_HIDDEN) is not guaranteed (it did not arrive in run gpq-mem-optimized-a16-12100814),
        // so the same release runs here too; repeating it is harmless (caches are already empty, layers rebuild on draw).
        if (!isChangingConfigurations) {
            xyz.goosegba.arc.core.designsystem.ImageMemory.onTrim(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            android.util.Log.i("GA-mem", "stop -> release, after=" + xyz.goosegba.arc.core.designsystem.ImageMemory.describe())
        }
    }

    override fun onDestroy() {
        getSystemService(android.hardware.input.InputManager::class.java)?.unregisterInputDeviceListener(deviceListener)
        super.onDestroy()
    }

    private val orientation = OrientationGate(this)

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        orientation.save(outState)
    }

    // S-5: the orientation the Activity was last in (for counting real rotations).
    private var lastLandscape: Boolean? = null

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val l = newConfig.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        if (lastLandscape != null && lastLandscape != l) OrientationStats.rotated(l)
        lastLandscape = l
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val created = android.os.SystemClock.uptimeMillis()
        OrientationStats.log = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (BuildConfig.DEV_TOOLS && OrientationStats.log) loadDevelopmentOptions(filesDir)
        getSystemService(android.hardware.input.InputManager::class.java)?.registerInputDeviceListener(deviceListener, null)
        android.view.InputDevice.getDeviceIds().forEach { id -> if (hub.isPad(android.view.InputDevice.getDevice(id))) hub.padAdded(id) }
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = (application as GooseyArcApp).container
        // E6-C: the controller's stick calibration follows its setting (default = the old rule)
        lifecycleScope.launch {
            container.settings.text(xyz.goosegba.arc.core.model.StickCalibration.KEY).collect {
                xyz.goosegba.arc.core.datastore.GamepadMapping.calibration = xyz.goosegba.arc.core.model.StickCalibration.fromJson(it)
            }
        }
        // 1.6-rc5 runs full screen (no status / navigation bar; swipe shows them transiently).
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        // "屏幕方向" (global value): 1.6-rc5 default is locked landscape and the library follows it
        // (DESIGN_TOKENS §0 #7). Per-game values apply in-game once the game screen exists (Phase 3).
        // S-5 (D-101): the direction is settled before the first frame and asked for only when it really changes
        // (OrientationGate); the requests stay on the main thread, where Android requires them.
        orientation.initial(savedInstanceState)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Editor phase 3: the layout editor's temporary direction, then a running game's own value, then the
                // global setting (OrientationRequests). Re-checked on every start, so the editor keeps its direction.
                kotlinx.coroutines.flow.combine(
                    container.settings.string(SettingKeys.orientation).onEach { orientation.rememberGlobal(it) },
                    xyz.goosegba.arc.feature.game.OrientationRequests.editor,
                    xyz.goosegba.arc.feature.game.OrientationRequests.game,
                ) { global, editor, game -> xyz.goosegba.arc.feature.game.OrientationRequests.resolve(global, editor, game) }
                    .distinctUntilChanged()
                    // changes in quick succession (leaving a game and its editor, fast toggles) are sent once, last value
                    .collectLatest { v -> kotlinx.coroutines.delay(OrientationGate.COALESCE_MS); orientation.apply(v, "setting") }
            }
        }
        lastLandscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        androidx.core.view.OneShotPreDrawListener.add(window.decorView) { OrientationStats.firstFrame(android.os.SystemClock.uptimeMillis() - created) }
        setContent {
            GooseyArcTheme {
                GooseyArcNavHost(container, showDevTools = BuildConfig.DEV_TOOLS) // debug + local optimized test build; false in release
            }
        }
    }
}
