// SPDX-License-Identifier: GPL-3.0-only
@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package xyz.goosegba.arc.feature.dex

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Countdown
import xyz.goosegba.arc.core.model.Stopwatch
import xyz.goosegba.arc.core.model.TimeEntry
import xyz.goosegba.arc.core.model.TimeLog
import xyz.goosegba.arc.core.model.ToolCalc
import xyz.goosegba.arc.core.model.ToolMatrix
import java.math.BigDecimal

/*
 * E6-E (calculator and timers). Calculations go through ToolCalc (a fixed grammar; nothing is run as code). Timers use
 * SystemClock.elapsedRealtime (keeps counting in the background and with the screen off, not affected by changing the
 * clock) and have nothing to do with the game: no link to the in-game timed pause, game pause or speed. No
 * notification, alarm or foreground service: a countdown that ends in the background is shown when the page is opened.
 */

private val CardMod = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(GaColors.Surface).padding(14.dp)

@Composable
private fun Btn(text: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    Text(text, fontSize = 15.sp, color = if (enabled) GaColors.Ink else GaColors.Faint,
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(GaColors.Bg)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = 44.dp).padding(horizontal = 14.dp, vertical = 12.dp).testTag(tag))
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, tag: String, hint: String, number: Boolean = false, modifier: Modifier = Modifier.fillMaxWidth(), label: String? = null) {
    Column(modifier.clip(RoundedCornerShape(10.dp)).background(GaColors.Bg).padding(horizontal = 10.dp, vertical = 10.dp)) {
        // D-133 UI-D14: a field whose value is never empty (matrix rows / columns) names itself with a label
        if (label != null) Text(label, fontSize = 12.sp, color = GaColors.Muted)
        if (value.isEmpty()) Text(hint, fontSize = 13.sp, color = GaColors.Faint)
        BasicTextField(value, { onChange(it.take(ToolCalc.MAX_LENGTH)) }, singleLine = true,
            textStyle = TextStyle(color = GaColors.Ink, fontSize = 15.sp, fontFamily = FontFamily.Monospace), cursorBrush = SolidColor(GaColors.Accent),
            keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Decimal else KeyboardType.Text),
            modifier = Modifier.fillMaxWidth().testTag(tag))
    }
}

@Composable
private fun errorText(e: ToolCalc.Result.Error): String = stringResource(when (e.kind) {
    ToolCalc.Kind.EMPTY -> R.string.cx_err_empty; ToolCalc.Kind.INVALID -> R.string.cx_err_invalid; ToolCalc.Kind.DIV_ZERO -> R.string.cx_err_div0
    ToolCalc.Kind.OVERFLOW -> R.string.cx_err_overflow; ToolCalc.Kind.DOMAIN -> R.string.cx_err_domain; ToolCalc.Kind.UNKNOWN_NAME -> R.string.cx_err_name
    ToolCalc.Kind.TOO_LONG -> R.string.cx_err_long
})

@Composable
private fun ResultLine(r: ToolCalc.Result, tag: String) {
    when (r) {
        is ToolCalc.Result.Value -> Text("= " + r.text, fontSize = 22.sp, color = GaColors.Ink, fontFamily = FontFamily.Monospace, modifier = Modifier.testTag(tag))
        is ToolCalc.Result.Error -> if (r.kind != ToolCalc.Kind.EMPTY) Text(errorText(r), fontSize = 14.sp, color = GaColors.Accent, modifier = Modifier.testTag(tag))
    }
}

// ---- calculator + percentages ----------------------------------------------------------------------------------

internal class CalcState {
    var expr by mutableStateOf("")
    var history by mutableStateOf(listOf<Pair<String, String>>())
    var pA by mutableStateOf(""); var pB by mutableStateOf("")
}

