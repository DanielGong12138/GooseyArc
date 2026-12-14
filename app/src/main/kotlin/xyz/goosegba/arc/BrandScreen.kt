// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import xyz.goosegba.arc.core.designsystem.BrandLogo
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.i18n.R

/**
 * Launch page: the standard brand picture (owner brand baseline, D-034 / D-036) — generated radial
 * background, goose head and "GooseyArc" wordmark at the reference proportions, centred and scaled to
 * fit both orientations. Rhythm as 1.6-rc5 (system splash → short brand page → library).
 * Tap to skip; skipped entirely when "reduce motion" is on.
 */
@Composable
fun BrandScreen(versionName: String, reduceMotion: Boolean, onFinished: () -> Unit) {
    val fade = remember { Animatable(0f) }
    LaunchedEffect(reduceMotion) {
        if (reduceMotion) { onFinished(); return@LaunchedEffect }
        fade.animateTo(1f, tween(320))
        delay(700)
        onFinished()
    }
    Box(
        Modifier
            .fillMaxSize()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onFinished)
            .testTag("brand"),
    ) {
        BrandLogo(Modifier.fillMaxSize().alpha(0.999f))
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp).alpha(fade.value), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.brand_maker), color = GaColors.Faint, fontSize = 12.sp)
            // Development and test builds only; a release shows the maker line alone.
            if (BuildConfig.DEV_TOOLS) Text(stringResource(R.string.brand_dev_build, versionName), color = GaColors.Faint, fontSize = 11.sp)
        }
    }
}
