// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.dex

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.RomCheck

/**
 * E6-D (X-TOOL-07): pick a file (system picker, read only), check it in one streaming pass with progress and
 * cancel, show the result (selectable for copying), optionally save a text report to Reports/ (owner B-3).
 * No network, no reference database, never "genuine / unmodified".
 */
internal class RomCheckState {
    var name by mutableStateOf<String?>(null)
    var total by mutableStateOf(0L)
    var done by mutableStateOf(0L)
    var running by mutableStateOf(false)
    var report by mutableStateOf<RomCheck.Report?>(null)
    var error by mutableStateOf<String?>(null)
    var saved by mutableStateOf<String?>(null)
    /**
     * D-133 RC-01 / RC-02: the run whose results this page shows. A run that is no longer current (a newer check
     * started, the page was left) never writes to the page again, so no late result or error can appear.
     */
    @Volatile var run: RomCheck.Run? = null
    var job: Job? = null

    /** Cancel button and leaving the page: the read stops (the stream is closed), the job ends. */
    fun cancel() { run?.cancel() }

    /** Leaving the page: the run stops and is forgotten (nothing it still reports is shown). */
    fun end() { val r = run; run = null; r?.cancel(); job?.cancel(); if (running) running = false }
}

/** Test hook: a check started without the picker (instrumentation passes a file Uri). */
object RomCheckTestHook {
    @Volatile var pick: Uri? = null
    /** D-133: the last run started by the page (device tests check that it stopped and closed its stream). */
    @Volatile var lastRun: RomCheck.Run? = null
}

@Composable
internal fun rememberRomCheck(): Pair<RomCheckState, (Uri) -> Unit> {
    val st = remember { RomCheckState() }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cancelledText = stringResource(R.string.rc_cancelled)
    val failedText = stringResource(R.string.rc_failed)
    val start: (Uri) -> Unit = { uri ->
        st.end()
        // read only: the player's file is opened for reading and never written
        val run = RomCheck.Run { ctx.contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException(uri.toString()) }
        st.run = run; RomCheckTestHook.lastRun = run
        st.report = null; st.error = null; st.saved = null; st.done = 0
        st.job = scope.launch {
            st.running = true
            try {
                val (name, size) = withContext(Dispatchers.IO) {
                    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                        if (c.moveToFirst()) (c.getString(0) ?: uri.lastPathSegment ?: "?") to (if (c.isNull(1)) -1L else c.getLong(1)) else null
                    } ?: ((uri.lastPathSegment ?: "?") to -1L)
                }
                if (st.run !== run) return@launch
                st.name = name; st.total = size
                val outcome = withContext(Dispatchers.IO) { run.execute(name, progress = { if (st.run === run) st.done = it }) }
                if (st.run !== run) return@launch // a newer check or the page closed: no late result
                when (outcome) {
                    is RomCheck.Run.Outcome.Done -> st.report = outcome.report
                    RomCheck.Run.Outcome.Cancelled -> st.error = cancelledText
                    // a real read error is still reported as a failure, with its kind
                    is RomCheck.Run.Outcome.Failed -> st.error = failedText + " (" + outcome.error.javaClass.simpleName + ")"
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // RC-02: the page going away is not a failed check; the read is stopped and nothing is shown
                run.cancel(); throw e
            } catch (e: Exception) {
                if (st.run === run) st.error = if (run.cancelled) cancelledText else failedText + " (" + e.javaClass.simpleName + ")"
            } finally {
                if (st.run === run) st.running = false
            }
        }
    }
    // RC-01: leaving the toolbox ends the check (the read stops, the stream is closed)
    DisposableEffect(st) { onDispose { st.end() } }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) start(uri) }
    return st to { u -> if (u == Uri.EMPTY) launcher.launch(arrayOf("*/*")) else start(u) }
}

