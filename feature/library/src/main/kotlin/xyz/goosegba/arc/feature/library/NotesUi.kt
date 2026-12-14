// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import xyz.goosegba.arc.core.data.NotesHub
import xyz.goosegba.arc.core.data.NotesHub.NoteKind
import xyz.goosegba.arc.core.database.NoteEntity
import xyz.goosegba.arc.core.designsystem.DialogButton
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.designsystem.gameNameOr
import xyz.goosegba.arc.core.designsystem.GaDialog
import xyz.goosegba.arc.core.designsystem.GaDialogFrame
import xyz.goosegba.arc.core.designsystem.GaHintBar
import xyz.goosegba.arc.core.designsystem.PillButton
import xyz.goosegba.arc.core.designsystem.TrayCard
import xyz.goosegba.arc.core.designsystem.Wordmark
import xyz.goosegba.arc.core.i18n.R
import xyz.goosegba.arc.core.model.Game
import java.text.DateFormat
import java.util.Date

@Composable
private fun kindLabel(k: String): String = stringResource(
    when (k) {
        NoteKind.GUIDE.name -> R.string.note_kind_guide
        NoteKind.PROGRESS.name -> R.string.note_kind_progress
        NoteKind.CHECKLIST.name -> R.string.note_kind_checklist
        NoteKind.CHEAT.name -> R.string.note_kind_cheat
        else -> R.string.note_kind_note
    },
)

/**
 * Notes of one game ([game] set) or of all games (null) — X-LIB-04. Local only; nothing is fetched from anywhere.
 */
@Composable
fun NotesScreen(game: Game?, games: List<Game>, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val all by NotesHub.notes.collectAsState(initial = emptyList())
    var query by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<NoteEntity?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<NoteEntity?>(null) }
    var hint by remember { mutableStateOf<String?>(null) }
    val names = games.associate { it.id to it.title }
    val shown = all.filter { game == null || it.gameId == game.id }
        .filter { query.isBlank() || it.title.contains(query, true) || it.body.contains(query, true) }
    val exported = stringResource(R.string.note_exported)
    Box(Modifier.fillMaxSize().background(GaColors.Bg).windowInsetsPadding(WindowInsets.safeDrawing).testTag("notesScreen"), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                // D-132-C 1.2: the title gets the whole width of the header (two lines, then "…"); the two buttons sit in
                // their own row under it, at the end, instead of taking the title's width away.
                Column(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(18.dp)).background(GaColors.Surface).padding(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.lib_back), color = GaColors.Ink, modifier = Modifier.clickable(onClick = onBack).padding(horizontal = 10.dp, vertical = 14.dp))
                        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                            Wordmark(64.dp, tint = GaColors.Faint)
                            Text(
                                game?.title ?: stringResource(R.string.note_all_title), style = MaterialTheme.typography.headlineSmall, color = GaColors.Ink,
                                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("notesHeaderTitle"),
                            )
                        }
                    }
                    if (game != null) {
                        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                            PillButton(stringResource(R.string.note_export), onClick = { scope.launch { hint = exported.format(NotesHub.exportMarkdown(game.id, game.title)) } }, modifier = Modifier.testTag("noteExport"))
                            Spacer(Modifier.size(6.dp))
                            PillButton(stringResource(R.string.note_new), primary = true, onClick = { creating = true }, modifier = Modifier.testTag("noteNew"))
                        }
                    }
                }
            }
            item { LibrarySearchField(query, stringResource(R.string.note_search), { query = it }, {}) }
            if (shown.isEmpty()) item { Text(stringResource(if (all.isEmpty() || game != null && all.none { it.gameId == game.id }) R.string.note_empty else R.string.note_no_match), color = GaColors.Muted, fontSize = 14.sp, modifier = Modifier.padding(8.dp).testTag("noteEmpty")) }
            items(shown, key = { it.id }) { n ->
                TrayCard(Modifier.clickable { editing = n }.testTag("note:" + n.id)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(kindLabel(n.kind), color = GaColors.OnAccent, fontSize = 11.sp, modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(GaColors.Accent).padding(horizontal = 6.dp, vertical = 2.dp))
                        Text(n.title.ifBlank { stringResource(R.string.note_untitled) }, color = GaColors.Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, modifier = Modifier.weight(1f).padding(start = 8.dp))
                        Text("✕", color = GaColors.Muted, fontSize = 16.sp, modifier = Modifier.clickable { deleting = n }.padding(6.dp).testTag("noteDelete:" + n.id))
                    }
                    if (game == null) Text(gameNameOr(names[n.gameId], n.gameId), color = GaColors.Faint, fontSize = 12.sp)
                    if (n.kind == NoteKind.CHECKLIST.name) {
                        n.body.lines().forEachIndexed { i, l ->
                            val done = l.startsWith("[x] "); val box = done || l.startsWith("[ ] ")
                            Row(Modifier.fillMaxWidth().then(if (box) Modifier.clickable { scope.launch { NotesHub.toggleChecklistLine(n.id, i) } } else Modifier).padding(vertical = 3.dp).testTag("noteLine:${n.id}:$i")) {
                                Text(if (!box) "" else if (done) "☑ " else "☐ ", color = GaColors.Accent, fontSize = 15.sp)
                                Text(l.removePrefix("[x] ").removePrefix("[ ] "), color = if (done) GaColors.Faint else GaColors.Ink, fontSize = 14.sp)
                            }
                        }
                    } else {
                        Text(n.body, color = GaColors.Ink, fontSize = 14.sp, maxLines = 6)
                    }
                    Text(stringResource(R.string.note_times, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(n.createdAt)), DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(n.updatedAt))), color = GaColors.Faint, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
            item { Spacer(Modifier.size(24.dp)) }
        }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) { GaHintBar(hint, onGone = { hint = null }) }
    }
    val target = editing
    if (creating || target != null) {
        val gid = target?.gameId ?: game?.id
        if (gid != null) NoteEditor(target, onSave = { title, body, kind ->
            scope.launch { NotesHub.save(gid, target?.id, title, body, kind); editing = null; creating = false }
        }, onDismiss = { editing = null; creating = false })
    }
    deleting?.let { n ->
        GaDialog(
            title = stringResource(R.string.note_delete_title), text = stringResource(R.string.note_delete_text, n.title.ifBlank { stringResource(R.string.note_untitled) }),
            confirm = stringResource(R.string.note_delete), onConfirm = { scope.launch { NotesHub.delete(n.id); deleting = null } },
            dismiss = stringResource(R.string.cancel), onDismiss = { deleting = null }, danger = true,
        )
    }
}

