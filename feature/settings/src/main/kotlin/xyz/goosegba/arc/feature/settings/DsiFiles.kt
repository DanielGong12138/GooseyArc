// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.goosegba.arc.core.designsystem.SettingRow
import xyz.goosegba.arc.core.i18n.R

/** Developer-only, read-only system dump checks. A successful preflight never enables the DSi boot path. */
@Composable
internal fun DsiFiles() {
    val ctx = LocalContext.current
    val prefs = remember(ctx) { ctx.getSharedPreferences("dsi_preflight", Context.MODE_PRIVATE) }
    var verify by remember { mutableIntStateOf(0) }
    val selections = remember(ctx) { mutableStateMapOf<DsiDumpCheck.Slot, Int>() }
    var summary by remember { mutableIntStateOf(R.string.dsi_profile_check) }
    SettingRow(stringResource(R.string.dsi_files), stringResource(R.string.dsi_preflight))
    for (slot in DsiDumpCheck.Slot.values()) {
        var selected by remember { mutableStateOf<Uri?>(null) }
        var attempt by remember { mutableIntStateOf(0) }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                if (slot != DsiDumpCheck.Slot.CARTRIDGE) {
                    verify = 0
                    summary = R.string.dsi_profile_check
                }
                selections.remove(slot)
                selected = uri
                attempt++
            }
        }
        // A provider can change or regain access at the same URI. Recheck each selection.
        LaunchedEffect(attempt) {
            val pending = selected
            val status = withContext(Dispatchers.IO) {
                val uri = pending ?: prefs.getString(slot.name, null)?.let(Uri::parse)
                    ?: return@withContext R.string.dsi_select
                if (uri.scheme != "content") return@withContext R.string.dsi_invalid
                if (slot != DsiDumpCheck.Slot.CARTRIDGE &&
                    prefs.all.any { it.key != slot.name && it.value == uri.toString() }) return@withContext R.string.dsi_duplicate
                val resolver = ctx.contentResolver
                try {
                    val fd = resolver.openFileDescriptor(uri, "r") ?: return@withContext R.string.dsi_inaccessible
                    val result = inspectDsiSelection(slot, fd) ?: return@withContext R.string.dsi_inaccessible
                    when (result) {
                        DsiDumpCheck.Result.STRUCTURE -> {
                            if (pending != null) {
                                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            R.string.dsi_checked
                        }
                        DsiDumpCheck.Result.DS -> R.string.dsi_ds
                        DsiDumpCheck.Result.ENHANCED -> R.string.dsi_enhanced
                        DsiDumpCheck.Result.DSI_ONLY -> R.string.dsi_only
                        else -> R.string.dsi_invalid
                    }
                } catch (_: java.io.IOException) {
                    R.string.dsi_inaccessible
                } catch (_: RuntimeException) {
                    R.string.dsi_inaccessible
                }
            }
            // A cancelled, slower check must never overwrite a more recent choice.
            if (pending != null && status == R.string.dsi_checked) {
                prefs.edit().putString(slot.name, pending.toString()).apply()
            }
            selections[slot] = status
        }
        val label = when (slot) {
            DsiDumpCheck.Slot.ARM9 -> "ARM9 BIOS · 4 KiB"
            DsiDumpCheck.Slot.ARM7 -> "ARM7 BIOS · 16 KiB"
            DsiDumpCheck.Slot.ARM9I -> "ARM9i BIOS · 64 KiB"
            DsiDumpCheck.Slot.ARM7I -> "ARM7i BIOS · 64 KiB"
            DsiDumpCheck.Slot.FIRMWARE -> stringResource(R.string.dsi_firmware)
            DsiDumpCheck.Slot.NAND -> "NAND"
            DsiDumpCheck.Slot.CARTRIDGE -> stringResource(R.string.dsi_cartridge)
        }
        SettingRow(label, stringResource(selections[slot] ?: R.string.dsi_select), onClick = { picker.launch(arrayOf("*/*")) })
    }
    LaunchedEffect(verify) {
        if (verify > 0) {
            // An invalid replacement leaves the last saved URI intact. Do not validate that
            // older selection while a different one is shown on this screen.
            val issue = systemSlots.map { selections[it] ?: R.string.dsi_missing }
                .firstOrNull { it != R.string.dsi_checked }
            summary = when (issue) {
                null -> withContext(Dispatchers.IO) {
                    verifyDsiProfile(prefs.all) { ctx.contentResolver.openFileDescriptor(it, "r") }
                }
                R.string.dsi_select -> R.string.dsi_missing
                else -> issue
            }
        }
    }
    SettingRow(stringResource(R.string.dsi_profile), stringResource(summary), onClick = { verify++ })
}

