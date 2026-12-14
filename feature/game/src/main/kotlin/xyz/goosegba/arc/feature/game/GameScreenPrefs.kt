// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.model.SettingKeys

/*
 * Settings the game screen reads, gathered in their own functions: the GameScreen method is at the JVM 64 KB limit
 * (every state read there costs bytecode). Behaviour is the same as when they were read inline.
 */

/** Pad settings used by the game screen. */
data class PadPrefs(val diagonal: Boolean, val showZones: Boolean, val rewindOn: Boolean, val rewindSeconds: Int)

@Composable
fun rememberPadPrefs(settings: SettingsStore): PadPrefs {
    val diagonal by settings.bool(SettingKeys.diagonal).collectAsState(initial = false)
    val showZones by settings.bool(SettingKeys.showHitZones).collectAsState(initial = false)
    val rewindOn by settings.bool(SettingKeys.rewindEnabled).collectAsState(initial = false)
    val rewindSeconds by settings.int(SettingKeys.rewindSeconds).collectAsState(initial = SettingKeys.rewindSeconds.default)
    return PadPrefs(diagonal, showZones, rewindOn, rewindSeconds)
}

/** E5-B performance mode (X-PERF-02): applied to the runtime (priority, pacing, hints) and the refresh request. */
@Composable
fun rememberPowerMode(settings: SettingsStore, runtime: GameRuntime): PowerMode {
    val ctx = LocalContext.current
    val option by settings.string(SettingKeys.powerMode).collectAsState(initial = SettingKeys.powerMode.default)
    val mode = PowerMode.fromString(option)
    remember(runtime) { runtime.powerHints = PowerHints.of(ctx); 0 }
    SideEffect { runtime.powerMode = mode }
    PowerRefreshRequest(mode, runtime)
    return mode
}
