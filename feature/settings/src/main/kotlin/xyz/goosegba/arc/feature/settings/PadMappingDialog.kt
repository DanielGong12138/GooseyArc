// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.datastore.GamepadHub
import xyz.goosegba.arc.core.datastore.GamepadMapping
import xyz.goosegba.arc.core.datastore.PadFunction
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.designsystem.DialogButton
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.i18n.R

/** Key codes that are defaults for [f] (INPUT_SPEC §6.1), for display. */
private fun defaultKeys(f: PadFunction): List<Int> = (0..android.view.KeyEvent.getMaxKeyCode()).filter { GamepadMapping.default(it, nds = true) == f }

@Composable
private fun functionName(f: PadFunction): String = when (f) {
    PadFunction.UP -> stringResource(R.string.pf_up); PadFunction.DOWN -> stringResource(R.string.pf_down)
    PadFunction.LEFT -> stringResource(R.string.pf_left); PadFunction.RIGHT -> stringResource(R.string.pf_right)
    PadFunction.QUICK_SAVE -> stringResource(R.string.pf_quick_save); PadFunction.QUICK_LOAD -> stringResource(R.string.pf_quick_load)
    PadFunction.HOLD_FAST -> stringResource(R.string.pf_hold_fast); PadFunction.TOGGLE_FAST -> stringResource(R.string.pf_toggle_fast)
    PadFunction.HOLD_SLOW -> stringResource(R.string.speed_pad_hold)
    PadFunction.TOGGLE_SLOW -> stringResource(R.string.speed_pad_toggle)
    PadFunction.NORMAL_SPEED -> stringResource(R.string.speed_pad_normal)
    PadFunction.STEP_FRAME -> stringResource(R.string.speed_pad_step)
    PadFunction.MENU -> stringResource(R.string.pf_menu)
    PadFunction.RESET -> stringResource(R.string.pf_reset)
    PadFunction.START -> "Start"; PadFunction.SELECT -> "Select"
    else -> f.name
}

/**
 * "选择要绑定的功能" (S05-14, F-PAD-02): the 15 functions with their current keys; tap one, then press a key on
 * a controller or keyboard (only keys from a real device are accepted). "恢复默认" clears every custom binding.
 */
