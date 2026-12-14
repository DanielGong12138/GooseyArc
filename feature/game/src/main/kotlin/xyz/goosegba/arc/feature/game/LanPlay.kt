// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.PillButton
import xyz.goosegba.arc.feature.game.LanTransport.State

private val privateDialog = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)

@Composable
private fun watchRoom(link: LanTransport?, onStop: () -> Unit): State? {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val close by rememberUpdatedState(onStop)
    var state by remember(link) { mutableStateOf(link?.state) }
    DisposableEffect(lifecycle, link) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) close()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            link?.close()
        }
    }
    LaunchedEffect(link) {
        if (link != null) while (true) {
            state = link.state
            if (state == State.CLOSED || state == State.FAILED) break
            delay(100)
        }
    }
    return state
}

@Composable
internal fun LanHost(room: LinkRoom) {
    val context = LocalContext.current
    var host by remember(room) { mutableStateOf<LanTransport?>(null) }
    var show by remember { mutableStateOf(false) }
    fun stop() {
        room.host = null
        host?.close()
        host = null
        show = false
    }
    val state = watchRoom(host, ::stop)
    DisposableEffect(room) { onDispose { room.host?.close(); room.host = null } }
    val current = host
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (current == null) {
            PillButton(stringResource(R.string.lan_host), { show = true }, modifier = Modifier.testTag("lanHost"))
        } else {
            val status = when (state) {
                State.CONNECTED -> R.string.lan_connected
                State.WAITING, State.APPROVAL -> R.string.lan_pending
                State.FAILED, State.CLOSED -> R.string.lan_error
                else -> R.string.lan_loading
            }
            Text(stringResource(status), Modifier.weight(1f), color = GaColors.Ink)
            if (state == State.WAITING) PillButton(stringResource(R.string.lan_show), { show = true })
            PillButton(stringResource(R.string.lan_stop), ::stop)
        }
    }
    val request = current?.pending
    if (state == State.APPROVAL && request != null) {
        AlertDialog(properties = privateDialog,
            onDismissRequest = { current.approve(request, false) },
            text = { Text(stringResource(R.string.lan_ask, request.ip)) },
            confirmButton = { TextButton(onClick = { show = false; current.approve(request, true) }) {
                Text(stringResource(R.string.lan_allow))
            } },
            dismissButton = { TextButton(onClick = { current.approve(request, false) }) {
                Text(stringResource(R.string.lan_refuse))
            } })
    } else if (show && (current == null || state == State.WAITING)) {
        AlertDialog(properties = privateDialog, onDismissRequest = { show = false },
            title = { Text(stringResource(if (current == null) R.string.lan_host else R.string.lan_private)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.lan_share))
                    current?.invitation?.let {
                        Text(it.chunked(6).joinToString(" "), fontFamily = FontFamily.Monospace)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (current == null) {
                        host = LanTransport.host(context, room.games[1].platform)
                        room.host = host
                    } else show = false
                }) { Text(stringResource(if (current == null) R.string.lan_host else R.string.lan_back)) }
            },
            dismissButton = { if (current == null) TextButton(onClick = { show = false }) {
                Text(stringResource(R.string.lan_back))
            } })
    }
}

@Composable
internal fun ColumnScope.LanGuest(exit: () -> Unit) {
    val ctx = LocalContext.current
    var link by remember { mutableStateOf<LanTransport?>(null) }
    var code by remember { mutableStateOf("") }
    val pad = remember { LinkPad() }
    var display by remember { mutableStateOf(LinkDisplay(ctx)) }
    fun disconnect() {
        link?.close()
        link = null
        pad.clear()
        code = ""
    }
    fun leave() { disconnect(); exit() }
    BackHandler { leave() }
    val state = watchRoom(link, ::disconnect)
    val transport = link
    val platform = transport?.platform
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.lan_join), Modifier.weight(1f), color = GaColors.Ink)
        PillButton(stringResource(R.string.link_leave), ::leave)
    }
    if (transport != null && state == State.CONNECTED && platform != null) {
        LaunchedEffect(transport) {
            while (transport.state == State.CONNECTED) {
                transport.sendInput(pad.buttons(), pad.pen.read())
                delay(16)
            }
        }
        LinkController(pad, display, platform, 1, platform, Modifier.weight(1f))
    } else if (state == State.STARTING || state == State.APPROVAL) {
        Text(stringResource(if (state == State.STARTING) R.string.lan_loading else R.string.lan_wait), color = GaColors.Ink)
    } else {
        AlertDialog(properties = privateDialog, onDismissRequest = ::leave, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.lan_receive))
                if (state == State.FAILED) Text(stringResource(R.string.lan_error), color = GaColors.Danger)
                OutlinedTextField(code, { if (it.length <= 100) code = it }, label = { Text(stringResource(R.string.lan_code)) },
                    visualTransformation = PasswordVisualTransformation(), singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("lanCode"))
            }
        }, confirmButton = {
            TextButton(enabled = code.replace(" ", "").length == 72, onClick = {
                pad.clear()
                val surface = LinkDisplay(ctx)
                display = surface
                link = LanTransport.guest(ctx, code, surface::remote)
                code = ""
            }) { Text(stringResource(R.string.lan_connect)) }
        }, dismissButton = { TextButton(onClick = ::leave) { Text(stringResource(R.string.lan_back)) } })
    }
}