internal fun LazyListScope.calcItems(st: CalcState) {
    item(key = "cxCalc") {
        Column(CardMod, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(st.expr, { st.expr = it }, "cxExpr", stringResource(R.string.cx_hint))
            val r = ToolCalc.eval(st.expr)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { ResultLine(r, "cxResult") }
                Btn(stringResource(R.string.cx_keep), "cxKeep", enabled = r is ToolCalc.Result.Value) {
                    (r as? ToolCalc.Result.Value)?.let { st.history = (listOf(st.expr to it.text) + st.history).take(20) }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                // D-133 UI-D08 / UI-D09: the keys wrap onto more lines instead of running off the card
                Btn("⌫", "cxBack") { st.expr = st.expr.dropLast(1) }
                Btn("C", "cxClear") { st.expr = "" }
                for (k in listOf("(", ")", "^", "%", "÷", "×", "sqrt(", "pi")) Btn(k, "cxKey_$k") { st.expr += k }
            }
        }
    }
    if (st.history.isNotEmpty()) item(key = "cxHistory") {
        Column(CardMod.testTag("cxHistory"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((e, v) in st.history) Text("$e = $v", fontSize = 13.sp, color = GaColors.Muted, fontFamily = FontFamily.Monospace,
                modifier = Modifier.fillMaxWidth().clickable { st.expr = v })
        }
    }
    item(key = "cxPercent") {
        Column(CardMod, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.tk_percent), fontSize = 15.sp, color = GaColors.Ink)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(st.pA, { st.pA = it }, "cxPA", "A", number = true, modifier = Modifier.weight(1f))
                Field(st.pB, { st.pB = it }, "cxPB", "B", number = true, modifier = Modifier.weight(1f))
            }
            val a = st.pA.toBigDecimalOrNull(); val b = st.pB.toBigDecimalOrNull()
            fun f(v: BigDecimal?) = v?.let { ToolCalc.format(it) } ?: "—"
            Text(stringResource(R.string.cx_pct_of, f(if (a != null && b != null) ToolCalc.Percent.of(a, b) else null)), fontSize = 13.sp, color = GaColors.Ink, modifier = Modifier.testTag("cxPctOf"))
            Text(stringResource(R.string.cx_pct_ratio, f(if (a != null && b != null) ToolCalc.Percent.ratio(a, b) else null)), fontSize = 13.sp, color = GaColors.Ink, modifier = Modifier.testTag("cxPctRatio"))
            Text(stringResource(R.string.cx_pct_change, f(if (a != null && b != null) ToolCalc.Percent.change(a, b) else null)), fontSize = 13.sp, color = GaColors.Ink, modifier = Modifier.testTag("cxPctChange"))
        }
    }
}

// ---- formulas with parameters -----------------------------------------------------------------------------------

internal class FormulaState(ctx: Context) {
    var list by mutableStateOf(ToolboxStore.formulas(ctx))
    var name by mutableStateOf(""); var expr by mutableStateOf("")
    var values by mutableStateOf(mapOf<String, String>())
}

internal fun LazyListScope.formulaItems(st: FormulaState, ctx: Context) {
    item(key = "fxEdit") {
        Column(CardMod, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(st.name, { st.name = it.take(24) }, "fxName", stringResource(R.string.fx_name))
            Field(st.expr, { st.expr = it }, "fxExpr", stringResource(R.string.fx_hint))
            val params = ToolCalc.paramsOf(st.expr)
            val bad = params.filterNot { ToolCalc.validName(it) }
            for (p in params) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(p, fontSize = 14.sp, color = GaColors.Ink, modifier = Modifier.width(96.dp))
                Field(st.values[p] ?: "", { st.values = st.values + (p to it) }, "fxVal_$p", "0", number = true, modifier = Modifier.weight(1f))
            }
            val vars = params.mapNotNull { p -> st.values[p]?.toBigDecimalOrNull()?.let { p to it } }.toMap()
            if (st.expr.isNotBlank()) ResultLine(ToolCalc.eval(st.expr, vars), "fxResult")
            if (bad.isNotEmpty()) Text(stringResource(R.string.fx_bad_name, bad.joinToString()), fontSize = 12.sp, color = GaColors.Accent)
            val canSave = st.name.isNotBlank() && st.expr.isNotBlank() && bad.isEmpty() && st.list.size < ToolboxStore.MAX_FORMULAS
            Btn(stringResource(R.string.fx_save), "fxSave", enabled = canSave) {
                st.list = listOf(ToolCalc.Formula(st.name.trim(), st.expr.trim(), params)) + st.list.filter { it.name != st.name.trim() }
                ToolboxStore.saveFormulas(ctx, st.list)
            }
            Text(stringResource(R.string.fx_note), fontSize = 12.sp, color = GaColors.Faint)
        }
    }
    itemsIndexed(st.list, key = { _, f -> "fx_" + f.name }) { _, f ->
        Row(CardMod.testTag("fxItem_${f.name}"), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable { st.name = f.name; st.expr = f.expression }) {
                Text(f.name, fontSize = 15.sp, color = GaColors.Ink)
                Text(f.expression, fontSize = 12.sp, color = GaColors.Muted, fontFamily = FontFamily.Monospace)
            }
            Btn(stringResource(R.string.fx_delete), "fxDel_${f.name}") { st.list = st.list - f; ToolboxStore.saveFormulas(ctx, st.list) }
        }
    }
}

