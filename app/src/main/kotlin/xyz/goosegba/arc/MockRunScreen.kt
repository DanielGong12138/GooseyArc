// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.PillButton
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.engine.api.Buttons
import xyz.goosegba.arc.engine.api.InputState
import xyz.goosegba.arc.engine.runtime.CoreOpenException
import xyz.goosegba.arc.engine.runtime.NativeCoreSession

/**
 * Development-only pipeline check: Kotlin → JNI → dlopen(libga_mockcore.so) → ga_core ABI → frame back.
 * Runs on the UI frame clock for simplicity; the real emulation thread arrives in Phase 3.
 * MockCore shows a test pattern only and never runs a game.
 */
@Composable
fun MockRunScreen(container: AppContainer, onBack: () -> Unit) {
    val core = container.cores.testCore() ?: return
    var error by remember { mutableStateOf<Int?>(null) }
    val session = remember {
        runCatching { NativeCoreSession.open(core).also { it.loadGame(ByteArray(0)) } }
            .onFailure { error = (it as? CoreOpenException)?.code ?: -1 }.getOrNull()
    }
    DisposableEffect(Unit) { onDispose { session?.close() } }

    val bitmap = remember { Bitmap.createBitmap(240, 160, Bitmap.Config.ARGB_8888) }
    val pixels = remember { IntArray(240 * 160) }
    var buttons by remember { mutableIntStateOf(0) }
    var frames by remember { mutableLongStateOf(0) }
    var fps by remember { mutableStateOf(0.0) }
    var tick by remember { mutableIntStateOf(0) }
    var saved by remember { mutableStateOf<ByteArray?>(null) }
    // Starts paused with one rendered frame; "Run" starts the per-display-frame loop.
    var running by remember { mutableStateOf(false) }

    LaunchedEffect(session) {
        if (session == null) return@LaunchedEffect
        session.runFrame(InputState())
        if (session.readFrame(pixels) > 0) bitmap.setPixels(pixels, 0, 240, 0, 0, 240, 160)
        frames = 1
        tick++
    }

    LaunchedEffect(session, running) {
        if (session == null || !running) return@LaunchedEffect
        var windowStart = 0L
        var windowFrames = 0
        while (true) {
            withFrameNanos { now ->
                session.runFrame(InputState(buttons = buttons))
                if (session.readFrame(pixels) > 0) bitmap.setPixels(pixels, 0, 240, 0, 0, 240, 160)
                frames++
                windowFrames++
                if (windowStart == 0L) windowStart = now
                if (now - windowStart >= 1_000_000_000L) {
                    fps = windowFrames * 1e9 / (now - windowStart); windowStart = now; windowFrames = 0
                }
                tick++
            }
        }
    }

    Column(
        Modifier.fillMaxSize().background(GaColors.Bg).windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.lib_back), color = GaColors.Ink, modifier = Modifier.clickable(onClick = onBack).padding(horizontal = 10.dp, vertical = 14.dp))
            Text(stringResource(R.string.mock_title), color = GaColors.Ink, fontSize = 18.sp)
        }
        Text(stringResource(R.string.mock_banner), color = GaColors.Accent, fontSize = 13.sp, modifier = Modifier.testTag("mockBanner"))
        if (error != null) {
            Text(stringResource(R.string.mock_error, error!!), color = GaColors.Danger)
            return@Column
        }
        @Suppress("UNUSED_EXPRESSION") tick // recompose on every frame so the bitmap refreshes
        Image(
            bitmap.asImageBitmap(), contentDescription = stringResource(R.string.mock_banner),
            filterQuality = FilterQuality.None, modifier = Modifier.fillMaxWidth().aspectRatio(1.5f),
        )
        val aCount = session?.saveRam()?.let { (it[0].toInt() and 0xFF) or ((it[1].toInt() and 0xFF) shl 8) } ?: 0
        Text(
            stringResource(R.string.mock_stats, frames, fps, session?.audioFramesProduced() ?: 0L, aCount),
            color = GaColors.Muted, fontSize = 12.sp, modifier = Modifier.testTag("mockStats"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            HoldKey("←", Buttons.LEFT) { b, down -> buttons = if (down) buttons or b else buttons and b.inv() }
            HoldKey("↑", Buttons.UP) { b, down -> buttons = if (down) buttons or b else buttons and b.inv() }
            HoldKey("↓", Buttons.DOWN) { b, down -> buttons = if (down) buttons or b else buttons and b.inv() }
            HoldKey("→", Buttons.RIGHT) { b, down -> buttons = if (down) buttons or b else buttons and b.inv() }
            HoldKey("A", Buttons.A) { b, down -> buttons = if (down) buttons or b else buttons and b.inv() }
            HoldKey("B", Buttons.B) { b, down -> buttons = if (down) buttons or b else buttons and b.inv() }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton(if (running) "❚❚" else "▶", primary = true, onClick = { running = !running }, modifier = Modifier.testTag("mockRun"))
            PillButton(stringResource(R.string.mock_save_state), onClick = { saved = session?.saveState() })
            PillButton(stringResource(R.string.mock_load_state), enabled = saved != null, onClick = { saved?.let { session?.loadState(it) } })
        }
        session?.info?.let {
            // D-133 UI-D13: a localized "测试核心" mark instead of the field dump "test core = true"
            Text("${it.name} · ${it.version} · ${it.licenseSpdx}" + if (it.isTestCore) " · " + stringResource(R.string.core_test_mark) else "", color = GaColors.Faint, fontSize = 11.sp)
        }
    }
}

@Composable
private fun HoldKey(label: String, bit: Int, onChange: (Int, Boolean) -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(GaColors.Surface2).pointerInput(bit) {
            awaitEachGesture {
                awaitFirstDown()
                onChange(bit, true)
                waitForUpOrCancellation()
                onChange(bit, false)
            }
        },
        contentAlignment = Alignment.Center,
    ) { Text(label, color = GaColors.Ink, fontSize = 16.sp) }
}