private val systemSlots = DsiDumpCheck.Slot.values().filterNot { it == DsiDumpCheck.Slot.CARTRIDGE }

// A provider may return a pipe or a writable descriptor even when asked for "r".
// Reject it before reading, persisting a grant or replacing the last usable selection.
private fun readOnlyIdentity(fd: ParcelFileDescriptor): Pair<Long, Long>? {
    val stat = Os.fstat(fd.fileDescriptor)
    if (!OsConstants.S_ISREG(stat.st_mode) ||
        (Os.fcntlInt(fd.fileDescriptor, OsConstants.F_GETFL, 0) and OsConstants.O_ACCMODE) != OsConstants.O_RDONLY
    ) return null
    return stat.st_dev to stat.st_ino
}

internal fun inspectDsiSelection(slot: DsiDumpCheck.Slot, fd: ParcelFileDescriptor): DsiDumpCheck.Result? =
    ParcelFileDescriptor.AutoCloseInputStream(fd).use { stream ->
        try {
            if (readOnlyIdentity(fd) == null) null else DsiDumpCheck.inspect(slot, stream.channel)
        } catch (_: android.system.ErrnoException) {
            null
        }
    }

/** Reopen all six saved files together, retaining the descriptors until comparison is complete. */
internal fun verifyDsiProfile(saved: Map<String, *>, open: (Uri) -> ParcelFileDescriptor?): Int {
    val refs = systemSlots.map { Uri.parse(saved[it.name] as? String ?: return R.string.dsi_missing) }
    if (refs.toSet().size != refs.size) return R.string.dsi_duplicate
    val handles = mutableListOf<ParcelFileDescriptor.AutoCloseInputStream>()
    val files = mutableSetOf<Pair<Long, Long>>()
    try {
        for ((i, slot) in systemSlots.withIndex()) {
            val uri = refs[i]
            if (uri.scheme != "content") return R.string.dsi_invalid
            val pfd = open(uri) ?: return R.string.dsi_inaccessible
            val stream = ParcelFileDescriptor.AutoCloseInputStream(pfd)
            handles.add(stream)
            val identity = readOnlyIdentity(pfd) ?: return R.string.dsi_inaccessible
            if (!files.add(identity)) return R.string.dsi_duplicate
            if (DsiDumpCheck.inspect(slot, stream.channel) != DsiDumpCheck.Result.STRUCTURE)
                return R.string.dsi_invalid
        }
        val arm9i = handles[systemSlots.indexOf(DsiDumpCheck.Slot.ARM9I)].channel
        val arm7i = handles[systemSlots.indexOf(DsiDumpCheck.Slot.ARM7I)].channel
        if (DsiDumpCheck.sameBios(arm9i, arm7i)) return R.string.dsi_duplicate
        return R.string.dsi_profile_ready
    } catch (_: java.io.IOException) {
        return R.string.dsi_inaccessible
    } catch (_: android.system.ErrnoException) {
        return R.string.dsi_inaccessible
    } catch (_: RuntimeException) {
        return R.string.dsi_inaccessible
    } finally {
        handles.forEach { runCatching { it.close() } }
    }
}
