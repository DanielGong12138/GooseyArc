// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import xyz.goosegba.arc.core.designsystem.GaColors
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.model.BallMaterial
import xyz.goosegba.arc.core.model.GlassBall
import xyz.goosegba.arc.core.model.MotionDir
import xyz.goosegba.arc.core.model.MotionMode
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.SettingKeys
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * X-MOTION-03: what the pad needs to draw the glass container in place of the D-pad. Its fields are snapshot states
 * read only inside the pad's draw block, so moving the ball redraws that canvas and recomposes nothing.
 */
class GlassView(val material: BallMaterial) {
    var x by mutableFloatStateOf(0f)        // ball centre, container radii, +y up
    var y by mutableFloatStateOf(0f)
    var roll by mutableFloatStateOf(0f)     // rolled angle (rad) for the moving inner swirl
    var flash by mutableFloatStateOf(0f)    // wall glint 0..1
    var flashAngle by mutableFloatStateOf(0f)
    var dirs by mutableIntStateOf(0)        // tilt directions given to the game (lit ticks), never the ball position
    var simulated = false                   // drawn with the "simulated tilt" mark (tests / demo)
    // diagnostics: frames drawn by the loop, physics steps run
    var frames = 0L; internal set
}

/** Material colours (original): centre tint, edge, and how opaque the body is. */
private data class Glass(val core: Color, val edge: Color, val body: Float, val metal: Boolean = false)

private fun glassOf(m: BallMaterial) = when (m) {
    BallMaterial.ICE -> Glass(Color(0xFFCDEFFF), Color(0xFF4F9AD0), 0.55f)
    BallMaterial.EMERALD -> Glass(Color(0xFFA8F5CF), Color(0xFF1C8A57), 0.6f)
    BallMaterial.AMBER -> Glass(Color(0xFFFFD99A), Color(0xFFB86E12), 0.62f)
    BallMaterial.AMETHYST -> Glass(Color(0xFFE2C6FF), Color(0xFF6F45B8), 0.6f)
    BallMaterial.LIQUID_SILVER -> Glass(Color(0xFFF4F6F9), Color(0xFF6E7681), 1f, metal = true)
    BallMaterial.OBSIDIAN -> Glass(Color(0xFF5A6070), Color(0xFF0B0D12), 0.92f)
}

fun ballMaterialOf(s: String): BallMaterial = when (s) {
    "emerald" -> BallMaterial.EMERALD; "amber" -> BallMaterial.AMBER; "amethyst" -> BallMaterial.AMETHYST
    "silver" -> BallMaterial.LIQUID_SILVER; "obsidian" -> BallMaterial.OBSIDIAN; else -> BallMaterial.ICE
}

/**
 * The glass container: a dark metal rim, a sunken well with fine direction ticks (the tilt directions sent to the game
 * light up), and the ball with contact shadow, body tint, refraction crescent, moving inner swirl and a specular glint.
 * Same size and centre as the D-pad slot. [a] = key opacity.
 */
