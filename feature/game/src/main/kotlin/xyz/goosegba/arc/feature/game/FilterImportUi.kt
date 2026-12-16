// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import android.content.ActivityNotFoundException
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.designsystem.GaBottomSheet
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.GaDialog
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.designsystem.DialogButton
import xyz.goosegba.arc.core.i18n.R
import java.io.IOException

@Composable
internal fun importedFilterName(id: String?): String? {
    if (id == null) return null
    val context = LocalContext.current
    val revision by FilterImports.libraryRevision.collectAsState()
    var name by remember(id) { mutableStateOf<String?>(null) }
    LaunchedEffect(id, revision) {
        name = withContext(Dispatchers.IO) {
            try { FilterImports.list(context).filterDisplayNames()[id] }
            catch (_: IOException) { null }
            catch (_: SecurityException) { null }
        }
    }
    return name
}

internal enum class FilterAction(val label: Int, val prompt: Int) {
    PREVIEW(R.string.ft_preview, R.string.ft_preview_shader),
    ENABLE(R.string.ft_enable, R.string.ft_shader_confirm),
    REMOVE(R.string.sv_delete, R.string.ft_remove_confirm);

    fun needsConfirmation(item: ImportedFilter) = item.isShader || this == REMOVE
}

private data class FilterQuestion(val item: ImportedFilter, val action: FilterAction)
private data class FilterPreview(val item: ImportedFilter, val before: ImageBitmap, val after: ImageBitmap, val usesHistory: Boolean)

// Labels from different archives may be identical. Always use the stored content ID.
private val ImportedFilter.shaderLabel: String get() = "GLSL · SHA-256 ${id.take(12)}"

/** Even a single program from an archive requires a separate selection and confirmation. */
internal fun FilterScan.autoSelection(): ImportedFilter? =
    imported.singleOrNull()?.takeIf { !it.isShader && !limited && skipped == 0 }

internal fun DisplayConfig.withBuiltInFilter(key: DisplayFilter) =
    copy(filter = key, importedId = null, importedStrength = 100)

// A zero mix keeps the user's selected ID for the slider, but renders no effect.
internal val DisplayConfig.activeImportId get() = importedId?.takeIf { importedStrength > 0 }

// Only a fresh enable action restores a muted effect. Loading saved settings never does.
internal fun DisplayConfig.enableImport(item: ImportedFilter): DisplayConfig {
    val selected = withImportedFilter(item)
    return if (selected.importedStrength == 0) selected.copy(importedStrength = 100) else selected
}

