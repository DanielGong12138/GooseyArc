// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import xyz.goosegba.arc.core.datastore.SettingsStore

/** The variant in use for this family / orientation / NDS preset (E3-F). */
@Composable
fun rememberActiveVariant(settings: SettingsStore, family: LayoutFamily, landscape: Boolean, preset: NdsLayoutKind?): LayoutVariant {
    val m by remember { settings.text(ActiveLayouts.KEY).map { ActiveLayouts.decode(it) } }.collectAsState(initial = emptyMap())
    return m[ActiveLayouts.slot(family, landscape, preset)] ?: LayoutVariant.STANDARD
}

suspend fun setActiveVariant(settings: SettingsStore, family: LayoutFamily, landscape: Boolean, preset: NdsLayoutKind?, v: LayoutVariant) {
    val cur = ActiveLayouts.decode(settings.text(ActiveLayouts.KEY).first())
    settings.setText(ActiveLayouts.KEY, ActiveLayouts.encode(cur + (ActiveLayouts.slot(family, landscape, preset) to v)))
}

/** The layout canvas of the current window: [w] × [h] px with the display-cutout insets. */
@Composable
fun rememberLayoutCanvas(w: Float, h: Float): LayoutCanvas {
    val dens = LocalDensity.current; val dir = LocalLayoutDirection.current
    val co = WindowInsets.displayCutout
    return LayoutCanvas(w, h, dens.density, co.getLeft(dens, dir).toFloat(), co.getTop(dens).toFloat(), co.getRight(dens, dir).toFloat(), co.getBottom(dens).toFloat())
}

/**
 * The saved layout of [variant], or — for a single-hand variant never saved — the one built for this canvas from
 * [standard] (the player's own keys and added keys). A MIRROR variant never saved falls back to [standard].
 */
@Composable
fun rememberVariantLayout(
    layouts: LayoutStore, family: LayoutFamily, landscape: Boolean, variant: LayoutVariant, standard: PadLayout,
    canvas: LayoutCanvas, preset: NdsLayoutKind? = null, presetGeometry: NdsPortraitPresets.Geometry? = null, screens: List<ScreenRect> = emptyList(),
): PadLayout {
    if (variant == LayoutVariant.STANDARD) return standard
    val saved by remember(family, landscape, variant, preset, standard) {
        if (preset != null) layouts.presetVariantLayout(preset, variant, standard) else layouts.variantLayout(family, landscape, variant)
    }.collectAsState(initial = null)
    saved?.let { return it }
    return builtVariant(family, landscape, variant, standard, canvas, preset, presetGeometry, screens) ?: standard
}

/** A single-hand layout built for [canvas] (null for MIRROR, an empty canvas, or an NDS preset without a version). */
fun builtVariant(
    family: LayoutFamily, landscape: Boolean, variant: LayoutVariant, standard: PadLayout, canvas: LayoutCanvas,
    preset: NdsLayoutKind?, presetGeometry: NdsPortraitPresets.Geometry?, screens: List<ScreenRect>,
): PadLayout? {
    val hand = when (variant) { LayoutVariant.LEFT -> Hand.LEFT; LayoutVariant.RIGHT -> Hand.RIGHT; else -> return null }
    if (canvas.w <= 0f || canvas.h <= 0f || !OneHandLayouts.supports(preset)) return null
    val avoid = if (family == LayoutFamily.NDS && !landscape) screens.map { Rect(it.left, it.top, it.right, it.bottom) } else emptyList()
    return OneHandLayouts.build(family, landscape, hand, canvas, standard, if (preset != null) presetGeometry else null, avoid)
}


/**
 * D-133 UI-D01 / UI-D02: the standard layout as shown — the saved one when the player saved one, otherwise the default
 * fitted to [canvas] ([FittedLayouts]). Used wherever the game's own keys are drawn outside the game (insert
 * animation, Studio preview), so they match the game screen.
 */
@Composable
fun rememberShownLayout(layouts: LayoutStore, family: LayoutFamily, landscape: Boolean, canvas: LayoutCanvas, ndsScreens: List<ScreenRect>? = null): PadLayout {
    val stored by remember(family, landscape) { layouts.layout(family, landscape) }.collectAsState(initial = PadLayout.default(family, landscape))
    val custom by remember(family, landscape) { layouts.isCustom(family, landscape) }.collectAsState(initial = false)
    if (custom) return stored
    return remember(family, landscape, canvas, ndsScreens) { FittedLayouts.fitted(family, landscape, canvas, ndsScreens) }
}
