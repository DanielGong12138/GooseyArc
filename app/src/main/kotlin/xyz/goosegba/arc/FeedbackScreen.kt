// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

import android.app.ActivityManager
import android.graphics.BitmapFactory
import android.os.Build
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun FeedbackScreen(platform: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val zh = LocalConfiguration.current.locales[0].language == "zh"
    fun tr(a: String, b: String) = if (zh) a else b
    val labels = if (zh) listOf("游戏无法运行","存档及数据","画面及滤镜","音频","按键及手柄","游戏速度",
        "翻译","联机","购买及更新","功能建议","其他") else listOf("Game launch","Saves and data","Display and filters",
        "Audio","Controls","Game speed","Translation","Multiplayer","Purchases and updates","Suggestion","Other")
    val states = if (zh) listOf("已提交","已受理","处理中","待补充信息","已解决")
        else listOf("Submitted","Accepted","In progress","Needs information","Resolved")
    val files = remember { FeedbackFiles(File(context.noBackupFilesDir, "feedback")) }
    fun fresh() = FeedbackDraft("other", platform.takeIf { it in FeedbackPolicy.platforms } ?: "unknown",
        BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.FLAVOR, "Android " + Build.VERSION.SDK_INT,
        if (zh) "zh" else "en")
    var d by remember { mutableStateOf(fresh()) }
    var tickets by remember { mutableStateOf(emptyList<FeedbackTicket>()) }
    var busy by remember { mutableStateOf(true) }
    var preview by remember { mutableStateOf(false) }
    var agreed by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    val connected = BuildConfig.FEEDBACK_LAB
    var deletePrompt by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val repeatHint = tr("请检查网络后重试，草稿保留在本机。","Check your connection and retry. Your draft is on this device.")
    fun runTask(failure: String = repeatHint, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        notice = ""
        scope.launch {
            try { action() }
            catch (ex: CancellationException) { throw ex }
            catch (ex: Exception) {
                notice = when ((ex as? FeedbackError)?.status) {
                    409 -> tr("内容或状态已改变，先刷新查看原反馈。","Content or status changed. Check the previous report first.")
                    413 -> tr("附件过大，请剪短录屏。","Attachments too large. Trim the recording.")
                    429 -> tr("提交过于频繁，请稍后重试。","Too many attempts. Try again later.")
                    404 -> tr("当前服务或反馈暂不可用。","This service or report is unavailable.")
                    else -> failure
                }
            } finally { busy = false }
        }
    }
    LaunchedEffect(files) {
        try {
            val saved = withContext(Dispatchers.IO) { files.tickets() to files.restore() }
            tickets = saved.first
            saved.second?.let {
                if (tickets.none { t -> t.key == it.key }) {
                    d = it
                    preview = it.awaitingReceipt
                    notice = if (it.awaitingReceipt)
                        tr("尚未收到回执。核对后原样重发可找回编号。","No receipt yet. Review and resend unchanged to recover the case number.")
                    else tr("已恢复本机草稿","Local draft restored")
                }
            }
        } catch (_: Exception) { notice = tr("本机记录读取失败，未删除原文件。","Could not read local data. Files were kept.") }
        finally { busy = false }
    }
    fun save(close: Boolean) {
        val safe = d.clean()
        runTask(tr("草稿保存失败，请检查空间。","Cannot save this draft. Check storage.")) {
            withContext(Dispatchers.IO) { files.store(safe) }
            d = safe
            notice = tr("草稿已保存在本机","Draft saved on this device")
            if (close) onBack()
        }
    }
    fun leave() {
        if (busy) return
        when {
            d.awaitingReceipt -> save(true)
            preview -> { preview = false; agreed = false }
            d.description.isNotBlank() || d.contact.isNotBlank() || d.media.isNotEmpty() || d.diagnostics.isNotBlank() -> save(true)
            else -> runTask(tr("草稿未能清空","Could not clear draft")) {
                withContext(Dispatchers.IO) { files.discard() }
                onBack()
            }
        }
    }
    BackHandler { leave() }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && d.media.size < 2 && !preview && !d.awaitingReceipt) {
            runTask(tr("无法处理，请选较小图片或 120 秒内的 MP4。","Use a smaller image or an MP4 up to 120 seconds.")) {
                d = withContext(Dispatchers.IO) {
                    val media = FeedbackMedia.pick(context, uri, files.directory, FeedbackPolicy.maxMedia - d.media.sumOf { it.length() })
                    d.copy(media = d.media + media).also { files.store(it) }
                }
            }
        }
    }
    val accent = Color(0xffffab54)
    val scheme = darkColorScheme(primary = accent, onPrimary = Color(0xff201407), surface = Color(0xff1d2026))
    MaterialTheme(colorScheme = scheme) {
        Surface(Modifier.fillMaxSize(), color = Color(0xff111318)) {
            Column(Modifier.systemBarsPadding().imePadding().padding(horizontal = 18.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(enabled = !busy, onClick = { leave() }) { Text(tr("‹ 返回","‹ Back")) }
                    Text(if (preview) tr("确认反馈","Review report") else tr("帮助与反馈","Help and feedback"),
                        Modifier.padding(top = 12.dp), fontSize = 18.sp)
                    TextButton(enabled = !busy, onClick = { save(false) }) { Text(tr("存草稿","Save")) }
                }
                if (!connected) Text(tr("本次仅保存在本机，测试服务未连接。","Local drafts only. Test service is not connected."),
                    color = Color.LightGray, fontSize = 13.sp)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                AnimatedVisibility(notice.isNotBlank()) { Text(notice, Modifier.padding(8.dp), color = accent) }
                Column(Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth().verticalScroll(scroll),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val meta = listOf(d.version + " (" + d.code + ")", d.channel, d.system,
                        d.platform.uppercase(), d.locale).joinToString(" · ")
                    Text(meta, color = Color.LightGray, fontSize = 13.sp)
                    val category = labels[FeedbackPolicy.categories.indexOf(d.category)]
                    if (!preview) {
                        var expanded by remember { mutableStateOf(false) }
                        Box {
                            OutlinedButton(onClick = { expanded = true }, enabled = !busy) {
                                Text(tr("反馈类型　","Category   ") + category + "  ▾")
                            }
                            DropdownMenu(expanded, { expanded = false }) {
                                labels.forEachIndexed { i, label ->
                                    DropdownMenuItem(text = { Text(label) }, onClick = {
                                        d = d.copy(category = FeedbackPolicy.categories[i])
                                        expanded = false
                                    })
                                }
                            }
                        }
                        OutlinedTextField(d.description, { if (it.length <= 2000) d = d.copy(description = it) },
                            Modifier.fillMaxWidth(), enabled = !busy, label = { Text(tr("问题与复现步骤","What happened and how to repeat it")) },
                            minLines = 4, maxLines = 9)
                        OutlinedTextField(d.contact, { if (it.length <= 254) d = d.copy(contact = it) },
                            Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                            label = { Text(tr("联系邮箱（可选）","Contact email (optional)")) },
                            isError = !FeedbackPolicy.contact(d.contact.trim()))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Switch(d.diagnostics.isNotEmpty(), enabled = !busy, onCheckedChange = { enabled ->
                                val m = context.resources.displayMetrics
                                val a = context.getSystemService(ActivityManager::class.java)
                                d = d.copy(diagnostics = if (!enabled || a == null) "" else
                                    "sdk=" + Build.VERSION.SDK_INT + " locale=" + d.locale + " screen=" + m.widthPixels +
                                    "x" + m.heightPixels + " memoryMiB=" + a.memoryClass + " lowRam=" + a.isLowRamDevice)
                            })
                            Text(tr("附加诊断摘要","Include diagnostic summary"), Modifier.padding(top = 12.dp))
                        }
                        Text(tr("只选截图或录屏，最多两份，共 6 MiB。录屏会静音。请先遮挡画面里的隐私信息。","Choose up to two images or recordings, 6 MiB total. Videos are muted. Hide personal details in the picture first."))
                        OutlinedButton(enabled = !busy && d.media.size < 2, onClick = {
                            pick.launch(arrayOf("image/png","image/jpeg","image/webp","video/mp4"))
                        }) { Text(tr("添加截图或录屏","Choose media")) }
                    } else {
                        Text(category, color = accent, fontSize = 18.sp)
                        Text(d.description)
                        if (d.contact.isNotBlank()) Text(d.contact)
                    }
                    if (d.diagnostics.isNotEmpty()) Text(d.diagnostics, fontSize = 13.sp)
                    d.media.forEach { file ->
                        key(file) {
                            AttachmentPreview(file, zh)
                            if (!preview) TextButton(enabled = !busy, onClick = {
                                val next = d.copy(media = d.media - file)
                                runTask(tr("未能更新草稿","Could not update draft")) {
                                    withContext(Dispatchers.IO) { files.store(next); file.delete() }
                                    d = next
                                }
                            }) { Text(tr("移除副本","Remove copy")) }
                        }
                    }
                    if (!preview) {
                        Button(enabled = !busy && FeedbackPolicy.scrub(d.description).length in 1..2000 &&
                            FeedbackPolicy.contact(d.contact.trim()), modifier = Modifier.fillMaxWidth(), onClick = {
                            d = d.clean()
                            agreed = false
                            preview = true
                            notice = ""
                            scope.launch { scroll.scrollTo(0) }
                        }) { Text(tr("预览提交内容","Review before sending")) }
                    } else {
                        Row {
                            Checkbox(checked = agreed, enabled = !busy, onCheckedChange = { agreed = it })
                            Text(tr("已核对文字及附件，不含凭证、隐私画面或其他敏感数据，同意发送上述内容。","I reviewed the text and media, removed private details and credentials, and agree to send these items."))
                        }
                        Button(enabled = connected && agreed && !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                            runTask {
                                // Freeze the reviewed content before sending. If the reply is lost,
                                // a retry after process death keeps the same bytes and case credential.
                                val frozen = d.copy(awaitingReceipt = true)
                                val payload = withContext(Dispatchers.IO) {
                                    val body = frozen.json(true)
                                    files.store(frozen)
                                    body
                                }
                                d = frozen
                                val result = try {
                                    withContext(Dispatchers.IO) {
                                        val t = FeedbackApi.post("submit", frozen.key, payload)
                                        files.remember(t)
                                        files.discard()
                                        t
                                    }
                                } catch (ex: FeedbackError) {
                                    if (ex.status in listOf(400, 413, 415, 422)) {
                                        d = frozen.copy(awaitingReceipt = false)
                                        withContext(Dispatchers.IO) { files.store(d) }
                                        agreed = false
                                    }
                                    throw ex
                                }
                                tickets = listOf(result) + tickets.filterNot { it.id == result.id }
                                notice = tr("已提交 ","Submitted ") + result.id
                                d = fresh()
                                preview = false
                                agreed = false
                                scroll.scrollTo(0)
                            }
                        }) { Text(if (d.awaitingReceipt) tr("原样重试","Retry unchanged") else tr("确认提交","Send report")) }
                    }
                    TextButton(enabled = !busy, onClick = { deletePrompt = true }) { Text(tr("删除本机草稿","Discard local draft")) }
                    if (deletePrompt) AlertDialog(
                        onDismissRequest = { deletePrompt = false },
                        title = { Text(tr("删除本机草稿和附件副本？","Discard this draft and its copies?")) },
                        text = { Text(if (d.awaitingReceipt)
                            tr("尚未收到回执。删除后可能无法找回原反馈编号。","No receipt yet. Deleting this draft may prevent recovery of your ticket.")
                            else tr("保留原始文件和已提交记录。","Original files and submitted reports will be kept.")) },
                        confirmButton = { TextButton(onClick = {
                            deletePrompt = false
                            runTask(tr("草稿未能清空","Could not clear draft")) {
                                withContext(Dispatchers.IO) { files.discard() }
                                d = fresh(); preview = false; agreed = false
                            }
                        }) { Text(tr("删除草稿","Discard")) } },
                        dismissButton = { TextButton(onClick = { deletePrompt = false }) { Text(tr("取消","Cancel")) } },
                    )
                    Text(tr("本机提交记录","Reports from this device"), fontSize = 18.sp)
                    if (tickets.isEmpty()) Text(tr("暂无记录","No reports yet"))
                    for (t in tickets) key(t.id) {
                        TicketCard(t, states[FeedbackPolicy.statuses.indexOf(t.status)], zh, connected && !busy) { message ->
                            runTask(tr("未能更新，请稍后重试。","Could not refresh. Please retry.")) {
                                val refreshed = withContext(Dispatchers.IO) {
                                    val body = JSONObject().put("id", t.id)
                                    if (message != null) body.put("description", message)
                                    FeedbackApi.post(if (message == null) "status" else "supplement", t.key, body)
                                        .also { files.remember(it) }
                                }
                                tickets = tickets.map { if (it.id == refreshed.id) refreshed else it }
                            }
                        }
                    }
                    Spacer(Modifier.height(32.dp))
                }
            }
        }
    }
}

