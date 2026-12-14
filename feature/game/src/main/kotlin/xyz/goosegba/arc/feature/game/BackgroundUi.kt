// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.designsystem.DialogButton
import xyz.goosegba.arc.core.designsystem.GaBottomSheet
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.designsystem.GaHintBar
import xyz.goosegba.arc.core.designsystem.SheetAction
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.core.model.SettingKeys

/*
 * "画面背景 / 机身皮肤" (editor phase 3): the default GooseyArc body, the player's own pictures and a fixed "＋ 导入".
 * Scopes: all platforms or one platform family, both directions or one. Pictures are picked with the system photo
 * picker (it falls back to the system file picker by itself) — no storage, photo or network permission.
 */

private fun scopeFamilies() = listOf<LayoutFamily?>(null, LayoutFamily.GB, LayoutFamily.GBA, LayoutFamily.NDS)
private fun familyLabel(f: LayoutFamily?, all: String) = when (f) { null -> all; LayoutFamily.GB -> "GB / GBC"; LayoutFamily.GBA -> "GBA"; LayoutFamily.NDS -> "NDS" }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BackgroundsScreen(settings: SettingsStore, initialScope: BgScope, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { Backgrounds.get(ctx) }
    val st by store.state.collectAsState()
    val scope = rememberCoroutineScope()
    var family by remember { mutableStateOf(initialScope.family) }
    var dir by remember { mutableStateOf(initialScope.landscape) }
    val bgScope = BgScope(family, dir)
    var menuFor by remember { mutableStateOf<BgImage?>(null) }
    var renaming by remember { mutableStateOf<BgImage?>(null) }
    var deleting by remember { mutableStateOf<BgImage?>(null) }
    var adjusting by remember { mutableStateOf<BgPlacement?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var hint by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val frameStyle by settings.string(SettingKeys.frameStyle).collectAsState(initial = SettingKeys.frameStyle.default)
    val errUnsupported = stringResource(R.string.bg_err_unsupported)
    val errLarge = stringResource(R.string.bg_err_large)
    val errCorrupt = stringResource(R.string.bg_err_corrupt)
    val namePrefix = stringResource(R.string.bg_name_prefix)
    val msgDeleted = stringResource(R.string.bg_deleted)

    fun importUri(uri: android.net.Uri) = scope.launch {
        busy = true
        val r = store.import(ctx, uri, namePrefix + " " + (st.images.size + 1))
        busy = false
        when (r) {
            is BackgroundStore.ImportResult.Ok -> adjusting = BgPlacement(r.image.id) // straight into preview + adjust
            BackgroundStore.ImportResult.Unsupported -> error = errUnsupported
            BackgroundStore.ImportResult.TooLarge -> error = errLarge
            BackgroundStore.ImportResult.Corrupt -> error = errCorrupt
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) importUri(uri) }
    fun pick() { BackgroundTestHook.pickUri?.let { importUri(it) } ?: picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }

    adjusting?.let { p ->
        BackgroundAdjustScreen(bgScope, p, onCancel = { adjusting = null }, onSave = { np -> store.assign(bgScope, np); adjusting = null })
        return
    }
    BackHandler(onBack = onBack)
    val own = st.assign[bgScope.key]
    val effective = st.resolve(family ?: LayoutFamily.GBA, dir ?: (LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE))
    Column(Modifier.fillMaxSize().background(GaColors.Bg).windowInsetsPadding(WindowInsets.displayCutout).testTag("bgPage")) {
        Row(Modifier.fillMaxWidth().background(GaColors.SettingsHeader).padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("‹", color = GaColors.Ink, fontSize = 26.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onBack).padding(horizontal = 12.dp).testTag("bgBack"))
            Text(stringResource(R.string.bg_title), color = GaColors.Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(stringResource(R.string.bg_scope), color = GaColors.Muted, fontSize = 13.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                val all = stringResource(R.string.bg_scope_all)
                for (f in scopeFamilies()) Chip(familyLabel(f, all), family == f, "bgScope" + (f?.name ?: "All")) { family = f }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                Chip(stringResource(R.string.bg_dir_both), dir == null, "bgDirBoth") { dir = null }
                Chip(stringResource(R.string.ep_land), dir == true, "bgDirLand") { dir = true }
                Chip(stringResource(R.string.ep_port), dir == false, "bgDirPort") { dir = false }
            }
            val effName = effective?.let { (s, p) -> (st.image(p.id)?.name ?: "") + if (s != bgScope) "  " + stringResource(R.string.bg_inherited) else "" } ?: stringResource(R.string.bg_default)
            Text(stringResource(R.string.bg_effective, effName), color = GaColors.Ink, fontSize = 14.sp, modifier = Modifier.padding(vertical = 6.dp).testTag("bgEffective"))
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Default GooseyArc body: choosing it removes this scope's own picture (other scopes are untouched).
                Tile(stringResource(R.string.bg_default), selected = own == null, tag = "bgDefault", onClick = { store.assign(bgScope, null) }) { DefaultBodyThumb() }
                for (img in st.images) {
                    val inUse = own?.id == img.id
                    Tile(img.name, selected = inUse, tag = "bgItem_${img.id}", badge = if (st.usedIn(img.id).isNotEmpty()) stringResource(R.string.bg_in_use) else null, onClick = { menuFor = img }) {
                        Thumb(store, img)
                    }
                }
                Tile(stringResource(R.string.bg_import), selected = false, tag = "bgImport", onClick = { if (!busy) pick() }) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("＋", color = GaColors.Accent, fontSize = 34.sp) }
                }
            }
            // E4-B: the dynamic ambient background, an independent mode of the same page (default off; pictures untouched).
            AmbientSection(settings, bgScope, family ?: LayoutFamily.GBA, dir ?: (LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE))
            Spacer(Modifier.height(14.dp))
            Text(stringResource(R.string.bg_frame_style), color = GaColors.Muted, fontSize = 13.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                Chip(stringResource(R.string.bg_frame_goosey), frameStyle == "goosey", "bgFrameGoosey") { scope.launch { settings.setString(SettingKeys.frameStyle, "goosey") } }
                Chip(stringResource(R.string.bg_frame_plain), frameStyle == "plain", "bgFramePlain") { scope.launch { settings.setString(SettingKeys.frameStyle, "plain") } }
            }
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.bg_notice), color = GaColors.Faint, fontSize = 12.sp, modifier = Modifier.testTag("bgNotice"))
        }
    }
    menuFor?.let { img ->
        GaBottomSheet(
            img.name, null,
            listOf(
                SheetAction("✓", stringResource(R.string.bg_use), null, accent = true, tag = "bgUse") { menuFor = null; adjusting = st.assign[bgScope.key]?.takeIf { it.id == img.id } ?: BgPlacement(img.id) },
                SheetAction("✥", stringResource(R.string.bg_adjust), null, tag = "bgAdjust") { menuFor = null; adjusting = st.assign[bgScope.key]?.takeIf { it.id == img.id } ?: BgPlacement(img.id) },
                SheetAction("✎", stringResource(R.string.bg_rename), null, tag = "bgRename") { menuFor = null; renaming = img },
                SheetAction("✕", stringResource(R.string.bg_delete), null, danger = true, tag = "bgDelete") { menuFor = null; deleting = img },
            ),
            onDismiss = { menuFor = null }, tag = "bgMenu",
        )
    }
    renaming?.let { img ->
        var text by remember(img.id) { mutableStateOf(img.name) }
        GaDialogFrame(
            stringResource(R.string.bg_rename),
            listOf(
                DialogButton(stringResource(R.string.ed_cancel), tag = "dialogCancel") { renaming = null },
                DialogButton(stringResource(R.string.ep_ok), tag = "dialogConfirm") { store.rename(img.id, text); renaming = null },
            ),
            onDismiss = { renaming = null }, tag = "bgRenameDialog",
        ) {
            BasicTextField(
                text, { text = it.take(40) }, singleLine = true, textStyle = TextStyle(color = GaColors.Ink, fontSize = 16.sp), cursorBrush = SolidColor(GaColors.Accent),
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(GaColors.Surface2).padding(12.dp).testTag("bgRenameField"),
            )
        }
    }
    deleting?.let { img ->
        GaDialogFrame(
            stringResource(R.string.bg_delete_title),
            listOf(
                DialogButton(stringResource(R.string.ed_cancel), tag = "dialogCancel") { deleting = null },
                DialogButton(stringResource(R.string.bg_delete), danger = true, tag = "dialogConfirm") { store.delete(img.id); deleting = null; hint = msgDeleted },
            ),
            onDismiss = { deleting = null }, tag = "bgDeleteDialog",
        ) { Text(stringResource(R.string.bg_delete_body, img.name), fontSize = 16.sp, color = GaColors.Ink) }
    }
    error?.let { msg ->
        GaDialogFrame(stringResource(R.string.bg_err_title), listOf(DialogButton(stringResource(R.string.ep_ok), tag = "bgErrorOk") { error = null }), onDismiss = { error = null }, tag = "bgError") {
            Text(msg, fontSize = 16.sp, color = GaColors.Ink)
        }
    }
    GaHintBar(hint, onGone = { hint = null })
}

