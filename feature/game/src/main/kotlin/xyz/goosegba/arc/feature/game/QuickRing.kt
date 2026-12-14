// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.composed
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaOverlay
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** One quick-menu item as shown (X-PLAY-01). Only items the current game and core can really run are ever passed in. */
data class RingItem(
    val id: String, val icon: String, val label: String, val locked: Boolean = false, val unlocked: Boolean = false,
    /** Preview only: a fixed lock-mark state (0 gone … 1 closed) instead of the animated one. */
    val shackle: Float? = null,
)

/**
 * E3-C texts of the anti-mis-touch states in the hub / list footer: a selected locked item, the separate hold that is
 * unlocking it, and an item unlocked in this session (it runs only on a new, separate pick).
 */
data class GuardTexts(val locked: String = "", val holding: String = "", val unlocked: String = "", val tag: String = "")

/** E3-C: the item being held to unlock ([index], −1 = none) and how far the 1000 ms hold is (0…1). */
data class UnlockState(val index: Int = -1, val progress: Float = 0f)

/** Unit direction of item [i] of [n], first item at the top, clockwise (equal angles, [RingGeometry.step]). */
fun ringDir(i: Int, n: Int): Offset {
    val a = Math.toRadians(RingGeometry.angle(i, n))
    return Offset(sin(a).toFloat(), -cos(a).toFloat())
}

/** Which ring part a point (px, relative to the ring centre) is on: item index, [HUB], or [OUTSIDE] the disc. */
fun ringHit(dx: Float, dy: Float, n: Int, density: Float): Int {
    val d = hypot(dx, dy)
    if (d > RingGeometry.disc(n) * density) return OUTSIDE
    if (d < RingGeometry.HUB / 2f * density) return HUB
    val deg = (Math.toDegrees(atan2(dx.toDouble(), -dy.toDouble())) + 360.0) % 360.0
    val step = RingGeometry.step(n)
    return (((deg + step / 2) / step).toInt()) % n
}
const val HUB = -1
const val OUTSIDE = -2

/**
 * GooseyArc Quick Menu, ring form (X-PLAY-01): a dark machined disc with the items as round keys, the highlighted item in
 * the accent colour and its name in the hub. Every count 5…8 has its own layout ([RingGeometry]). No separate cursor
 * (owner, 2026-12-03): the rim arc, the key's gold edge and the hub text show the selection. [open] 0…1 is the opening / closing
 * animation. Drawing only; [QuickMenuOverlay] adds the touch handling.
 */
