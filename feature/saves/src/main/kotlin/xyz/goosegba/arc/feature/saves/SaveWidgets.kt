// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.saves

import android.graphics.BitmapFactory
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaOverlay
import xyz.goosegba.arc.core.i18n.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** Colours of the pause menu and save rows, measured on S06-01 / S06-03 (DESIGN_TOKENS_APPLIED §8). */
object SaveColors {
    /** Big buttons, grid cells, small slot buttons. */
    val Button = Color(0xFF202B38)
    val ButtonEdge = Color(0xFF3B4550)
    val ButtonDisabled = Color(0xFF1A2430)
    val WellRim = Color(0xFF515D69)
    val WellRing = Color(0xFF080D13)
    val WellEdge = Color(0xFF1B2632)
    val WellFace = Color(0xFF0B1119)
}

fun timeShort(ms: Long): String = SimpleDateFormat("MM-dd HH:mm", Locale.ROOT).format(Date(ms))
fun timeLong(ms: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date(ms))
fun stampForFile(ms: Long): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(ms))

fun sizeText(bytes: Long): String = when {
    bytes >= 1L shl 20 -> "%.1f MB".format(Locale.ROOT, bytes / 1048576.0)
    bytes >= 1024 -> "${bytes / 1024} KB"
    else -> "$bytes B"
}

/** Slot name in the pause timeline ("快速存档" / "槽 n", S06-01) or in lists ("快速存档槽" / "便捷存档槽 n", S06-07). */
@Composable
fun slotName(slot: Int, list: Boolean = false): String = when {
    slot == 0 && list -> stringResource(R.string.sv_quick_slot_list)
    slot == 0 -> stringResource(R.string.sv_quick_slot)
    list -> stringResource(R.string.sv_slot_list, slot)
    else -> stringResource(R.string.sv_slot, slot)
}

@Composable
fun rememberThumb(bytes: ByteArray?): ImageBitmap? = remember(bytes?.contentHashCode()) {
    bytes?.takeIf { it.isNotEmpty() }?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }.getOrNull() }
}

/**
 * Screenshot well (UI_SPEC §10): light rim, dark ring, sunken face with the thumbnail inside; same
 * language as the library's cartridge slots.
 */
@Composable
fun SlotWell(thumb: ImageBitmap?, width: Dp, height: Dp, modifier: Modifier = Modifier, radius: Dp = 9.dp) {
    val outer = RoundedCornerShape(radius)
    Box(
        modifier.size(width, height).clip(outer).background(SaveColors.WellRing).border(1.dp, SaveColors.WellRim, outer).padding(3.dp),
    ) {
        val inner = RoundedCornerShape((radius - 3.dp).coerceAtLeast(2.dp))
        if (thumb != null) {
            Image(thumb, null, Modifier.fillMaxSize().clip(inner), contentScale = ContentScale.Fit, filterQuality = FilterQuality.None)
        } else {
            Box(Modifier.fillMaxSize().clip(inner).background(SaveColors.WellFace).border(2.dp, SaveColors.WellEdge, inner))
        }
    }
}

/** Small rounded text button of the slot cards ("保存" orange / "读取"), S06-01. */
@Composable
fun SlotButton(text: String, accent: Boolean, enabled: Boolean, modifier: Modifier = Modifier, tag: String? = null, onClick: () -> Unit) {
    Box(
        modifier.height(29.dp).clip(RoundedCornerShape(8.dp)).background(if (enabled) SaveColors.Button else SaveColors.ButtonDisabled)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = when { !enabled -> GaColors.Faint; accent -> GaColors.Accent; else -> GaColors.Ink })
    }
}

/** Section title inside a sheet ("游戏内存档（SAV）", "即时存档 · 长按拖动排序"). */
@Composable
fun SectionTitle(text: String) {
    Text(text, fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
}

/** A row of the save manager (S06-08): icon/thumbnail, title, detail, text buttons on the right. */
data class RowButton(val text: String, val danger: Boolean = false, val enabled: Boolean = true, val tag: String? = null, val accent: Boolean = false, val onClick: () -> Unit)

@Composable
fun SaveRow(lead: @Composable BoxScope.() -> Unit, title: String, detail: String?, buttons: List<RowButton>, tag: String? = null, warn: String? = null) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp).then(if (tag != null) Modifier.testTag(tag) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(60.dp), contentAlignment = Alignment.Center, content = lead)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = GaColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, fontSize = 12.sp, color = GaColors.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (warn != null) Text(warn, fontSize = 12.sp, color = GaColors.Danger, maxLines = 2)
        }
        for (b in buttons) {
            Text(
                b.text, fontSize = 15.sp,
                color = when { !b.enabled -> GaColors.Faint; b.danger -> GaColors.Danger; b.accent -> GaColors.Accent; else -> GaColors.Ink },
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).then(if (b.enabled) Modifier.clickable(onClick = b.onClick) else Modifier)
                    .padding(horizontal = 9.dp, vertical = 8.dp).then(if (b.tag != null) Modifier.testTag(b.tag) else Modifier),
            )
        }
    }
}

