// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Debug
import android.os.Process
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.SliderRow
import xyz.goosegba.arc.core.designsystem.SwitchRow
import xyz.goosegba.arc.core.datastore.SettingsStore
import xyz.goosegba.arc.core.i18n.R
import kotlin.math.roundToInt

private val Good = Color(0xFF7BE07B)
private val Warn = Color(0xFFFFC24A)
private val Bad = Color(0xFFFF6B5E)

/** Test probe (E5-A): how often the live panel was composed and how many samples were taken. Never read by the app. */
object PerfDisplayStats {
    @Volatile @JvmField var compositions = 0
    @Volatile @JvmField var samples = 0
    /** How often the automatic place was worked out (layout changes only) and the last one: "x,y,w,h" in the layer's px. */
    @Volatile @JvmField var autoComputed = 0
    @Volatile @JvmField var autoPlaced = ""
    /** px² of keys, the NDS touch screen, the floating screen and the input display the automatic place covers; obstacles seen. */
    @Volatile @JvmField var autoKeyOverlap = 0.0
    @Volatile @JvmField var autoObstacles = 0
    /** Size the automatic place uses (the configured one, or smaller by the D-114 fallback). */
    @Volatile @JvmField var autoScale = 1f
    /** Diagnostics: the layer size and the key-weight obstacles ("l,t,r,b") of the last automatic place, layer px. */
    @Volatile @JvmField var autoKeyAreas = ""
    /** The automatic place shows the simple panel because the detailed one has no room (D-114 回退). */
    @Volatile @JvmField var autoFallback = false
}

/**
 * Samples [runtime] every [PerfDisplayConfig.periodMillis] while [sampling] is true (display on, game running, panel
 * shown). Nothing runs otherwise: [PerfProbe.active] is switched off, so the runtime and the views count nothing either.
 * PSS and the battery temperature are read every 5 s, in the detailed mode only.
 */
@Composable
fun rememberPerfSample(runtime: GameRuntime, cfg: PerfDisplayConfig, sampling: Boolean): State<PerfSample?> {
    val ctx = LocalContext.current.applicationContext
    // the display refresh rate, read once: the expected draw period is never shorter than one refresh
    val refreshHz = LocalView.current.display?.refreshRate?.toDouble() ?: 0.0
    val out = remember(runtime) { mutableStateOf<PerfSample?>(null) }
    LaunchedEffect(runtime, sampling, cfg.mode) {
        if (!sampling) { PerfProbe.active = false; return@LaunchedEffect }
        val sampler = PerfSampler(ctx, runtime)
        PerfProbe.restart(); PerfProbe.active = true
        try {
            val window = PerfWindow() // a new window: what came before the pause or the mode change is not in it
            window.start(sampler.read())
            var slow: Slow? = null
            var slowAt = 0L
            while (isActive) {
                delay(cfg.periodMillis)
                val cur = sampler.read()
                val d = PerfProbe.drain()
                val nowMs = cur.atNanos / 1_000_000
                if (cfg.mode == PerfMode.DETAIL && (slow == null || nowMs - slowAt >= 5_000)) { slow = withContext(Dispatchers.Default) { sampler.slow() }; slowAt = nowMs }
                val s = window.push(cur, d, runtime.nominalFps, runtime.speed, Runtime.getRuntime().availableProcessors(), refreshHz)
                    ?.copy(targetPercent = if (runtime.frameAdvance.active) 0 else runtime.speedPercent)
                if (s != null) {
                    PerfDisplayStats.samples++
                    out.value = s.copy(
                        pssMb = slow?.pssMb, batteryC = slow?.batteryC,
                        rewindMb = runtime.rewindUsedBytes.takeIf { runtime.rewindBudgetBytes > 0 }?.let { it / PerfMath.MB },
                        rewindBudgetMb = runtime.rewindBudgetBytes.takeIf { it > 0 }?.let { it / PerfMath.MB },
                        coreName = runtime.info?.name ?: "", testCore = runtime.info?.isTestCore == true,
                        audioUnderruns = runtime.audioStats?.takeIf { it.state == AudioState.LOW_LATENCY || it.state == AudioState.NORMAL }?.underruns,
                        audioLatencyMs = runtime.audioStats?.latencyMs,
                    )
                }
            }
        } finally { PerfProbe.active = false }
    }
    return out
}

