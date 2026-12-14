// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.SliderRow
import xyz.goosegba.arc.core.designsystem.SwitchRow
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.i18n.R

/** The badge as it looks while recording, for the settings page and the placer (no buttons that act). */
@Composable
fun RecBadgeSample(modifier: Modifier = Modifier) {
    Row(
        modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xCC000000)).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(Color(0xFFE53935)))
        Text("01:23", color = Color.White, fontSize = 12.sp)
        Text("Ⅱ", color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 4.dp))
        Text("■", color = Color(0xFFFF8A80), fontSize = 14.sp, modifier = Modifier.padding(horizontal = 4.dp))
    }
}

/**
 * P6 §7.2 settings of the recording badge, per platform family and orientation: automatic place (default), size,
 * opacity, place by hand, restore default; a live example. Stored in the portable settings.
 */
@Composable
fun RecBadgeSettingsScreen(settings: SettingsStore, family: LayoutFamily, landscape: Boolean, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var fam by remember { mutableStateOf(family) }
    var land by remember { mutableStateOf(landscape) }
    val key = RecBadgeConfig.key(fam, land)
    val stored by remember(key) { settings.text(key) }.collectAsState(initial = null)
    val cfg = RecBadgeConfig.fromJson(stored)
    fun save(c: RecBadgeConfig) { scope.launch { settings.setText(key, c.toJson()) } }
    var scale by remember(key, cfg.scale) { mutableFloatStateOf(cfg.scale) }
    var alpha by remember(key, cfg.alpha) { mutableFloatStateOf(cfg.alpha) }
    var placing by remember { mutableStateOf(false) }
    BackHandler(enabled = !placing) { onBack() }
    Box(Modifier.fillMaxSize().background(GaColors.Bg).pointerInput(Unit) { detectTapGestures { } }.testTag("recBadgeSettings")) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
            OverlaySettingsHeader(stringResource(R.string.rb_entry), "rbBack", onBack)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IdSeg(listOf(stringResource(R.string.qms_landscape), stringResource(R.string.qms_portrait)), if (land) 0 else 1, "rbOrient") { land = it == 0 }
                IdSeg(listOf("GBA", "GB / GBC", "NDS"), when (fam) { LayoutFamily.GBA -> 0; LayoutFamily.GB -> 1; else -> 2 }, "rbFamily") {
                    fam = when (it) { 0 -> LayoutFamily.GBA; 1 -> LayoutFamily.GB; else -> LayoutFamily.NDS }
                }
            }
            Spacer(Modifier.height(8.dp))
            Box(Modifier.testTag("rbAuto")) { SwitchRow(stringResource(R.string.pf_auto), null, cfg.auto) { save(cfg.copy(auto = it)) } }
            SliderRow(stringResource(R.string.id_size), "${(scale * 100).roundToInt()}%", scale, RecBadgeConfig.SCALES, 8, { scale = (it * 10).roundToInt() / 10f }) { save(cfg.copy(scale = scale)) }
            SliderRow(stringResource(R.string.id_alpha), "${(alpha * 100).roundToInt()}%", alpha, RecBadgeConfig.ALPHAS, 5, { alpha = (it * 10).roundToInt() / 10f }) { save(cfg.copy(alpha = alpha)) }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                Text(stringResource(R.string.id_position) + " ›", fontSize = 14.sp, color = GaColors.Accent, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { placing = true }.padding(8.dp).testTag("rbPlace"))
                Spacer(Modifier.weight(1f))
                Text(stringResource(R.string.id_reset), fontSize = 14.sp, color = GaColors.Accent, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { scope.launch { settings.setText(key, null) } }.padding(8.dp).testTag("rbReset"))
            }
            Text(stringResource(R.string.id_example), fontSize = 12.sp, color = GaColors.Muted, modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 6.dp))
            RecBadgeSample(Modifier.graphicsLayer(scaleX = scale, scaleY = scale, alpha = alpha, transformOrigin = TransformOrigin(0f, 0f)).testTag("rbExample"))
            Spacer(Modifier.height(160.dp))
        }
        if (placing) RecBadgePlacer(cfg.copy(scale = scale, alpha = alpha),
            // placing by hand ends the automatic place for this screen; the place is kept as the player left it
            onDone = { x, y -> save(cfg.copy(auto = false, x = x, y = y, scale = scale, alpha = alpha)); placing = false }, onCancel = { placing = false })
    }
}

/** Drag the example badge to where it should sit; saved as fractions of the usable screen (the game clamps the same way). */
@Composable
private fun RecBadgePlacer(cfg: RecBadgeConfig, onDone: (Float, Float) -> Unit, onCancel: () -> Unit) {
    BackHandler { onCancel() }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF0B0F14)).windowInsetsPadding(WindowInsets.safeDrawing).testTag("rbPlacer")) {
        val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
        var size by remember { mutableStateOf(IntSize.Zero) }
        var pos by remember { mutableStateOf<Offset?>(null) }
        val pw = size.width * cfg.scale; val ph = size.height * cfg.scale
        val p = pos ?: placePanel(cfg.placement(), w, h, pw, ph).let { Offset(it.first, it.second) }
        Text(stringResource(R.string.rb_place_hint), fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.align(Alignment.Center))
        Box(
            Modifier.offset { IntOffset(p.x.roundToInt(), p.y.roundToInt()) }.onSizeChanged { size = it }
                .graphicsLayer(scaleX = cfg.scale, scaleY = cfg.scale, alpha = cfg.alpha, transformOrigin = TransformOrigin(0f, 0f))
                .border(1.dp, GaColors.Accent, RoundedCornerShape(14.dp))
                .pointerInput(w, h, pw, ph) { detectDragGestures { c, drag -> c.consume(); val cur = pos ?: p; pos = Offset((cur.x + drag.x).coerceIn(0f, maxOf(0f, w - pw)), (cur.y + drag.y).coerceIn(0f, maxOf(0f, h - ph))) } }
                .testTag("rbPlaceBadge"),
        ) { RecBadgeSample() }
        Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PlaceBtn(stringResource(R.string.kl_cancel), "rbPlaceCancel", false, onCancel)
            PlaceBtn(stringResource(R.string.id_place_done), "rbPlaceDone", true) { val q = pos ?: p; onDone(if (w > 0) q.x / w else cfg.x, if (h > 0) q.y / h else cfg.y) }
        }
    }
}

/** The badge over the game (P6 §7.2), with its configuration for this screen; [panels] = other panels shown now (root px). */
@Composable
fun GameRecordingBadge(
    rec: RecordControl, settings: SettingsStore, family: LayoutFamily, landscape: Boolean,
    layoutObstacles: () -> List<PerfObstacle>, avoid: () -> List<AvoidArea>, panels: () -> List<androidx.compose.ui.geometry.Rect>,
) {
    val stored by remember(family, landscape) { settings.text(RecBadgeConfig.key(family, landscape)) }.collectAsState(initial = null)
    val cfg = remember(stored) { RecBadgeConfig.fromJson(stored) }
    RecordingBadge(
        rec, Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(6.dp), cfg,
        obstacles = { layoutObstacles() + panels().map { PerfObstacle(AvoidArea(it.left, it.top, it.right, it.bottom), PerfAutoPlace.NOTE) } },
        avoid = avoid,
    )
}
