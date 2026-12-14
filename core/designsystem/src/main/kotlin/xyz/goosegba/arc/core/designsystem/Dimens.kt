// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.designsystem

import androidx.compose.ui.unit.dp

/**
 * Size / radius / spacing tokens of the 1.6-rc5 visual baseline
 * (docs/reference/ui-1.6-rc5/DESIGN_TOKENS.md §3–§6 and design-tokens.json; measured at 1 dp = 2.625 px, ±1 dp).
 */
object GaDimens {
    val PageMargin = 12.dp
    val GridGap = 10.dp
    val ChipGap = 8.dp
    val ChipHeight = 33.dp
    val TopButtonHeight = 33.dp
    val SearchHeight = 40.dp
    val EmptyButtonHeight = 40.dp
    val TouchMin = 44.dp

    val RadiusCard = 14.dp
    val RadiusSlot = 11.dp
    val RadiusBadge = 6.dp
    val TrayDot = 3.dp
    val TrayDotInset = 7.dp

    /** Library columns: 5 in landscape, 2 in portrait (DESIGN_TOKENS §0 #8). */
    const val ColumnsLandscape = 5
    const val ColumnsPortrait = 2

    /** Slot well aspect (width / height) measured on S02-02 / S02-17: 154×133 dp and 178×152 dp. */
    const val SlotAspect = 1.16f

    /** Continue card: ≈379×156 dp landscape (≈46 % of the row), ≈387×141 dp portrait (full row). */
    val ContinueHeightLandscape = 156.dp
    val ContinueHeightPortrait = 141.dp
    const val ContinueFractionLandscape = 0.455f

    /** Recent cards: 136×142 dp landscape, 124 dp wide portrait; gap 10 dp. */
    val RecentWidthLandscape = 136.dp
    val RecentWidthPortrait = 124.dp
}