@Composable
fun QuickRing(
    items: List<RingItem>,
    selected: Int,
    title: String,
    hint: String,
    anchor: Offset? = null,
    open: Float = 1f,
    lockedHint: String = "",
    modifier: Modifier = Modifier,
    guardTexts: GuardTexts = GuardTexts(locked = lockedHint),
    unlock: UnlockState = UnlockState(),
    onDisc: (Modifier.() -> Modifier) = { this },
) {
    val n = items.size.coerceAtLeast(1)
    val dens = LocalDensity.current.density
    BoxWithConstraints(modifier.fillMaxSize().testTag("quickRing")) {
        val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
        val disc = RingGeometry.disc(n) * dens
        val c = anchor ?: Offset(w / 2f, h / 2f)
        val ctr = RingGeometry.disc(n)
        Box(
            Modifier.offset { IntOffset((c.x - disc).roundToInt(), (c.y - disc).roundToInt()) }.size((ctr * 2).dp)
                .graphicsLayer { val s = 0.72f + 0.28f * open; scaleX = s; scaleY = s; alpha = open }.onDisc().testTag("ringDisc"),
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val cc = Offset(size.width / 2f, size.height / 2f)
                val rDisc = size.width / 2f
                // body: dark machined disc, light cut edge, groove through the keys
                drawCircle(Brush.radialGradient(listOf(Color(0xFF222C38), Color(0xFF141B24)), cc, rDisc), rDisc, cc)
                drawCircle(Color(0xFF3B4550), rDisc - 1.dp.toPx(), cc, style = Stroke(1.5.dp.toPx()))
                drawCircle(Color(0x14FFFFFF), rDisc - 5.dp.toPx(), cc, style = Stroke(1.dp.toPx()))
                drawCircle(Color(0xFF0B1119), RingGeometry.radius(n).dp.toPx(), cc, style = Stroke(RingGeometry.key(n).dp.toPx() + 6.dp.toPx()))
                // the highlighted sector: accent arc on the rim, centred on the selected key
                if (selected in items.indices) {
                    val sweep = RingGeometry.step(n).toFloat()
                    val start = -90f + sweep * selected - sweep / 2f
                    val rr = rDisc - 6.dp.toPx()
                    drawArc(GaColors.Accent, start + 4f, sweep - 8f, false, Offset(cc.x - rr, cc.y - rr), Size(rr * 2, rr * 2), style = Stroke(3.dp.toPx()))
                }
                // small rivets between the keys
                for (i in 0 until n) drawCircle(Color(0xFF3B4550), 2.dp.toPx(), cc + ringDir(2 * i + 1, 2 * n) * RingGeometry.radius(n).dp.toPx())
            }
            items.forEachIndexed { i, it ->
                val d = ringDir(i, n) * RingGeometry.radius(n)
                val k = RingGeometry.key(n)
                RingKey(it, i == selected, k, if (unlock.index == i) unlock.progress else -1f, Modifier.offset((ctr + d.x - k / 2f).dp, (ctr + d.y - k / 2f).dp).testTag("ringItem_${it.id}"))
            }
            // hub
            val sel = items.getOrNull(if (unlock.index >= 0) unlock.index else selected)
            val note = guardNote(sel, unlock, guardTexts)?.replace(" · ", "\n") ?: hint
            Column(
                Modifier.offset((ctr - RingGeometry.HUB / 2f).dp, (ctr - RingGeometry.HUB / 2f).dp).size(RingGeometry.HUB.dp).clip(CircleShape)
                    .background(Brush.verticalGradient(listOf(Color(0xFF263241), Color(0xFF18202A)))).border(1.5.dp, GaOverlay.Edge, CircleShape)
                    .padding(8.dp).testTag("ringHub"),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Text(sel?.label ?: title, fontSize = if (sel != null) 15.sp else 13.sp, fontWeight = FontWeight.Bold, color = if (sel != null) GaColors.Accent else GaColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                Spacer(Modifier.size(2.dp))
                Text(note, fontSize = 9.5.sp, lineHeight = 12.sp, color = if (note != hint) GaColors.Accent else GaColors.Muted, maxLines = 2, textAlign = TextAlign.Center, modifier = Modifier.testTag("ringNote"))
            }
        }
    }
}

/** E3-C: what the hub (or the list footer) says for the selected / held item; null = the normal hint. */
fun guardNote(sel: RingItem?, unlock: UnlockState, t: GuardTexts): String? = when {
    sel == null -> null
    unlock.index >= 0 && t.holding.isNotEmpty() -> t.holding
    sel.locked && t.locked.isNotEmpty() -> t.locked
    sel.unlocked && t.unlocked.isNotEmpty() -> t.unlocked
    else -> null
}

/**
 * One ring key. A locked key keeps the normal selection feedback (gold edge, gold text) but its icon and name are dimmed
 * and it carries the arc clasp on its upper rim. [hold] ≥ 0 draws the 1000 ms unlock hold as a gold ring growing around the key.
 */
@Composable
private fun RingKey(item: RingItem, selected: Boolean, size: Float, hold: Float, modifier: Modifier) {
    val anim by animateShackle(item.locked)
    val lockT = item.shackle ?: anim
    val dim = 1f - 0.5f * lockT // follows the lock mark: dims as it closes, brightens as it opens
    Box(modifier.size(size.dp)) {
        Column(
            Modifier.fillMaxSize().clip(CircleShape)
                .background(if (selected) Brush.verticalGradient(listOf(Color(0xFF3A2C16), Color(0xFF241B0E))) else Brush.verticalGradient(listOf(Color(0xFF2C3744), Color(0xFF1A222C))))
                .border(if (selected) 2.dp else 1.dp, if (selected) GaColors.Accent else Color(0xFF3B4550), CircleShape),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            val ink = (if (selected) GaColors.Accent else GaColors.Ink).let { it.copy(alpha = it.alpha * dim) }
            Text(item.icon, fontSize = (19f * size / 60f).sp, lineHeight = (21f * size / 60f).sp, color = ink)
            Text(item.label, fontSize = 10.sp, lineHeight = 12.sp, color = ink, maxLines = 1, overflow = TextOverflow.Clip)
        }
        // outside the key's own (gold, when selected) edge, so the filling ring is always visible
        if (hold >= 0f) Canvas(Modifier.align(Alignment.Center).requiredSize((size + 14f).dp).testTag("unlockRing")) {
            val sw = 4.dp.toPx()
            val d = this.size
            // the clasp of a locked key stays inside this ring's radius, so the two never overlap
            drawCircle(Color(0x33F2A33A), d.width / 2f - sw / 2f, style = Stroke(sw))
            drawArc(GaColors.Accent, -90f, 360f * hold, false, Offset(sw / 2f, sw / 2f), Size(d.width - sw, d.height - sw), style = Stroke(sw))
        }
        // the arc clasp on the upper rim, set into the frame: the key is the locked body (drawing only)
        if (lockT > 0f) Canvas(Modifier.fillMaxSize().then(if (item.locked) Modifier.testTag("lockShackle") else Modifier)) {
            val r = this.size.width / 2f
            drawKeyLock(Offset(r, r), r, lockT)
        }
    }
}


