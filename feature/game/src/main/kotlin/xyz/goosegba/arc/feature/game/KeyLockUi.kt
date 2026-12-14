// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.engine.api.Buttons
import kotlin.math.min

/**
 * E3-G hold colour: teal, so a held key can never be mistaken for the E3-C gold lock (a refused function key).
 */
internal val HoldTeal = Color(0xFF35D0C2)
private val HoldDeep = Color(0xFF0E4F4A)

/** The hold glyph: an arrow pressing down onto a bar ("kept pressed"). */
private fun DrawScope.holdGlyph(c: Offset, r: Float) {
    val w = r * 0.16f
    drawLine(Color.White, c + Offset(0f, -r * 0.5f), c + Offset(0f, r * 0.12f), strokeWidth = w, cap = StrokeCap.Round)
    val head = Path().apply {
        moveTo(c.x - r * 0.34f, c.y - r * 0.08f); lineTo(c.x, c.y + r * 0.22f); lineTo(c.x + r * 0.34f, c.y - r * 0.08f)
    }
    drawPath(head, Color.White, style = Stroke(w, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
    drawLine(Color.White, c + Offset(-r * 0.42f, r * 0.5f), c + Offset(r * 0.42f, r * 0.5f), strokeWidth = w, cap = StrokeCap.Round)
}

/** Round badge with the hold glyph. */
private fun DrawScope.holdBadge(c: Offset, r: Float, chosen: Boolean = true) {
    drawCircle(Color.Black.copy(alpha = 0.35f), r * 1.08f, c + Offset(0f, r * 0.12f))
    drawCircle(if (chosen) HoldTeal else HoldDeep, r, c)
    drawCircle(HoldDeep, r, c, style = Stroke(r * 0.14f))
    holdGlyph(c, r * 0.78f)
}

/** Outline around one key: a ring for round keys, a rounded frame for the flat ones (L/R, SELECT/START). */
private fun DrawScope.keyOutline(k: KeySlot, color: Color, width: Float, dashed: Boolean = false) {
    val fx = if (dashed) PathEffect.dashPathEffect(floatArrayOf(6f * density, 5f * density)) else null
    if (k.round) drawCircle(color, min(k.size.width, k.size.height) / 2f + 4f * density, k.center, style = Stroke(width, pathEffect = fx))
    else {
        val r = k.rect.inflate(4f * density)
        drawRoundRect(color, r.topLeft, r.size, CornerRadius(min(r.width, r.height) / 2f), style = Stroke(width, pathEffect = fx))
    }
}

/** Where a key's badge sits: on its upper-right rim. */
private fun badgeAt(k: KeySlot, density: Float): Offset =
    if (k.round) { val r = min(k.size.width, k.size.height) / 2f; k.center + Offset(r * 0.74f, -r * 0.74f) }
    else Offset(k.rect.right - 2f * density, k.rect.top + 2f * density)

private val DIR_VEC = mapOf(Buttons.UP to Offset(0f, -1f), Buttons.DOWN to Offset(0f, 1f), Buttons.LEFT to Offset(-1f, 0f), Buttons.RIGHT to Offset(1f, 0f))

/** In-game: every locked key gets the teal ring and badge; locked D-pad directions get a badge at their arrow. */
fun DrawScope.drawHoldMarks(slots: List<KeySlot>, locks: Set<String>, platform: Platform) {
    val br = 9f * density
    for (k in slots) {
        if (k.key == PadKey.DPAD) {
            val r = k.size.width / 2f
            for ((id, bit) in KeyLocks.DIRS) if (id in locks) holdBadge(k.center + DIR_VEC.getValue(bit) * (r * 1.02f), br)
            continue
        }
        if (k.id !in locks) continue
        keyOutline(k, HoldTeal.copy(alpha = 0.35f), 7f * density)
        keyOutline(k, HoldTeal, 2.4f * density)
        holdBadge(badgeAt(k, density), br)
    }
}

/**
 * Picker: keys that cannot be locked are dimmed; lockable ones have a dashed teal frame; chosen ones the full hold mark.
 * The D-pad shows four direction targets.
 */
fun DrawScope.drawLockPicker(slots: List<KeySlot>, chosen: Set<String>, platform: Platform) {
    val br = 9f * density
    for (k in slots) {
        when {
            k.key == PadKey.DPAD -> {
                val r = k.size.width / 2f
                for ((id, bit) in KeyLocks.DIRS) {
                    val at = k.center + DIR_VEC.getValue(bit) * (r * 1.02f)
                    if (id in chosen) holdBadge(at, br)
                    else drawCircle(HoldTeal, br, at, style = Stroke(2f * density, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f * density, 3f * density))))
                }
            }
            !KeyLocks.lockable(k.key, k.custom) -> {
                if (k.round) drawCircle(Color.Black.copy(alpha = 0.62f), min(k.size.width, k.size.height) / 2f + 1f * density, k.center)
                else { val r = k.rect.inflate(1f * density); drawRoundRect(Color.Black.copy(alpha = 0.62f), r.topLeft, r.size, CornerRadius(min(r.width, r.height) / 2f)) }
            }
            k.id in chosen -> { keyOutline(k, HoldTeal.copy(alpha = 0.35f), 7f * density); keyOutline(k, HoldTeal, 2.4f * density); holdBadge(badgeAt(k, density), br) }
            else -> keyOutline(k, HoldTeal.copy(alpha = 0.9f), 1.8f * density, dashed = true)
        }
    }
}