/** The orange ▣ mark used for SAV / backup rows (S06-08). */
@Composable
fun SavMark() {
    Box(Modifier.size(15.dp).border(1.5.dp, GaColors.Accent, RoundedCornerShape(2.dp)).padding(3.5.dp).background(GaColors.Accent))
}

@Composable
fun Hairline() = Box(Modifier.padding(vertical = 6.dp).fillMaxWidth().height(1.dp).background(GaOverlay.Edge))

/**
 * Long-press drag re-ordering (F-SLOT-03, A-17): after ~0.45 s the item lifts (scale, shadow, haptic),
 * follows the finger, the others slide out of the way, the strip scrolls at its edges, and releasing
 * reports the new order of ids. Only the display order changes — ids stay attached to their content.
 */
@Composable
fun <T> ReorderableStrip(
    ids: List<T>,
    pitch: Dp,
    vertical: Boolean,
    scroll: ScrollState,
    onDrop: (List<T>) -> Unit,
    modifier: Modifier = Modifier,
    /** Where the strip starts inside the scrolled content (px); 0 when the strip is the scrolled content itself. */
    offsetInScroll: () -> Float = { 0f },
    item: @Composable (id: T, lifted: Boolean) -> Unit,
) {
    val order = remember { mutableStateListOf<T>() }
    var dragging by remember { mutableStateOf<T?>(null) }
    // Follow the caller's order whenever nothing is being dragged.
    if (dragging == null && order.toList() != ids) { order.clear(); order.addAll(ids) }
    var dragDelta by remember { mutableFloatStateOf(0f) }
    var edgeSpeed by remember { mutableFloatStateOf(0f) }
    val haptic = LocalHapticFeedback.current
    val pitchPx = with(LocalDensity.current) { pitch.toPx() }
    val drop by rememberUpdatedState(onDrop)
    val viewport = scroll.viewportSize.toFloat()

    // Auto-scroll while the lifted item is held near an edge.
    LaunchedEffect(dragging) {
        while (dragging != null) {
            if (edgeSpeed != 0f) {
                val before = scroll.value
                scroll.scrollBy(edgeSpeed)
                dragDelta += scroll.value - before
                settle(order, dragging, pitchPx, { dragDelta }, { dragDelta = it })
            }
            delay(16)
        }
    }

    Box(modifier.then(if (vertical) Modifier.height(pitch * ids.size) else Modifier.width(pitch * ids.size))) {
        for (id in ids) {
            val index = order.indexOf(id).coerceAtLeast(0)
            val lifted = dragging == id
            val pos by animateFloatAsState(index * pitchPx, tween(if (lifted) 0 else 160), label = "reorder")
            val scale by animateFloatAsState(if (lifted) 1.06f else 1f, tween(120), label = "lift")
            Box(
                Modifier
                    .zIndex(if (lifted) 1f else 0f)
                    .graphicsLayer {
                        val p = if (lifted) index * pitchPx + dragDelta else pos
                        if (vertical) translationY = p else translationX = p
                        scaleX = scale; scaleY = scale
                    }
                    .then(if (lifted) Modifier.shadow(10.dp, RoundedCornerShape(12.dp)).background(GaColors.Surface, RoundedCornerShape(12.dp)) else Modifier)
                    .pointerInput(id) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { dragging = id; dragDelta = 0f; haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                            onDragEnd = { dragging = null; dragDelta = 0f; edgeSpeed = 0f; drop(order.toList()) },
                            onDragCancel = { dragging = null; dragDelta = 0f; edgeSpeed = 0f; order.clear(); order.addAll(ids) },
                        ) { change, amount ->
                            change.consume()
                            dragDelta += if (vertical) amount.y else amount.x
                            settle(order, id, pitchPx, { dragDelta }, { dragDelta = it })
                            // Edge auto-scroll: position of the item inside the visible part.
                            val onScreen = offsetInScroll() + order.indexOf(id) * pitchPx + dragDelta - scroll.value
                            edgeSpeed = when {
                                viewport <= 0f -> 0f
                                onScreen < pitchPx * 0.3f -> -12f
                                onScreen + pitchPx > viewport - pitchPx * 0.3f -> 12f
                                else -> 0f
                            }
                        }
                    },
            ) { item(id, lifted) }
        }
    }
}

/** Moves the dragged id one place whenever it has travelled past half a neighbour. */
private fun <T> settle(order: MutableList<T>, id: T?, pitchPx: Float, get: () -> Float, set: (Float) -> Unit) {
    if (id == null) return
    var i = order.indexOf(id)
    while (get() > pitchPx / 2 && i < order.size - 1) { order.removeAt(i); order.add(i + 1, id); i++; set(get() - pitchPx) }
    while (get() < -pitchPx / 2 && i > 0) { order.removeAt(i); order.add(i - 1, id); i--; set(get() + pitchPx) }
}