fun DrawScope.drawGlassContainer(c: Offset, r: Float, g: GlassView, platform: Platform, a: Float) {
    val mat = glassOf(g.material)
    // rim and well
    drawCircle(Brush.radialGradient(listOf(Color(0xFF3A414B), Color(0xFF1B2027), Color(0xFF0E1216)), center = c - Offset(r * 0.3f, r * 0.35f), radius = r * 1.5f), radius = r * 1.07f, center = c, alpha = a)
    drawCircle(Color(0x33FFFFFF), radius = r * 1.06f, center = c, style = Stroke(r * 0.012f), alpha = a)
    val well = r * 0.93f
    drawCircle(Brush.radialGradient(listOf(Color(0xFF232A33), Color(0xFF161B21), Color(0xFF07090C)), center = c + Offset(0f, r * 0.08f), radius = well), radius = well, center = c, alpha = a)
    // inner shadow at the top edge, a faint reflected light at the bottom edge
    drawCircle(Brush.verticalGradient(0f to Color(0x66000000), 0.35f to Color.Transparent, 0.85f to Color.Transparent, 1f to Color(0x14FFFFFF), startY = c.y - well, endY = c.y + well), radius = well, center = c, alpha = a)
    val hot = GaColors.platformAccent(platform)
    for (i in 0 until 8) {
        val t = Math.toRadians(i * 45.0 - 90.0)
        val dx = cos(t).toFloat(); val dy = sin(t).toFloat()
        val lit = when (i) {
            0 -> g.dirs and MotionDir.UP != 0 && g.dirs and (MotionDir.LEFT or MotionDir.RIGHT) == 0
            2 -> g.dirs and MotionDir.RIGHT != 0 && g.dirs and (MotionDir.UP or MotionDir.DOWN) == 0
            4 -> g.dirs and MotionDir.DOWN != 0 && g.dirs and (MotionDir.LEFT or MotionDir.RIGHT) == 0
            6 -> g.dirs and MotionDir.LEFT != 0 && g.dirs and (MotionDir.UP or MotionDir.DOWN) == 0
            1 -> g.dirs == (MotionDir.UP or MotionDir.RIGHT); 3 -> g.dirs == (MotionDir.DOWN or MotionDir.RIGHT)
            5 -> g.dirs == (MotionDir.DOWN or MotionDir.LEFT); else -> g.dirs == (MotionDir.UP or MotionDir.LEFT)
        }
        val col = if (lit) hot else if (i % 2 == 0) Color(0xFF4A525C) else Color(0xFF2E343C)
        drawLine(col.copy(alpha = a), c + Offset(dx, dy) * well * 0.84f, c + Offset(dx, dy) * well * 0.96f, strokeWidth = (if (lit) 2.6f else 1.4f) * density, cap = StrokeCap.Round)
    }
    // wall glint where the ball last hit
    if (g.flash > 0.01f) {
        val deg = Math.toDegrees(-g.flashAngle.toDouble()).toFloat()
        drawArc(Color.White.copy(alpha = 0.55f * g.flash * a), deg - 18f, 36f, false, topLeft = c - Offset(well, well), size = Size(well * 2, well * 2), style = Stroke(r * 0.035f, cap = StrokeCap.Round))
    }
    // ball
    val br = well * GlassBallDefaults.R
    val bc = c + Offset(g.x, -g.y) * well
    drawOval(Brush.radialGradient(listOf(Color(0x88000000), Color.Transparent), center = bc + Offset(br * 0.18f, br * 0.32f), radius = br * 1.15f),
        topLeft = bc + Offset(-br * 0.95f, -br * 0.6f), size = Size(br * 2.3f, br * 2.1f), alpha = a)
    // body: edge colour at the rim, tinted centre (more see-through for glass, solid for metal)
    drawCircle(Brush.radialGradient(listOf(mat.core.copy(alpha = mat.body), mat.edge.copy(alpha = (mat.body + 0.35f).coerceAtMost(1f)), mat.edge), center = bc - Offset(br * 0.2f, br * 0.25f), radius = br * 1.25f), radius = br, center = bc, alpha = a)
    // inner swirl turning with the rolled distance (the ball looks like it rolls, not slides)
    rotate(Math.toDegrees(g.roll.toDouble()).toFloat(), pivot = bc) {
        drawArc(Color.White.copy(alpha = if (mat.metal) 0.18f else 0.22f), 200f, 110f, false, topLeft = bc - Offset(br * 0.62f, br * 0.62f), size = Size(br * 1.24f, br * 1.24f), style = Stroke(br * 0.07f, cap = StrokeCap.Round), alpha = a)
        drawArc(mat.edge.copy(alpha = 0.35f), 20f, 80f, false, topLeft = bc - Offset(br * 0.4f, br * 0.4f), size = Size(br * 0.8f, br * 0.8f), style = Stroke(br * 0.05f, cap = StrokeCap.Round), alpha = a)
    }
    // refraction: light gathered on the side away from the light (bottom right)
    drawArc(Brush.radialGradient(listOf(mat.core.copy(alpha = 0.9f), Color.Transparent), center = bc + Offset(br * 0.35f, br * 0.45f), radius = br * 0.7f),
        10f, 100f, false, topLeft = bc - Offset(br * 0.86f, br * 0.86f), size = Size(br * 1.72f, br * 1.72f), style = Stroke(br * 0.16f, cap = StrokeCap.Round), alpha = a * (if (mat.metal) 0.5f else 1f))
    // rim and specular glint (the light is fixed above-left; the glint shifts a little as the ball moves across the well)
    drawCircle(Color.White.copy(alpha = 0.28f), radius = br, center = bc, style = Stroke(br * 0.05f), alpha = a)
    val gl = bc + Offset(-br * (0.34f + g.x * 0.08f), -br * (0.38f - g.y * 0.08f))
    drawOval(Color.White.copy(alpha = 0.85f), topLeft = gl - Offset(br * 0.2f, br * 0.13f), size = Size(br * 0.4f, br * 0.26f), alpha = a)
    drawCircle(Color.White.copy(alpha = 0.9f), radius = br * 0.06f, center = bc + Offset(br * 0.42f, -br * 0.1f), alpha = a * 0.6f)
    if (g.simulated) drawCircle(Color(0xFFFFB020), radius = r * 0.06f, center = c + Offset(r * 0.78f, -r * 0.78f), alpha = a)
}

object GlassBallDefaults { const val R = 0.30f }

