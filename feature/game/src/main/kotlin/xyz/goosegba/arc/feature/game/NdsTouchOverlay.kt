// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

/** Root-pixel obstacles, safe-area-local result. Reserve the whole hit box over the entire animation. */
internal fun ndsOverlayPosition(
    space: IntSize, size: IntSize, preferred: IntOffset, origin: Offset,
    minimum: Int, rise: Int, obstacles: List<PerfObstacle>,
): IntOffset? {
    val padX = (minimum - size.width).coerceAtLeast(0).plus(1) / 2 + 1
    val padY = (minimum - size.height).coerceAtLeast(0).plus(1) / 2 + 1
    val w = size.width + 2 * padX
    val h = size.height + 2 * padY + rise
    val local = obstacles.map { (a, weight) ->
        PerfObstacle(AvoidArea(a.l - origin.x, a.t - origin.y, a.r - origin.x, a.b - origin.y), weight)
    }
    val desired = LivePosition.fromPixels(
        (preferred.x - padX).toFloat(), (preferred.y - padY - rise).toFloat(), space.width - w, space.height - h,
    )
    val (x, y) = desired.place(space.width, space.height, w, h, local, 0) ?: return null
    return IntOffset(x + padX, y + padY + rise)
}

/** Render the interactive child only at a legal location. A fallback must have no pointer handler. */
@Composable
internal fun NdsTouchOverlay(
    ndsObstacles: (() -> List<PerfObstacle>)?,
    top: Dp,
    start: Dp? = null,
    rise: Dp = 0.dp,
    passive: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val safe = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
    if (ndsObstacles == null) {
        // The key lock bar on single-screen platforms keeps its original placement.
        Box(safe.padding(top = top), contentAlignment = Alignment.TopCenter) { content() }
        return
    }
    var origin by remember { mutableStateOf<Offset?>(null) }
    val target = LocalViewConfiguration.current.minimumTouchTargetSize
    SubcomposeLayout(safe.onGloballyPositioned { origin = it.positionInRoot() }) { limits ->
        val space = IntSize(limits.maxWidth, limits.maxHeight)
        val loose = limits.copy(minWidth = 0, minHeight = 0)
        val child = subcompose(true, content).single().measure(loose)
        val x = when {
            start == null -> (space.width - child.width) / 2
            layoutDirection == LayoutDirection.Rtl -> space.width - child.width - start.roundToPx()
            else -> start.roundToPx()
        }
        val wanted = IntOffset(x, top.roundToPx())
        val position = origin?.let {
            ndsOverlayPosition(space, IntSize(child.width, child.height), wanted, it,
                ceil(maxOf(48.dp, target.width, target.height).toPx()).toInt(), ceil(rise.toPx()).toInt(), ndsObstacles())
        }
        val fallback = if (position == null && passive != null) subcompose(false, passive).single().measure(loose) else null
        layout(space.width, space.height) {
            if (position != null) child.place(position)
            else fallback?.place(x.coerceIn(0, space.width - fallback.width), wanted.y.coerceAtMost(space.height - fallback.height))
        }
    }
}
