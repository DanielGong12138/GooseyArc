// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.gamedata.PrefsStore
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.SettingRow
import xyz.goosegba.arc.core.designsystem.SliderRow
import xyz.goosegba.arc.core.designsystem.SwitchRow
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.SettingKeys
import xyz.goosegba.arc.feature.game.R as GameR

/** Device-test probe: how often a volume was written (a drag must write once, on release). */
object AudioUiStats { @Volatile @JvmField var volumeSaves = 0 }

/**
 * P6 (REVIEW-E5C-02, D-117): this game's own volume, kept in the game's `prefs.txt` (key [KEY]) — the per-game file
 * that is already synced to the public folder and in the full backup. null = follow the volume for all games.
 */
class GameVolumeCtl internal constructor(private val prefs: PrefsStore?, private val scope: CoroutineScope, private val audio: GameAudio) {
    var value by mutableStateOf<Int?>(null)
        private set

    internal suspend fun load() {
        val v = withContext(Dispatchers.IO) { runCatching { prefs?.get(KEY)?.toIntOrNull()?.coerceIn(0, 100) }.getOrNull() }
        value = v; audio.gameVolume = v
    }

    /** Sets (null = follow all games) and saves once. */
    fun set(v: Int?) {
        val n = v?.coerceIn(0, 100)
        if (n == value) return
        value = n; audio.gameVolume = n
        AudioUiStats.volumeSaves++
        scope.launch(Dispatchers.IO) { runCatching { prefs?.set(KEY, n?.toString()) } }
    }

    companion object { const val KEY = "volume" }
}

/** What the game screen needs from the audio settings: the mute state for the menus, this game's volume. */
class AudioCtl(val muted: State<Boolean>, val game: GameVolumeCtl)

/**
 * Applies the stored volume (all games and this game's), mute, fast-forward sound and buffer settings to [audio] as
 * they change. One mute for every game (F-AUD-01…04, E5-C).
 */
@Composable
fun rememberGameAudioSettings(settings: SettingsStore, audio: GameAudio, prefs: PrefsStore? = null): AudioCtl {
    val volume by settings.int(SettingKeys.volume).collectAsState(initial = SettingKeys.volume.default)
    val muted = settings.bool(SettingKeys.muted).collectAsState(initial = false)
    val normal by settings.bool(SettingKeys.normalAudio).collectAsState(initial = true)
    val music by settings.bool(SettingKeys.gbaMusic).collectAsState(initial = false)
    val quietAt by settings.int(SettingKeys.quiet).collectAsState(initial = SettingKeys.quiet.default)
    val buffer by settings.string(SettingKeys.audioBuffer).collectAsState(initial = SettingKeys.audioBuffer.default)
    val scope = rememberCoroutineScope()
    val game = remember(audio, prefs) { GameVolumeCtl(prefs, scope, audio) }
    LaunchedEffect(game) { game.load() }
    // applied when a stored value changes, not on every recomposition: a mute set directly on [audio] (heard at once)
    // is never put back by a recomposition that still sees the old stored value (e5c2 c05)
    LaunchedEffect(audio, volume) { audio.volumePercent = volume }
    LaunchedEffect(audio, muted.value) { audio.muted = muted.value }
    LaunchedEffect(audio, normal, quietAt) { audio.normalAudio = normal; audio.quietAt = quietAt }
    LaunchedEffect(audio, music) { audio.gbaMusic = music }
    LaunchedEffect(audio, buffer) { audio.buffer = AudioBuffer.fromString(buffer) }
    return remember(muted, game) { AudioCtl(muted, game) }
}

/**
 * Game settings rows (X-AUDIO-01 / 02, P6): the volume for all games and this game's own (heard while dragging,
 * saved once on release), mute (the same global value as the quick menu's), the audio buffer, the fast-forward sound
 * (F-AUD-02 / 03) and the output's live state. [audio] / [game] null (no game running): only the global rows.
 */
