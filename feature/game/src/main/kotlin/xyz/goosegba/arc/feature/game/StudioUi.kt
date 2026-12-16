// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.SliderRow
import xyz.goosegba.arc.core.designsystem.SwitchRow
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Argb
import xyz.goosegba.arc.core.model.EditHistory
import xyz.goosegba.arc.core.model.ImageOps
import xyz.goosegba.arc.core.model.SkinMaterial
import xyz.goosegba.arc.core.model.SkinScheme
import xyz.goosegba.arc.core.model.StickerLayer
import xyz.goosegba.arc.core.model.TiltMath
import kotlin.math.roundToInt

/** Studio sticker targets offered in the list (the keys every layout has, then the body). */
val STUDIO_TARGETS = listOf(StickerLayer.BODY, "A", "B", "X", "Y", "L", "R", "SELECT", "START", "MENU", "DPAD")

/**
 * X-STUDIO-01..06 "个性化工作室": material (none / Holographic / Crystal Core) with its parameters and a live preview,
 * stickers (import → edit → apply to a key or the body), the layer list, pack export / import. Works on a draft:
 * Save writes it, Cancel / back with changes asks first, Reset returns to the normal body without stickers.
 */
@Composable
fun StudioScreen(settings: SettingsStore, onBack: () -> Unit, editLayout: ((LayoutFamily) -> Unit)? = null, initialFamily: LayoutFamily = LayoutFamily.GBA) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { StudioStore(ctx) }
    val stored by remember(settings) { settings.text(SKIN_KEY) }.collectAsState(initial = null)
    val saved = remember(stored) { runCatching { stored?.let { SkinScheme.parse(it) } }.getOrNull() ?: SkinScheme() }
    var draft by remember(saved) { mutableStateOf(saved) }
    val dirty = draft != saved
    var askLeave by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Pair<String, Argb>?>(null) }
    var selected by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    // D-124 STUDIO-GAP-PORTRAIT: the preview's direction starts as the device is held; nothing about it is saved
    var previewPortrait by remember { mutableStateOf(ctx.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT) }
    var previewFamily by remember { mutableStateOf(PreviewFamily.entries.first { it.family == initialFamily }) }
    var occluded by remember { mutableStateOf<List<StickerLayer>>(emptyList()) }
    var askCopyDir by remember { mutableStateOf(false) }
    val tImportFail = stringResource(R.string.sd_import_failed); val tPackFail = stringResource(R.string.sd_pack_failed); val tPackOk = stringResource(R.string.sd_pack_ok); val tExportOk = stringResource(R.string.sd_export_ok)
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            when (val r = withContext(Dispatchers.IO) { store.importPicture(uri) }) {
                is StudioStore.Import.Ok -> editing = r.id to r.image
                is StudioStore.Import.Failed -> note = tImportFail.format(r.reason)
            }
        }
    }
    val exportPack = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
        if (uri != null) scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openOutputStream(uri)?.use { store.exportPack(draft, it) } != null }.getOrDefault(false) }
            note = if (ok) tExportOk else tPackFail.format("write")
        }
    }
    // STUDIO-GAP-1: one sticker as a transparent PNG (the stored sticker file itself: ARGB with its alpha, no re-encoding)
    var exportPngName by remember { mutableStateOf<String?>(null) }
    val tPngOk = stringResource(R.string.sd_export_png_ok)
    val exportPng = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri: Uri? ->
        val name = exportPngName; exportPngName = null
        if (uri != null && name != null) scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { val b = store.stickerBytes(name) ?: return@runCatching false; ctx.contentResolver.openOutputStream(uri)?.use { it.write(b) } != null }.getOrDefault(false) }
            note = if (ok) tPngOk else tPackFail.format("write")
        }
    }
    val importPack = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val (s, why) = withContext(Dispatchers.IO) { store.importPack(uri) }
            if (s != null) { draft = s; note = tPackOk } else note = tPackFail.format(why ?: "?")
        }
    }
    // D-123 §7: separate skin-asset backup (all stickers + the saved skin); restore only adds and goes to the draft
    val tLibOk = stringResource(R.string.sd_lib_ok); val tLibRestored = stringResource(R.string.sd_lib_restored)
    val tLibRestoredNoScheme = stringResource(R.string.sd_lib_restored_nos); val tLibFail = stringResource(R.string.sd_lib_failed)
    val exportLib = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
        if (uri != null) scope.launch {
            val n = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openOutputStream(uri)?.use { store.exportLibrary(saved, it) } }.getOrNull() }
            note = if (n != null) tLibOk.format(n) else tLibFail.format("write")
        }
    }
    val importLib = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val (s, n, why) = withContext(Dispatchers.IO) { store.importLibrary(uri) }
            note = when {
                why != null -> tLibFail.format(why)
                s != null -> { draft = s; tLibRestored.format(n) }
                else -> tLibRestoredNoScheme.format(n)
            }
        }
    }
    val ed = editing
    if (ed != null) {
        StickerEditor(store, ed.first, ed.second, onCancel = { editing = null }) { file, target ->
            val id = "s" + (draft.layers.size + 1) + "_" + file.take(6)
            draft = draft.copy(layers = draft.layers + StickerLayer(id, file, target, x = if (target == StickerLayer.BODY) 0.5f else 0.5f, y = 0.5f, scale = 1f))
            selected = id; editing = null
        }
        return
    }
    BackHandler { if (dirty) askLeave = true else onBack() }
    Box(Modifier.fillMaxSize().background(GaColors.Bg).pointerInput(Unit) { detectTapGestures { } }.testTag("studioScreen")) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("‹", fontSize = 26.sp, color = GaColors.Ink, modifier = Modifier.clip(CircleShape).clickable { if (dirty) askLeave = true else onBack() }.padding(horizontal = 8.dp).testTag("stBack"))
                Text(stringResource(R.string.sd_title), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink, modifier = Modifier.weight(1f))
                if (dirty) Text(stringResource(R.string.sd_unsaved), fontSize = 12.sp, color = GaColors.Accent, modifier = Modifier.testTag("stDirty"))
            }
            if (!dirty && editLayout != null) {
                StudioButton(R.string.s_layout, "studioLayout") { editLayout(previewFamily.family) }
            }
            // ---- material ----
            Text(stringResource(R.string.sd_material), fontSize = 15.sp, color = GaColors.Ink, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
            IdSeg(listOf(stringResource(R.string.sd_mat_none), stringResource(R.string.sd_mat_holo), stringResource(R.string.sd_mat_crystal)), draft.material.ordinal, "stMaterial") { i ->
                val m = SkinMaterial.entries[i]
                draft = draft.copy(material = m, params = when (m) { SkinMaterial.HOLO -> SkinParams.HOLO_DEFAULT; SkinMaterial.CRYSTAL -> SkinParams.CRYSTAL_DEFAULT; else -> emptyMap() })
            }
            // D-124 STUDIO-GAP-PORTRAIT: landscape / portrait preview of the real layout, each direction its own places
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
                IdSeg(listOf(stringResource(R.string.sd_orient_land), stringResource(R.string.sd_orient_port)), if (previewPortrait) 1 else 0, "stOrient") { previewPortrait = it == 1 }
                IdSeg(PreviewFamily.entries.map { it.name }, previewFamily.ordinal, "stFamily") { previewFamily = PreviewFamily.entries[it] }
            }
            // STUDIO-GAP-2: the selected body sticker follows drag / pinch / two-finger rotation in the preview
            val selBody = draft.layers.firstOrNull { it.id == selected && it.target == StickerLayer.BODY && !it.locked }
            StudioPreview(draft, store, settings, previewPortrait, previewFamily, selBody, onBodyChange = { n -> draft = draft.copy(layers = draft.layers.map { if (it.id == n.id) n else it }) }, onOccluded = { occluded = it })
            if (occluded.isNotEmpty()) Text(stringResource(R.string.sd_occluded, occluded.joinToString("、") { "#" + (draft.layers.indexOfFirst { l -> l.id == it.id } + 1) }),
                fontSize = 12.sp, color = Color(0xFFFFB020), modifier = Modifier.padding(vertical = 2.dp).testTag("stOccluded"))
            if (draft.layers.any { it.target == StickerLayer.BODY }) Row(modifier = Modifier.padding(vertical = 4.dp)) {
                StudioButton(R.string.sd_copy_dir, "stCopyDir") { askCopyDir = true }
            }
            fun param(k: String, v: Float) { draft = draft.copy(params = draft.params + (k to v)) }
            when (draft.material) {
                SkinMaterial.HOLO -> {
                    ParamSlider(R.string.sd_hue, draft, SkinParams.HUE, "°", 1f) { param(SkinParams.HUE, it) }
                    ParamSlider(R.string.sd_gloss, draft, SkinParams.GLOSS, "%", 100f) { param(SkinParams.GLOSS, it) }
                    ParamSlider(R.string.sd_iris, draft, SkinParams.IRIS, "%", 100f) { param(SkinParams.IRIS, it) }
                    ParamSlider(R.string.sd_range, draft, SkinParams.RANGE, "%", 100f) { param(SkinParams.RANGE, it) }
                    ParamSlider(R.string.sd_sens, draft, SkinParams.SENS, "%", 100f) { param(SkinParams.SENS, it) }
                }
                SkinMaterial.CRYSTAL -> {
                    Chips(R.string.sd_shell, listOf(R.string.sd_c_blue, R.string.sd_c_emerald, R.string.sd_c_amber, R.string.sd_c_amethyst, R.string.sd_c_smoke), SkinParams.get(draft, SkinParams.SHELL).roundToInt(), "stShell") { param(SkinParams.SHELL, it.toFloat()) }
                    Chips(R.string.sd_board, listOf(R.string.sd_b_green, R.string.sd_b_blue, R.string.sd_b_black, R.string.sd_b_purple), SkinParams.get(draft, SkinParams.BOARD).roundToInt(), "stBoard") { param(SkinParams.BOARD, it.toFloat()) }
                    ParamSlider(R.string.sd_shell_alpha, draft, SkinParams.SHELL_ALPHA, "%", 100f) { param(SkinParams.SHELL_ALPHA, it) }
                    ParamSlider(R.string.sd_inner, draft, SkinParams.INNER, "%", 100f) { param(SkinParams.INNER, it) }
                    ParamSlider(R.string.sd_parallax, draft, SkinParams.PARALLAX, "%", 100f) { param(SkinParams.PARALLAX, it) }
                    ParamSlider(R.string.sd_glare, draft, SkinParams.GLARE, "%", 100f) { param(SkinParams.GLARE, it) }
                }
                SkinMaterial.NONE -> Unit
            }
            if (draft.material != SkinMaterial.NONE) Box(Modifier.testTag("stDynamic")) {
                SwitchRow(stringResource(R.string.sd_dynamic), null, SkinParams.get(draft, SkinParams.DYNAMIC) > 0.5f) { param(SkinParams.DYNAMIC, if (it) 1f else 0f) }
            }
            // ---- stickers ----
            Text(stringResource(R.string.sd_stickers), fontSize = 15.sp, color = GaColors.Ink, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StudioButton(R.string.sd_import_image, "stImport") { pickImage.launch(arrayOf("image/png", "image/jpeg", "image/webp")) }
            }
            for ((i, l) in draft.layers.withIndex().reversed()) {
                LayerRow(l, i + 1, previewPortrait, store, l.id == selected, onSelect = { selected = if (selected == l.id) null else l.id },
                    onChange = { n -> draft = draft.copy(layers = draft.layers.map { if (it.id == l.id) n else it }) },
                    onMove = { d -> val j = (i + d).coerceIn(0, draft.layers.size - 1); if (j != i) draft = draft.copy(layers = draft.layers.toMutableList().also { val x = it.removeAt(i); it.add(j, x) }) },
                    onCopy = { draft = draft.copy(layers = draft.layers + l.copy(id = l.id.take(20) + "c" + draft.layers.size, x = (l.x + 0.05f).coerceAtMost(1f))) },
                    onDelete = { draft = draft.copy(layers = draft.layers.filter { it.id != l.id }) },
                    onExportPng = { exportPngName = l.file; exportPng.launch("goosey-sticker.png") })
            }
            if (draft.layers.isEmpty()) Text(stringResource(R.string.sd_no_stickers), fontSize = 12.sp, color = GaColors.Faint, modifier = Modifier.padding(vertical = 6.dp).testTag("stNoStickers"))
            // ---- save / packs ----
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 14.dp)) {
                StudioButton(R.string.sd_save, "stSave", primary = dirty) { val d = draft; scope.launch { settings.setText(SKIN_KEY, if (d == SkinScheme()) null else d.toText()) } }
                StudioButton(R.string.sd_cancel, "stCancel") { draft = saved }
                StudioButton(R.string.sd_reset, "stReset") { draft = SkinScheme() }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 10.dp)) {
                StudioButton(R.string.sd_export, "stExport") { exportPack.launch("goosey-skin.gaskin") }
                StudioButton(R.string.sd_import_pack, "stImportPack") { importPack.launch(arrayOf("application/octet-stream", "application/zip", "*/*")) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 10.dp)) {
                StudioButton(R.string.sd_lib_backup, "stLibBackup") { exportLib.launch("goosey-skin-assets.gaskinlib") }
                StudioButton(R.string.sd_lib_restore, "stLibRestore") { importLib.launch(arrayOf("application/octet-stream", "application/zip", "*/*")) }
            }
            Text(stringResource(R.string.sd_lib_desc), fontSize = 11.sp, color = GaColors.Faint, modifier = Modifier.padding(vertical = 6.dp))
            note?.let { Text(it, fontSize = 12.sp, color = GaColors.Accent, modifier = Modifier.padding(vertical = 4.dp).testTag("stNote")) }
            Spacer(Modifier.height(120.dp))
        }
        // "复制另一方向配置": only the draft changes (saved with 保存, undone with 取消), and only after this question
        if (askCopyDir) xyz.goosegba.arc.core.designsystem.GaDialog(
            title = stringResource(R.string.sd_copy_dir_title),
            text = stringResource(if (previewPortrait) R.string.sd_copy_dir_to_port else R.string.sd_copy_dir_to_land),
            confirm = stringResource(R.string.sd_copy_dir_ok), onConfirm = {
                askCopyDir = false
                val toPortrait = previewPortrait
                draft = draft.copy(layers = draft.layers.map { l ->
                    if (l.target != StickerLayer.BODY) l else if (toPortrait) l.copy(portrait = l.pose(false)) else l.withPose(false, l.pose(true))
                })
            },
            dismiss = stringResource(R.string.sd_cancel), onDismiss = { askCopyDir = false },
        )
        if (askLeave) xyz.goosegba.arc.core.designsystem.GaDialog(
            title = stringResource(R.string.sd_leave_title), text = stringResource(R.string.sd_leave_msg),
            confirm = stringResource(R.string.sd_leave_discard), onConfirm = { askLeave = false; onBack() },
            dismiss = stringResource(R.string.sd_cancel), onDismiss = { askLeave = false },
        )
    }
}