// ---- general number matrix -------------------------------------------------------------------------------------

internal class MatrixState(ctx: Context) {
    var list by mutableStateOf(ToolboxStore.matrices(ctx))
    var current by mutableStateOf(0)
    var rows by mutableStateOf("3"); var cols by mutableStateOf("3")
    var row by mutableStateOf(0)
    var picked by mutableStateOf(listOf<Int>())
    var edit by mutableStateOf<Pair<Int, Int>?>(null)
    var editText by mutableStateOf("")
}

internal fun LazyListScope.matrixItems(st: MatrixState, ctx: Context) {
    fun save() = ToolboxStore.saveMatrices(ctx, st.list)
    item(key = "mxNew") {
        Column(CardMod, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Field(st.rows, { st.rows = it.filter(Char::isDigit).take(2) }, "mxRows", stringResource(R.string.mx_rows), number = true, modifier = Modifier.weight(1f), label = stringResource(R.string.mx_rows))
                Field(st.cols, { st.cols = it.filter(Char::isDigit).take(2) }, "mxCols", stringResource(R.string.mx_cols), number = true, modifier = Modifier.weight(1f), label = stringResource(R.string.mx_cols))
                val r = st.rows.toIntOrNull() ?: 0; val c = st.cols.toIntOrNull() ?: 0
                Btn(stringResource(R.string.mx_create), "mxCreate", enabled = r in 1..ToolMatrix.MAX && c in 1..ToolMatrix.MAX && st.list.size < ToolboxStore.MAX_MATRICES) {
                    st.list = st.list + ToolMatrix.blank("#" + (st.list.size + 1), r, c); st.current = st.list.size - 1; st.picked = emptyList(); st.row = 0; save()
                }
            }
            if (st.list.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                st.list.forEachIndexed { i, m -> Btn((if (i == st.current) "● " else "") + m.name, "mxPick_$i") { st.current = i; st.picked = emptyList(); st.row = 0 } }
            }
        }
    }
    val m = st.list.getOrNull(st.current) ?: return
    item(key = "mxGrid") {
        Column(CardMod.horizontalScroll(rememberScrollState()).testTag("mxGrid"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("", modifier = Modifier.width(72.dp))
                m.cols.forEachIndexed { j, c ->
                    Text(c, fontSize = 12.sp, color = if (j in st.picked) GaColors.Accent else GaColors.Muted, maxLines = 1,
                        modifier = Modifier.width(64.dp).clickable { st.picked = (st.picked + j).takeLast(4) }.testTag("mxCol_$j"))
                }
            }
            m.rows.forEachIndexed { i, r ->
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(r, fontSize = 12.sp, color = if (i == st.row) GaColors.Accent else GaColors.Muted, maxLines = 1,
                        modifier = Modifier.width(72.dp).clickable { st.row = i }.testTag("mxRow_$i"))
                    m.cells[i].forEachIndexed { j, v ->
                        Text(ToolCalc.format(v), fontSize = 13.sp, color = GaColors.Ink, fontFamily = FontFamily.Monospace,
                            modifier = Modifier.width(64.dp).clip(RoundedCornerShape(6.dp)).background(GaColors.Bg)
                                .clickable { st.edit = i to j; st.editText = v.toPlainString() }.padding(6.dp).testTag("mxCell_${i}_$j"))
                    }
                }
            }
        }
    }
    st.edit?.let { (i, j) ->
        item(key = "mxEdit") {
            Column(CardMod, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(m.rows[i] + " × " + m.cols[j], fontSize = 13.sp, color = GaColors.Muted)
                Field(st.editText, { st.editText = it }, "mxEditValue", "1", number = true)
                val v = ToolMatrix.parseCell(st.editText)
                if (v == null) Text(stringResource(R.string.mx_bad_value), fontSize = 12.sp, color = GaColors.Accent, modifier = Modifier.testTag("mxBad"))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn(stringResource(R.string.mx_set), "mxSet", enabled = v != null) {
                        st.list = st.list.mapIndexed { k, x -> if (k == st.current) x.set(i, j, v!!) else x }; st.edit = null; save()
                    }
                    Btn(stringResource(R.string.cancel), "mxCancel") { st.edit = null }
                }
            }
        }
    }
    item(key = "mxCombine") {
        Column(CardMod, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.mx_combine_hint), fontSize = 12.sp, color = GaColors.Faint)
            val row = st.row.coerceIn(0, m.rows.size - 1)
            val cs = st.picked.filter { it < m.cols.size }
            val text = if (cs.isEmpty()) "—" else m.rows[row] + " · " + cs.joinToString(" · ") { m.cols[it] } + " = " + ToolCalc.format(m.combine(row, cs))
            Text(text, fontSize = 15.sp, color = GaColors.Ink, fontFamily = FontFamily.Monospace, modifier = Modifier.testTag("mxProduct"))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn(stringResource(R.string.mx_clear_pick), "mxClearPick") { st.picked = emptyList() }
                Btn(stringResource(R.string.mx_delete), "mxDelete") {
                    st.list = st.list.filterIndexed { k, _ -> k != st.current }; st.current = 0; st.picked = emptyList(); st.edit = null; save()
                }
            }
        }
    }
}