/**
 * Compact list form of the quick menu (small screens and accessibility, X-PLAY-01): the same items as large rows in a
 * card centred on [anchor] (or the middle). [onPick] null = drawing only. A locked row is dimmed with "已锁定" on the right and a thin gold edge bar;
 * the footer says why it does not run and shows the unlock hold (E3-C).
 */
@Composable
fun QuickList(
    items: List<RingItem>,
    selected: Int,
    title: String,
    anchor: Offset? = null,
    anchorRight: Boolean = true,
    open: Float = 1f,
    modifier: Modifier = Modifier,
    guardTexts: GuardTexts = GuardTexts(),
    unlock: UnlockState = UnlockState(),
    onUnlockState: (UnlockState) -> Unit = {},
    onUnlock: (Int) -> Unit = {},
    onPick: ((Int) -> Unit)? = null,
) {
    BoxWithConstraints(modifier.fillMaxSize().padding(12.dp).testTag("quickList")) {
        val dens = LocalDensity.current.density
        val cardW = 232.dp
        val maxH = maxHeight
        val sel = items.getOrNull(if (unlock.index >= 0) unlock.index else selected)
        val note = guardNote(sel, unlock, guardTexts)
        var placed = Modifier.graphicsLayer { alpha = open; translationY = (1f - open) * 16f * dens }
        // the card never runs past the screen bottom: what does not fit scrolls, so the last row (完整菜单) is always reachable
        var capH = maxH
        // rows shrink from 46 dp to at least 38 dp when that lets every row (down to 完整菜单) fit without scrolling
        val headH = 16.dp + 22.dp + (if (note != null) 20.dp else 0.dp)
        if (anchor != null) {
            val wpx = constraints.maxWidth.toFloat(); val hpx = constraints.maxHeight.toFloat()
            val cw = cardW.value * dens
            val estH = minOf(hpx, (36f + 46f * items.size + 16f + (if (note != null) 30f else 0f)) * dens)
            val x = (anchor.x - 12f * dens - cw / 2f).coerceIn(0f, maxOf(0f, wpx - cw))
            val y = (anchor.y - 12f * dens - estH / 2f).coerceIn(0f, maxOf(0f, hpx - estH))
            placed = placed.offset { IntOffset(x.roundToInt(), y.roundToInt()) }
            capH = ((hpx - y) / dens).dp
        }
        val rowH = ((capH - headH) / maxOf(1, items.size)).coerceIn(38.dp, 46.dp)
        Box(if (anchor != null) Modifier else Modifier.fillMaxSize(), contentAlignment = if (anchorRight) Alignment.CenterEnd else Alignment.CenterStart) {
            Column(
                placed.width(cardW).heightIn(max = capH).clip(RoundedCornerShape(16.dp)).background(Color(0xF2171F29)).border(1.dp, GaOverlay.Edge, RoundedCornerShape(16.dp))
                    .then(if (onPick != null) Modifier.pointerInput(Unit) { detectTapGestures { } } else Modifier)
                    .verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
            ) {
                Text(title, fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.padding(start = 16.dp, bottom = if (note != null) 0.dp else 4.dp, top = 2.dp))
                // under the title, so it is always on screen however long the list is
                if (note != null) Text(
                    note, fontSize = 12.sp, color = GaColors.Accent,
                    modifier = Modifier.padding(start = 16.dp, end = 12.dp, bottom = 4.dp).testTag("listNote"),
                )
                items.forEachIndexed { i, it ->
                    val isSel = i == selected || i == unlock.index
                    val lockT by animateFade(it.locked)
                    Box(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = rowH).background(if (isSel) Color(0xFF2A2214) else Color.Transparent)
                                .then(if (onPick != null) Modifier.pickOrUnlock(items, { p, sz -> if (p.x >= 0f && p.y >= 0f && p.x <= sz.width && p.y <= sz.height) i else OUTSIDE }, onPick, {}, onUnlockState, onUnlock, consumeMoves = false) else Modifier)
                                .padding(horizontal = 12.dp).testTag("listItem_${it.id}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(3.dp, 26.dp).background(if (isSel) GaColors.Accent else Color.Transparent))
                            val ink = (if (isSel) GaColors.Accent else GaColors.Ink).let { c -> c.copy(alpha = 1f - 0.5f * lockT) }
                            Text(it.icon, fontSize = 18.sp, color = ink, textAlign = TextAlign.Center, modifier = Modifier.width(40.dp))
                            Text(it.label, fontSize = 15.sp, color = ink, modifier = Modifier.weight(1f), maxLines = 1)
                            // flat lock state for the list (owner 2026-12-03): small gold "已锁定" on the right, fading with the state
                            if (lockT > 0f && guardTexts.tag.isNotEmpty()) Text(
                                guardTexts.tag, fontSize = 11.sp, color = GaColors.Accent.copy(alpha = lockT), maxLines = 1,
                                modifier = Modifier.padding(start = 6.dp, end = 4.dp).then(if (it.locked) Modifier.testTag("lockTag") else Modifier),
                            )
                        }
                        // thin gold state bar on the row's right edge
                        if (lockT > 0f) Box(
                            Modifier.align(Alignment.CenterEnd).size(2.5.dp, 24.dp).clip(RoundedCornerShape(2.dp))
                                .background(GaColors.Accent.copy(alpha = 0.9f * lockT)).then(if (it.locked) Modifier.testTag("lockEdge") else Modifier),
                        )
                        if (unlock.index == i) Box(
                            Modifier.align(Alignment.BottomStart).fillMaxWidth(unlock.progress.coerceIn(0f, 1f)).height(3.dp)
                                .background(GaColors.Accent).testTag("unlockBar"),
                        )
                    }
                }
            }
        }
    }
}