/** Picker bar: what to do, what is chosen, cancel / lock. The game is held while it is open. */
@Composable
internal fun KeyLockPickerBar(chosen: List<String>, onCancel: () -> Unit, onLock: () -> Unit, modifier: Modifier) {
    Column(
        modifier.widthIn(max = 560.dp).clip(RoundedCornerShape(14.dp)).background(GaColors.Tray.copy(alpha = 0.95f))
            .border(1.dp, HoldTeal, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 10.dp).testTag("keyLockPicker"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.kl_title), color = HoldTeal, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.kl_pick_hint), color = GaColors.Ink, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
        Text(
            if (chosen.isEmpty()) stringResource(R.string.kl_none) else stringResource(R.string.kl_chosen, chosen.joinToString(" · ")),
            color = if (chosen.isEmpty()) GaColors.Muted else HoldTeal, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 6.dp).testTag("keyLockChosen"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
            LockBtn(stringResource(R.string.kl_cancel), "keyLockCancel", false, true, onCancel)
            LockBtn(stringResource(R.string.kl_lock), "keyLockApply", true, chosen.isNotEmpty(), onLock)
        }
    }
}

/** In-game bar while keys are locked: which ones, and "全部解除". Its touches never reach the pad below. */
@Composable
internal fun KeyLockBar(labels: List<String>, onReleaseAll: () -> Unit, modifier: Modifier) {
    Row(
        modifier.clip(RoundedCornerShape(18.dp)).background(Color(0xE0161B21)).border(1.dp, HoldTeal.copy(alpha = 0.8f), RoundedCornerShape(18.dp))
            .padding(start = 12.dp, end = 4.dp, top = 3.dp, bottom = 3.dp).testTag("keyLockBar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.kl_bar, labels.joinToString(" · ")), color = HoldTeal, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1,
            modifier = Modifier.testTag("keyLockBarText"))
        Box(
            Modifier.padding(start = 8.dp).heightIn(min = 32.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFF2B333C))
                .clickable(role = Role.Button, onClick = onReleaseAll).padding(horizontal = 10.dp).testTag("keyLockReleaseAll"),
            contentAlignment = Alignment.Center,
        ) { Text(stringResource(R.string.kl_release_all), color = GaColors.Ink, fontSize = 12.sp) }
    }
}

@Composable
private fun LockBtn(text: String, tag: String, primary: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(10.dp))
            .background(if (primary && enabled) HoldTeal else Color(0xFF59606A).copy(alpha = if (enabled) 0.55f else 0.3f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 18.dp).testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Text(text, fontSize = 14.sp, color = if (primary && enabled) Color(0xFF062824) else GaColors.Ink.copy(alpha = if (enabled) 1f else 0.5f), fontWeight = if (primary) FontWeight.Bold else FontWeight.Normal) }
}