@Composable
fun PadMappingDialog(store: SettingsStore, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    // E6-C (X-INPUT-06): "全部平台" edits the global mapping; GB / GBA / NDS edit that platform's own (a copy of the
    // global one on first change; "恢复默认" there returns the platform to the global mapping).
    var family by remember { mutableStateOf<String?>(null) }
    val fam = family
    val custom by (if (fam == null) store.padMapping else store.padMappingFor(fam)).collectAsState(initial = emptyMap())
    var waiting by remember { mutableStateOf<PadFunction?>(null) }
    var last by remember { mutableStateOf<String?>(null) }
    val w = waiting
    if (w != null) {
        val fname = functionName(w)
        val binder: (android.view.KeyEvent) -> Boolean = remember(w, fam) {
            { e ->
                if (waiting == w && e.action == android.view.KeyEvent.ACTION_DOWN && e.repeatCount == 0 &&
                    e.keyCode != android.view.KeyEvent.KEYCODE_UNKNOWN && GamepadMapping.fromRealDevice(e) && GamepadMapping.isControllerSource(e.source) &&
                    e.keyCode != android.view.KeyEvent.KEYCODE_BACK
                ) {
                    val code = e.keyCode
                    scope.launch { if (fam == null) store.bindPad(code, w) else store.bindPadFor(fam, code, w) }
                    last = GamepadMapping.keyName(code) + " → " + fname
                    waiting = null
                    true
                } else e.action == android.view.KeyEvent.ACTION_UP && e.keyCode != android.view.KeyEvent.KEYCODE_BACK
            }
        }
        DisposableEffect(binder) {
            GamepadHub.binder = binder
            onDispose { if (GamepadHub.binder === binder) GamepadHub.binder = null }
        }
        GaDialogFrame(
            stringResource(R.string.pm_bind_wait_title, fname),
            listOf(DialogButton(stringResource(R.string.cancel), tag = "pmBindCancel") { waiting = null }),
            onDismiss = { waiting = null }, tag = "padBindWait",
        ) {
            // The modal owns a separate Android Window. Its keys never reach MainActivity.
            // Capture before Compose translates A, Enter or the d-pad into focus actions.
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            DisposableEffect(window, binder) {
                val dialog = window?.callback as? android.app.Dialog
                dialog?.setOnKeyListener { _, _, event -> binder(event) }
                onDispose { dialog?.setOnKeyListener(null) }
            }
            Text(stringResource(R.string.pm_bind_wait), fontSize = 16.sp, color = GaColors.Ink)
        }
        return
    }
    GaDialogFrame(
        stringResource(R.string.pm_bind_title),
        listOf(
            DialogButton(stringResource(R.string.pm_bind_reset), tag = "pmBindReset") {
                android.util.Log.i("GA-pad", "mapping reset")
                scope.launch { if (fam == null) store.resetPadMapping() else store.resetPadMappingFor(fam); android.util.Log.i("GA-pad", "mapping reset done $fam") }; last = null
            },
            DialogButton(stringResource(R.string.pm_bind_close), tag = "pmBindClose", onClick = onDismiss),
        ),
        onDismiss = onDismiss, tag = "padMapping",
    ) {
        // The list scrolls inside a bounded height so "恢复默认 / 关闭" stay on screen in landscape (about 411 dp high on MuMu).
        val win = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
        val maxList = with(androidx.compose.ui.platform.LocalDensity.current) { (win.height * 0.42f).toDp() }
        Column(Modifier.heightIn(max = maxList).verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 6.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                for (f in listOf<String?>(null, "GB", "GBA", "NDS", "FC")) {
                    val on = f == fam
                    Text(f ?: stringResource(R.string.pm_scope_all), fontSize = 14.sp, color = if (on) GaColors.Bg else GaColors.Ink,
                        modifier = Modifier.background(if (on) GaColors.Accent else GaColors.Surface, androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                            .clickable { family = f; last = null }
                            .padding(horizontal = 10.dp, vertical = 6.dp).testTag("pmScope_" + (f ?: "ALL")))
                }
            }
            last?.let { Text(it, color = GaColors.Accent, fontSize = 14.sp, modifier = Modifier.padding(bottom = 6.dp).testTag("pmBindLast")) }
            Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                for (xy in listOf(false, true)) {
                    if (xy && fam != "NDS") continue
                    if (GamepadMapping.swapFaces(custom, xy) == null) continue
                    Text(if (xy) "X ↔ Y" else "A ↔ B", color = GaColors.Accent, fontSize = 16.sp,
                        modifier = Modifier.clickable {
                            scope.launch { store.swapPadFaces(fam, xy) }
                            last = null
                        }.padding(12.dp).testTag(if (xy) "pmSwapXY" else "pmSwapAB"))
                }
            }
            for (f in PadFunction.bindable) {
                if (fam == "FC" && (f == PadFunction.L || f == PadFunction.R)) continue
                if ((f == PadFunction.X || f == PadFunction.Y) && fam != "NDS") continue
                val mine = custom.filterValues { it == f }.keys
                val keys = (mine + defaultKeys(f).filterNot { it in custom.keys }).joinToString(" / ") { GamepadMapping.keyName(it) }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { waiting = f }.padding(vertical = 6.dp).testTag("pmBind_${f.name}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(functionName(f), color = GaColors.Ink, fontSize = 17.sp, modifier = Modifier.weight(1f))
                    Text(keys.ifEmpty { stringResource(R.string.pm_bind_none) }, color = if (mine.isNotEmpty()) GaColors.Accent else GaColors.Muted, fontSize = 13.sp)
                }
            }
        }
    }
}