/**
 * E3-C touch rule for the open quick menu (ring disc or one list row): a press on an item that is not locked runs it
 * when lifted on the same item; a press on a locked item never runs it — it only starts the separate 1000 ms unlock
 * hold ([UnlockHold]), which unlocks (and runs nothing) once the finger stayed on that item for the whole time. Leaving
 * the item, lifting early or a system cancel unlocks nothing. Lifting a finger that was on the hub does nothing;
 * outside the items calls [onOutside]. Every pointer change is consumed, so nothing reaches the game.
 */
fun Modifier.pickOrUnlock(
    items: List<RingItem>,
    hitOf: (Offset, androidx.compose.ui.unit.IntSize) -> Int,
    onTap: (Int) -> Unit,
    onOutside: () -> Unit,
    onState: (UnlockState) -> Unit,
    onUnlock: (Int) -> Unit,
    /** false for list rows: the list can still be scrolled (scrolling moves the finger off the row and ends the press). */
    consumeMoves: Boolean = true,
): Modifier = composed {
    val cur = rememberUpdatedState(items)
    val tap = rememberUpdatedState(onTap); val out = rememberUpdatedState(onOutside)
    val st = rememberUpdatedState(onState); val un = rememberUpdatedState(onUnlock); val hit = rememberUpdatedState(hitOf)
    val scope = rememberCoroutineScope()
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            down.consume()
            val first = hit.value(down.position, size)
            val locked = first >= 0 && cur.value.getOrNull(first)?.locked == true
            val hold = UnlockHold()
            hold.down(down.uptimeMillis, first, locked)
            var unlocked = false
            var jobs: List<kotlinx.coroutines.Job> = emptyList()
            if (locked) {
                st.value(UnlockState(first, 0f))
                val t0 = android.os.SystemClock.uptimeMillis()
                // the drawing only
                val draw = scope.launch {
                    while (true) {
                        st.value(UnlockState(first, ((android.os.SystemClock.uptimeMillis() - t0).toFloat() / UnlockHold.HOLD_MS).coerceIn(0f, 1f)))
                        kotlinx.coroutines.delay(16)
                    }
                }
                // the decision: its own 1000 ms timer, started by this press only
                val decide = scope.launch {
                    kotlinx.coroutines.delay(UnlockHold.HOLD_MS)
                    if (hold.timerFired() == UnlockHold.Result.UNLOCKED) { draw.cancel(); unlocked = true; st.value(UnlockState()); un.value(first) }
                }
                jobs = listOf(decide, draw)
            }
            fun stopDrawing() { jobs.getOrNull(1)?.cancel() }
            try {
                while (true) {
                    val ev = awaitPointerEvent()
                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (!ch.pressed) {
                        val cancelled = ch.isConsumed // ACTION_CANCEL arrives as an already consumed release
                        ch.consume()
                        jobs.forEach { it.cancel() }
                        if (cancelled) { hold.cancel(); break }
                        val r = hold.up(ch.uptimeMillis)
                        val end = hit.value(ch.position, size)
                        when {
                            unlocked -> Unit // the unlocking press never runs the item
                            r == UnlockHold.Result.UNLOCKED -> { unlocked = true; un.value(first) } // late timer: a full hold
                            first >= 0 && end == first -> tap.value(first) // a locked item is refused by the caller's check
                            first == OUTSIDE && end == OUTSIDE -> out.value()
                            else -> Unit
                        }
                        break
                    }
                    val now = hit.value(ch.position, size)
                    if (hold.move(now) == UnlockHold.Result.CANCELLED) { jobs.forEach { it.cancel() }; st.value(UnlockState()) }
                    if (consumeMoves) ch.consume()
                }
            } finally {
                jobs.forEach { it.cancel() }
                stopDrawing()
                if (locked) { if (!unlocked) hold.cancel(); st.value(UnlockState()) }
            }
        }
    }
}