@Composable
private fun Chip(text: String, on: Boolean, tag: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(if (on) GaColors.Accent else GaColors.Surface2)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 14.dp, vertical = 7.dp).testTag(tag),
    ) { Text(text, color = if (on) GaColors.OnAccent else GaColors.Ink, fontSize = 14.sp, maxLines = 1) }
}

@Composable
private fun Tile(name: String, selected: Boolean, tag: String, badge: String? = null, onClick: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.width(132.dp).clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = onClick).testTag(tag)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 10f).clip(RoundedCornerShape(10.dp)).background(GaColors.Surface)
                .border(if (selected) 2.dp else 1.dp, if (selected) GaColors.Accent else GaColors.Line, RoundedCornerShape(10.dp)),
        ) {
            content()
            if (badge != null) Text(
                badge, color = GaColors.OnAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).clip(RoundedCornerShape(6.dp)).background(GaColors.Accent).padding(horizontal = 5.dp, vertical = 1.dp).testTag("${tag}_badge"),
            )
        }
        Text(name, color = if (selected) GaColors.Accent else GaColors.Ink, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp, start = 2.dp))
    }
}

@Composable
private fun Thumb(store: BackgroundStore, img: BgImage) {
    var bmp by remember(img.id) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(img.id) { bmp = store.bitmap(img.id, thumb = true) }
    bmp?.let { Image(it, img.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
}

@Composable
private fun DefaultBodyThumb() {
    // The real machine with the brand boot screen, laid out at about the size of a landscape phone screen and shown
    // scaled down to the tile, so it looks like the default game screen in miniature.
    val k = 6f
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp))) {
        Box(
            Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).requiredSize(maxWidth * k, maxHeight * k)
                .graphicsLayer(scaleX = 1f / k, scaleY = 1f / k, transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)),
        ) { Machine(Platform.GBA, true, Modifier.fillMaxSize()) { BootScreen(Platform.GBA) } }
    }
}

