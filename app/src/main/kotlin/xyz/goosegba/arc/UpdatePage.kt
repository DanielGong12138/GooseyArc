// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import xyz.goosegba.arc.core.designsystem.LocalGaReduceMotion
import xyz.goosegba.arc.core.designsystem.ReleaseNotice
import xyz.goosegba.arc.core.i18n.R as Strings

@Composable
internal fun releaseNotice(controller: UpdateController): ReleaseNotice {
    val pair by remember(controller) {
        controller.state.map { it.notify(BuildConfig.VERSION_CODE) to (it.stage == UpdateStage.CURRENT) }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(false to false)
    val status = when {
        pair.first -> stringResource(Strings.string.update_found)
        pair.second -> stringResource(Strings.string.update_current)
        else -> null
    }
    return ReleaseNotice(BuildConfig.VERSION_NAME,pair.first,status)
}

private tailrec fun Context.host(): Activity = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.host()
    else -> error("Update screen requires an Activity")
}

@Composable
internal fun UpdatePage(controller: UpdateController,history: Boolean,back: () -> Unit,historyPage: () -> Unit) {
    val state by controller.state.collectAsStateWithLifecycle()
    val activity=LocalContext.current.host()
    val reduced=LocalGaReduceMotion.current
    val onBack by rememberUpdatedState(back)
    val onHistory by rememberUpdatedState(historyPage)
    LifecycleResumeEffect(controller,history) {
        controller.onUpdatePage=!history
        if(!history) controller.onResume()
        onPauseOrDispose { controller.onUpdatePage=false }
    }
    LaunchedEffect(history,controller) {
        if(history) controller.perform(activity,UpdateAction.HISTORY)
        else if (state.stage==UpdateStage.IDLE) controller.check(automatic=true)
    }
    Box(Modifier.fillMaxSize().background(Color(0xff101419)).safeDrawingPadding(),contentAlignment=Alignment.TopCenter) {
        AndroidView(modifier=Modifier.widthIn(max=620.dp).fillMaxSize(),factory={ ctx ->
            UpdatePanel(ctx,ctx.applicationInfo.loadIcon(ctx.packageManager),ctx.installedIdentity(),
                BuildConfig.FLAVOR=="play",history,reduced, { onBack() },
                { if(it==UpdateAction.HISTORY) onHistory() else controller.perform(activity,it) },
                controller::setOptions, controller.storeOnly)
        },update={ it.render(state) })
    }
}