@Composable
fun AudioRows(settings: SettingsStore, audio: GameAudio?, testCore: Boolean, game: GameVolumeCtl? = null) {
    val scope = rememberCoroutineScope()
    val volume by settings.int(SettingKeys.volume).asState(SettingKeys.volume.default)
    val muted by settings.bool(SettingKeys.muted).asState(false)
    val normal by settings.bool(SettingKeys.normalAudio).asState(true)
    val music by settings.bool(SettingKeys.gbaMusic).asState(false)
    val quiet by settings.int(SettingKeys.quiet).asState(SettingKeys.quiet.default)
    val bufferOpt by settings.string(SettingKeys.audioBuffer).asState(SettingKeys.audioBuffer.default)
    var dragVol by remember { mutableStateOf<Int?>(null) }
    var dragGame by remember { mutableStateOf<Int?>(null) }
    var dragQuiet by remember { mutableStateOf<Int?>(null) }
    val own = game?.value
    // the panel closing under the finger: back to the saved volume, nothing written
    DisposableEffect(audio) { onDispose { audio?.previewPercent = null } }
    Box(Modifier.padding(vertical = 6.dp).fillMaxWidth().height(1.dp).background(Color(0xFF333B45)))
    Column(Modifier.testTag("audioRows")) {
        Text(stringResource(R.string.au_title), fontSize = 14.sp, color = GaColors.Ink, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        val v = dragVol ?: volume
        Box(Modifier.testTag("auVolume")) {
            SliderRow(stringResource(R.string.au_volume_all), "$v%", v.toFloat(), 0f..100f, 0, {
                // heard while dragging only when this game follows the volume for all games
                val n = it.toInt(); dragVol = n; if (own == null) audio?.previewPercent = n
            }) {
                val n = dragVol ?: return@SliderRow
                dragVol = null
                audio?.volumePercent = n; audio?.previewPercent = null
                if (n != volume) { AudioUiStats.volumeSaves++; scope.launch { settings.setInt(SettingKeys.volume, n) } }
            }
        }
        if (game != null) {
            Box(Modifier.testTag("auGameFollow")) {
                SwitchRow(stringResource(R.string.au_volume_follow), null, own == null) { follow -> game.set(if (follow) null else volume) }
            }
            if (own != null) {
                val g = dragGame ?: own
                Box(Modifier.testTag("auGameVolume")) {
                    SliderRow(stringResource(R.string.au_volume_game), "$g%", g.toFloat(), 0f..100f, 0, {
                        val n = it.toInt(); dragGame = n; audio?.previewPercent = n
                    }) {
                        val n = dragGame ?: return@SliderRow
                        dragGame = null
                        audio?.previewPercent = null
                        game.set(n)
                    }
                }
            }
            Box(Modifier.testTag("auReset")) {
                SettingRow(stringResource(R.string.au_volume_reset), onClick = {
                    game.set(null)
                    if (volume != SettingKeys.volume.default) { AudioUiStats.volumeSaves++; scope.launch { settings.setInt(SettingKeys.volume, SettingKeys.volume.default) } }
                })
            }
        }
        Box(Modifier.testTag("auMute")) {
            SwitchRow(stringResource(R.string.au_mute), null, muted) { on -> audio?.muted = on; scope.launch { settings.setBool(SettingKeys.muted, on) } }
        }
        // P6 audio buffer (REVIEW-E5C-02): applied at once; the output thread drops the old sound and reopens
        val buf = AudioBuffer.fromString(bufferOpt)
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text(stringResource(R.string.au_buffer), fontSize = 15.sp, color = GaColors.Ink, modifier = Modifier.padding(bottom = 4.dp))
            IdSeg(listOf(stringResource(R.string.au_buffer_low), stringResource(R.string.au_buffer_balanced), stringResource(R.string.au_buffer_stable)), buf.ordinal, "auBuffer") { i ->
                val b = AudioBuffer.entries[i]
                audio?.buffer = b
                scope.launch { settings.setString(SettingKeys.audioBuffer, b.option) }
            }
        }
        Box(Modifier.testTag("auNormal")) {
            SwitchRow(stringResource(R.string.s_normal_audio), null, normal) { on -> scope.launch { settings.setBool(SettingKeys.normalAudio, on) } }
        }
        if (normal) Box(Modifier.testTag("auGbaMusic")) {
            SwitchRow(stringResource(GameR.string.music104_title), stringResource(GameR.string.music104_hint), music) { on ->
                scope.launch { settings.setBool(SettingKeys.gbaMusic, on) }
            }
        }
        val q = dragQuiet ?: quiet
        Box(Modifier.testTag("auQuiet")) {
            SliderRow(
                stringResource(R.string.s_quiet), if (q >= SettingKeys.quiet.max) stringResource(R.string.s_quiet_never) else "$q×", q.toFloat(),
                SettingKeys.quiet.min.toFloat()..SettingKeys.quiet.max.toFloat(), SettingKeys.quiet.max - SettingKeys.quiet.min - 1, { dragQuiet = it.toInt() },
                // only while the setting has no effect ("keep normal audio" on)
                hint = if (normal) stringResource(R.string.au_quiet_off_note) else null,
            ) { val n = dragQuiet ?: return@SliderRow; dragQuiet = null; scope.launch { settings.setInt(SettingKeys.quiet, n) } }
        }
        if (audio != null) {
            // shown only when the system audio output could not be opened (the game then runs without sound)
            var unavailable by remember { mutableStateOf(false) }
            LaunchedEffect(audio) {
                while (true) {
                    unavailable = audio.stats().state == AudioState.UNAVAILABLE
                    delay(1_000)
                }
            }
            if (unavailable) Text(stringResource(R.string.au_out_na), fontSize = 11.sp, color = GaColors.Accent, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp).testTag("auStatus"))
        }
        // the test core's only sound is a 440 Hz tone while A is held: say so, it is not game sound
        if (testCore) Text(stringResource(R.string.au_test_tone), fontSize = 11.sp, color = GaColors.Accent, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp).testTag("auTestTone"))
    }
}