@Composable
private fun AttachmentPreview(file: File, zh: Boolean) {
    val bounds = Modifier.fillMaxWidth().height(220.dp).background(Color.Black)
    if (file.extension == "jpg") {
        val bitmap by produceState<android.graphics.Bitmap?>(null, file) {
            value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.path) }
        }
        bitmap?.let { Image(it.asImageBitmap(), if (zh) "截图" else "Screenshot", bounds) }
    } else {
        var playing by remember { mutableStateOf(false) }
        if (playing) AndroidView(factory = { context ->
            VideoView(context).apply {
                setVideoPath(file.path)
                setOnPreparedListener { it.setVolume(0f, 0f); start() }
                setOnCompletionListener { playing = false }
                setOnErrorListener { _, _, _ -> playing = false; true }
            }
        }, modifier = bounds, onRelease = { it.stopPlayback() })
        else OutlinedButton(onClick = { playing = true }) { Text(if (zh) "预览无声录屏" else "Preview muted recording") }
    }
}

@Composable
private fun TicketCard(ticket: FeedbackTicket, state: String, zh: Boolean, enabled: Boolean, action: (String?) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(state, color = MaterialTheme.colorScheme.primary)
            SelectionContainer { Text(ticket.id, fontSize = 14.sp) }
            if (ticket.reply.isNotBlank()) Text(ticket.reply)
            if (ticket.fix.isNotBlank()) Text((if (zh) "修复版本 " else "Fix version ") + ticket.fix)
            TextButton(enabled = enabled, onClick = { action(null) }) { Text(if (zh) "刷新进度" else "Refresh status") }
            if (ticket.status == "needs_info") {
                var extra by remember { mutableStateOf("") }
                val clean = FeedbackPolicy.scrub(extra)
                OutlinedTextField(extra, { if (it.length <= 2000) extra = it }, enabled = enabled,
                    label = { Text(if (zh) "补充信息" else "Additional details") })
                if (clean.isNotBlank()) Text(clean)
                Button(enabled = enabled && clean.length in 1..2000, onClick = { action(clean) }) {
                    Text(if (zh) "确认发送上方补充内容" else "Send reviewed text")
                }
            }
        }
    }
}
