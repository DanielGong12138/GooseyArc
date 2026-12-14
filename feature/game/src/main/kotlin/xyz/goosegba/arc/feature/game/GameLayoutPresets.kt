// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import xyz.goosegba.arc.core.designsystem.GaBottomSheet
import xyz.goosegba.arc.core.designsystem.GaDialog
import xyz.goosegba.arc.core.designsystem.SheetAction
import xyz.goosegba.arc.core.gamedata.PrefsStore
import xyz.goosegba.arc.core.i18n.R

/**
 * "布局" presets for GB / GBC / GBA (F-VID-07, SETTINGS_SPEC §4, S04-10). Values are written to this game's
 * own prefs only, so other games are not affected (T-E2E-07). NDS uses its dual-screen layouts instead.
 *
 * Written values: orientation (applied while this game runs), screen mode, scale, frame, and the key layout of
 * the preset's orientation is reset to the default. Screen mode / scale / frame are recorded here, but the
 * renderer does not read them yet (those display settings are still marked "not wired", BATCH6_UI_DIFF §3).
 *
 * "经典掌机" needs an original body (D-031 item 7, E-19): it is listed but disabled until the owner confirms
 * a new body design; no restricted shell is drawn.
 */
object GameLayoutPresets {
    const val PRESET = "layoutPreset"
    const val ORIENTATION = "orientation"
    const val SCREEN_MODE = "screenMode"
    const val SCALE = "scale"
    const val FRAME = "frame"
    const val COMFORT_PORTRAIT = "comfort_portrait"
    const val IMMERSIVE_LANDSCAPE = "immersive_landscape"
    const val CLASSIC = "classic"

    /** Per-game keys this feature owns; "恢复默认" removes them (plus the per-game filter) so the game follows the global settings. */
    val OWNED = listOf(PRESET, ORIENTATION, SCREEN_MODE, SCALE, FRAME, PrefsStore.FILTER, PrefsStore.FILTER_STRENGTH)

    /** Values written by a preset (SETTINGS_SPEC §4). Second = the orientation whose key layout is reset. */
    fun values(id: String): Pair<Map<String, String>, Boolean>? = when (id) {
        COMFORT_PORTRAIT -> mapOf(PRESET to id, ORIENTATION to "portrait", SCREEN_MODE to "default", SCALE to "100", FRAME to "goosey") to false
        IMMERSIVE_LANDSCAPE -> mapOf(PRESET to id, ORIENTATION to "landscape", SCREEN_MODE to "fit", SCALE to "100", FRAME to "goosey") to true
        else -> null // CLASSIC: waiting for the owner's original body design
    }

    fun apply(prefs: PrefsStore, id: String): Boolean? {
        val (m, land) = values(id) ?: return null
        // the preset name last: once it is visible, every value of the preset is written
        for ((k, v) in m.entries.sortedBy { it.key == PRESET }) prefs.set(k, v)
        return land
    }

    fun reset(prefs: PrefsStore) { for (k in OWNED) prefs.set(k, null) }

    fun requested(orientation: String?): Int? = when (orientation) {
        "portrait" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        "landscape" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        "sensor" -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        else -> null
    }

    fun global(orientation: String): Int = requested(orientation) ?: ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
}

tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun presetName(id: String?): String? = when (id) {
    GameLayoutPresets.COMFORT_PORTRAIT -> stringResource(R.string.lp_comfort)
    GameLayoutPresets.IMMERSIVE_LANDSCAPE -> stringResource(R.string.lp_immersive)
    GameLayoutPresets.CLASSIC -> stringResource(R.string.lp_classic)
    else -> null
}

/** S04-10: title "布局", subtitle names the game; three presets, "恢复默认" (confirmed), plus the key editor. */
@Composable
fun LayoutPresetSheet(gameTitle: String, current: String?, onPick: (String) -> Unit, onReset: () -> Unit, onEditKeys: () -> Unit, onDismiss: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    if (confirm) {
        GaDialog(
            stringResource(R.string.lp_reset_title), stringResource(R.string.lp_reset_text, gameTitle),
            stringResource(R.string.lp_reset_ok), { confirm = false; onReset() }, stringResource(R.string.cancel), { confirm = false },
        )
        return
    }
    fun mark(id: String) = if (id == current) "✓" else ""
    GaBottomSheet(
        stringResource(R.string.pm_layout), gameTitle,
        listOf(
            SheetAction(mark(GameLayoutPresets.COMFORT_PORTRAIT), stringResource(R.string.lp_comfort), null, accent = current == GameLayoutPresets.COMFORT_PORTRAIT, tag = "lpComfort") { onPick(GameLayoutPresets.COMFORT_PORTRAIT) },
            SheetAction(mark(GameLayoutPresets.IMMERSIVE_LANDSCAPE), stringResource(R.string.lp_immersive), null, accent = current == GameLayoutPresets.IMMERSIVE_LANDSCAPE, tag = "lpImmersive") { onPick(GameLayoutPresets.IMMERSIVE_LANDSCAPE) },
            SheetAction("", stringResource(R.string.lp_classic), stringResource(R.string.lp_classic_pending), enabled = false, tag = "lpClassic") {},
            SheetAction("↺", stringResource(R.string.lp_reset), null, tag = "lpReset", keepOpen = true) { confirm = true },
            SheetAction("✥", stringResource(R.string.pause_layout), null, divider = true, tag = "lpEditKeys", onClick = onEditKeys),
        ),
        onDismiss, tag = "layoutPresetSheet",
    )
}
