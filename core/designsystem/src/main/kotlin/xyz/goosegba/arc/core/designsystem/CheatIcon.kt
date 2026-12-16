// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.dp

/** Original chip and lightning mark. The adjacent button label supplies its accessible name. */
@Composable
fun CheatIcon(modifier: Modifier = Modifier, add: Boolean = false, onAccent: Boolean = false) {
    val bolt = remember {
        Path().apply {
            moveTo(13.4f, 5.8f)
            lineTo(7.8f, 13f)
            lineTo(11.3f, 13f)
            lineTo(10.4f, 18.2f)
            lineTo(16.2f, 10.8f)
            lineTo(12.6f, 10.8f)
            close()
        }
    }
    val face = remember(onAccent) {
        val colors = if (onAccent) listOf(GaColors.Navy, GaColors.OnAccent) else listOf(Color(0xFFFFDB78), Color(0xFFF79027))
        Brush.linearGradient(colors, Offset(5f, 4f), Offset(17f, 20f))
    }
    val ink = if (onAccent) GaColors.OnAccent else GaColors.Accent
    val cut = if (onAccent) GaColors.Accent else GaColors.Well
    Canvas(modifier.size(24.dp)) {
        scale(size.minDimension / 24f, pivot = Offset.Zero) {
            for (i in 8..16 step 4) {
                val p = i.toFloat()
                drawLine(ink, Offset(p, 1.6f), Offset(p, 22.4f), 1.8f, StrokeCap.Round)
                drawLine(ink, Offset(1.6f, p), Offset(22.4f, p), 1.8f, StrokeCap.Round)
            }
            drawRoundRect(face, Offset(4f, 4f), Size(16f, 16f), CornerRadius(3.5f))
            drawPath(bolt, cut)
            if (add) {
                val badge = Offset(18.5f, 18.5f)
                drawCircle(cut, 6.2f, badge)
                drawCircle(ink, 5f, badge)
                drawLine(cut, Offset(15.9f, badge.y), Offset(21.1f, badge.y), 1.8f, StrokeCap.Round)
                drawLine(cut, Offset(badge.x, 15.9f), Offset(badge.x, 21.1f), 1.8f, StrokeCap.Round)
            }
        }
    }
}