@Composable
private fun StudioButton(res: Int, tag: String, primary: Boolean = false, onClick: () -> Unit) {
    Text(stringResource(res), fontSize = 14.sp, color = if (primary) Color.Black else GaColors.Accent,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(if (primary) GaColors.Accent else Color(0xFF222932)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp).testTag(tag))
}

@Composable
private fun ParamSlider(title: Int, s: SkinScheme, key: String, unit: String, shownScale: Float, onSet: (Float) -> Unit) {
    val r = SkinParams.RANGES.getValue(key)
    var v by remember(s.params[key], s.material) { mutableStateOf(SkinParams.get(s, key)) }
    SliderRow(stringResource(title), "${(v * shownScale).roundToInt()}$unit", v, r, 0, { v = it }) { onSet(v) }
}

@Composable
private fun Chips(title: Int, names: List<Int>, sel: Int, tag: String, onPick: (Int) -> Unit) {
    Text(stringResource(title), fontSize = 14.sp, color = GaColors.Ink, modifier = Modifier.padding(start = 12.dp, top = 6.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        names.forEachIndexed { i, n ->
            Text(stringResource(n), fontSize = 13.sp, color = if (i == sel) Color.Black else GaColors.Ink,
                modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(if (i == sel) GaColors.Accent else Color(0xFF2A3038)).clickable { onPick(i) }.padding(horizontal = 12.dp, vertical = 6.dp).testTag("${tag}_$i"))
        }
    }
}

/** D-124 STUDIO-GAP-PORTRAIT: the machine the Studio preview shows (its screen and keys). */
internal enum class PreviewFamily(val family: LayoutFamily, val platform: xyz.goosegba.arc.core.model.Platform) {
    GBA(LayoutFamily.GBA, xyz.goosegba.arc.core.model.Platform.GBA),
    GB(LayoutFamily.GB, xyz.goosegba.arc.core.model.Platform.GB),
    NDS(LayoutFamily.NDS, xyz.goosegba.arc.core.model.Platform.NDS),
    FC(LayoutFamily.FC, xyz.goosegba.arc.core.model.Platform.FC),
}

/**
 * Body stickers whose centre lies under the game screen or a key at this size: they are only reported (the editor
 * says so); a sticker is never moved or put on another layer for the player (D-124 §十).
 */
internal fun occludedBody(layers: List<StickerLayer>, portrait: Boolean, w: Float, h: Float, screens: List<androidx.compose.ui.geometry.Rect>, keys: List<androidx.compose.ui.geometry.Rect>): List<StickerLayer> =
    layers.filter { it.target == StickerLayer.BODY && !it.hidden }.filter { l ->
        val p = l.pose(portrait); val c = Offset(p.x * w, p.y * h)
        screens.any { it.contains(c) } || keys.any { it.contains(c) }
    }

/**
 * The device's own size in this direction (dp): the long side across in landscape, down in portrait. The game is drawn
 * edge to edge over the whole display, so this is the full display (window bounds with the system bars and the cutout),
 * not the configuration's screen size (which leaves them out: sp-a12-12110139, NDS keys 4 % lower in the preview).
 */
@Composable
internal fun deviceSizeDp(portrait: Boolean): Pair<Float, Float> {
    val ctx = LocalContext.current
    val conf = androidx.compose.ui.platform.LocalConfiguration.current
    val (wPx, hPx) = remember(conf) {
        val wm = ctx.getSystemService(android.view.WindowManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 30) wm.maximumWindowMetrics.bounds.let { it.width() to it.height() }
        else android.util.DisplayMetrics().also { @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(it) }.let { it.widthPixels to it.heightPixels }
    }
    val d = ctx.resources.displayMetrics.density
    val long = (maxOf(wPx, hPx) / d).coerceAtLeast(1f)
    val short = (minOf(wPx, hPx) / d).coerceAtLeast(1f)
    return if (portrait) short to long else long to short
}

/**
 * The display cutout (safe insets left, top, right, bottom in px) as the game would have it in the previewed direction:
 * the current cutout turned back to the device's natural orientation (portrait), then to landscape as rotation 90 when
 * the device is not held sideways now. The game draws under the cutout's band edge to edge and keeps its screens out of
 * it (Machine cutTop, NdsScreens), so the preview must use the same band (sp-a12-12110145: NDS screens 6 % wider).
 */
@Composable
internal fun cutoutFor(portrait: Boolean): FloatArray {
    val view = androidx.compose.ui.platform.LocalView.current
    val conf = androidx.compose.ui.platform.LocalConfiguration.current
    return remember(conf, portrait) {
        val d = view.display
        val c = if (android.os.Build.VERSION.SDK_INT >= 29) d?.cutout else null
        val cur = if (c == null) floatArrayOf(0f, 0f, 0f, 0f) else floatArrayOf(c.safeInsetLeft.toFloat(), c.safeInsetTop.toFloat(), c.safeInsetRight.toFloat(), c.safeInsetBottom.toFloat())
        val rot = d?.rotation ?: android.view.Surface.ROTATION_0
        // natural (rotation 0) l, t, r, b
        val n = when (rot) {
            android.view.Surface.ROTATION_90 -> floatArrayOf(cur[3], cur[0], cur[1], cur[2])
            android.view.Surface.ROTATION_180 -> floatArrayOf(cur[2], cur[3], cur[0], cur[1])
            android.view.Surface.ROTATION_270 -> floatArrayOf(cur[1], cur[2], cur[3], cur[0])
            else -> cur
        }
        val nowLandscape = rot == android.view.Surface.ROTATION_90 || rot == android.view.Surface.ROTATION_270
        when {
            portrait -> n
            nowLandscape -> cur
            else -> floatArrayOf(n[1], n[2], n[3], n[0]) // as rotation 90: left = natural top
        }
    }
}

/**
 * The real game layout at the device's size in the chosen direction, drawn small (D-124 STUDIO-GAP-PORTRAIT): the same
 * machine body / NDS screens (machineGeometry, NdsScreens), the player's saved standard key layout (resolveSlots), the
 * keys with their key stickers and letters (drawKey) and the body stickers with the place for this direction
 * (drawBodyStickers): what the game draws, scaled down. The material keeps its own UI-rate tilt.
 */
@Composable
private fun StudioPreview(
    s: SkinScheme, store: StudioStore, settings: SettingsStore, portrait: Boolean, pf: PreviewFamily,
    selBody: StickerLayer? = null, onBodyChange: (StickerLayer) -> Unit = {}, onOccluded: (List<StickerLayer>) -> Unit = {},
) {
    val ctx = LocalContext.current
    val source = remember { TiltSource.get(ctx) }
    val tilt = remember { SkinTilt() }
    val dynamic = s.material != SkinMaterial.NONE && SkinParams.get(s, SkinParams.DYNAMIC) > 0.5f
    if (dynamic && source.kind != TiltSource.Kind.NONE) {
        DisposableEffect(source) { val sub = source.subscribe(TiltSource.Rate.UI); onDispose { sub.close() } }
        LaunchedEffect(source, s) {
            while (isActive) {
                withFrameNanos { }
                val sm = source.latest.value
                tilt.step(if (sm != null && source.valid()) TiltMath.tiltOf(sm.up) else null, android.os.SystemClock.elapsedRealtimeNanos(), SkinParams.get(s, SkinParams.SENS))
            }
        }
    }
    val board = SkinParams.get(s, SkinParams.BOARD).roundToInt()
    var art by remember { mutableStateOf<CrystalArt?>(null) }
    val landscape = !portrait
    val (vw, vh) = deviceSizeDp(portrait)
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    val wPx = vw * density; val hPx = vh * density
    val layouts = remember { LayoutStore(ctx) }
    val opacity by remember(settings) { settings.int(xyz.goosegba.arc.core.model.SettingKeys.opacity) }.collectAsState(initial = xyz.goosegba.arc.core.model.SettingKeys.opacity.default)
    val padSkin = rememberPadSkin(settings)
    val look = remember(s.layers) { lookOf(store, s) }
    // the player's picture scaling for this machine and direction (E4-A), as the game applies it to the NDS screens
    val dispStored by remember(pf, landscape) { settings.text(DisplayConfig.key(pf.family, landscape)) }.collectAsState(initial = null)
    val disp = remember(dispStored) { DisplayConfig.fromJson(dispStored) }
    val cut = cutoutFor(portrait)
    val ndsRects = remember(pf, landscape, wPx, hPx, disp, cut) {
        if (pf != PreviewFamily.NDS) emptyList()
        else DisplayFit.ndsRects(NdsScreens.defaults(NdsScreens.defaultKind(landscape), false, wPx, hPx, density, landscape, cut[1], cut[3], cut[0], cut[2]), disp.scale, disp.maxMultiple).values.filterNotNull()
    }
    // D-133: the keys as the game shows them on a view of this size (saved layout, or the default fitted to it)
    val layout = rememberShownLayout(layouts, pf.family, landscape, LayoutCanvas(wPx, hPx, density, cut[0], cut[1], cut[2], cut[3]), ndsRects.takeIf { it.isNotEmpty() })
    val screens = remember(pf, landscape, layout, wPx, hPx, ndsRects, cut) {
        if (pf == PreviewFamily.NDS) ndsRects.map { androidx.compose.ui.geometry.Rect(it.left, it.top, it.left + it.width, it.top + it.height) }
        else listOf(machineGeometry(wPx, hPx, density, pf.platform, landscape, cutTop = cut[1], screen = layout.screen).screen)
    }
    val hidden = if (pf == PreviewFamily.NDS) setOf(PadKey.REWIND) else emptySet()
    val slots = remember(layout, pf, landscape, wPx, hPx, opacity, ndsRects) { resolveSlots(layout, pf.family, landscape, wPx, hPx, density, opacity / 100f, hidden, ndsRects) }
    val occluded = remember(s.layers, portrait, slots, screens) { occludedBody(s.layers, portrait, wPx, hPx, screens, slots.map { it.rect }) }
    val report by rememberUpdatedState(onOccluded)
    LaunchedEffect(occluded) { report(occluded) }
    val cur by rememberUpdatedState(selBody)
    val change by rememberUpdatedState(onBodyChange)
    val measurer = androidx.compose.ui.text.rememberTextMeasurer(16)
    // the whole preview stays on screen: at most 80 % of the window's height (a portrait preview on a phone held sideways)
    val maxW = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.8f * vw / vh
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        // an explicit width: a fraction of the row, never wider than the height limit allows (fillMaxWidth would fix it first)
        val boxW = minOf(maxWidth.value * (if (portrait) 0.56f else 1f), maxW)
        // the margin goes outside the aspect box: inside it, it would cut the bottom of the layout (sp-a12-12110145)
        Box(Modifier.padding(vertical = 8.dp).width(boxW.dp).aspectRatio(vw / vh).clip(RoundedCornerShape(16.dp)).border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(16.dp))
            .pointerInput(selBody?.id, portrait) {
                if (selBody == null) return@pointerInput
                // Several pointer events can arrive before the next composition: each step builds on the gesture's own
                // running value (started from the layer as shown when the finger went down), never on a stale state.
                // Only this direction's place changes (StickerLayer.withPose).
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var live = cur ?: return@awaitEachGesture
                    while (true) {
                        val ev = awaitPointerEvent()
                        if (ev.changes.none { it.pressed }) break
                        val pan = ev.calculatePan(); val zoom = ev.calculateZoom(); val rot = ev.calculateRotation()
                        if (pan != Offset.Zero || zoom != 1f || rot != 0f) {
                            val p = live.pose(portrait)
                            val moved = StickerGesture.apply(live.copy(x = p.x, y = p.y, scale = p.scale, rotation = p.rotation), pan.x / size.width, pan.y / size.height, zoom, rot)
                            live = live.withPose(portrait, xyz.goosegba.arc.core.model.StickerPose(moved.x, moved.y, moved.scale, moved.rotation))
                            change(live)
                            ev.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    }
                }
            }
            .testTag("stPreview")) {
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
                val k = vw / maxWidth.value.coerceAtLeast(1f)
                Box(
                    Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).requiredSize(vw.dp, vh.dp)
                        .graphicsLayer(scaleX = 1f / k, scaleY = 1f / k, transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)),
                ) {
                    val skin: (@Composable () -> Unit)? = if (s.material == SkinMaterial.NONE) null else { {
                        Canvas(Modifier.fillMaxSize()) {
                            when (s.material) {
                                SkinMaterial.HOLO -> drawHolo(s, if (dynamic) tilt else null)
                                SkinMaterial.CRYSTAL -> {
                                    val w = size.width.roundToInt(); val h = size.height.roundToInt()
                                    val a = art?.takeIf { it.w == w && it.h == h && it.board == board } ?: CrystalArt(w, h, board, CrystalArt.MARGIN).also { art = it }
                                    drawCrystal(s, a, if (dynamic) tilt else null)
                                }
                                SkinMaterial.NONE -> Unit
                            }
                        }
                    } }
                    val decor: (@Composable () -> Unit)? = if (look.body.isEmpty()) null else { { Canvas(Modifier.fillMaxSize().testTag("stBodyStickers")) { drawBodyStickers(look.body) } } }
                    if (pf == PreviewFamily.NDS) Box(Modifier.fillMaxSize().background(NdsBackground)) {
                        skin?.invoke()
                        decor?.invoke()
                        Canvas(Modifier.fillMaxSize()) { for (r in screens) drawRect(Color.Black, r.topLeft, r.size) }
                    } else Machine(pf.platform, landscape, Modifier.fillMaxSize(), screen = layout.screen, skin = skin, decor = decor, cutTopOverride = cut[1]) { BootScreen(pf.platform) }
                    Canvas(Modifier.fillMaxSize()) { for (slot in slots) drawKey(slot, null, measurer, pf.platform, landscape, skin = padSkin, stickers = look.keyStickers) }
                }
            }
            if (source.simulated) Text(stringResource(R.string.mt_simulated), fontSize = 10.sp, color = Color(0xFFFFB020), modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).testTag("stSimulated"))
        }
    }
}

