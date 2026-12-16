// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

data class ReleaseNotice(val version: String, val remind: Boolean, val status: String?)
val LocalReleaseNotice = compositionLocalOf { ReleaseNotice("",false,null) }

@Composable
fun ReleaseDot(content: @Composable () -> Unit) {
    Box {
        content()
        if (LocalReleaseNotice.current.remind) {
            Box(Modifier.align(Alignment.TopEnd).size(8.dp).background(Color(0xfff35352), CircleShape))
        }
    }
}
