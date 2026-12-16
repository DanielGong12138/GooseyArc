// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.saves

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.backup.BackupFormat
import xyz.goosegba.arc.core.data.backup.BackupHub
import xyz.goosegba.arc.core.designsystem.GaColors
import xyz.goosegba.arc.core.gamedata.*
import xyz.goosegba.arc.core.model.Game

/** Re-evaluate pending items when a ROM is added. Matching is read-only, including after a reinstall. */
@Composable
fun PendingSaveHint(games: List<Game>, onOpen: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val count by produceState(0,games) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val files = MigrationFiles(context)
                val pending = files.store.inbox.list().filterNot { it.archived }
                if (pending.isEmpty()) return@runCatching 0
                val targets = games.filterNot { it.isDemo }.map(files::game)
                val index = SaveRecognition.Index(targets)
                pending.count { index.best(it)!=null }
            }.getOrDefault(0)
        }
    }
    if (count>0) Text(stringResource(R.string.mg_pending,count),color=GaColors.Accent,
        modifier=Modifier.fillMaxWidth().testTag("pendingSaves").clickable(onClick=onOpen).padding(vertical=12.dp))
}

@Composable
private fun Section(text: String) = Text(text,color=GaColors.Ink,fontSize=18.sp,fontWeight=FontWeight.Bold,
    modifier=Modifier.padding(top=10.dp))

@Composable
private fun Detail(text: String) = Text(text,color=GaColors.Muted,fontSize=14.sp,lineHeight=20.sp)

@Composable
private fun Action(label: Int, primary: Boolean=false, click: ()->Unit) {
    Button(onClick=click,shape=RoundedCornerShape(14.dp),
        colors=ButtonDefaults.buttonColors(
            containerColor=if(primary) GaColors.Accent else GaColors.Surface2,
            contentColor=if(primary) GaColors.OnAccent else GaColors.Ink,
        ),contentPadding=PaddingValues(horizontal=16.dp,vertical=10.dp)) {
        Text(stringResource(label),fontWeight=FontWeight.SemiBold)
    }
}

@Composable
private fun Actions(content: @Composable RowScope.()->Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement=Arrangement.spacedBy(8.dp),content=content)
}

@Composable
private fun Tile(content: @Composable ColumnScope.()->Unit) {
    Column(Modifier.fillMaxWidth().background(GaColors.Surface,RoundedCornerShape(18.dp)).padding(14.dp),
        verticalArrangement=Arrangement.spacedBy(6.dp),content=content)
}

private fun Game.summary() = platform.shortName+" · "+title+" · "+id.take(12)
private fun IncomingSave.summary() = "$bytes B · "+digest.take(12)

