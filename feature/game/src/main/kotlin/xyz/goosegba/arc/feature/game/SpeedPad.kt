// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.i18n.R

/** Only the individual keys hit-test. Gameplay, including a second finger on the DS, stays live. */
@Composable
internal fun SpeedPad(
    controls: SpeedControls, rate: Int, opacity: Float, canSlow: () -> Boolean,
    onNormal: () -> Unit, onBounds: (Rect) -> Unit, obstacles: () -> List<PerfObstacle>,
) {
    val manual = controls.manual
    val visible = controls.config.showButton
    if (!manual && !visible && rate == 100) return
    var origin by remember { mutableStateOf<Offset?>(null) }
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(6.dp)
        .onGloballyPositioned { origin = it.positionInRoot() }) {
        val at = origin ?: return@BoxWithConstraints
        val avoid = obstacles()
        val minimum = LocalViewConfiguration.current.minimumTouchTargetSize
        val cell = with(LocalDensity.current) { kotlin.math.ceil(maxOf(48.dp, minimum.width, minimum.height).toPx()).toInt() }
        val size = with(LocalDensity.current) { cell.toDp() }
        val gap = with(LocalDensity.current) { 6.dp.roundToPx() }
        val points = remember(avoid, constraints, cell, gap, at) {
            val local = avoid.map { (a, weight) ->
                PerfObstacle(AvoidArea(a.l - at.x, a.t - at.y, a.r - at.x, a.b - at.y), weight)
            }
            speedPositions(constraints.maxWidth, constraints.maxHeight, cell, gap, local)
        }
        // Reserve both keys while searching. Revealing 1× during a hold must not move the held key.
        val shown = points.take(if (manual || visible && rate != 100) 2 else 1)
        LaunchedEffect(shown, at, cell) {
            onBounds(if (shown.isEmpty()) Rect.Zero else Rect(
                at.x + shown.minOf { it.x }, at.y + shown.minOf { it.y },
                at.x + shown.maxOf { it.x } + cell, at.y + shown.maxOf { it.y } + cell,
            ))
        }
        shown.forEachIndexed { i, point ->
            Box(Modifier.absoluteOffset { point }.size(size).alpha(if (manual) 1f else opacity.coerceIn(.35f, 1f)),
                contentAlignment = Alignment.Center) {
                if (manual && i == 0) SpeedKey("+1", stringResource(R.string.speed_step_next), "speedNext", true,
                    Modifier.clickable { controls.step() })
                else if (manual) SpeedKey("▶", stringResource(R.string.speed_resume), "speedContinue", false,
                    Modifier.clickable { controls.stepMode(false) })
                else if (visible && i == 0) SlowButton(controls, rate, canSlow)
                else SpeedKey("1×", stringResource(R.string.speed_restore), "speedNormal", false,
                    Modifier.clickable(onClick = onNormal))
            }
        }
    }
}

/** A weighted search alone may still cover the touch LCD on a crowded layout.
 * Enforce hard exclusions for the entire hit box, then try a column or detached keys.
 * With no usable room the pause menu and controller remain available. */
internal fun speedPositions(w: Int, h: Int, cell: Int, gap: Int, obstacles: List<PerfObstacle>): List<IntOffset> {
    if (w < cell || h < cell) return emptyList()
    val span = cell * 2 + gap
    fun locate(bw: Int, bh: Int, avoid: List<PerfObstacle> = obstacles): IntOffset? {
        if (bw > w || bh > h) return null
        val (x, y) = PerfAutoPlace.place(w.toFloat(), h.toFloat(), bw.toFloat(), bh.toFloat(), avoid,
            cell * 1.25f, h * .32f, cell / 2f, gap.toFloat())
        val target = LivePosition.fromPixels(x, y, w - bw, h - bh)
        val (l, t) = target.place(w, h, bw, bh, avoid, gap) ?: target.place(w, h, bw, bh, avoid, 0) ?: return null
        return IntOffset(l, t)
    }
    locate(span, cell)?.let { return listOf(it, it + IntOffset(cell + gap, 0)) }
    locate(cell, span)?.let { return listOf(it, it + IntOffset(0, cell + gap)) }
    val first = locate(cell, cell) ?: return emptyList()
    val x = first.x.toFloat()
    val y = first.y.toFloat()
    val key = PerfObstacle(AvoidArea(x, y, x + cell, y + cell), PerfAutoPlace.KEY)
    return listOfNotNull(first, locate(cell, cell, obstacles + key))
}

@Composable
private fun SlowButton(controls: SpeedControls, rate: Int, canSlow: () -> Boolean) {
    val permit by rememberUpdatedState(canSlow)
    val icon = if (rate != 100) SpeedConfig.number(rate) + "×" else stringResource(R.string.speed_slow)
    SpeedKey(icon, stringResource(R.string.speed_hold), "speedSlow", rate < 100, Modifier.semantics {
        onClick {
            val accepted = controls.config.percent < 100 || permit()
            if (accepted) controls.slowToggle()
            accepted
        }
    }.pointerInput(controls) {
        try {
            awaitEachGesture {
                val press = awaitFirstDown()
                press.consume()
                if (controls.config.percent >= 100 && !permit()) return@awaitEachGesture
                controls.touchSlow = true
                var moved = false
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == press.id } ?: break
                    if (change.isConsumed) break
                    if ((change.position - press.position).getDistance() > viewConfiguration.touchSlop) moved = true
                    change.consume()
                    if (!change.pressed) {
                        if (controls.touchSlow && !moved && change.uptimeMillis - press.uptimeMillis < 250) controls.slowToggle()
                        break
                    }
                }
                controls.touchSlow = false
            }
        } finally {
            controls.touchSlow = false
        }
    })
}

@Composable
private fun SpeedKey(text: String, label: String, tag: String, active: Boolean, input: Modifier) {
    val color by animateColorAsState(if (active) GaColors.Accent else Color(0xE622252B), label = "speedKey")
    Box(Modifier.fillMaxSize().clip(CircleShape)
        .background(color)
        .testTag(tag).semantics { contentDescription = label; role = Role.Button }.then(input),
        contentAlignment = Alignment.Center) {
        Text(text, fontSize = if (text.length > 4) 11.sp else 14.sp, maxLines = 1,
            color = if (active) Color.Black else GaColors.Ink)
    }
}