internal fun LazyListScope.romCheckItems(st: RomCheckState, pick: (Uri) -> Unit, exportReport: ((String, String) -> Unit)?, labels: Map<String, String>) {
    item(key = "rcPick") {
        Action(stringResource(R.string.rc_pick), "rcPick", enabled = !st.running) { RomCheckTestHook.pick?.let { pick(it) } ?: pick(Uri.EMPTY) }
    }
    if (st.running) item(key = "rcProgress") {
        Column(Card.testTag("rcProgress")) {
            Text(st.name ?: "", fontSize = 14.sp, color = GaColors.Ink)
            val pct = if (st.total > 0) " · %d%%".format(st.done * 100 / st.total) else ""
            Text(stringResource(R.string.rc_reading, st.done / (1 shl 20)) + pct, fontSize = 13.sp, color = GaColors.Muted)
            Text(stringResource(R.string.rc_cancel), color = GaColors.Accent, fontSize = 15.sp,
                modifier = Modifier.clickable { st.cancel() }.padding(top = 8.dp).testTag("rcCancel"))
        }
    }
    st.error?.let { e -> item(key = "rcError") { Text(e, fontSize = 14.sp, color = GaColors.Accent, modifier = Card.testTag("rcError")) } }
    st.report?.let { r ->
        item(key = "rcResult") {
            SelectionContainer {
                Column(Card.testTag("rcResult"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    fun yn(b: Boolean?) = when (b) { true -> labels["ok"]; false -> labels["bad"]; null -> "—" }
                    Field(labels["name"], r.name); Field(labels["size"], "%,d".format(r.size) + if (r.unusualSize) " · " + labels["unusual"] else "")
                    Field(labels["platform"], r.header.platform?.name ?: labels["unknown"]); Field(labels["title"], r.header.title)
                    Field(labels["gameCode"], r.header.gameCode); Field(labels["maker"], r.header.maker); Field(labels["version"], r.header.version?.toString())
                    Field(labels["headerCheck"], yn(r.header.headerCheckOk)); Field(labels["globalCheck"], yn(r.globalCheckOk))
                    Field("SHA-256", r.sha256, "rcSha"); Field("CRC32", r.crc32, "rcCrc")
                    Text(labels["note"] ?: "", fontSize = 12.sp, color = GaColors.Faint)
                }
            }
        }
        if (exportReport != null) item(key = "rcExport") {
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.ROOT).format(java.util.Date())
            val safe = r.name.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9_\\-\\u4e00-\\u9fff]+"), "_").take(40)
            Action(stringResource(R.string.rc_export), "rcExport") {
                st.saved = null; exportReport("rom-check-${safe}-$stamp.txt", RomCheck.text(r, labels, stamp))
            }
        }
        st.saved?.let { s -> item(key = "rcSaved") { Text(if (s.isEmpty()) stringResource(R.string.rc_save_failed) else stringResource(R.string.rc_saved, s), fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.padding(horizontal = 4.dp).testTag("rcSaved")) } }
    }
}

private val Card = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(GaColors.Surface).padding(14.dp)

@Composable
private fun Field(k: String?, v: String?, tag: String? = null) {
    Text((k ?: "") + "：" + (v ?: "—"), fontSize = 13.sp, color = GaColors.Ink, modifier = if (tag != null) Modifier.testTag(tag) else Modifier)
}

@Composable
private fun Action(text: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    Text(text, fontSize = 15.sp, color = if (enabled) GaColors.Ink else GaColors.Faint,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(GaColors.Surface)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 14.dp).testTag(tag))
}

@Composable
internal fun romCheckLabels(): Map<String, String> = mapOf(
    "name" to stringResource(R.string.rc_f_name), "size" to stringResource(R.string.rc_f_size), "platform" to stringResource(R.string.rc_f_platform),
    "title" to stringResource(R.string.rc_f_title), "gameCode" to stringResource(R.string.rc_f_code), "maker" to stringResource(R.string.rc_f_maker),
    "version" to stringResource(R.string.rc_f_version), "headerCheck" to stringResource(R.string.rc_f_header), "globalCheck" to stringResource(R.string.rc_f_global),
    "sha256" to "SHA-256", "crc32" to "CRC32", "ok" to stringResource(R.string.rc_ok), "bad" to stringResource(R.string.rc_bad),
    "unknown" to stringResource(R.string.rc_unknown), "unusual" to stringResource(R.string.rc_unusual), "note" to stringResource(R.string.rc_result_note),
)
