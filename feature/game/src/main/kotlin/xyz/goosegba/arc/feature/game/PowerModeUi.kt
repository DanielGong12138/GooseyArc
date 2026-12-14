// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.Display
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.i18n.R

/** E5-B: what the game screen last asked of the display (device tests and the status line). */
object PowerRefresh {
    /** Refresh rates the display offers at the current resolution. */
    @Volatile var offered: List<Float> = emptyList()
    /** The rate asked for; null = the system's choice. */
    @Volatile var requested: Float? = null
    /** The display's refresh rate as last read while the game screen was shown (what the system actually gave). */
    @Volatile var actual: Float? = null
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/**
 * Asks the window for the refresh rate [PowerMode.refreshFor] picks, at the current resolution only (never a
 * resolution change), while the game screen is shown; the system's choice comes back when it closes or the mode is
 * balanced. On a display with one rate nothing is asked.
 */
@Composable
fun PowerRefreshRequest(mode: PowerMode, runtime: GameRuntime) {
    val act = LocalContext.current.activity() ?: return
    var fps by remember { mutableStateOf(0.0) }
    LaunchedEffect(runtime) { while (runtime.nominalFps <= 0.0) delay(100); fps = runtime.nominalFps }
    DisposableEffect(act, mode, fps) {
        @Suppress("DEPRECATION")
        val display: Display? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) act.display else act.windowManager.defaultDisplay
        val now = display?.mode
        val same = display?.supportedModes.orEmpty().filter { now != null && it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
        PowerRefresh.offered = same.map { it.refreshRate }.distinct().sorted()
        val rate = if (fps > 0.0) PowerMode.refreshFor(mode, PowerRefresh.offered, fps) else null
        val id = rate?.let { r -> same.minByOrNull { kotlin.math.abs(it.refreshRate - r) }?.modeId } ?: 0
        PowerRefresh.requested = if (id != 0) rate else null
        val w = act.window
        if (w.attributes.preferredDisplayModeId != id) w.attributes = w.attributes.also { it.preferredDisplayModeId = id }
        onDispose {
            if (w.attributes.preferredDisplayModeId != 0) w.attributes = w.attributes.also { it.preferredDisplayModeId = 0 }
            PowerRefresh.requested = null
        }
    }
}

/** The refresh rate the display runs at now, null when it cannot be read. */
fun currentRefresh(ctx: Context): Float? {
    val act = ctx.activity() ?: return null
    @Suppress("DEPRECATION")
    val d: Display? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) act.display else act.windowManager.defaultDisplay
    return d?.refreshRate?.takeIf { it > 1f }
}

/** Performance mode picker for the in-game settings sheet: three choices. */
@Composable
fun PowerModeRows(mode: PowerMode, runtime: GameRuntime?, onPick: (PowerMode) -> Unit) {
    Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
        Text(stringResource(R.string.pw_title), fontSize = 14.sp, color = GaColors.Ink, modifier = Modifier.padding(bottom = 4.dp))
        IdSeg(listOf(stringResource(R.string.pw_performance), stringResource(R.string.pw_balanced), stringResource(R.string.pw_saver)), mode.ordinal, "pwMode") { onPick(PowerMode.entries[it]) }
        if (runtime != null) {
            // the display's rate is still read once a second while the picker is shown (PowerRefresh.actual); no text
            val ctx = LocalContext.current
            LaunchedEffect(runtime, mode) {
                while (true) {
                    PowerRefresh.actual = currentRefresh(ctx)
                    delay(1_000)
                }
            }
        }
    }
}
