// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.designsystem

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.model.Platform

/** UI_SPEC §3.1 interface colours (dark theme is the only theme). */
object GaColors {
    val Bg = Color(0xFF0E141C)
    val Surface = Color(0xFF17202B)
    val Surface2 = Color(0xFF202B38)
    val Line = Color(0x1FFFFFFF)
    val Ink = Color(0xFFF3EFE4)
    val Muted = Color(0xFF95A3B3)
    val Faint = Color(0xFF66778A)
    val Accent = Color(0xFFF2A33A)
    val OnAccent = Color(0xFF1B1206)
    val Navy = Color(0xFF17243A)
    val Danger = Color(0xFFFF7B6B)

    /*
     * Tokens measured on the 1.6-rc5 visual baseline (docs/reference/ui-1.6-rc5/DESIGN_TOKENS.md §0/§1,
     * design-tokens.json). Values only; no artwork is taken from the reference screenshots.
     */
    /** "Hard tray" panel: library trays, settings cards, about cards (separate token, not Surface). */
    val Tray = Color(0xFF262D37)
    /** Recessed slot well / screenshot well. */
    val Well = Color(0xFF10141A)
    /** Darker seat inside a slot well that the cartridge sits in. */
    val WellSeat = Color(0xFF07090C)
    /** Light cut edge around a recessed well. */
    val WellRim = Color(0xFF3A414B)
    /** Flat cartridge shell. */
    val CartShell = Color(0xFF3C444F)
    val SettingsHeader = Color(0xFF141B23)
    val SheetHandle = Color(0xFF515860)
    /** Darker bottom "thickness" edge under a tray. */
    val TrayEdge = Color(0xFF0A0E13)
    val TrayDot = Color(0xFF7D8590)

    /** Brand mark colours (UI_SPEC §2). */
    val GooseCream = Color(0xFFF6F1E4)
    val Wordmark = Color(0xFFF5EFE3)

    /** UI_SPEC §3.2 platform accent (thin lines, indicators) and plastic (tray, default cover). */
    fun platformAccent(p: Platform?): Color = when (p?.filterGroup) {
        Platform.GB -> Color(0xFF6B8FE0)
        Platform.GBC -> Color(0xFF52B375)
        Platform.GBA -> Color(0xFFE0605A)
        Platform.NDS -> Color(0xFFA594F5)
        Platform.FC -> Color(0xFFE99A42)
        else -> Accent
    }

    /** Platform badge fill ≈ accent darkened 25 % (DESIGN_TOKENS §1.2: GB #506BA8, GBC #3E8658). */
    fun platformBadge(p: Platform?): Color = shade(platformAccent(p), 0.75f)

    /** Default-cover / cartridge-label base ≈ accent darkened 55 % (GB #304065). */
    fun platformLabel(p: Platform?): Color = shade(platformAccent(p), 0.45f)

    /** Large arc on the default cover ≈ accent darkened 30 % (NDS #7468AC). */
    fun platformLabelArc(p: Platform?): Color = shade(platformAccent(p), 0.70f)

    private fun shade(c: Color, k: Float) = Color(c.red * k, c.green * k, c.blue * k, 1f)

    fun platformPlastic(p: Platform?): Color = when (p?.filterGroup) {
        Platform.GB -> Color(0xFF3A62C8)
        Platform.GBC -> Color(0xFF2F9A58)
        Platform.GBA -> Color(0xFFD22D2F)
        Platform.NDS -> Color(0xFF7A69C8)
        Platform.FC -> Color(0xFFAC500D)
        else -> Color(0xFF15191F) // matte black tray for "all"
    }
}

/** Accent colour in effect: orange in the library, platform accent in-game (UI_SPEC §3.2). */
val LocalGaAccent = staticCompositionLocalOf { GaColors.Accent }

private val GaTypography = Typography(
    headlineSmall = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold),
    titleSmall = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold),
    bodyLarge = TextStyle(fontSize = 15.sp),
    bodyMedium = TextStyle(fontSize = 13.sp),
    bodySmall = TextStyle(fontSize = 12.sp),
    labelMedium = TextStyle(fontSize = 12.sp),
    labelSmall = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Bold),
)

@Composable
fun GooseyArcTheme(accent: Color = GaColors.Accent, content: @Composable () -> Unit) {
    val scheme = darkColorScheme(
        primary = accent,
        onPrimary = GaColors.OnAccent,
        background = GaColors.Bg,
        onBackground = GaColors.Ink,
        surface = GaColors.Surface,
        onSurface = GaColors.Ink,
        surfaceVariant = GaColors.Surface2,
        onSurfaceVariant = GaColors.Muted,
        outline = GaColors.Line,
        error = GaColors.Danger,
        secondary = GaColors.Surface2,
        onSecondary = GaColors.Ink,
    )
    CompositionLocalProvider(LocalGaAccent provides accent) {
        MaterialTheme(colorScheme = scheme, typography = GaTypography, content = content)
    }
}