// ---- timers ------------------------------------------------------------------------------------------------------

/** Clock for the timer pages: elapsedRealtime, refreshed each frame while something runs. */
@Composable
internal fun rememberNow(running: Boolean): Long {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(running) {
        now = SystemClock.elapsedRealtime()
        while (running) withFrameMillis { now = SystemClock.elapsedRealtime() }
    }
    return now
}

internal class TimerState(private val ctx: Context) {
    var sw by mutableStateOf(Stopwatch.fromText(ToolboxStore.read(ctx, "stopwatch.txt")))
    var cd by mutableStateOf(Countdown.fromText(ToolboxStore.read(ctx, "countdown.txt")))
    var log by mutableStateOf(TimeLog.fromText(ToolboxStore.read(ctx, "timelog.txt")))
    var cdInput by mutableStateOf("")
    var label by mutableStateOf("")
    fun putSw(v: Stopwatch) { sw = v; ToolboxStore.write(ctx, "stopwatch.txt", v.toText()) }
    fun putCd(v: Countdown) { cd = v; ToolboxStore.write(ctx, "countdown.txt", v.toText()) }
    fun addLog(e: TimeEntry) { log = TimeLog.add(log, e); ToolboxStore.write(ctx, "timelog.txt", TimeLog.toText(log)) }
    fun clearLog() { log = emptyList(); ToolboxStore.write(ctx, "timelog.txt", null) }
}