private data class Slow(val pssMb: Double?, val batteryC: Double?)

/** Reads the counters of [runtime] and of the app process. */
private class PerfSampler(private val ctx: Context, private val runtime: GameRuntime) {
    fun read(): PerfReading {
        val rt = Runtime.getRuntime()
        return PerfReading(
            atNanos = System.nanoTime(), coreFrames = runtime.framesRun, pictures = runtime.frameNo.value,
            cpuMillis = runCatching { Process.getElapsedCpuTime() }.getOrNull(),
            heapBytes = rt.totalMemory() - rt.freeMemory(), heapMaxBytes = rt.maxMemory(),
        )
    }

    /** Process PSS (Debug.getPss, a few ms) and the battery temperature (sticky broadcast, no receiver kept). */
    fun slow(): Slow {
        val pss = runCatching { Debug.getPss() / 1024.0 }.getOrNull()?.takeIf { it > 0 }
        val temp = runCatching {
            ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        }.getOrNull()?.takeIf { it != Int.MIN_VALUE }?.let { it / 10.0 }
        return Slow(pss, temp)
    }
}

/**
 * Where the automatic place looks (root px, read in the layout phase only): what the panel should keep clear of, and
 * the game picture (for the preferred spot under it in portrait). Not used once the player placed the panel.
 */
class PerfAutoContext(val family: LayoutFamily, val landscape: Boolean, val obstacles: () -> List<PerfObstacle>, val picture: () -> AvoidArea?)

/**
 * The live panel over the game. [sample] is read here so a new sample recomposes this panel only (once per refresh).
 * No pointer input anywhere: every touch goes through to the pad and the NDS lower screen below.
 * Place: the player's own place, or (default) the automatic one from [auto]; either then steps aside from the
 * prompts in [avoid] while they are shown, without changing the saved place.
 */