@Composable
private fun NoteEditor(n: NoteEntity?, onSave: (String, String, NoteKind) -> Unit, onDismiss: () -> Unit) {
    var title by remember { mutableStateOf(n?.title ?: "") }
    var body by remember { mutableStateOf(n?.body ?: "") }
    var kind by remember { mutableStateOf(n?.kind?.let { k -> NoteKind.entries.firstOrNull { it.name == k } } ?: NoteKind.NOTE) }
    GaDialogFrame(
        stringResource(if (n == null) R.string.note_new else R.string.note_edit),
        listOf(
            DialogButton(stringResource(R.string.cancel), tag = "noteCancel", onClick = onDismiss),
            DialogButton(stringResource(R.string.note_save), tag = "noteSave") { onSave(title, body, kind) },
        ),
        onDismiss = onDismiss, tag = "noteEditor",
    ) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (k in NoteKind.entries) LibraryChip(kindLabel(k.name), kind == k, {
                kind = k
                if (k == NoteKind.CHECKLIST && body.isBlank()) body = "[ ] "
            })
        }
        Spacer(Modifier.size(10.dp))
        Field(title, { title = it.take(200) }, stringResource(R.string.note_title_hint), single = true, tag = "noteTitle")
        Spacer(Modifier.size(8.dp))
        Field(body, { body = it.take(100_000) }, stringResource(if (kind == NoteKind.CHECKLIST) R.string.note_checklist_hint else R.string.note_body_hint), single = false, tag = "noteBody")
    }
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, hint: String, single: Boolean, tag: String) {
    Box(Modifier.fillMaxWidth().heightIn(min = if (single) 44.dp else 140.dp).clip(RoundedCornerShape(10.dp)).background(GaColors.Bg).border(1.dp, GaColors.Line, RoundedCornerShape(10.dp)).padding(10.dp)) {
        if (value.isEmpty()) Text(hint, color = GaColors.Faint, fontSize = 15.sp)
        BasicTextField(value, onChange, singleLine = single, textStyle = TextStyle(color = GaColors.Ink, fontSize = 15.sp), cursorBrush = SolidColor(GaColors.Accent), modifier = Modifier.fillMaxWidth().testTag(tag))
    }
}