internal fun LazyListScope.stopwatchItems(st: TimerState, now: Long) {
    item(key = "swMain") {
        val s = st.sw
        Column(CardMod, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(TimeLog.format(s.elapsed(now)), fontSize = 40.sp, color = GaColors.Ink, fontFamily = FontFamily.Monospace, modifier = Modifier.testTag("swTime"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val t = SystemClock.elapsedRealtime()
                if (s.running) Btn(stringResource(R.string.sw_pause), "swPause") { st.putSw(st.sw.pause(SystemClock.elapsedRealtime())) }
                else Btn(stringResource(if (s.elapsed(t) == 0L) R.string.sw_start else R.string.sw_resume), "swStart") { st.putSw(st.sw.start(SystemClock.elapsedRealtime())) }
                Btn(stringResource(R.string.sw_lap), "swLap", enabled = s.running && s.laps.size < Stopwatch.MAX_LAPS) { st.putSw(st.sw.lap(SystemClock.elapsedRealtime())) }
                Btn(stringResource(R.string.sw_reset), "swReset", enabled = !s.running && s.elapsed(t) > 0) { st.putSw(st.sw.reset()) }
                Btn(stringResource(R.string.tl_save), "swSave", enabled = !s.running && s.elapsed(t) > 0) {
                    st.addLog(TimeEntry("stopwatch", st.sw.elapsed(SystemClock.elapsedRealtime()), System.currentTimeMillis(), st.label, st.sw.laps))
                }
            }
            Field(st.label, { st.label = it.take(60) }, "tlLabel", stringResource(R.string.tl_label))
        }
    }
    val laps = st.sw.lapTimes
    if (laps.isNotEmpty()) item(key = "swLaps") {
        Column(CardMod.testTag("swLaps"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            laps.withIndex().reversed().forEach { (i, l) ->
                Text("%2d   %s   %s".format(i + 1, TimeLog.format(l), TimeLog.format(st.sw.laps[i])), fontSize = 13.sp, color = GaColors.Muted, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

internal fun LazyListScope.countdownItems(st: TimerState, now: Long) {
    item(key = "cdMain") {
        val c = st.cd
        Column(CardMod, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val done = c.finished(now)
            Text(TimeLog.format(c.remaining(now)).substringBeforeLast('.'), fontSize = 40.sp, color = if (done) GaColors.Accent else GaColors.Ink,
                fontFamily = FontFamily.Monospace, modifier = Modifier.testTag("cdTime"))
            if (done) {
                val endedWall = System.currentTimeMillis() - (now - (c.finishedAt ?: now))
                val at = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(endedWall))
                Text(stringResource(R.string.cd_done, at), fontSize = 15.sp, color = GaColors.Accent, modifier = Modifier.testTag("cdDone"))
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(st.cdInput, { st.cdInput = it.filter { ch -> ch.isDigit() || ch == ':' }.take(9) }, "cdInput", stringResource(R.string.cd_hint), modifier = Modifier.weight(1f))
                val ms = Countdown.parse(st.cdInput)
                Btn(stringResource(R.string.cd_set), "cdSet", enabled = ms != null && !c.running) { st.putCd(Countdown().set(ms!!)) }
            }
            if (st.cdInput.isNotEmpty() && Countdown.parse(st.cdInput) == null) Text(stringResource(R.string.cd_bad), fontSize = 12.sp, color = GaColors.Accent, modifier = Modifier.testTag("cdBad"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (c.running && !done) Btn(stringResource(R.string.sw_pause), "cdPause") { st.putCd(st.cd.pause(SystemClock.elapsedRealtime())) }
                else Btn(stringResource(R.string.sw_start), "cdStart", enabled = !done && c.left > 0) { st.putCd(st.cd.start(SystemClock.elapsedRealtime())) }
                Btn(stringResource(R.string.sw_reset), "cdReset", enabled = c.total > 0) { st.putCd(st.cd.reset()) }
                Btn(stringResource(R.string.tl_save), "cdSave", enabled = c.total > 0 && (!c.running || done)) {
                    val t = SystemClock.elapsedRealtime()
                    st.addLog(TimeEntry("countdown", st.cd.total - st.cd.remaining(t), System.currentTimeMillis(), st.label))
                }
            }
            Text(stringResource(R.string.timer_note), fontSize = 12.sp, color = GaColors.Faint)
        }
    }
}

internal fun LazyListScope.timeLogItems(st: TimerState) {
    if (st.log.isEmpty()) item(key = "tlEmpty") { Text(stringResource(R.string.tl_empty), fontSize = 14.sp, color = GaColors.Muted, modifier = CardMod.testTag("tlEmpty")) }
    itemsIndexed(st.log, key = { i, e -> "tl_${e.wallMs}_$i" }) { i, e ->
        Column(CardMod.testTag("tlItem_$i")) {
            val wall = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(e.wallMs))
            Text(stringResource(if (e.kind == "countdown") R.string.tk_countdown else R.string.tk_stopwatch) + "  " + TimeLog.format(e.ms), fontSize = 15.sp, color = GaColors.Ink)
            Text(wall + if (e.label.isNotBlank()) "  · " + e.label else "", fontSize = 12.sp, color = GaColors.Muted)
            if (e.laps.isNotEmpty()) Text(stringResource(R.string.tl_laps, e.laps.size), fontSize = 12.sp, color = GaColors.Muted)
        }
    }
    if (st.log.isNotEmpty()) item(key = "tlClear") { Btn(stringResource(R.string.tl_clear), "tlClear") { st.clearLog() } }
    item(key = "tlNote") { Text(stringResource(R.string.tl_note), fontSize = 12.sp, color = GaColors.Faint, modifier = Modifier.padding(horizontal = 4.dp)) }
}