@Composable
fun PerfDisplayOverlay(cfg: PerfDisplayConfig, sample: () -> PerfSample?, avoid: () -> List<AvoidArea> = { emptyList() }, auto: PerfAutoContext? = null, onBounds: ((androidx.compose.ui.geometry.Rect) -> Unit)? = null, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxSize().testTag("perfDisplayLayer")) {
        // size, origin and the areas to avoid are read only in the placement (layout phase): one composition per sample.
        var size by remember { mutableStateOf(IntSize.Zero) }
        var origin by remember { mutableStateOf(Offset.Zero) }
        val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
        val density = LocalDensity.current.density
        val gap = 6f * density
        val memo = remember { AutoMemo() }
        // the size shown: the configured one, or a smaller one chosen by the automatic fallback (D-114, layout phase)
        val shown = remember { androidx.compose.runtime.mutableFloatStateOf(cfg.scale) }
        // D-114 回退: the detailed panel at the default size (down to 70 %) still covers a key or the touch screen in this
        // layout -> the automatic place shows the simple panel instead. A size or place the player chose is shown as is.
        val autoDetail = auto != null && cfg.place.auto && !cfg.place.sized && cfg.mode == PerfMode.DETAIL
        var fallback by remember { mutableStateOf(false) }
        val useFallback = fallback && autoDetail
        val rendered = if (useFallback) PerfMode.SIMPLE else cfg.mode
        val detailSize = remember { IntArray(2) } // the detailed panel at 100 %, kept while the simple one shows
        var sizeOf by remember { mutableStateOf(cfg.mode) }
        val memoSimple = remember { AutoMemo() }
        Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() })
        val s = sample()
        SideEffect { PerfDisplayStats.compositions++ }
        PerfPanel(
            s, rendered, cfg.graph,
            Modifier.offset {
                val o = origin
                fun AvoidArea.local() = AvoidArea(l - o.x, t - o.y, r - o.x, b - o.y)
                val local = avoid().map { it.local() }
                var pw = size.width * cfg.scale; var ph = size.height * cfg.scale
                var sc = cfg.scale
                val base = if (auto != null && cfg.place.auto && size.width > 0) {
                    val obs = auto.obstacles().map { PerfObstacle(it.area.local(), it.weight) }
                    val pic = auto.picture()?.local()
                    val anchor = { a: Float, b: Float -> PerfAutoPlace.anchor(auto.family, auto.landscape, w, a, b, pic, gap) }
                    var p: PerfAutoPlace.Placed
                    if (autoDetail) {
                        if (sizeOf == PerfMode.DETAIL) { detailSize[0] = size.width; detailSize[1] = size.height }
                        val dw = detailSize[0].toFloat(); val dh = detailSize[1].toFloat()
                        p = memo.get(w, h, dw, dh, cfg.scale, true, obs) { PerfAutoPlace.placeScaled(w, h, dw, dh, cfg.scale, true, obs, anchor, 12f * density, gap) }
                        val noRoom = dw > 0f && p.keyOverlap >= 0.5
                        if (noRoom != fallback) fallback = noRoom
                        if (noRoom && sizeOf == PerfMode.SIMPLE) {
                            val sw = size.width.toFloat(); val sh = size.height.toFloat()
                            p = memoSimple.get(w, h, sw, sh, 1f, false, obs) { PerfAutoPlace.placeScaled(w, h, sw, sh, 1f, false, obs, anchor, 12f * density, gap) }
                        }
                    } else {
                        val uw = size.width.toFloat(); val uh = size.height.toFloat()
                        p = memo.get(w, h, uw, uh, cfg.scale, !cfg.place.sized, obs) { PerfAutoPlace.placeScaled(w, h, uw, uh, cfg.scale, !cfg.place.sized, obs, anchor, 12f * density, gap) }
                    }
                    PerfDisplayStats.autoKeyOverlap = p.keyOverlap
                    PerfDisplayStats.autoFallback = useFallback && sizeOf == PerfMode.SIMPLE
                    sc = p.scale; pw = size.width * sc; ph = size.height * sc
                    PerfDisplayStats.autoPlaced = "${p.x.roundToInt()},${p.y.roundToInt()},${pw.roundToInt()},${ph.roundToInt()}"
                    PerfDisplayStats.autoScale = sc
                    cfg.placement().copy(x = if (w > 0) p.x / w else 0f, y = if (h > 0) p.y / h else 0f, scale = sc)
                } else cfg.placement()
                if (shown.floatValue != sc) shown.floatValue = sc
                val (px, py) = placePanel(base, w, h, pw, ph, local, gap)
                IntOffset(px.roundToInt(), py.roundToInt())
            }.onSizeChanged { size = it; sizeOf = rendered }
                .graphicsLayer { val k = shown.floatValue; scaleX = k; scaleY = k; alpha = cfg.alpha; transformOrigin = TransformOrigin(0f, 0f) }
                .let { m -> if (onBounds == null) m else m.onGloballyPositioned { onBounds(it.boundsInRoot()) } },
        )
    }
}

/** The last automatic place: computed again only when the layout (size, obstacles) changes, never per sample. */
private class AutoMemo {
    private var key: Any? = null
    private var value = PerfAutoPlace.Placed(0f, 0f, 1f, 0.0)
    fun get(w: Float, h: Float, uw: Float, uh: Float, scale: Float, shrink: Boolean, obs: List<PerfObstacle>, compute: () -> PerfAutoPlace.Placed): PerfAutoPlace.Placed {
        val k = listOf(w, h, uw, uh, scale, shrink, obs)
        if (k != key) {
            value = compute(); key = k; PerfDisplayStats.autoComputed++
            PerfDisplayStats.autoObstacles = obs.size
            PerfDisplayStats.autoKeyAreas = "layer=${w.roundToInt()}x${h.roundToInt()} " + obs.filter { it.weight >= PerfAutoPlace.KEY }.joinToString(" ") { o -> "${o.area.l.roundToInt()},${o.area.t.roundToInt()},${o.area.r.roundToInt()},${o.area.b.roundToInt()}" }
        }
        return value
    }
}

private fun speedTint(s: PerfSample): Color = when (PerfMath.speedLevel(s.speedPercent, s.targetPercent)) { 0 -> Good; 1 -> Warn; else -> Bad }

/** Fixed width of [chars] monospace digits at [size] (the panel does not change width when 99 % becomes 100 %). */
@Composable
private fun digits(chars: Int, size: Float) = with(LocalDensity.current) { (size * 0.62f * chars).sp.toDp() }

