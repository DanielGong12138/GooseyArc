// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.gamedata.PrefsStore

/** Session-only holds and stepping never leak into a saved cartridge preference. */
internal class SpeedControls(private val runtime: GameRuntime, private val persist: (SpeedConfig) -> Unit) {
    var config by mutableStateOf(SpeedConfig())
        private set
    var manual by mutableStateOf(false)
        private set
    var touchSlow by mutableStateOf(false)
    var padSlow by mutableStateOf(false)
    var padFast by mutableStateOf(false)
    private var edited = false

    fun restore(saved: SpeedConfig) {
        if (!edited) config = saved
    }

    fun update(value: SpeedConfig) {
        edited = true
        if (config != value) {
            config = value
            persist(value)
        }
    }

    fun slowToggle() = select(config.toggleSlow().percent)

    fun select(percent: Int) {
        release()
        manual = false
        runtime.setFrameMode(false)
        update(config.select(percent))
    }

    fun release() {
        touchSlow = false
        padSlow = false
        padFast = false
    }

    fun stepMode(enabled: Boolean) {
        release()
        manual = enabled
        runtime.setFrameMode(enabled)
    }

    fun step() {
        if (!manual) stepMode(true)
        runtime.requestFrame()
    }
}

// One serial writer across sessions. An accepted change survives immediate navigation away.
private val speedIo = Dispatchers.IO.limitedParallelism(1)

@Composable
internal fun rememberSpeedControls(runtime: GameRuntime, prefs: PrefsStore, failure: () -> Unit): SpeedControls {
    val scope = rememberCoroutineScope()
    val controls = remember(runtime, prefs) {
        SpeedControls(runtime) { selection ->
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                val saved = withContext(speedIo + NonCancellable) {
                    runCatching { prefs.set(SpeedConfig.KEY, selection.encode()) }.isSuccess
                }
                if (!saved) failure()
            }
        }
    }
    LaunchedEffect(controls) {
        val stored = withContext(speedIo) { runCatching { prefs[SpeedConfig.KEY] } }
        if (stored.isFailure) failure()
        controls.restore(SpeedConfig.decode(stored.getOrNull()))
    }
    return controls
}
