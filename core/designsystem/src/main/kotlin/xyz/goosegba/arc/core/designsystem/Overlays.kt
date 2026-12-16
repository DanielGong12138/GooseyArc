// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.designsystem

import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * Unified bottom sheet, dialog and hint bar (F-UI-02 / F-UI-03), restored from the 1.6-rc5 baseline:
 * UI_VISUAL_REFERENCE §4, DESIGN_TOKENS §5/§6, ANIMATION_REFERENCE §5 and values measured on
 * S03-04 / S03-10 / S03-11 / S02-14 / S02-15 (docs/ui-restoration/BATCH2_UI_DIFF.md).
 * No Material sheet / dialog visuals are used.
 */

/** "Reduce motion" (F-SET): sheets do not slide, dialogs do not fade. Provided by the app. */
val LocalGaReduceMotion = staticCompositionLocalOf { false }

/** Measured overlay tokens. */
object GaOverlay {
    /** S03-04: page #0E141C behind the scrim reads #06080B → black at ~58 %. */
    const val ScrimAlpha = 0.58f
    val SheetMaxWidth = 560.dp
    /** The sheet never reaches higher than 41 dp below the top edge (S03-04). */
    val SheetTopGap = 41.dp
    /** Portrait: the sheet top stops ~202 dp below a 914 dp screen top (S03-08). */
    const val SheetPortraitFraction = 0.78f
    val SheetRadius = 20.dp
    val HandleWidth = 36.dp
    val HandleHeight = 4.dp
    val HandleTop = 8.dp
    val SheetPadding = 20.dp
    val IconColumn = 40.dp
    val DialogMaxWidth = 560.dp
    val DialogRadius = 14.dp
    /** Divider / dialog edge #333B45 (S03-04, S03-10). */
    val Edge = Color(0xFF333B45)
    const val OpenMs = 220
    const val CloseMs = 200
    const val DialogMs = 120
}

/**
 * Full-screen layer in its own window so it sits above everything (also when called from inside a
 * list item) while the activity stays immersive (no status / navigation bars, as in 1.6-rc5).
 */
