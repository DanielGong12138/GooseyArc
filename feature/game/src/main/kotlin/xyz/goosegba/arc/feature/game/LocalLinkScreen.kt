// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.PillButton

/** Available only from the library, with no single-player session open. */
@Composable
fun LocalLinkScreen(settings: SettingsStore? = null, onExit: () -> Unit) {
    val context = LocalContext.current
    var room by remember { mutableStateOf<LinkRoom?>(null) }
    val active = room
    val lan = remember(context) {
        context.checkSelfPermission(android.Manifest.permission.ACCESS_NETWORK_STATE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED &&
            context.checkSelfPermission(android.Manifest.permission.INTERNET) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }
    var joining by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(GaColors.Bg).windowInsetsPadding(WindowInsets.safeDrawing)
        .padding(horizontal = 10.dp, vertical = 4.dp)) {
        if (joining) {
            LanGuest { joining = false }
        } else if (active == null) {
            BackHandler { onExit() }
            LinkLobby(onExit, if (lan) ({ joining = true }) else null) { a,b -> room = LinkRoom(context, listOf(a,b)) }
        } else {
            LinkPlayers(active, settings, lan) { room = null }
        }
    }
}

@Composable
private fun LinkLobby(onExit: () -> Unit, join: (() -> Unit)?, start: (LinkGame,LinkGame) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var one by remember { mutableStateOf<LinkGame?>(null) }
    var two by remember { mutableStateOf<LinkGame?>(null) }
    var choosing by rememberSaveable { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            loading = true
            val game = withContext(Dispatchers.IO) { runCatching { LinkGame.select(context, uri) }.getOrNull() }
            failed = game == null || (choosing == 1 && one?.platform != game.platform)
            if (!failed) {
                if (choosing == 0) { one = game; two = null } else two = game
            }
            loading = false
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.link_title), Modifier.weight(1f), color = GaColors.Ink,
                fontSize = 22.sp, fontWeight = FontWeight.Bold)
            PillButton(stringResource(R.string.link_leave), onExit)
        }
        if (join != null) PillButton(stringResource(R.string.lan_join), join, enabled = !loading,
            modifier = Modifier.fillMaxWidth().testTag("lanJoin"))
        Text(stringResource(R.string.link_waiting), color = GaColors.Muted, fontSize = 14.sp)
        Text(stringResource(R.string.link_formats), color = GaColors.Ink, fontSize = 13.sp)
        for (i in 0..1) {
            val game = if (i==0) one else two
            PillButton(
                game?.let { stringResource(R.string.link_seat, i+1, it.name) }
                    ?: stringResource(if (i==0) R.string.link_create else R.string.link_join),
                { choosing=i; pick.launch(arrayOf("*/*")) },
                enabled = !loading && (i==0 || one != null),
                modifier = Modifier.fillMaxWidth().testTag("localLinkPlayer$i"))
        }
        if (one?.platform=="NDS") Text(stringResource(R.string.link_unsupported_nds), color=GaColors.Muted, fontSize=13.sp)
        if (failed) Text(stringResource(R.string.link_unsupported), color = GaColors.Danger)
        PillButton(stringResource(R.string.link_confirm), {
            val a=one
            val b=two
            if (a!=null && b!=null) start(a,b)
        }, primary = true, enabled = !loading && one != null && two != null && !failed,
            modifier = Modifier.fillMaxWidth().testTag("localLinkStart"))
    }
}

// Only an explicit discard consumes the save warning. Never hide a different teardown error.
internal fun linkShouldReturnToLobby(ended: Boolean, problem: Int, discard: Boolean): Boolean =
    ended && (problem == 0 || (discard && problem == R.string.link_save_failed))