/**
 * Preview and adjust (editor phase 3): the picture under the real machine and keys of the scope's platform and direction.
 * One finger moves it, two fingers zoom it (switching to "自定义裁剪"), the same gesture style as the layout editor.
 * Brightness and opacity apply to the background only.
 */
@Composable
fun BackgroundAdjustScreen(scope: BgScope, initial: BgPlacement, onCancel: () -> Unit, onSave: (BgPlacement) -> Unit) {
    val ctx = LocalContext.current
    val store = remember { Backgrounds.get(ctx) }
    var p by remember(initial) { mutableStateOf(initial) }
    var img by remember { mutableStateOf<ImageBitmap?>(null) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var collapsed by remember { mutableStateOf(false) }
    LaunchedEffect(initial.id) { img = store.bitmap(initial.id) }
    // A direction-specific scope is previewed in that direction (temporary request, the setting is never written).
    val before = remember { OrientationRequests.editor.value }
    DisposableEffect(scope.landscape) {
        if (scope.landscape != null) OrientationRequests.editor(scope.landscape)
        onDispose { if (scope.landscape != null) OrientationRequests.restoreEditor(before) }
    }
    BackHandler(onBack = onCancel)
    val landscape = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val family = scope.family ?: LayoutFamily.GBA
    val platform = when (family) { LayoutFamily.GB -> Platform.GB; LayoutFamily.NDS -> Platform.NDS; LayoutFamily.GBA -> Platform.GBA }
    val cur by rememberUpdatedState(p)
    val bg = img?.let { p to it }
    Box(Modifier.fillMaxSize().background(GaColors.Bg).onSizeChanged { size = it }.testTag("bgAdjust")) {
        if (family == LayoutFamily.NDS) {
            Box(Modifier.fillMaxSize().background(NdsBackground)) {
                BackgroundLayer(bg)
                val d = androidx.compose.ui.platform.LocalDensity.current.density
                val rects = NdsScreens.defaults(NdsScreens.defaultKind(landscape), false, size.width.toFloat(), size.height.toFloat(), d, landscape)
                Canvas(Modifier.fillMaxSize()) { for (r in rects.values.filterNotNull()) drawRect(Color.Black, Offset(r.left, r.top), androidx.compose.ui.geometry.Size(r.width, r.height)) }
            }
        } else Machine(platform, landscape, Modifier.fillMaxSize(), background = bg) { BootScreen(platform) }
        // the keys (drawn, not active) so the picture can be framed around them
        val measurer = rememberTextMeasurer(16)
        val d = androidx.compose.ui.platform.LocalDensity.current.density
        val layout = remember(family, landscape) { PadLayout.default(family, landscape) }
        Canvas(Modifier.fillMaxSize()) {
            if (size.width > 0) for (s in resolveSlots(layout, family, landscape, this.size.width, this.size.height, d, 0.85f, emptySet(), emptyList()))
                drawKey(s, null, measurer, platform, landscape)
        }
        // gestures on the picture
        Box(
            Modifier.fillMaxSize().testTag("bgCanvas").pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val w = size.width.toFloat().coerceAtLeast(1f); val h = size.height.toFloat().coerceAtLeast(1f)
                    val start = cur.let { if (it.mode == BgMode.CROP) it else it.copy(mode = BgMode.CROP, cx = 0.5f, cy = 0.5f, zoom = if (it.mode == BgMode.FIT) img?.let { b -> kotlin.math.min(w / b.width, h / b.height) / kotlin.math.max(w / b.width, h / b.height) } ?: 1f else 1f) }
                    var pinch = false; var pinchOver = false
                    var startDist = 1f; var startZoom = start.zoom
                    var moved = false
                    while (true) {
                        val ev = awaitPointerEvent()
                        val pressed = ev.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size >= 2 && !pinchOver) {
                            val a = pressed[0].position; val b = pressed[1].position
                            if (!pinch) { pinch = true; startDist = (a - b).getDistance().coerceAtLeast(1f); startZoom = cur.let { if (it.mode == BgMode.CROP) it.zoom else start.zoom } }
                            else p = (if (cur.mode == BgMode.CROP) cur else start).copy(zoom = (startZoom * (a - b).getDistance() / startDist).coerceIn(BgPlacement.MIN_ZOOM, BgPlacement.MAX_ZOOM))
                            ev.changes.forEach { it.consume() }
                        } else if (pressed.size == 1) {
                            if (pinch) pinchOver = true
                            else {
                                val t = pressed[0].position - down.position
                                if (moved || t.getDistance() > viewConfiguration.touchSlop) {
                                    moved = true
                                    p = start.copy(cx = (start.cx + t.x / w).coerceIn(0f, 1f), cy = (start.cy + t.y / h).coerceIn(0f, 1f), zoom = cur.let { if (it.mode == BgMode.CROP) it.zoom else start.zoom })
                                }
                                pressed[0].consume()
                            }
                        }
                    }
                }
            },
        )
        AdjustPanel(p, collapsed, onCollapse = { collapsed = it }, onChange = { p = it }, onCancel = onCancel, onSave = { onSave(p) }, Modifier.align(Alignment.TopCenter))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdjustPanel(p: BgPlacement, collapsed: Boolean, onCollapse: (Boolean) -> Unit, onChange: (BgPlacement) -> Unit, onCancel: () -> Unit, onSave: () -> Unit, modifier: Modifier) {
    val win = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    val dens = androidx.compose.ui.platform.LocalDensity.current.density
    val wDp = win.width / dens; val landscape = win.width > win.height
    val panelW = if (landscape) (wDp * 0.46f).coerceIn(420f, 560f) else (wDp - 24f).coerceAtMost(520f)
    Column(modifier.windowInsetsPadding(WindowInsets.displayCutout).padding(top = if (collapsed) 0.dp else 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (!collapsed) Column(
            Modifier.width(panelW.dp).clip(RoundedCornerShape(14.dp)).background(GaColors.Tray.copy(alpha = 0.94f))
                .border(1.dp, Color(0xFF3B4552), RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 10.dp).testTag("bgPanel"),
        ) {
            Text(stringResource(R.string.bg_adjust_title), color = GaColors.Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                Chip(stringResource(R.string.bg_mode_fill), p.mode == BgMode.FILL, "bgModeFill") { onChange(p.copy(mode = BgMode.FILL)) }
                Chip(stringResource(R.string.bg_mode_fit), p.mode == BgMode.FIT, "bgModeFit") { onChange(p.copy(mode = BgMode.FIT)) }
                Chip(stringResource(R.string.bg_mode_crop), p.mode == BgMode.CROP, "bgModeCrop") { onChange(p.copy(mode = BgMode.CROP)) }
            }
            // transparency (owner): 0 = the picture fully shown, 100 = fully see-through; stored as opacity
            val b = (p.brightness * 100).toInt(); val o = ((1f - p.opacity) * 100).roundToIntCompat()
            Text(stringResource(R.string.bg_brightness, b), color = GaColors.Ink, fontSize = 13.sp, modifier = Modifier.testTag("bgBrightnessLabel"))
            Slider(b.toFloat(), { onChange(p.copy(brightness = (it / 100f).coerceIn(-1f, 1f))) }, valueRange = -100f..100f,
                colors = SliderDefaults.colors(thumbColor = GaColors.Ink, activeTrackColor = GaColors.Accent, inactiveTrackColor = Color(0xFF4A5563)), modifier = Modifier.height(30.dp).testTag("bgBrightness"))
            Text(stringResource(R.string.bg_opacity, o), color = GaColors.Ink, fontSize = 13.sp, modifier = Modifier.testTag("bgOpacityLabel"))
            Slider(o.toFloat(), { onChange(p.copy(opacity = (1f - it / 100f).coerceIn(0f, 1f))) }, valueRange = 0f..100f,
                colors = SliderDefaults.colors(thumbColor = GaColors.Ink, activeTrackColor = GaColors.Accent, inactiveTrackColor = Color(0xFF4A5563)), modifier = Modifier.height(30.dp).testTag("bgOpacity"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                Chip(stringResource(R.string.bg_reset_pos), false, "bgResetPos") { onChange(p.copy(cx = 0.5f, cy = 0.5f)) }
                Chip(stringResource(R.string.bg_reset_zoom), false, "bgResetZoom") { onChange(p.copy(zoom = 1f)) }
                Spacer(Modifier.width(8.dp))
                Chip(stringResource(R.string.ed_cancel), false, "bgCancel", onCancel)
                Box(
                    Modifier.clip(RoundedCornerShape(50)).background(GaColors.Accent).clickable(role = Role.Button, onClick = onSave).padding(horizontal = 18.dp, vertical = 7.dp).testTag("bgSave"),
                ) { Text(stringResource(R.string.ep_save), color = GaColors.OnAccent, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
            }
        }
        Box(
            Modifier.size(width = if (collapsed) 64.dp else 76.dp, height = if (collapsed) 16.dp else 22.dp).clip(RoundedCornerShape(bottomStart = 10.dp, bottomEnd = 10.dp))
                .background(GaColors.Tray.copy(alpha = 0.94f)).clickable(role = Role.Button) { onCollapse(!collapsed) }.testTag(if (collapsed) "bgExpand" else "bgCollapse"),
            contentAlignment = Alignment.Center,
        ) { Text(if (collapsed) "⌄" else "⌃", color = GaColors.Ink, fontSize = 12.sp) }
    }
}

private fun Float.roundToIntCompat(): Int = kotlin.math.round(this).toInt()