/**
 * Runs the ball for the game screen while the glass or mixed mode is on: physics from the controller's calibrated tilt
 * on a monotonic clock (independent of game speed and display rate), the wall sounds and optional vibration. The loop
 * idles (100 ms checks, no frames) while the ball rests, the game is paused or the app is in the background.
 * Visual rate by power mode: performance and balanced every frame, saver about 30 Hz (input is never throttled).
 */
@Composable
fun rememberGlassView(ctl: MotionController, settings: SettingsStore, runtime: GameRuntime): GlassView? {
    val ctx = LocalContext.current
    val matName by settings.string(SettingKeys.ballMaterial).collectAsState(initial = SettingKeys.ballMaterial.default)
    val soundOn by settings.bool(SettingKeys.motionSound).collectAsState(initial = true)
    val soundVol by settings.int(SettingKeys.motionSoundVolume).collectAsState(initial = SettingKeys.motionSoundVolume.default)
    val vibOn by settings.bool(SettingKeys.motionVibrate).collectAsState(initial = false)
    val muted by settings.bool(SettingKeys.muted).collectAsState(initial = false)
    val power by settings.string(SettingKeys.powerMode).collectAsState(initial = SettingKeys.powerMode.default)
    val reduce by settings.bool(SettingKeys.reduceMotion).collectAsState(initial = false)
    val mode = ctl.configState.value.mode
    if (mode == MotionMode.DPAD) return null
    val view = remember(matName) { GlassView(ballMaterialOf(matName)).also { it.simulated = ctl.simulated } }
    val player = remember { GlassSoundPlayer(ctx) }
    DisposableEffect(player) { onDispose { player.release() } }
    val vib = remember { vibrator(ctx) }
    LaunchedEffect(soundOn, soundVol, muted) { player.enabled = soundOn && !muted; player.volume = soundVol / 100f }
    LaunchedEffect(view, power, reduce, vibOn) {
        val ball = ctl.ball
        ball.reset()
        var lastDraw = 0L
        while (isActive) {
            val live = ctl.wanted
            player.allowed = live
            if (!live) { player.stopAll(); ball.reset(); view.x = 0f; view.y = 0f; view.dirs = 0; view.flash = 0f; delay(100); continue }
            // at rest (level, or held still against the wall): no frames; check the tilt every 50 ms
            if (ball.resting && !reduce) {
                view.dirs = ctl.bits; view.flash = 0f; delay(if (ctl.usesGyro) 16 else 50)
                val n0 = SystemClock.elapsedRealtimeNanos()
                if (ctl.usesGyro) ball.follow(ctl.relative, n0, ctl.config.triggerDeg + xyz.goosegba.arc.core.model.GyroAim.RANGE_DEG, ctl.config.sensitivity)
                else ball.advance(ctl.relative, n0, ctl.config.sensitivity)
                continue
            }
            withFrameNanos { }
            val ns = SystemClock.elapsedRealtimeNanos()
            val tilt = ctl.relative
            if (reduce) {
                // reduced motion: no rolling or bouncing; the ball sits where the tilt points (still a live direction display)
                val t = tilt ?: xyz.goosegba.arc.core.model.TiltMath.Tilt(0f, 0f)
                val k = ball.limit / 30f
                val px = (t.roll * k).coerceIn(-ball.limit, ball.limit); val py = (t.pitch * k).coerceIn(-ball.limit, ball.limit)
                val d = hypot(px, py); val s = if (d > ball.limit) ball.limit / d else 1f
                view.x = px * s; view.y = py * s; view.dirs = ctl.bits; view.frames++
                delay(66); continue
            }
            val oldX = ball.x; val oldY = ball.y
            // gyroscope styles: the ball sits where the reading points (no rolling lag); tilt style: rolling physics
            val hits = if (ctl.usesGyro) ball.follow(tilt, ns, ctl.config.triggerDeg + xyz.goosegba.arc.core.model.GyroAim.RANGE_DEG, ctl.config.sensitivity)
                else ball.advance(tilt, ns, ctl.config.sensitivity)
            if (hits.isNotEmpty()) {
                player.onHits(hits)
                val h = hits.first()
                view.flash = (h.speed / 3f).coerceIn(0.2f, 1f); view.flashAngle = h.angle
                if (vibOn && h.speed > 1.2f) vib?.buzz(2)
            }
            val minGap = if (power == "saver") 33_000_000L else 0L
            if (ns - lastDraw >= minGap) {
                lastDraw = ns
                view.roll += hypot(ball.x - oldX, ball.y - oldY) / GlassBallDefaults.R * (if (ball.x - oldX >= 0) 1 else -1)
                view.x = ball.x; view.y = ball.y; view.dirs = ctl.bits
                view.flash = (view.flash - 0.08f).coerceAtLeast(0f)
                view.frames++
            }
            if (ball.resting) view.flash = 0f
        }
    }
    return view
}