/**
 * The panel itself. Simple: picture draw rate and speed (with the target when it is not 1×). Detailed: draw rate and
 * speed first, then running figures, frame times and resources; unavailable figures in low emphasis. Both have a fixed
 * width so new figures never move or resize them.
 */
@Composable
fun PerfPanel(s: PerfSample?, mode: PerfMode, graph: Boolean, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(if (mode == PerfMode.SIMPLE) 9.dp else 12.dp)
    val base = modifier.clip(shape).background(Color(0xE60E141C)).border(1.dp, Color(0x33FFFFFF), shape)
        .semantics { contentDescription = s?.let { "core=${fpsText(it.coreFps)};present=${fpsText(it.presentFps)};speed=${it.speedPercent};target=${it.targetPercent}" } ?: "waiting" }
    if (mode == PerfMode.SIMPLE) {
        Row(base.padding(horizontal = 9.dp, vertical = 4.dp).testTag("perfSimple"), verticalAlignment = Alignment.CenterVertically) {
            Text(s?.let { fpsText(it.presentFps) } ?: "—", fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = GaColors.Ink,
                textAlign = TextAlign.End, modifier = Modifier.width(digits(5, 13f)).testTag("perfFps"))
            Text(" FPS", fontSize = 9.sp, color = GaColors.Muted)
            Box(Modifier.padding(horizontal = 7.dp).width(1.dp).height(12.dp).background(Color(0x33FFFFFF)))
            Text(s?.let { "${it.speedPercent}%" } ?: "—", fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                color = s?.let(::speedTint) ?: GaColors.Muted, textAlign = TextAlign.End, modifier = Modifier.width(digits(5, 13f)).testTag("perfSpeed"))
            if (s != null && s.targetPercent != 100) Text(" / ${s.targetPercent}%", fontSize = 9.sp, fontFamily = FontFamily.Monospace, color = GaColors.Muted)
        }
        return
    }
    val na = stringResource(R.string.pf_na)
    Column(base.width(232.dp).padding(horizontal = 11.dp, vertical = 9.dp).testTag("perfDetail")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(6.dp).height(6.dp).clip(CircleShape).background(s?.let(::speedTint) ?: GaColors.Faint))
            Text(stringResource(R.string.pf_title), fontSize = 11.sp, color = GaColors.Accent, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 5.dp).weight(1f))
            Text(if (s?.testCore == true) stringResource(R.string.pf_test_core) else "", fontSize = 8.sp, color = Warn)
        }
        // first: what the player looks for — pictures drawn and the speed against its target
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.pf_present_fps), fontSize = 9.sp, color = GaColors.Muted)
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(s?.let { fpsText(it.presentFps) } ?: "—", fontSize = 19.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, color = GaColors.Ink, modifier = Modifier.testTag("perfPresentFps"))
                    Text(" FPS", fontSize = 8.sp, color = GaColors.Faint, modifier = Modifier.padding(bottom = 3.dp))
                }
            }
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.pf_speed), fontSize = 9.sp, color = GaColors.Muted)
                Text(s?.let { "${it.speedPercent}%" } ?: "—", fontSize = 19.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                    color = s?.let(::speedTint) ?: GaColors.Muted, modifier = Modifier.testTag("perfSpeedRow"))
            }
        }
        Divider()
        Metric(stringResource(R.string.pf_core_fps), s?.let { fpsText(it.coreFps) }, s?.let { stringResource(R.string.pf_nominal, fpsText(it.nominalFps)) }, "perfCoreFps")
        Metric(stringResource(R.string.pf_update_fps), s?.let { fpsText(it.updateFps) }, "FPS", "perfUpdateFps")
        Metric(stringResource(R.string.pf_target_speed), s?.let { "${it.targetPercent}%" }, null, "perfTarget")
        Metric(stringResource(R.string.pf_loop), s?.let { "${msText(it.loopAvgMs)} / ${msText(it.loopMaxMs)}" }, "ms", "perfLoop")
        Metric(stringResource(R.string.pf_interval), s?.let { "${msText(it.p50Ms)} / ${msText(it.p90Ms)} / ${msText(it.p99Ms)}" }, "ms", "perfInterval")
        Metric(stringResource(R.string.pf_stutter), s?.let { "${it.stutters}" }, null, "perfStutter", s?.let { if (it.stutters == 0) null else Warn })
        if (graph) Trend(s?.intervalsMs.orEmpty(), s?.let { PerfMath.expectedPeriodMs(it.nominalFps, it.refreshHz).toFloat() } ?: 16.7f)
        Divider()
        Metric(stringResource(R.string.pf_cpu), s?.cpuPercent?.let { "$it%" } ?: s?.let { na }, s?.let { stringResource(R.string.pf_cpu_def, it.cores) }, "perfCpu")
        Metric(stringResource(R.string.pf_heap), s?.let { "${mbText(it.heapMb)} / ${mbText(it.heapMaxMb)}" }, "MB", "perfHeap")
        Metric(stringResource(R.string.pf_pss), s?.let { mbText(it.pssMb) }, "MB", "perfPss")
        Metric(stringResource(R.string.pf_rewind), s?.let { if (it.rewindBudgetMb == null) stringResource(R.string.pf_off) else "${mbText(it.rewindMb)} / ${mbText(it.rewindBudgetMb)}" }, s?.rewindBudgetMb?.let { "MB" }, "perfRewind")
        Metric(stringResource(R.string.pf_temp), s?.batteryC?.let { String.format(java.util.Locale.ROOT, "%.1f", it) } ?: s?.let { "—" }, "℃", "perfTemp")
        Metric(stringResource(R.string.pf_gpu), na, null, "perfGpu", GaColors.Faint, faint = true)
        // E5-C: the system's underrun count of the game audio output, and the estimated latency
        val au = s?.audioUnderruns
        if (au == null) Metric(stringResource(R.string.pf_audio), na, null, "perfAudio", GaColors.Faint, faint = true)
        else Metric(stringResource(R.string.pf_audio), "$au", s.audioLatencyMs?.let { stringResource(R.string.pf_audio_latency, it) }, "perfAudio", if (au == 0) null else Warn)
        Text(if (s != null && s.coreName.isNotEmpty()) stringResource(R.string.pf_core_name, s.coreName) else " ", fontSize = 8.sp, color = GaColors.Faint, maxLines = 1, modifier = Modifier.padding(top = 3.dp))
    }
}