@Composable
fun SaveMigrationScreen(games: List<Game>, initialGameId: String? = null, onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val model: SaveMigrationModel = viewModel(factory=viewModelFactory { initializer { SaveMigrationModel(context) } })
    val state by model.state.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    var choosing by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    var undoId by rememberSaveable { mutableStateOf<String?>(null) }
    var showCopies by rememberSaveable { mutableStateOf(false) }
    val undo = state.history.firstOrNull { it.id==undoId }
    val selected = state.rows.firstOrNull { it.file.key==choosing }
    val initial = state.games.firstOrNull { it.game.id==initialGameId }
    val pending = remember(state.rows) { state.rows.filterNot { it.file.archived } }
    val suggestions = remember(pending) { pending.mapNotNull { row -> row.suggestion?.let { row.file to it } } }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) model.scan(uris=it)
    }
    val tree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        if (it!=null) model.scan(tree=it)
    }
    val backup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        if (it!=null) model.backup(it)
    }
    val zip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {
        if (it!=null) model.export(it,false)
    }
    val originals = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {
        if (it!=null) model.export(it,true)
    }
    LaunchedEffect(games) { model.load(games) }
    LaunchedEffect(state.busy,choosing,undoId,state.plans) {
        if (!state.busy && (state.plans.isNotEmpty() || choosing!=null || state.notice.isNotBlank() ||
                state.problems.isNotEmpty() || undo!=null)) list.scrollToItem(0)
    }
    fun back() {
        when {
            state.busy -> Unit
            choosing!=null -> choosing=null
            undoId!=null -> undoId=null
            state.plans.isNotEmpty() -> model.dismiss()
            else -> onBack()
        }
    }
    BackHandler { back() }
    Box(Modifier.fillMaxSize().background(GaColors.Bg).safeDrawingPadding(),contentAlignment=Alignment.TopCenter) {
        Column(Modifier.widthIn(max=720.dp).fillMaxSize().padding(horizontal=16.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick={ back() },enabled=!state.busy) { Text("‹  "+stringResource(R.string.mg_back),color=GaColors.Accent) }
                Text(stringResource(R.string.mg_title),color=GaColors.Ink,fontSize=19.sp,fontWeight=FontWeight.Bold)
            }
            if (state.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth(),color=GaColors.Accent)
                Detail(stringResource(R.string.mg_busy))
                return@Column
            }
            LazyColumn(state=list,verticalArrangement=Arrangement.spacedBy(10.dp),
                contentPadding=PaddingValues(bottom=30.dp),modifier=Modifier.testTag("migrationList")) {
                if (selected!=null) {
                    item {
                        Section(stringResource(R.string.mg_manual))
                        Detail(selected.file.name)
                        OutlinedTextField(value=search,onValueChange={search=it},singleLine=true,
                            label={ Text(stringResource(R.string.mg_filter)) },modifier=Modifier.fillMaxWidth())
                        if (state.games.isEmpty()) Detail(stringResource(R.string.mg_none))
                    }
                    items(state.games.filter { it.game.summary().contains(search,true) }) { g ->
                        Text(g.game.summary(),color=GaColors.Ink,modifier=Modifier.fillMaxWidth()
                            .background(GaColors.Surface,RoundedCornerShape(12.dp)).clickable {
                                choosing=null
                                model.preview(listOf(selected.file to g))
                            }.padding(18.dp))
                    }
                    return@LazyColumn
                }
                if (undo!=null) {
                    item { Tile {
                        Section(undo.title)
                        Detail(undo.name)
                        Text(stringResource(R.string.mg_undo_desc),color=GaColors.Ink)
                        Actions {
                            Action(R.string.mg_again) { undoId=null }
                            Action(R.string.mg_undo,true) { undoId=null; model.undo(undo) }
                        }
                    } }
                    return@LazyColumn
                }
                if (state.notice.isNotEmpty()) item { Text(state.notice,color=GaColors.Accent) }
                if (state.problems.isNotEmpty()) {
                    item { Detail(stringResource(R.string.mg_skip,state.problems.size)) }
                    items(state.problems) { Text(it,color=GaColors.Danger,fontSize=14.sp) }
                }
                if (state.plans.isNotEmpty()) {
                    item { Text(stringResource(R.string.mg_warn),color=GaColors.Ink) }
                    items(state.plans) { p ->
                        Tile {
                            Text(p.item.name,color=GaColors.Ink)
                            Detail(p.item.summary()+" → "+p.size+" B")
                            Text(p.title+" · "+p.gameId.take(12),color=GaColors.Accent,fontWeight=FontWeight.Bold)
                            Text(when {
                                p.slot>=0 -> stringResource(R.string.mg_slot,p.slot)
                                p.replacing -> stringResource(R.string.mg_change)
                                else -> stringResource(R.string.mg_add)
                            },color=if(p.replacing) GaColors.Danger else GaColors.Ink)
                            when (p.note) {
                                SavImport.Note.PADDED -> Detail(stringResource(R.string.mg_pad))
                                SavImport.Note.TRIMMED_BLANK -> Detail(stringResource(R.string.mg_trim))
                                SavImport.Note.FOOTER_REMOVED -> Detail(stringResource(R.string.mg_dsv))
                                else -> Unit
                            }
                        }
                    }
                    item { Actions {
                        Action(R.string.mg_again) { model.dismiss() }
                        Action(R.string.mg_write,true) { model.confirm(state.plans) }
                    } }
                    return@LazyColumn
                }
                item { Tile {
                    if (initial!=null) Text(initial.game.summary(),color=GaColors.Accent)
                    Detail(stringResource(R.string.mg_help))
                    Detail(stringResource(R.string.mg_types))
                    Actions {
                        Action(R.string.mg_files,true) { files.launch(arrayOf("*/*")) }
                        Action(R.string.mg_folder) { tree.launch(null) }
                    }
                    if (state.linked) {
                        Detail(stringResource(R.string.mg_auto))
                        Actions {
                            Action(R.string.mg_scan) { model.rescan() }
                            Action(R.string.mg_forget) { model.forget() }
                        }
                    }
                } }
                if (state.history.isNotEmpty()) {
                    item { Section(stringResource(R.string.mg_history)) }
                    items(state.history,key={it.id}) { ticket -> Tile {
                        Text(ticket.title,color=GaColors.Ink)
                        Detail(ticket.name+" · "+DateFormat.getDateTimeInstance().format(Date(ticket.created)))
                        if (ticket.interrupted) Text(stringResource(R.string.mg_interrupted),color=GaColors.Danger)
                        Action(R.string.mg_undo) { undoId=ticket.id }
                    } }
                }
                if (pending.isNotEmpty()) {
                    item {
                        Section(stringResource(R.string.mg_pending_title,pending.size))
                        if (suggestions.size>1 && initial==null) Action(R.string.mg_batch,true) { model.preview(suggestions) }
                    }
                    items(pending,key={it.file.key}) { row ->
                        val g = initial ?: row.suggestion
                        Tile {
                            Text(row.file.name,color=GaColors.Ink,fontWeight=FontWeight.SemiBold)
                            Detail(row.file.summary())
                            if (g==null) Detail(stringResource(R.string.mg_waiting))
                            else Text(stringResource(if(initial!=null) R.string.mg_selected else R.string.mg_choice)+" · "+
                                g.game.summary(),color=GaColors.Accent)
                            Actions {
                                if (g!=null) Action(R.string.mg_preview,true) { model.preview(listOf(row.file to g)) }
                                Action(R.string.mg_manual) { search=""; choosing=row.file.key }
                            }
                            Action(R.string.mg_keep) { model.retain(row.file) }
                        }
                    }
                }
                val count = state.rows.size-pending.size
                if (count>0) {
                    item { Text((if(showCopies)"▾ " else "▸ ")+stringResource(R.string.mg_copies,count),
                        color=GaColors.Ink,modifier=Modifier.fillMaxWidth().clickable { showCopies=!showCopies }.padding(vertical=14.dp)) }
                    if (showCopies) items(state.rows.filter { it.file.archived }) { row -> Tile {
                        Text(row.file.name,color=GaColors.Ink)
                        Detail(row.file.summary())
                        Action(R.string.mg_use) { model.retain(row.file) }
                    } }
                }
                item { Tile {
                    Section(stringResource(R.string.mg_export))
                    Detail(stringResource(R.string.mg_backup_desc))
                    Action(R.string.mg_zip) { zip.launch("GooseyArc-Saves.zip") }
                    if (state.rows.isNotEmpty()) {
                        Detail(stringResource(R.string.mg_inbox))
                        Action(R.string.mg_original) { originals.launch("GooseyArc-Originals.zip") }
                    }
                    Action(R.string.mg_backup) {
                        backup.launch(BackupFormat.fileName(BackupHub.stamp(System.currentTimeMillis())))
                    }
                } }
            }
        }
    }
}
