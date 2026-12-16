// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.dex

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.datastore.GamepadHub
import xyz.goosegba.arc.core.datastore.GamepadMapping
import xyz.goosegba.arc.core.datastore.PadFunction
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.PadTester

/**
 * E6-B (X-INPUT-04): controller test. Every controller connected now gets a card: system name and id, whether the
 * system reports it as a real device, keys held now (raw code and the effective GooseyArc functions), both sticks as a
 * round preview with values, triggers and hat. It takes the controller events only while it is open (GamepadHub
 * tester hooks), so it never reaches a game; nothing is stored.
 */
@Composable
internal fun PadTestState(): Pair<PadTester, Long> {
    val tester = remember { PadTester() }
    var tick by remember { mutableLongStateOf(0L) }
    DisposableEffect(tester) {
        fun info(id: Int): Pair<String, Boolean> { val d = InputDevice.getDevice(id); return (d?.name ?: "#$id") to (d != null && !d.isVirtual) }
        for (id in InputDevice.getDeviceIds()) if (GamepadHub.isPad(InputDevice.getDevice(id))) { val (n, r) = info(id); tester.connected(id, n, r) }
        val onKey: (KeyEvent) -> Boolean = { e ->
            if (GamepadMapping.isControllerSource(e.source) || GamepadHub.isPad(InputDevice.getDevice(e.deviceId))) {
                val (n, r) = info(e.deviceId)
                if (e.action == KeyEvent.ACTION_DOWN || e.action == KeyEvent.ACTION_UP) tester.key(e.deviceId, n, r, e.keyCode, e.action == KeyEvent.ACTION_DOWN, SystemClock.elapsedRealtimeNanos())
                tick = tester.version
                e.keyCode != KeyEvent.KEYCODE_BACK // back still leaves the page
            } else false
        }
        val onMotion: (MotionEvent) -> Boolean = { e ->
            if (GamepadMapping.isControllerSource(e.source)) {
                val (n, r) = info(e.deviceId)
                tester.axes(e.deviceId, n, r, PadTester.Axis.entries.associate { it.id to e.getAxisValue(it.id) }, SystemClock.elapsedRealtimeNanos())
                tick = tester.version; true
            } else false
        }
        val onGone: (Int) -> Unit = { id -> tester.removed(id); tick = tester.version }
        GamepadHub.testerKey = onKey; GamepadHub.testerMotion = onMotion; GamepadHub.testerGone = onGone
        onDispose {
            if (GamepadHub.testerKey === onKey) GamepadHub.testerKey = null
            if (GamepadHub.testerMotion === onMotion) GamepadHub.testerMotion = null
            if (GamepadHub.testerGone === onGone) GamepadHub.testerGone = null
        }
    }
    return tester to tick
}

internal fun LazyListScope.padTestItems(tester: PadTester, @Suppress("UNUSED_PARAMETER") version: Long, settings: SettingsStore?) {
    val devs = tester.all()
    if (devs.isEmpty()) item(key = "padNone") {
        Text(stringResource(R.string.pt_none), fontSize = 14.sp, color = GaColors.Muted,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(GaColors.Surface).padding(14.dp).testTag("padNone"))
    }
    items(devs, key = { "pad_" + it.id }) { d -> PadCard(d, settings) }
}

@Composable
private fun PadCard(d: PadTester.Device, settings: SettingsStore?) {
    val bindings = listOf("GB", "GBA", "NDS", "FC").associateWith { family ->
        settings?.padMappingFor(family)?.collectAsState(initial = emptyMap())?.value.orEmpty()
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(GaColors.Surface).padding(14.dp).testTag("padCard_${d.id}"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(d.name, fontSize = 15.sp, color = GaColors.Ink)
        val keys = d.keys.sorted().joinToString("  ") { c ->
            val byPlatform = bindings.mapValues { (family, map) ->
                GamepadMapping.resolve(c, map, family == "NDS")?.takeUnless {
                    family == "FC" && (it == PadFunction.L || it == PadFunction.R)
                }
            }
            val functions = byPlatform.values.distinct()
            val mapping = if (functions.size == 1) functions.single()?.name.orEmpty()
                else byPlatform.entries.filter { it.value != null }.joinToString(" / ") { "${it.key}: ${it.value?.name}" }
            GamepadMapping.keyName(c) + if (mapping.isEmpty()) "" else " → $mapping"
        }
        Text(stringResource(R.string.pt_keys, keys.ifEmpty { "—" }), fontSize = 13.sp, color = GaColors.Ink, modifier = Modifier.testTag("padKeys_${d.id}"))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Stick("L", d.axes[PadTester.Axis.LX] ?: 0f, d.axes[PadTester.Axis.LY] ?: 0f)
            Stick("R", d.axes[PadTester.Axis.RX] ?: 0f, d.axes[PadTester.Axis.RY] ?: 0f)
        }
        val rest = listOf(PadTester.Axis.LT, PadTester.Axis.RT, PadTester.Axis.BRAKE, PadTester.Axis.GAS, PadTester.Axis.HAT_X, PadTester.Axis.HAT_Y)
            .joinToString("  ") { a -> "%s %.2f".format(a.label, d.axes[a] ?: 0f) }
        Text(rest, fontSize = 12.sp, color = GaColors.Muted, modifier = Modifier.testTag("padAxes_${d.id}"))
    }
}

@Composable
private fun Stick(label: String, x: Float, y: Float) {
    Column {
        val ink = GaColors.Ink; val faint = GaColors.Faint; val accent = GaColors.Accent
        Canvas(Modifier.size(72.dp)) {
            val r = size.minDimension / 2f
            val c = Offset(size.width / 2f, size.height / 2f)
            drawCircle(faint, r - 2f, c, style = Stroke(2f))
            drawLine(faint, Offset(c.x - r, c.y), Offset(c.x + r, c.y), 1f)
            drawLine(faint, Offset(c.x, c.y - r), Offset(c.x, c.y + r), 1f)
            val (px, py) = PadTester.circle(x, y)
            drawCircle(accent, r * 0.16f, Offset(c.x + px * (r - 6f), c.y + py * (r - 6f)))
            drawCircle(ink, 2f, c)
        }
        Text("%s %.2f, %.2f".format(label, x, y), fontSize = 11.sp, color = GaColors.Muted)
    }
}