/**
 * The quick menu over the game (E3-A): scrim, ring or list at the configured place, and the touch rules of
 * "长按后松手点选" (also used after a hold & slide that ended in the centre): tapping an item runs it, tapping the hub
 * does nothing, tapping outside closes. Every touch is consumed here, so nothing reaches a game key or the NDS lower
 * screen. [menuKey] is the menu key's centre in this box (px). E3-C: a press on a locked item starts the separate unlock
 * hold instead ([pickOrUnlock]); [extUnlock] draws a hold made with the controller.
 */
@Composable
fun QuickMenuOverlay(
    cfg: QuickMenuConfig,
    items: List<RingItem>,
    selected: Int,
    title: String,
    hint: String,
    lockedHint: String,
    menuKey: Offset?,
    open: Float,
    interactive: Boolean,
    onPick: (Int) -> Unit,
    onClose: () -> Unit,
    guardTexts: GuardTexts = GuardTexts(locked = lockedHint),
    extUnlock: UnlockState = UnlockState(),
    onUnlock: (Int) -> Unit = {},
) {
    val dens = LocalDensity.current
    val insets = WindowInsets.safeDrawing
    val dir = LocalLayoutDirection.current
    var touchUnlock by remember { mutableStateOf(UnlockState()) }
    LaunchedEffect(interactive) { if (!interactive) touchUnlock = UnlockState() }
    val unlock = if (touchUnlock.index >= 0) touchUnlock else extUnlock
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.42f * open)).testTag("quickMenu")
            .then(if (interactive) Modifier.pointerInput(Unit) { detectTapGestures(onTap = { onClose() }) } else Modifier),
    ) {
        val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
        val area = Area(insets.getLeft(dens, dir).toFloat(), insets.getTop(dens).toFloat(), w - insets.getRight(dens, dir), h - insets.getBottom(dens))
        val n = items.size.coerceAtLeast(1)
        if (cfg.style == RingStyle.LIST) {
            val anchor = when (cfg.position) {
                RingPosition.CENTER -> null
                RingPosition.MENU_KEY -> menuKey
                RingPosition.CUSTOM -> Offset(area.left + area.w * cfg.customX, area.top + area.h * cfg.customY)
            }
            QuickList(
                items, selected, title, anchor = anchor, anchorRight = true, open = open, guardTexts = guardTexts, unlock = unlock,
                onUnlockState = { touchUnlock = it }, onUnlock = onUnlock, onPick = if (interactive) onPick else null,
            )
        } else {
            val disc = RingGeometry.disc(n) * dens.density
            val (cx, cy) = ringCenter(cfg, area, menuKey?.let { it.x to it.y }, disc, 10f * dens.density, besidePx = disc + 40f * dens.density)
            QuickRing(
                items, selected, title, hint, anchor = Offset(cx, cy), open = open, lockedHint = lockedHint, guardTexts = guardTexts, unlock = unlock,
                onDisc = {
                    if (!interactive) this else pickOrUnlock(
                        items, { p, sz -> ringHit(p.x - sz.width / 2f, p.y - sz.width / 2f, n, dens.density) },
                        onTap = onPick, onOutside = onClose, onState = { touchUnlock = it }, onUnlock = onUnlock,
                    )
                },
            )
        }
    }
}
