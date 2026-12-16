// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.feature.game.TranslationPack.Phase

@Composable
internal fun offerModel(start: () -> Unit): () -> Unit {
    var open by rememberSaveable { mutableStateOf(false) }
    if (open) ModelDialog({ open = false }, start)
    return {
        if (TranslationPack.available && TranslationPack.status.value.phase != Phase.READY) open = true
        else start()
    }
}

@Composable
internal fun ModelDialog(close: () -> Unit, start: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val state by TranslationPack.status.collectAsState()
    val picker = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) TranslationPack.obtain(ctx, uri)
    }
    var confirm by remember { mutableStateOf(false) }
    val ready = state.phase == Phase.READY
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.model_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(if (confirm) R.string.model_confirm else R.string.model_info))
                when (state.phase) {
                    Phase.READY -> if (!confirm) {
                        Text(stringResource(R.string.model_ready))
                        TextButton(onClick = { confirm = true }) { Text(stringResource(R.string.model_remove)) }
                    }
                    Phase.CHECKING -> Text(stringResource(R.string.model_checking))
                    Phase.TRANSFER -> {
                        Text(stringResource(R.string.model_transfer, (state.bytes * 100 / TranslationPack.BYTES).toInt()))
                        TextButton(onClick = TranslationPack::cancel) { Text(stringResource(R.string.model_cancel)) }
                    }
                    else -> {
                        when (state.phase) {
                            Phase.FAILED -> Text(stringResource(R.string.model_failed))
                            Phase.INVALID -> Text(stringResource(R.string.model_invalid))
                            Phase.NO_SPACE -> Text(stringResource(R.string.model_space))
                            else -> Unit
                        }
                        if (TranslationPack.downloadUrl.isNotEmpty()) {
                            Text(stringResource(R.string.model_privacy))
                            TextButton(onClick = { TranslationPack.obtain(ctx, null) }) { Text(stringResource(R.string.model_get)) }
                            TextButton(onClick = { TranslationPack.obtain(ctx, null, github = true) }) { Text(stringResource(R.string.model_github)) }
                        }
                        TextButton(modifier = Modifier.testTag("importModel"), onClick = { picker.launch(arrayOf("*/*")) }) {
                            Text(stringResource(R.string.model_import))
                        }
                    }
                }
                if (!confirm) {
                    BilingualPackControls(ready, fromChinese = false)
                    BilingualPackControls(ready, fromChinese = true)
                }
            }
        },
        confirmButton = {
            if (confirm) TextButton(onClick = { confirm = false; TranslationPack.remove() }) {
                Text(stringResource(R.string.model_remove))
            } else if (start != null) TextButton(onClick = { close(); start() }) {
                Text(stringResource(if (ready) R.string.model_start else R.string.model_basic))
            }
        },
        dismissButton = {
            TextButton(onClick = { if (confirm) confirm = false else close() }) {
                Text(stringResource(if (confirm) R.string.model_keep else R.string.model_close))
            }
        }
    )
}

@Composable
private fun BilingualPackControls(baseReady: Boolean, fromChinese: Boolean) {
    val ctx = LocalContext.current
    val state by (if (fromChinese) TranslationPack.chineseStatus else TranslationPack.englishStatus).collectAsState()
    val size = if (fromChinese) ChinesePack.BYTES else EnglishPack.BYTES
    if (!baseReady && state.phase == Phase.EMPTY) return
    val picker = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) TranslationPack.obtainPack(ctx, uri, fromChinese)
    }
    var confirm by remember(state.phase) { mutableStateOf(false) }
    Text(stringResource(when {
        fromChinese && confirm -> R.string.zh_pack_confirm
        fromChinese -> R.string.zh_pack_info
        confirm -> R.string.en_pack_confirm
        else -> R.string.en_pack_info
    }))
    when (state.phase) {
        Phase.READY -> {
            if (!confirm) Text(stringResource(if (baseReady) R.string.model_ready else R.string.en_pack_base))
            if (!confirm) PackCredits(fromChinese)
            TextButton(onClick = { if (confirm) TranslationPack.removePack(fromChinese) else confirm = true }) {
                Text(stringResource(if (fromChinese) R.string.zh_pack_remove else R.string.en_pack_remove))
            }
            if (confirm) TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.model_keep)) }
        }
        Phase.CHECKING -> Text(stringResource(R.string.model_checking))
        Phase.TRANSFER -> {
            Text(stringResource(R.string.model_transfer, (state.bytes * 100 / size).toInt()))
            TextButton(onClick = { TranslationPack.cancelPack(fromChinese) }) { Text(stringResource(R.string.model_cancel)) }
        }
        else -> {
            when (state.phase) {
                Phase.FAILED -> Text(stringResource(R.string.model_failed))
                Phase.INVALID -> Text(stringResource(if (fromChinese) R.string.zh_pack_invalid else R.string.en_pack_invalid))
                Phase.NO_SPACE -> Text(stringResource(R.string.en_pack_space))
                else -> Unit
            }
            if (baseReady) TextButton(
                modifier = Modifier.testTag(if (fromChinese) "importChinesePack" else "importEnglishPack"),
                onClick = { picker.launch(arrayOf("*/*")) },
            ) { Text(stringResource(if (fromChinese) R.string.zh_pack_import else R.string.en_pack_import)) }
        }
    }
}

@Composable
private fun PackCredits(fromChinese: Boolean) {
    var open by remember(fromChinese) { mutableStateOf(false) }
    val tag = if (fromChinese) "chinesePackCredits" else "englishPackCredits"
    TextButton(onClick = { open = !open }, modifier = Modifier.testTag(tag)) {
        Text(stringResource(if (open) R.string.zh_pack_hide_credits else R.string.zh_pack_credits))
    }
    if (!open) return
    val resources = LocalContext.current.resources
    val credits by produceState<String?>(initialValue = null, key1 = fromChinese) {
        value = withContext(Dispatchers.IO) {
            try {
                if (fromChinese) TranslationPack.chineseFile()?.let(ChinesePack::credits).orEmpty()
                else TranslationPack.englishFile()?.let { file ->
                    val attribution = resources.openRawResource(R.raw.opus_en_zh_attribution)
                        .bufferedReader().use { it.readText() }
                    EnglishPack.credits(file, attribution)
                }.orEmpty()
            } catch (_: java.io.IOException) {
                ""
            }
        }
    }
    Text(credits?.ifBlank { stringResource(R.string.zh_pack_credits_error) }
        ?: stringResource(R.string.model_checking))
}