@Composable
private fun LayerRow(l: StickerLayer, number: Int, portrait: Boolean, store: StudioStore, open: Boolean, onSelect: () -> Unit, onChange: (StickerLayer) -> Unit, onMove: (Int) -> Unit, onCopy: () -> Unit, onDelete: () -> Unit, onExportPng: () -> Unit) {
    val img = remember(l.file) { store.sticker(l.file) }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(10.dp)).background(if (open) Color(0xFF1E252E) else Color(0xFF161B21)).testTag("stLayer_${l.id}")) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable(onClick = onSelect).padding(8.dp)) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF2A3038))) { if (img != null) Image(img, null, Modifier.fillMaxSize()) }
            Text("#$number " + (if (l.target == StickerLayer.BODY) stringResource(R.string.sd_target_body) else stringResource(R.string.sd_target_key, l.target)) + (if (l.hidden) " · " + stringResource(R.string.sd_hidden) else "") + (if (l.locked) " · 🔒" else ""),
                fontSize = 13.sp, color = GaColors.Ink, modifier = Modifier.padding(start = 10.dp).weight(1f))
            Text("▲", color = GaColors.Muted, modifier = Modifier.clickable { onMove(1) }.padding(6.dp).testTag("stUp_${l.id}"))
            Text("▼", color = GaColors.Muted, modifier = Modifier.clickable { onMove(-1) }.padding(6.dp).testTag("stDown_${l.id}"))
        }
        if (open) {
            val locked = l.locked
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 8.dp)) {
                StudioButton(if (l.hidden) R.string.sd_show else R.string.sd_hide, "stHide_${l.id}") { onChange(l.copy(hidden = !l.hidden)) }
                StudioButton(if (locked) R.string.sd_unlock else R.string.sd_lock, "stLock_${l.id}") { onChange(l.copy(locked = !locked)) }
                StudioButton(R.string.sd_copy, "stCopy_${l.id}") { onCopy() }
                StudioButton(R.string.sd_delete, "stDelete_${l.id}") { onDelete() }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                StudioButton(R.string.sd_export_png, "stExportPng_${l.id}") { onExportPng() }
            }
            if (!locked && l.target == StickerLayer.BODY) {
                // body: the place in the direction the preview shows (the other direction is not touched)
                val p = l.pose(portrait)
                if (portrait && l.portrait == null) Text(stringResource(R.string.sd_port_inherit), fontSize = 11.sp, color = GaColors.Faint, modifier = Modifier.padding(horizontal = 12.dp).testTag("stInherit_${l.id}"))
                key(portrait) {
                    LayerSlider(R.string.sd_x, p.x, 0f..1f) { onChange(l.withPose(portrait, p.copy(x = it))) }
                    LayerSlider(R.string.sd_y, p.y, 0f..1f) { onChange(l.withPose(portrait, p.copy(y = it))) }
                    LayerSlider(R.string.sd_scale, p.scale, 0.2f..3f) { onChange(l.withPose(portrait, p.copy(scale = it))) }
                    LayerSlider(R.string.sd_rotation, p.rotation, -180f..180f) { onChange(l.withPose(portrait, p.copy(rotation = it))) }
                }
            } else if (!locked) {
                LayerSlider(R.string.sd_x, l.x, 0f..1f) { onChange(l.copy(x = it)) }
                LayerSlider(R.string.sd_y, l.y, 0f..1f) { onChange(l.copy(y = it)) }
                LayerSlider(R.string.sd_scale, l.scale, 0.2f..3f) { onChange(l.copy(scale = it)) }
                LayerSlider(R.string.sd_rotation, l.rotation, -180f..180f) { onChange(l.copy(rotation = it)) }
            }
            LayerSlider(R.string.sd_alpha, l.alpha, 0.1f..1f) { onChange(l.copy(alpha = it)) }
            if (l.target != StickerLayer.BODY) Box(Modifier.testTag("stKeep_${l.id}")) { SwitchRow(stringResource(R.string.sd_keep_label), null, l.keepLabel) { onChange(l.copy(keepLabel = it)) } }
        }
    }
}