@Composable
private fun Metric(label: String, value: String?, unit: String?, tag: String, tint: Color? = null, faint: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 0.5.dp).testTag(tag), verticalAlignment = Alignment.Bottom) {
        Text(label, fontSize = 9.5.sp, color = if (faint) GaColors.Faint else GaColors.Muted, maxLines = 1, modifier = Modifier.weight(1f))
        Text(value ?: "—", fontSize = if (faint) 9.sp else 10.5.sp, fontFamily = FontFamily.Monospace, fontWeight = if (faint) FontWeight.Normal else FontWeight.Bold, color = tint ?: GaColors.Ink, maxLines = 1)
        if (unit != null) Text(" $unit", fontSize = 7.5.sp, color = GaColors.Faint, maxLines = 1)
    }
}

@Composable
private fun Divider() = Box(Modifier.padding(vertical = 3.dp).fillMaxWidth().height(1.dp).background(Color(0x22FFFFFF)))

/** Draw intervals of the last second; the dashed line is the expected picture period, red bars are stutter intervals. */
@Composable
private fun Trend(intervals: List<Float>, period: Float) {
    Canvas(Modifier.fillMaxWidth().height(30.dp).padding(vertical = 3.dp).testTag("perfTrend")) {
        val top = maxOf(period * 3f, intervals.maxOrNull() ?: 0f)
        val n = intervals.size
        drawRect(Color(0x14FFFFFF))
        val y0 = size.height * (1f - period / top)
        drawLine(Color(0x55FFFFFF), Offset(0f, y0), Offset(size.width, y0), strokeWidth = 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 4f)))
        if (n < 2) return@Canvas
        val path = Path()
        for ((i, v) in intervals.withIndex()) {
            val x = size.width * i / (n - 1); val y = size.height * (1f - (v / top).coerceIn(0f, 1f))
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            if (v > period * 1.5f) drawLine(Bad, Offset(x, size.height), Offset(x, y), strokeWidth = 2f)
        }
        drawPath(path, GaColors.Accent, style = Stroke(width = 1.5f))
    }
}

