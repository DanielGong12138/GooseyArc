// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.designsystem.GaDialog
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.engine.api.CoreResult
import xyz.goosegba.arc.engine.api.CoreSession

/** A bounded, single-session handoff. Never wait on a device read on the emulation thread. */
internal class MicSamples {
    private var pcm: ShortArray? = null
    @Volatile private var count = 0
    @Volatile var rejected = false
        private set

    @Synchronized fun append(block: ShortArray, size: Int) {
        val data = pcm ?: ShortArray(2048).also { pcm = it }
        val keep = count.coerceIn(0, data.size - size)
        if (keep in 1 until count) data.copyInto(data, 0, count - keep, count)
        block.copyInto(data, keep, 0, size)
        count = keep + size
    }

    @Synchronized fun clear() {
        pcm?.fill(0)
        count = -1
        rejected = false
    }

    fun deliver(session: CoreSession) {
        if (count == 0) return
        synchronized(this) {
            val data = pcm ?: return
            if (count != 0) {
                rejected = session.micInput(data, count.coerceAtLeast(0)) != CoreResult.OK
                count = 0
            }
        }
    }
}

internal class NdsMicControl(val enabled: Boolean, val toggle: () -> Unit, val dialog: @Composable () -> Unit)

@Composable
internal fun rememberNdsMic(
    runtime: GameRuntime, lifecycle: Lifecycle, running: Boolean, onNotice: (String) -> Unit,
): NdsMicControl? {
    val ctx = LocalContext.current
    if (!remember(ctx) { ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE) }) return null
    val notice by rememberUpdatedState(onNotice)
    val armed = stringResource(R.string.nds_mic_armed)
    val active = stringResource(R.string.nds_mic_active)
    val failed = stringResource(R.string.nds_mic_failed)
    var enabled by remember(runtime) { mutableStateOf(false) }
    var ask by remember(runtime) { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        enabled = granted && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        notice(if (enabled) armed else failed)
    }
    DisposableEffect(lifecycle) {
        val listener = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) enabled = false
        }
        lifecycle.addObserver(listener)
        onDispose { lifecycle.removeObserver(listener) }
    }
    if (running && enabled) {
        LaunchedEffect(runtime) {
            try {
                capture(ctx, runtime.micSamples) { notice(active) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: RuntimeException) {
                enabled = false
                notice(failed)
            }
        }
    }
    return NdsMicControl(enabled, { if (enabled) enabled = false else ask = true }) {
        if (ask) GaDialog(
            stringResource(R.string.nds_mic_enable), stringResource(R.string.nds_mic_privacy),
            stringResource(R.string.nds_mic_enable), {
                ask = false
                request.launch(Manifest.permission.RECORD_AUDIO)
            }, stringResource(R.string.cancel), { ask = false },
        )
    }
}

private suspend fun capture(context: Context, sink: MicSamples, started: () -> Unit) = withContext(Dispatchers.IO) {
    check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    val channel = AudioFormat.CHANNEL_IN_MONO
    val encoding = AudioFormat.ENCODING_PCM_16BIT
    val minBytes = AudioRecord.getMinBufferSize(48000, channel, encoding)
    check(minBytes > 0)
    val samples = ShortArray(1024)
    val recorder = AudioRecord(MediaRecorder.AudioSource.MIC, 48000, channel, encoding, maxOf(8192, minBytes))
    try {
        check(recorder.state == AudioRecord.STATE_INITIALIZED)
        recorder.startRecording()
        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        withContext(Dispatchers.Main.immediate) { started() }
        while (isActive) {
            val count = recorder.read(samples, 0, samples.size, AudioRecord.READ_NON_BLOCKING)
            check(count >= 0 && !sink.rejected)
            if (count > 0) sink.append(samples, count)
            delay(8)
        }
    } finally {
        sink.clear()
        samples.fill(0)
        recorder.release()
    }
}