@Composable
private fun LayerSlider(title: Int, value: Float, range: ClosedFloatingPointRange<Float>, onSet: (Float) -> Unit) {
    var v by remember(value) { mutableStateOf(value) }
    SliderRow(stringResource(title), if (range.endInclusive > 10f) "${v.roundToInt()}°" else "${(v * 100).roundToInt()}%", v, range, 0, { v = it }) { onSet(v) }
}

/**
 * STUDIO-3 sticker editor on a copy of the imported picture: crop (four edges), quarter turns, erase / restore brush,
 * colour background removal (tolerance; tap = "this is background"), edge feather, undo / redo, start over, then apply
 * to a key or the body. The player's original file is never changed; the safe copy stays for "start over".
 */
@Composable
fun StickerEditor(store: StudioStore, id: String, start: Argb, onCancel: () -> Unit, onApply: (file: String, target: String) -> Unit) {
    val scope = rememberCoroutineScope()
    val history = remember(id) { EditHistory(start) }
    var ver by remember { mutableIntStateOf(0) }
    val cur = remember(ver) { history.current }
    val bmp = remember(ver) { StudioStore.bitmap(cur) }
    var tool by remember { mutableIntStateOf(0) } // 0 erase, 1 restore, 2 background
    var brush by remember { mutableStateOf(0.06f) }
    var tol by remember { mutableStateOf(40f) }
    var feather by remember { mutableStateOf(0f) }
    var crop by remember { mutableStateOf(listOf(0f, 0f, 1f, 1f)) }
    var target by remember { mutableStateOf(StickerLayer.BODY) }
    var working by remember { mutableStateOf(false) }
    var stroke by remember { mutableStateOf<Argb?>(null) }
    var strokeTick by remember { mutableIntStateOf(0) }
    val original = remember(id) { start.copy() }
    fun commit(a: Argb) { history.push(a); ver++ }
    BackHandler { onCancel() }
    Box(Modifier.fillMaxSize().background(GaColors.Bg).pointerInput(Unit) { detectTapGestures { } }.testTag("stickerEditor")) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("‹", fontSize = 26.sp, color = GaColors.Ink, modifier = Modifier.clip(CircleShape).clickable(onClick = onCancel).padding(horizontal = 8.dp).testTag("seBack"))
                Text(stringResource(R.string.sde_title), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = GaColors.Ink, modifier = Modifier.weight(1f))
            }
            // picture over a checkerboard (transparency visible); drag = brush, tap = background seed in that tool
            // a square no taller than 62 % of the screen: in landscape a full-width square was over two screens tall and
            // pushed the target chips and Apply far below (StudioDeviceTest t1, chip bounds 0 x 0)
            val cfg = androidx.compose.ui.platform.LocalConfiguration.current
            val side = minOf(cfg.screenWidthDp - 32, (cfg.screenHeightDp * 0.62f).toInt()).coerceAtLeast(160).dp
            Box(Modifier.align(Alignment.CenterHorizontally).size(side).padding(vertical = 8.dp).clip(RoundedCornerShape(12.dp)).testTag("seCanvas")) {
                Canvas(Modifier.fillMaxSize().pointerInput(tool, ver, brush, tol) {
                    fun toImg(o: Offset): Pair<Float, Float> { val k = minOf(size.width / cur.w.toFloat(), size.height / cur.h.toFloat()); val ox = (size.width - cur.w * k) / 2; val oy = (size.height - cur.h * k) / 2; return ((o.x - ox) / k) to ((o.y - oy) / k) }
                    if (tool == 2) detectTapGestures { o -> val (x, y) = toImg(o); working = true; scope.launch { val r = withContext(Dispatchers.Default) { ImageOps.removeBackground(cur, tol.roundToInt(), seeds = listOf(x.toInt() to y.toInt())).first }; commit(r); working = false } }
                    else detectDragGestures(onDragStart = { stroke = cur.copy() }, onDragEnd = { stroke?.let { commit(it) }; stroke = null }, onDragCancel = { stroke = null }) { ch, _ ->
                        val s = stroke ?: return@detectDragGestures
                        val (x, y) = toImg(ch.position)
                        ImageOps.brush(s, x, y, brush * maxOf(cur.w, cur.h), 0.5f, erase = tool == 0, original = if (tool == 1) original.takeIf { it.w == s.w && it.h == s.h } else null)
                        strokeTick++ // redraw the stroke preview (the history gets the stroke when the finger lifts)
                    }
                }) {
                    val cell = 12.dp.toPx(); var yy = 0f; var row = 0
                    while (yy < size.height) { var xx = 0f; var col = row % 2; while (xx < size.width) { drawRect(if (col % 2 == 0) Color(0xFF3A3F46) else Color(0xFF2A2E34), Offset(xx, yy), Size(cell, cell)); xx += cell; col++ }; yy += cell; row++ }
                    @Suppress("UNUSED_VARIABLE") val tick = strokeTick
                    val shown = stroke?.let { StudioStore.bitmap(it) } ?: bmp
                    val k = minOf(size.width / shown.width, size.height / shown.height); val dw = shown.width * k; val dh = shown.height * k
                    val ox = (size.width - dw) / 2; val oy = (size.height - dh) / 2
                    drawImage(shown, androidx.compose.ui.unit.IntOffset.Zero, androidx.compose.ui.unit.IntSize(shown.width, shown.height), androidx.compose.ui.unit.IntOffset(ox.roundToInt(), oy.roundToInt()), androidx.compose.ui.unit.IntSize(dw.roundToInt(), dh.roundToInt()))
                    val (l, t, r, b) = crop
                    if (l > 0f || t > 0f || r < 1f || b < 1f) drawRect(GaColors.Accent, Offset(ox + l * dw, oy + t * dh), Size((r - l) * dw, (b - t) * dh), style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                }
                if (working) Text(stringResource(R.string.sde_working), color = GaColors.Accent, modifier = Modifier.align(Alignment.Center).testTag("seWorking"))
            }
            IdSeg(listOf(stringResource(R.string.sde_erase), stringResource(R.string.sde_restore), stringResource(R.string.sde_bg)), tool, "seTool") { tool = it }
            if (tool == 2) {
                SliderRow(stringResource(R.string.sde_tolerance), "${tol.roundToInt()}", tol, 0f..120f, 0, { tol = it }) {}
                Text(stringResource(R.string.sde_bg_desc), fontSize = 12.sp, color = GaColors.Muted, modifier = Modifier.padding(horizontal = 12.dp).testTag("seBgDesc"))
                StudioButton(R.string.sde_bg_auto, "seBgAuto") { working = true; scope.launch { val r = withContext(Dispatchers.Default) { ImageOps.removeBackground(cur, tol.roundToInt()).first }; commit(r); working = false } }
            } else SliderRow(stringResource(R.string.sde_brush), "${(brush * 100).roundToInt()}%", brush, 0.01f..0.2f, 0, { brush = it }) {}
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                StudioButton(R.string.sde_undo, "seUndo") { if (history.undo()) ver++ }
                StudioButton(R.string.sde_redo, "seRedo") { if (history.redo()) ver++ }
                StudioButton(R.string.sde_rotate, "seRotate") { commit(ImageOps.rotate(cur, 1)) }
                StudioButton(R.string.sde_restart, "seRestart") { scope.launch { val o = withContext(Dispatchers.IO) { store.original(id) } ?: start; commit(o) } }
            }
            Text(stringResource(R.string.sde_crop), fontSize = 14.sp, color = GaColors.Ink, modifier = Modifier.padding(start = 12.dp, top = 6.dp))
            val names = listOf(R.string.sde_left, R.string.sde_top, R.string.sde_right, R.string.sde_bottom)
            for (i in 0..3) SliderRow(stringResource(names[i]), "${(crop[i] * 100).roundToInt()}%", crop[i], 0f..1f, 0, { v ->
                crop = crop.toMutableList().also { c -> c[i] = when (i) { 0 -> v.coerceAtMost(c[2] - 0.05f); 1 -> v.coerceAtMost(c[3] - 0.05f); 2 -> v.coerceAtLeast(c[0] + 0.05f); else -> v.coerceAtLeast(c[1] + 0.05f) } }
            }) {}
            StudioButton(R.string.sde_crop_apply, "seCropApply") {
                val (l, t, r, b) = crop
                commit(ImageOps.crop(cur, (l * cur.w).toInt(), (t * cur.h).toInt(), ((r - l) * cur.w).toInt(), ((b - t) * cur.h).toInt())); crop = listOf(0f, 0f, 1f, 1f)
            }
            SliderRow(stringResource(R.string.sde_feather), "${feather.roundToInt()} px", feather, 0f..12f, 11, { feather = it }) {}
            Text(stringResource(R.string.sde_target), fontSize = 14.sp, color = GaColors.Ink, modifier = Modifier.padding(start = 12.dp, top = 8.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (tg in STUDIO_TARGETS) Text(if (tg == StickerLayer.BODY) stringResource(R.string.sd_target_body) else tg, fontSize = 13.sp, color = if (tg == target) Color.Black else GaColors.Ink,
                    modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(if (tg == target) GaColors.Accent else Color(0xFF2A3038)).clickable { target = tg }.semantics { selected = tg == target }.padding(horizontal = 12.dp, vertical = 6.dp).testTag("seTarget_$tg"))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                StudioButton(R.string.sde_apply, "seApply", primary = true) {
                    working = true
                    scope.launch {
                        val f = feather.roundToInt()
                        val name = withContext(Dispatchers.IO) { store.saveSticker(id, if (f > 0) ImageOps.feather(cur, f) else cur) }
                        working = false; onApply(name, target)
                    }
                }
                StudioButton(R.string.sd_cancel, "seCancel") { onCancel() }
            }
            Spacer(Modifier.height(80.dp))
        }
    }
}