/** A fixed example for the settings page and the position editor (no game is measured there). */
fun samplePerf(): PerfSample = PerfSample(
    coreFps = 59.7, updateFps = 59.7, presentFps = 59.6, nominalFps = 59.73, speedPercent = 100, targetPercent = 100,
    loopAvgMs = 1.4, loopMaxMs = 3.1, p50Ms = 16.7, p90Ms = 16.9, p99Ms = 18.2, maxMs = 33.4, stutters = 1,
    cpuPercent = 38, cores = 8, heapMb = 24.6, heapMaxMb = 192.0, pssMb = 118.0, rewindMb = 12.0, rewindBudgetMb = 240.0, batteryC = 31.5,
    coreName = "MockCore", testCore = true,
    intervalsMs = List(40) { i -> if (i == 27) 33.4f else 16.7f + ((i * 7) % 5 - 2) * 0.15f },
)

/** The example as the settings page shows it: the fixed figures without the test-core marks. */
private fun examplePerf(): PerfSample = samplePerf().copy(coreName = "", testCore = false)

/**
 * E5-A settings (X-PERF-01): one configuration per platform family and orientation — on / off, simple or detailed,
 * trend, size, opacity, position, back to default. Same layout as the input display settings (E3-H).
 */
@Composable
fun PerfDisplaySettingsScreen(settings: SettingsStore, family: LayoutFamily, landscape: Boolean, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var fam by remember { mutableStateOf(family) }
    var land by remember { mutableStateOf(landscape) }
    val key = PerfDisplayConfig.key(fam, land)
    val stored by remember(key) { settings.text(key) }.collectAsState(initial = null)
    val cfg = PerfDisplayConfig.fromJson(stored).forScreen(fam, land)
    fun save(c: PerfDisplayConfig) { scope.launch { settings.setText(key, c.toJson()) } }
    var scale by remember(key, cfg.mode, cfg.scale) { mutableFloatStateOf(cfg.scale) }
    var alpha by remember(key, cfg.alpha) { mutableFloatStateOf(cfg.alpha) }
    var placing by remember { mutableStateOf(false) }
    BackHandler(enabled = !placing) { onBack() }
    Box(Modifier.fillMaxSize().background(GaColors.Bg).pointerInput(Unit) { detectTapGestures { } }.testTag("perfSettings")) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
            OverlaySettingsHeader(stringResource(R.string.pf_entry), "pfBack", onBack)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IdSeg(listOf(stringResource(R.string.qms_landscape), stringResource(R.string.qms_portrait)), if (land) 0 else 1, "pfOrient") { land = it == 0 }
                IdSeg(LayoutFamily.settingsOrder.map { it.label }, LayoutFamily.settingsOrder.indexOf(fam), "pfFamily") {
                    fam = LayoutFamily.settingsOrder[it]
                }
            }
            Spacer(Modifier.height(8.dp))
            Box(Modifier.testTag("pfEnabled")) { SwitchRow(stringResource(R.string.pf_on), null, cfg.enabled) { save(cfg.copy(enabled = it)) } }
            Text(stringResource(R.string.pf_mode), fontSize = 14.sp, color = GaColors.Ink, modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 4.dp))
            IdSeg(listOf(stringResource(R.string.pf_simple), stringResource(R.string.pf_detail)), cfg.mode.ordinal, "pfMode") { save(cfg.copy(mode = PerfMode.entries[it])) }
            Spacer(Modifier.height(4.dp))
            if (cfg.mode == PerfMode.DETAIL) Box(Modifier.testTag("pfGraph")) { SwitchRow(stringResource(R.string.pf_graph), null, cfg.graph) { save(cfg.copy(graph = it)) } }
            // size and place belong to the mode chosen above (the detailed panel defaults to 85 %)
            SliderRow(stringResource(R.string.id_size), "${(scale * 100).roundToInt()}%", scale, PerfDisplayConfig.SCALES, 17, { scale = (it * 20).roundToInt() / 20f }) { save(cfg.withPlace(cfg.place.copy(scale = scale, sized = true))) }
            SliderRow(stringResource(R.string.id_alpha), "${(alpha * 100).roundToInt()}%", alpha, PerfDisplayConfig.ALPHAS, 6, { alpha = (it * 10).roundToInt() / 10f }) { save(cfg.copy(alpha = alpha)) }
            Box(Modifier.testTag("pfAuto")) { SwitchRow(stringResource(R.string.pf_auto), null, cfg.place.auto) { save(cfg.withPlace(cfg.place.copy(auto = it))) } }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                Text(stringResource(R.string.id_position) + " ›", fontSize = 14.sp, color = GaColors.Accent, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { placing = true }.padding(8.dp).testTag("pfPlace"))
                Spacer(Modifier.weight(1f))
                Text(stringResource(R.string.id_reset), fontSize = 14.sp, color = GaColors.Accent, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { scope.launch { settings.setText(key, null) } }.padding(8.dp).testTag("pfReset"))
            }
            Text(stringResource(R.string.id_example), fontSize = 12.sp, color = GaColors.Muted, modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 6.dp))
            Box(Modifier.graphicsLayer(scaleX = scale, scaleY = scale, alpha = alpha, transformOrigin = TransformOrigin(0f, 0f))) {
                PerfPanel(examplePerf(), cfg.mode, cfg.graph)
            }
            // the tag marks the end of the example (screenshot tests scroll to it)
            Spacer(Modifier.height(160.dp).testTag("pfExampleEnd"))
        }
        if (placing) PerfDisplayPlacer(cfg.copy(alpha = alpha).withPlace(cfg.place.copy(scale = scale)),
            // placing by hand ends the automatic place for this mode; the place is kept as the player left it
            onDone = { x, y -> save(cfg.copy(alpha = alpha).withPlace(PerfPlace(auto = false, x = x, y = y, scale = scale, sized = cfg.place.sized || scale != cfg.scale))); placing = false }, onCancel = { placing = false })
    }
}