@Composable
internal fun FilterImportSheet(
    selected: String?, onApply: (ImportedFilter) -> Unit, onRemoved: (String) -> Unit, onDismiss: () -> Unit,
    frame: Bitmap?, screens: Int, adjust: ColorAdjust, shaderFactors: Map<Int, Float>,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val applyLatest by rememberUpdatedState(onApply)
    val removedLatest by rememberUpdatedState(onRemoved)
    var items by remember { mutableStateOf<List<ImportedFilter>>(emptyList()) }
    var aliases by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    var query by remember { mutableStateOf("") }
    val displayNames = remember(items) { items.filterDisplayNames() }
    val visible = remember(items, aliases, query, selected) {
        items.matchingFilters(query, aliases).sortedBy { it.id != selected }
    }
    var busy by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<String?>(null) }
    var question by remember { mutableStateOf<FilterQuestion?>(null) }
    var preview by remember { mutableStateOf<FilterPreview?>(null) }
    val failed = stringResource(R.string.ft_import_failed)
    val incompatible = stringResource(R.string.ft_incompatible)

    fun runAction(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        hint = null
        scope.launch {
            try { block() }
            catch (_: IOException) { hint = failed }
            catch (_: SecurityException) { hint = failed }
            catch (_: ActivityNotFoundException) { hint = failed }
            catch (_: IllegalArgumentException) { hint = failed }
            finally { busy = false }
        }
    }
    LaunchedEffect(Unit) {
        runAction {
            val (library, names) = withContext(Dispatchers.IO) {
                val saved = FilterImports.list(context)
                saved to FilterImports.storedAliases(context, saved)
            }
            items = library
            aliases = names
        }
    }

    suspend fun enable(item: ImportedFilter) {
        if (withContext(Dispatchers.IO) { FilterImports.enable(context, item, coroutineContext.job) }) applyLatest(item)
        else hint = incompatible
    }
    fun request(item: ImportedFilter, action: FilterAction, confirmed: Boolean = false) {
        if (!confirmed && action.needsConfirmation(item)) {
            question = FilterQuestion(item, action)
            return
        }
        runAction {
            when (action) {
                FilterAction.ENABLE -> enable(item)
                FilterAction.REMOVE -> if (withContext(Dispatchers.IO) { FilterImports.remove(context, item) }) {
                    items = items.filterNot { it.id == item.id }
                    aliases = aliases - item.id
                    report = null
                    removedLatest(item.id)
                } else hint = failed
                FilterAction.PREVIEW -> {
                    preview = withContext(Dispatchers.IO) {
                        try {
                            val effect = FilterImports.forPreview(context, item, allowShader = confirmed)
                                ?: return@withContext null
                            val raw = frame?.copy(Bitmap.Config.ARGB_8888, false) ?: return@withContext null
                            val scale = effect.shader?.previewScale(shaderFactors) ?: 2
                            val result = FilterStage.still(raw, screens, DisplayFilter.RAW, 1f, scale, adjust, effect,
                                requireShader = item.isShader, shaderFactors = shaderFactors)
                            FilterPreview(item, raw.asImageBitmap(), result.asImageBitmap(), (effect.shader?.history ?: 0) > 0)
                        } catch (_: IllegalArgumentException) { null }
                        catch (_: IllegalStateException) { null }
                        catch (_: OutOfMemoryError) { null }
                    }
                    if (preview == null) hint = incompatible
                }
            }
        }
    }
    fun scan(uri: Uri?) {
        if (uri == null) return
        runAction {
            report = null
            val result = withContext(Dispatchers.IO) { FilterImports.scan(context, uri) }
            items = (result.imported + items).distinctBy { it.id }
            aliases = aliases + result.aliases
            query = ""
            report = (if (result.imported.isEmpty()) context.getString(R.string.ft_none_found)
                else context.getString(R.string.ft_scan_result, result.imported.size, result.skipped)) +
                if (result.limited) " " + context.getString(R.string.ft_scan_limited) else ""
            result.autoSelection()?.let { enable(it) }
        }
    }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), ::scan)
    val tree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree(), ::scan)
    val shape = RoundedCornerShape(12.dp)
    GaBottomSheet(stringResource(R.string.ft_import), null, emptyList(), onDismiss, tag = "filterImportSheet",
        hint = hint, onHintGone = { hint = null }) {
        Text(stringResource(R.string.ft_import_help), color = GaColors.Muted, fontSize = 13.sp, lineHeight = 19.sp)
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (folder in listOf(false, true)) {
                Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(shape)
                    .background(if (folder) GaColors.Surface2 else GaColors.Accent)
                    .clickable(enabled = !busy, role = Role.Button) {
                        runAction { if (folder) tree.launch(null) else file.launch(arrayOf("*/*")) }
                    }.testTag(if (folder) "filterImportFolder" else "filterImportFile"), contentAlignment = Alignment.Center) {
                    Text(stringResource(if (folder) R.string.imp_folder else R.string.ft_choose_file),
                        fontSize = 14.sp, fontWeight = FontWeight.Bold, color = if (folder) GaColors.Ink else GaColors.OnAccent)
                }
            }
        }
        val status = if (busy) stringResource(R.string.ft_busy) else report
        if (status != null) Text(status, fontSize = 13.sp, color = GaColors.Accent, modifier = Modifier.testTag("filterImportStatus"))
        if (items.isNotEmpty()) {
            val label = stringResource(R.string.ft_imported)
            val focus = LocalFocusManager.current
            Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 6.dp).clip(shape).background(GaColors.Well)
                .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("⌕", fontSize = 20.sp, color = GaColors.Muted)
                BasicTextField(
                    query, { query = it.take(96) }, singleLine = true, enabled = !busy,
                    textStyle = TextStyle(color = GaColors.Ink, fontSize = 15.sp),
                    cursorBrush = SolidColor(GaColors.Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 14.dp)
                        .testTag("filterSearch").semantics { contentDescription = label },
                    decorationBox = { field ->
                        Box {
                            if (query.isEmpty()) Text("$label · SHA-256", fontSize = 13.sp, color = GaColors.Muted,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            field()
                        }
                    },
                )
                Text("${visible.size}/${items.size}", color = GaColors.Muted, fontSize = 13.sp)
                if (query.isNotEmpty()) Box(Modifier.heightIn(min = 48.dp)
                    .clickable(role = Role.Button) { query = ""; focus.clearFocus() }
                    .testTag("filterClearSearch").padding(start = 12.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.sv_clear), color = GaColors.Accent, fontSize = 13.sp)
                }
            }
        }
        for (item in visible) key(item.id) {
            val active = item.id == selected
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).heightIn(min = 54.dp).clip(shape)
                    .clickable(enabled = !busy, role = Role.Button) {
                        request(item, FilterAction.ENABLE)
                    }.testTag("filterApply_${item.id}").padding(vertical = 8.dp, horizontal = 6.dp)) {
                    Text((if (active) "✓ " else "") + displayNames.getValue(item.id), fontSize = 15.sp, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, color = if (active) GaColors.Accent else GaColors.Ink)
                    aliases[item.id]?.let { names ->
                        Text(names.joinToString(" · ", limit = 8), color = GaColors.Muted, fontSize = 12.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    val usage = stringResource(if (active) R.string.ft_active else R.string.ft_enable)
                    Text(if (item.isShader) "${item.shaderLabel} · $usage" else usage, fontSize = 12.sp, color = GaColors.Muted)
                }
                if (frame != null) Box(Modifier.heightIn(min = 48.dp).clip(shape).clickable(enabled = !busy, role = Role.Button) {
                    request(item, FilterAction.PREVIEW)
                }.testTag("filterPreview_${item.id}").padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.ft_preview), color = GaColors.Accent, fontSize = 13.sp)
                }
                Box(Modifier.heightIn(min = 48.dp).clip(shape).clickable(enabled = !busy, role = Role.Button) {
                    request(item, FilterAction.REMOVE)
                }.testTag("filterRemove_${item.id}").padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.sv_delete), color = GaColors.Danger, fontSize = 13.sp)
                }
            }
        }
    }
    question?.let { ask ->
        val item = ask.item
        val prompt = stringResource(ask.action.prompt)
        GaDialog(displayNames.getValue(item.id), if (item.isShader) "${item.shaderLabel}\n\n$prompt" else prompt,
            stringResource(ask.action.label), {
                question = null
                request(item, ask.action, confirmed = true)
            }, stringResource(R.string.cancel), { question = null }, danger = ask.action == FilterAction.REMOVE)
    }
    preview?.let { picture ->
        var raw by remember(picture) { mutableStateOf(false) }
        val compare = stringResource(if (raw) R.string.ft_preview_original else R.string.ft_preview_effect)
        GaDialogFrame(displayNames.getValue(picture.item.id), listOf(
            DialogButton(stringResource(R.string.cancel)) { preview = null },
            DialogButton(stringResource(R.string.ft_enable)) {
                preview = null
                request(picture.item, FilterAction.ENABLE)
            },
        ), { preview = null }, tag = "filterComparison") {
            Image(if (raw) picture.before else picture.after, compare, filterQuality = FilterQuality.None,
                modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp).clip(shape)
                    .clickable(role = Role.Button) { raw = !raw }.testTag("filterCompareToggle"))
            Text(compare, fontSize = 13.sp, color = GaColors.Muted, modifier = Modifier.padding(top = 8.dp))
            if (picture.usesHistory) Text(stringResource(R.string.ft_preview_history), fontSize = 13.sp, color = GaColors.Muted)
        }
    }
}
