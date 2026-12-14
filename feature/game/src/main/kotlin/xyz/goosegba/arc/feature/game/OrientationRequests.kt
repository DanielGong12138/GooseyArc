// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.pm.ActivityInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Who asks for which screen orientation (editor phase 3). The Activity applies, in this order:
 *  1. the layout editor's temporary orientation (the direction being edited, chosen in "布局方案"),
 *  2. a running game's own orientation (batch 6 per-game value),
 *  3. the global "屏幕方向" setting.
 * Requests never write the settings: when the editor closes its request is withdrawn and the game / global rule applies
 * again exactly as before. Because the Activity re-reads this on every start, coming back from the background keeps the
 * editor's direction instead of falling back to the global setting.
 */
object OrientationRequests {
    private val _editor = MutableStateFlow<Int?>(null)
    private val _game = MutableStateFlow<Int?>(null)
    val editor: StateFlow<Int?> = _editor.asStateFlow()
    val game: StateFlow<Int?> = _game.asStateFlow()

    fun editor(landscape: Boolean?) {
        // Fixed (not sensor-based) directions: the editor must switch even when the device lies flat or reports the
        // other way (MuMu: a SENSOR_PORTRAIT request stayed landscape; the fixed request turns at once).
        _editor.value = landscape?.let { if (it) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
    }
    fun game(requested: Int?) { _game.value = requested }
    /** Puts back an earlier editor request (a nested screen that previewed another direction is closing). */
    fun restoreEditor(previous: Int?) { _editor.value = previous }

    /** The orientation the Activity should request, given the global setting's value. */
    fun resolve(global: String, editor: Int?, game: Int?): Int = editor ?: game ?: GameLayoutPresets.global(global)
}