@Composable
private fun ColumnScope.LinkPlayers(room: LinkRoom, settings: SettingsStore?, lan: Boolean, onDone: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var leaving by remember { mutableStateOf(false) }
    if (settings != null) rememberGameAudioSettings(settings, room.sound)
    DisposableEffect(room) {
        val worker = Thread({ room.run() }, "local-link")
        worker.start()
        onDispose { room.disposed=true }
    }
    DisposableEffect(lifecycle,room) {
        val observer = LifecycleEventObserver { _, _ ->
            room.foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycle.addObserver(observer)
        room.foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        onDispose {
            lifecycle.removeObserver(observer)
            room.foreground = false
        }
    }
    fun leave() {
        if (room.ended) onDone()
        else if (room.error == 0) {
            leaving = true
            room.exiting = true
        }
    }
    BackHandler { leave() }
    val problem = room.error
    if (linkShouldReturnToLobby(room.ended, problem, room.discard)) {
        LaunchedEffect(room) { onDone() }
        return
    }
    if (problem != 0) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(problem),color=GaColors.Danger)
            if (problem == R.string.link_save_failed) {
                PillButton(stringResource(R.string.link_retry), { room.retry=true }, primary=true)
                PillButton(stringResource(R.string.link_discard), {
                    room.exiting=true
                    room.discard=true
                    leaving=true
                })
            } else PillButton(stringResource(R.string.link_leave), { leave() })
        }
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(when {
            leaving -> R.string.link_saving
            !room.running -> R.string.link_loading
            room.connected -> R.string.link_connected
            else -> R.string.link_offline
        }), Modifier.weight(1f).testTag("localLinkState"),color=GaColors.Ink,fontSize=14.sp)
        if (room.running && !leaving) PillButton(
            stringResource(if (room.connected) R.string.link_disconnect else R.string.link_reconnect),
            { room.requested = !room.connected },modifier = Modifier.testTag("localLinkCable"))
        PillButton(stringResource(R.string.link_leave), { leave() },enabled=!leaving,modifier=Modifier.testTag("localLinkExit"))
    }
    if (lan && room.running && !leaving) LanHost(room)
    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
        if (maxWidth > maxHeight) Row(Modifier.fillMaxSize(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            for (i in 0..1) LinkSeat(room,i,Modifier.weight(1f))
        } else Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            for (i in 0..1) LinkSeat(room,i,Modifier.weight(1f))
        }
    }
}

@Composable
private fun LinkSeat(room: LinkRoom, side: Int, modifier: Modifier) {
    LinkController(room.pads[side], room.displays[side], room.games[side].platform, side, room.games[side].name, modifier)
}

@Composable
internal fun LinkController(pad: LinkPad, display: LinkDisplay, platform: String, side: Int, name: String, modifier: Modifier) {
    val accent = if (side==0) GaColors.Accent else Color(0xFF71CED6)
    Column(modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.link_seat, side+1, name), color=accent,
            fontSize=12.sp, maxLines=1, overflow=TextOverflow.Ellipsis)
        AndroidView(factory={display},modifier=Modifier.fillMaxWidth().weight(1f)
            .background(Color.Black).testTag("localLinkDisplay$side").pointerInput(pad) {
                if (platform == "NDS") try {
                    awaitPointerEventScope {
                        while (true) {
                            val press = awaitPointerEvent().changes.firstOrNull { it.pressed }
                            pad.pen.update(press?.let { display.touch(it.position.x,it.position.y) } ?: -1)
                            press?.consume()
                        }
                    }
                } finally { pad.pen.clear() }
            })
        val buttons = remember(platform) {
            when {
                platform == "NDS" -> listOf(listOf(5,6,4,9,11,10),listOf(2,7,3,8,1,0))
                platform=="GBA" -> listOf(listOf(5,6,4,9,8),listOf(2,7,3,1,0))
                else -> listOf(listOf(5,6,4,1),listOf(2,7,3,0))
            }
        }
        for (row in buttons) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            for (bit in row) {
                var held by remember { mutableStateOf(false) }
                Box(Modifier.weight(1f).height(44.dp)
                    .background(if (held) accent else GaColors.Surface2,RoundedCornerShape(12.dp))
                    .testTag("localLinkKey-$side-$bit")
                    .semantics { role=Role.Button; onClick { pad.key(bit,true); pad.key(bit,false); true } }
                    .pointerInput(pad,bit) {
                        detectTapGestures(onPress = {
                            held=true
                            pad.key(bit,true)
                            try { tryAwaitRelease() } finally { pad.key(bit,false); held=false }
                        })
                    },contentAlignment=Alignment.Center) {
                    Text(linkLabels[bit],color=if (held) GaColors.OnAccent else GaColors.Ink,
                        fontSize=if (bit in 2..3) 10.sp else 16.sp,fontWeight=FontWeight.Bold,maxLines=1)
                }
            }
        }
    }
}

private val linkLabels = listOf("A","B","SEL","START","→","←","↑","↓","R","L","X","Y")