@Composable
fun GaFullScreenLayer(onBack: () -> Unit, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = onBack,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnClickOutside = false),
    ) {
        val view = LocalView.current
        val window = (view.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.let { w ->
                w.setDimAmount(0f)
                w.setWindowAnimations(0)
                w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
                w.setBackgroundDrawableResource(android.R.color.transparent)
                // dialogs with a text field (rename): the keyboard resizes the layer instead of covering the card
                @Suppress("DEPRECATION") w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                if (Build.VERSION.SDK_INT >= 28) {
                    w.attributes = w.attributes.apply {
                        layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                        else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
                WindowCompat.getInsetsController(w, view).apply {
                    hide(WindowInsetsCompat.Type.systemBars())
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }
        }
        content()
    }
}

/** One row of a sheet. [accent] = orange icon + title (first action, S03-04); [divider] draws a line above it. */
data class SheetAction(
    val icon: String,
    val title: String,
    val description: String?,
    val danger: Boolean = false,
    val enabled: Boolean = true,
    val accent: Boolean = false,
    val divider: Boolean = false,
    val tag: String? = null,
    /** Run before the sheet closes (for actions that open another sheet in place). */
    val keepOpen: Boolean = false,
    val iconContent: (@Composable () -> Unit)? = null,
    val onClick: () -> Unit,
)

/**
 * Unified bottom sheet (S03-04 / S02-14 / S03-01 / S03-09 / S02-09): slides up and fades in over a
 * darkening scrim (220 ms, decelerate), 20 dp top corners, grey 36 × 4 dp handle, landscape max
 * width 560 dp centred, portrait full width. Back, tapping the scrim or dragging the handle down
 * closes it (200 ms); choosing a row closes the sheet first and then runs the action.
 */
@Composable
fun GaBottomSheet(
    title: String,
    subtitle: String?,
    actions: List<SheetAction>,
    onDismiss: () -> Unit,
    tag: String = "sheet",
    /** A message shown inside the sheet's own window (a hint bar underneath would be hidden by it). */
    hint: String? = null,
    onHintGone: () -> Unit = {},
    /** Custom content above the rows; `it` closes the sheet and then runs the given action. */
    extra: (@Composable ColumnScope.(close: (then: () -> Unit) -> Unit) -> Unit)? = null,
) {
    val reduce = LocalGaReduceMotion.current
    val progress = remember { Animatable(if (reduce) 1f else 0f) }
    var closing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var dragPx by remember { mutableStateOf(0f) }

    fun close(then: () -> Unit) {
        if (closing) return
        closing = true
        scope.launch {
            if (!reduce) progress.animateTo(0f, tween(GaOverlay.CloseMs, easing = FastOutLinearInEasing))
            then()
        }
    }
    LaunchedEffect(Unit) { if (!reduce) progress.animateTo(1f, tween(GaOverlay.OpenMs, easing = LinearOutSlowInEasing)) }

    GaFullScreenLayer(onBack = { close(onDismiss) }) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val landscape = maxWidth > maxHeight
            val p = progress.value
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = GaOverlay.ScrimAlpha * p))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { close(onDismiss) },
            )
            val density = LocalDensity.current
            val slide = with(density) { 64.dp.toPx() }
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .then(if (landscape) Modifier.widthIn(max = GaOverlay.SheetMaxWidth).fillMaxWidth() else Modifier.fillMaxWidth())
                    // Landscape: up to 41 dp below the top (S03-04); portrait: about 78 % of the height (S03-08).
                    .heightIn(max = if (landscape) maxHeight - GaOverlay.SheetTopGap else maxHeight * GaOverlay.SheetPortraitFraction)
                    .graphicsLayer {
                        translationY = (1f - p) * slide + dragPx
                        alpha = p
                    }
                    .clip(RoundedCornerShape(topStart = GaOverlay.SheetRadius, topEnd = GaOverlay.SheetRadius))
                    .background(GaColors.Surface)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                    .testTag(tag),
            ) {
                // Drag handle: drag down to close.
                Box(
                    Modifier.fillMaxWidth().height(GaOverlay.HandleTop + GaOverlay.HandleHeight + 12.dp)
                        .pointerInput(Unit) {
                            detectVerticalDragGestures(
                                onDragEnd = { if (dragPx > 80.dp.toPx()) close(onDismiss) else dragPx = 0f },
                                onDragCancel = { dragPx = 0f },
                            ) { _, dy -> dragPx = (dragPx + dy).coerceAtLeast(0f) }
                        },
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Box(
                        Modifier.padding(top = GaOverlay.HandleTop).size(GaOverlay.HandleWidth, GaOverlay.HandleHeight)
                            .clip(RoundedCornerShape(50)).background(GaColors.SheetHandle),
                    )
                }
                Column(Modifier.padding(horizontal = GaOverlay.SheetPadding)) {
                    Text(title, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = GaColors.Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (subtitle != null) {
                        Spacer(Modifier.height(3.dp))
                        Text(subtitle, fontSize = 12.sp, lineHeight = 17.sp, color = GaColors.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.height(9.dp))
                }
                Column(
                    Modifier.verticalScroll(rememberScrollState())
                        .padding(horizontal = GaOverlay.SheetPadding)
                        .padding(bottom = 14.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
                ) {
                    extra?.invoke(this) { then -> close(then) }
                    for (a in actions) {
                        if (a.divider) {
                            Box(Modifier.padding(vertical = 5.dp).fillMaxWidth().height(1.dp).background(GaOverlay.Edge))
                        }
                        SheetRow(a) { if (a.keepOpen) a.onClick() else close(a.onClick) }
                    }
                }
            }
            GaHintBar(hint, onHintGone)
        }
    }
}