/** P6 (X-AUDIO-03, REVIEW-E5C-03): what the device can do with vibration. */
enum class VibeSupport { FULL, DURATION_ONLY, NONE }

fun vibeSupport(ctx: android.content.Context): VibeSupport = runCatching {
    val v = if (android.os.Build.VERSION.SDK_INT >= 31) (ctx.getSystemService(android.content.Context.VIBRATOR_MANAGER_SERVICE) as android.os.VibratorManager).defaultVibrator
    else @Suppress("DEPRECATION") (ctx.getSystemService(android.content.Context.VIBRATOR_SERVICE) as android.os.Vibrator)
    when { !v.hasVibrator() -> VibeSupport.NONE; v.hasAmplitudeControl() -> VibeSupport.FULL; else -> VibeSupport.DURATION_ONLY }
}.getOrDefault(VibeSupport.NONE)

/** Effective function-key vibration level (0 = off) from the two switches and the strength. */
fun funcVibeLevel(gameOn: Boolean, func: String, level: Int): Int = when (func) { "on" -> level; "off" -> 0; else -> if (gameOn) level else 0 }

/** Vibration levels in use (0 = off): game keys, function keys and the quick menu. */
data class VibeLevels(val game: Int = 0, val func: Int = 0)

@Composable
fun rememberVibeLevels(settings: SettingsStore): State<VibeLevels> {
    val on by settings.bool(SettingKeys.vibrate).collectAsState(initial = false)
    val level by settings.int(SettingKeys.vibrateLevel).collectAsState(initial = SettingKeys.vibrateLevel.default)
    val func by settings.string(SettingKeys.vibrateFunc).collectAsState(initial = SettingKeys.vibrateFunc.default)
    return remember { androidx.compose.runtime.derivedStateOf { VibeLevels(if (on) level else 0, funcVibeLevel(on, func, level)) } }
}

/** Vibration rows for the in-game settings (game keys, function keys, strength, device support, try it). */
@Composable
fun VibrationRows(settings: SettingsStore) {
    val scope = rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val support = remember { vibeSupport(ctx) }
    val vib = remember { vibrator(ctx) }
    val game by settings.bool(SettingKeys.vibrate).asState(false)
    val cart by settings.bool(SettingKeys.cartridgeRumble).asState(false)
    val func by settings.string(SettingKeys.vibrateFunc).asState(SettingKeys.vibrateFunc.default)
    val level by settings.int(SettingKeys.vibrateLevel).asState(SettingKeys.vibrateLevel.default)
    var drag by remember { mutableStateOf<Int?>(null) }
    Column(Modifier.testTag("vibRows")) {
        Text(stringResource(R.string.vb_title), fontSize = 14.sp, color = GaColors.Ink, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        // only when the device limits vibration (no vibrator, or no strength control)
        if (support != VibeSupport.FULL) Text(
            stringResource(if (support == VibeSupport.NONE) R.string.vb_support_none else R.string.vb_support_duration),
            fontSize = 11.sp, color = if (support == VibeSupport.NONE) GaColors.Accent else GaColors.Muted, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp).testTag("vbSupport"),
        )
        Box(Modifier.testTag("vbGame")) {
            SwitchRow(stringResource(R.string.vb_game), xyz.goosegba.arc.core.designsystem.hapticHint(game), game) { on -> scope.launch { settings.setBool(SettingKeys.vibrate, on) } }
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text(stringResource(R.string.vb_func), fontSize = 15.sp, color = GaColors.Ink, modifier = Modifier.padding(bottom = 4.dp))
            val opts = SettingKeys.vibrateFunc.options
            IdSeg(listOf(stringResource(R.string.vb_func_follow), stringResource(R.string.vb_func_on), stringResource(R.string.vb_func_off)), opts.indexOf(func).coerceAtLeast(0), "vbFunc") { i ->
                scope.launch { settings.setString(SettingKeys.vibrateFunc, opts[i]) }
            }
        }
        SwitchRow(stringResource(R.string.cart_rumble), null, cart) { on -> scope.launch { settings.setBool(SettingKeys.cartridgeRumble, on) } }
        val l = drag ?: level
        Box(Modifier.testTag("vbLevel")) {
            SliderRow(stringResource(R.string.vb_level), "$l", l.toFloat(), SettingKeys.vibrateLevel.min.toFloat()..SettingKeys.vibrateLevel.max.toFloat(), SettingKeys.vibrateLevel.max - SettingKeys.vibrateLevel.min - 1, { drag = it.toInt() }) {
                val n = drag ?: return@SliderRow; drag = null
                vib?.buzz(n)
                scope.launch { settings.setInt(SettingKeys.vibrateLevel, n) }
            }
        }
        if (vib != null) Box(Modifier.testTag("vbTest")) { SettingRow(stringResource(R.string.vb_test), onClick = { vib.buzz(level) }) }
    }
}

@Composable
private fun <T> Flow<T>.asState(initial: T) = produceState(initial, this) { collect { value = it } }