/** Drag the example panel to where it should sit; saved as fractions of the usable screen (the game clamps the same way). */
@Composable
private fun PerfDisplayPlacer(cfg: PerfDisplayConfig, onDone: (Float, Float) -> Unit, onCancel: () -> Unit) {
    BackHandler { onCancel() }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF0B0F14)).windowInsetsPadding(WindowInsets.safeDrawing).testTag("pfPlacer")) {
        val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
        var size by remember { mutableStateOf(IntSize.Zero) }
        var pos by remember { mutableStateOf<Offset?>(null) }
        val pw = size.width * cfg.scale; val ph = size.height * cfg.scale
        val p = pos ?: placePanel(cfg.placement(), w, h, pw, ph).let { Offset(it.first, it.second) }
        Text(stringResource(R.string.id_place_hint), fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.align(Alignment.Center))
        Box(
            Modifier.offset { IntOffset(p.x.roundToInt(), p.y.roundToInt()) }.onSizeChanged { size = it }
                .graphicsLayer(scaleX = cfg.scale, scaleY = cfg.scale, alpha = cfg.alpha, transformOrigin = TransformOrigin(0f, 0f))
                .border(1.dp, GaColors.Accent, RoundedCornerShape(12.dp))
                .pointerInput(w, h, pw, ph) { detectDragGestures { c, drag -> c.consume(); val cur = pos ?: p; pos = Offset((cur.x + drag.x).coerceIn(0f, maxOf(0f, w - pw)), (cur.y + drag.y).coerceIn(0f, maxOf(0f, h - ph))) } }
                .testTag("pfPlacePanel"),
        ) { PerfPanel(examplePerf(), cfg.mode, cfg.graph) }
        Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PlaceBtn(stringResource(R.string.kl_cancel), "pfPlaceCancel", false, onCancel)
            PlaceBtn(stringResource(R.string.id_place_done), "pfPlaceDone", true) { val q = pos ?: p; onDone(if (w > 0) q.x / w else cfg.place.x, if (h > 0) q.y / h else cfg.place.y) }
        }
    }
}

/** E5-A over the game: samples only while [shown] and [running]; drawn only while [shown] (kept out of GameScreen's method). */
@Composable
fun GamePerfDisplay(runtime: GameRuntime, cfg: PerfDisplayConfig, shown: Boolean, running: Boolean, avoid: () -> List<AvoidArea>, auto: PerfAutoContext, onBounds: (androidx.compose.ui.geometry.Rect) -> Unit) {
    val sample = rememberPerfSample(runtime, cfg, sampling = shown && running)
    if (shown) PerfDisplayOverlay(cfg, sample = { sample.value }, avoid = avoid, auto = auto, onBounds = onBounds,
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(6.dp))
}