@Composable
private fun SheetRow(a: SheetAction, onClick: () -> Unit) {
    val titleColor = when {
        !a.enabled -> GaColors.Faint
        a.danger -> GaColors.Danger
        a.accent -> GaColors.Accent
        else -> GaColors.Ink
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 53.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = a.enabled, role = Role.Button, onClick = onClick)
            .then(if (a.tag != null) Modifier.testTag(a.tag) else Modifier)
            .padding(vertical = 11.5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(GaOverlay.IconColumn), contentAlignment = Alignment.CenterStart) {
            if (a.iconContent != null) Box(Modifier.padding(start = 5.dp)) { a.iconContent.invoke() }
            else Text(
                a.icon, fontSize = if (a.icon == "✓") 21.sp else 15.sp, color = if (a.accent) GaColors.Accent else titleColor,
                modifier = Modifier.padding(start = 9.dp),
            )
        }
        Column(Modifier.weight(1f)) {
            Text(a.title, fontSize = 15.sp, lineHeight = 20.sp, color = titleColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (a.description != null) {
                Text(a.description, fontSize = 12.sp, lineHeight = 16.sp, color = GaColors.Muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A text button in a dialog: both buttons are orange in 1.6-rc5 (S03-10, S03-11). */
data class DialogButton(val text: String, val danger: Boolean = false, val tag: String? = null, val onClick: () -> Unit)

/**
 * Unified dialog (S03-10 / S03-11 / S03-02): centred #17202B card, 1 dp #333B45 edge, 14 dp
 * corners, max width 560 dp, bold title, body in ink, orange text buttons bottom-right, background
 * darkened; appears with a short fade and no scaling (ANIMATION_REFERENCE §5).
 */
@Composable
fun GaDialogFrame(
    title: String,
    buttons: List<DialogButton>,
    onDismiss: () -> Unit,
    tag: String = "dialog",
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduce = LocalGaReduceMotion.current
    val alpha = remember { Animatable(if (reduce) 1f else 0f) }
    LaunchedEffect(Unit) { if (!reduce) alpha.animateTo(1f, tween(GaOverlay.DialogMs)) }
    GaFullScreenLayer(onBack = onDismiss) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = GaOverlay.ScrimAlpha * alpha.value))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss)
                // Centre inside the safe display area (display cutout excluded), as the baseline does;
                // the scrim itself still covers the whole screen.
                .windowInsetsPadding(WindowInsets.displayCutout)
                // the card stays above the on-screen keyboard (landscape rename: little room is left)
                .imePadding(),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .padding(horizontal = 20.dp, vertical = 24.dp)
                    .widthIn(max = GaOverlay.DialogMaxWidth)
                    .fillMaxWidth()
                    .graphicsLayer { this.alpha = alpha.value }
                    .clip(RoundedCornerShape(GaOverlay.DialogRadius))
                    .background(GaColors.Surface)
                    .border(1.dp, GaOverlay.Edge, RoundedCornerShape(GaOverlay.DialogRadius))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                    .padding(start = 24.dp, end = 12.dp, top = 17.dp, bottom = 4.dp)
                    .testTag(tag),
            ) {
                // When the room left is small (landscape with the keyboard up) title and content scroll and the
                // buttons stay visible at the bottom of the card; a focused field is brought into view.
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Text(title, fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink, modifier = Modifier.padding(end = 12.dp))
                    Spacer(Modifier.height(14.dp))
                    Column(Modifier.padding(end = 12.dp).heightIn(max = 420.dp).verticalScroll(rememberScrollState())) { content() }
                }
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    for (b in buttons) {
                        Box(
                            Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp))
                                .clickable(role = Role.Button, onClick = b.onClick)
                                .then(if (b.tag != null) Modifier.testTag(b.tag) else Modifier)
                                .padding(horizontal = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(b.text, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = if (b.danger) GaColors.Danger else GaColors.Accent)
                        }
                    }
                }
            }
        }
    }
}

/** Plain message dialog. [dismiss] = null for a single button. */
@Composable
fun GaDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, dismiss: String?, onDismiss: () -> Unit, danger: Boolean = false) {
    val buttons = buildList {
        if (dismiss != null) add(DialogButton(dismiss, tag = "dialogCancel", onClick = onDismiss))
        add(DialogButton(confirm, danger = danger, tag = "dialogConfirm", onClick = onConfirm))
    }
    GaDialogFrame(title, buttons, onDismiss) {
        Text(text, fontSize = 16.sp, lineHeight = 23.sp, color = GaColors.Ink)
    }
}

/** Single-line input with a light underline (S03-10 rename). */
@Composable
fun GaUnderlineField(value: String, onChange: (String) -> Unit, onDone: () -> Unit, modifier: Modifier = Modifier) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(60); runCatching { focus.requestFocus() } }
    Column(modifier) {
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = true,
            textStyle = TextStyle(fontSize = 18.sp, color = GaColors.Ink),
            cursorBrush = SolidColor(GaColors.Accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
            modifier = Modifier.fillMaxWidth().focusRequester(focus).padding(vertical = 6.dp).testTag("renameField"),
        )
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFFC9CED6)))
    }
}

/** In-app hint bar (replaces system toasts, UI_VISUAL_REFERENCE §4.3): bottom centre, ~2.5 s. */
@Composable
fun GaHintBar(text: String?, onGone: () -> Unit, modifier: Modifier = Modifier, onBounds: (androidx.compose.ui.geometry.Rect) -> Unit = {}) {
    if (text == null) return
    LaunchedEffect(text) { delay(2_600); onGone() }
    Box(modifier.fillMaxSize().padding(bottom = 22.dp), contentAlignment = Alignment.BottomCenter) {
        Box(
            Modifier.onGloballyPositioned { onBounds(it.boundsInRoot()) }.widthIn(max = 560.dp).clip(RoundedCornerShape(22.dp)).background(GaColors.Surface)
                .border(1.dp, GaOverlay.Edge, RoundedCornerShape(22.dp)).padding(horizontal = 20.dp, vertical = 12.dp)
                .testTag("hintBar"),
        ) {
            Text(text, fontSize = 15.sp, color = GaColors.Ink, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}
