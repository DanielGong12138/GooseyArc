// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import xyz.goosegba.arc.core.model.SettingKeys
import xyz.goosegba.arc.feature.game.GameLayoutPresets
import xyz.goosegba.arc.feature.game.OrientationRequests

/**
 * S-5 orientation fix (D-101): the one place MainActivity asks the window manager for a direction.
 *
 * `setRequestedOrientation` is a synchronous binder call that must stay on the main thread; on the portrait-natural
 * Android 16 emulator one call blocked the main thread for 76 s while system_server was busy rotating (S-5 s5p4). The
 * player's choices are unchanged (global "屏幕方向", per-game value, the layout editor's direction, landscape / portrait
 * layouts); only *when* and *how often* the Activity asks changes:
 *
 *  1. Before the first frame. The manifest starts the Activity as `sensorLandscape` (the default "横屏" setting), so the
 *     launch itself needs no call. If the last known global value or a still-active game / editor request says
 *     otherwise, [initial] asks for it in `onCreate`, before anything is drawn.
 *  2. Never the same value twice, and never a fixed direction the screen is already in: a fixed request (layout
 *     editor) while the Activity already asks for the sensor variant of that direction and the screen is in it is not
 *     sent; the sensor variant is sent again when the fixed one is dropped only if the fixed one was really sent.
 *  3. Changes within [COALESCE_MS] are merged (game exit + editor close, quick toggles): only the last one is sent.
 *  4. Nothing is sent while the Activity is finishing or destroyed.
 *
 * The cached global value lives in a tiny SharedPreferences file read once in `onCreate`.
 */
internal class OrientationGate(private val activity: Activity) {
    /** What this Activity has asked for (the manifest value until the first call). */
    private var applied = MANIFEST

    /**
     * In `onCreate`, before the first frame. A recreated Activity (or one restored after process death) keeps the
     * request its window record already holds: [saved] tells what this gate had asked for.
     */
    fun initial(saved: android.os.Bundle?) {
        applied = saved?.getInt(KEY_APPLIED, MANIFEST) ?: MANIFEST
        val global = activity.getSharedPreferences(PREFS, Activity.MODE_PRIVATE).getString(KEY_GLOBAL, null) ?: SettingKeys.orientation.default
        apply(OrientationRequests.resolve(global, OrientationRequests.editor.value, OrientationRequests.game.value), "create")
    }

    fun save(out: android.os.Bundle) = out.putInt(KEY_APPLIED, applied)

    /** The global "屏幕方向" value as it is now (remembered for the next start). */
    fun rememberGlobal(global: String) {
        val p = activity.getSharedPreferences(PREFS, Activity.MODE_PRIVATE)
        if (p.getString(KEY_GLOBAL, null) != global) p.edit().putString(KEY_GLOBAL, global).apply()
    }

    fun apply(wanted: Int, why: String) {
        if (activity.isFinishing || activity.isDestroyed) { OrientationStats.skip(wanted, "$why, finishing"); return }
        if (wanted == applied) { OrientationStats.skip(wanted, "$why, same"); return }
        if (alreadyIn(wanted)) { OrientationStats.skip(wanted, "$why, already ${OrientationStats.name(applied)}"); return }
        OrientationStats.request(wanted, why) { activity.requestedOrientation = wanted }
        applied = wanted
    }

    /** A fixed direction asked while the sensor variant of the same direction is in force and the screen is in it. */
    private fun alreadyIn(wanted: Int): Boolean {
        val land = activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val port = activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        return (wanted == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE && applied == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE && land) ||
            (wanted == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT && applied == ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT && port)
    }

    companion object {
        /** android:screenOrientation of MainActivity in the manifest; keep the two the same. */
        val MANIFEST = GameLayoutPresets.global(SettingKeys.orientation.default)
        const val COALESCE_MS = 40L
        private const val PREFS = "ga_orientation"
        private const val KEY_GLOBAL = "global"
        private const val KEY_APPLIED = "ga.orientation.applied"
    }
}
