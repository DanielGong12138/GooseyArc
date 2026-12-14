// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.dex

import android.content.Context
import xyz.goosegba.arc.core.model.ToolCalc
import xyz.goosegba.arc.core.model.ToolMatrix
import java.io.File

/**
 * E6-E: the toolbox's own records (stopwatch / countdown state, time log, saved formulas, matrices) in the app's
 * private folder `files/toolbox/`. Deliberately NOT in settings, the public GooseyArc folder or the full backup
 * (that would widen the backup scope, which needs the owner). "删除全部数据" removes the folder (DataCleaner).
 * Every write goes to a temporary file first and is then renamed, so a crash leaves the old or the new file.
 */
object ToolboxStore {
    const val DIR = "toolbox"
    const val MAX_FORMULAS = 50
    const val MAX_MATRICES = 10
    private const val SEP = "\u001e"

    private fun dir(ctx: Context) = File(ctx.applicationContext.filesDir, DIR)

    fun read(ctx: Context, name: String): String? = runCatching { File(dir(ctx), name).takeIf { it.isFile }?.readText() }.getOrNull()

    fun write(ctx: Context, name: String, text: String?) {
        runCatching {
            val d = dir(ctx); d.mkdirs()
            val f = File(d, name)
            if (text == null) { f.delete(); return }
            val tmp = File(d, "$name.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    fun formulas(ctx: Context): List<ToolCalc.Formula> = read(ctx, "formulas.txt")?.lineSequence()?.mapNotNull { l ->
        val i = l.indexOf('\t'); if (i <= 0) null else l.substring(i + 1).let { e -> ToolCalc.Formula(l.substring(0, i), e, ToolCalc.paramsOf(e)) }
    }?.take(MAX_FORMULAS)?.toList() ?: emptyList()

    fun saveFormulas(ctx: Context, list: List<ToolCalc.Formula>) =
        write(ctx, "formulas.txt", list.take(MAX_FORMULAS).joinToString("\n") { clean(it.name) + "\t" + clean(it.expression) })

    fun matrices(ctx: Context): List<ToolMatrix> =
        read(ctx, "matrices.txt")?.split("\n$SEP\n")?.mapNotNull { ToolMatrix.fromText(it) }?.take(MAX_MATRICES) ?: emptyList()

    fun saveMatrices(ctx: Context, list: List<ToolMatrix>) = write(ctx, "matrices.txt", list.take(MAX_MATRICES).joinToString("\n$SEP\n") { it.toText() })

    private fun clean(s: String) = s.replace(Regex("[\\t\\r\\n$SEP]"), " ")
}
