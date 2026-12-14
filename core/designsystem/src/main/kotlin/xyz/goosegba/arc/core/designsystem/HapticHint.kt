// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.designsystem

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import xyz.goosegba.arc.core.i18n.R

/** Read only. Unknown OEM preferences must not be described as disabled. */
@Suppress("DEPRECATION")
@Composable
fun hapticHint(gameKeys: Boolean): String? {
    if (!gameKeys) return null
    val resolver = LocalContext.current.contentResolver
    val key = Settings.System.HAPTIC_FEEDBACK_ENABLED
    var off by remember(resolver) { mutableStateOf(false) }
    DisposableEffect(resolver) {
        fun refresh() {
            off = runCatching { Settings.System.getInt(resolver, key, -1) == 0 }.getOrDefault(false)
        }
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) = refresh()
        }
        val subscribed = runCatching {
            resolver.registerContentObserver(Settings.System.getUriFor(key), false, observer)
        }.isSuccess
        refresh()
        onDispose { if (subscribed) resolver.unregisterContentObserver(observer) }
    }
    return if (off) stringResource(R.string.vb_system_off) else null
}
