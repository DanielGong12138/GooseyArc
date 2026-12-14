// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * E0-S sync hook (UNIFIED_STORAGE §11: "只加同步钩子，不改写入逻辑"): told AFTER a file was committed by
 * [AtomicFiles.move] or removed by a store, so the unified storage can queue the public copy. The listener must
 * be quick and must not throw into the write path (errors are swallowed); it never changes how files are written.
 */
object DataEvents {
    @Volatile var listener: ((java.io.File) -> Unit)? = null

    fun changed(f: java.io.File) {
        val l = listener ?: return
        try { l(f) } catch (_: Throwable) { }
    }
}

/** Points where a write can be made to fail in tests (SAVE_SPEC §2.2, §6.2 ③, §7). */
enum class WriteStep { WRITE, SYNC, VERIFY, RENAME }

/**
 * Test hook: throws at a chosen step to simulate a full disk, an I/O error or the process dying
 * half-way. Production code uses [FaultInjector.None].
 */
fun interface FaultInjector {
    fun before(step: WriteStep, target: File)

    companion object {
        val None = FaultInjector { _, _ -> }
    }
}

/** Storage full (ENOSPC) — kept apart from other I/O errors because the messages differ (SAVE_SPEC §2.2). */
class NoSpaceException(message: String = "no space left on device") : IOException(message)

/** Process "killed" at a step: the operation stops without any clean-up, exactly like a real crash. */
class SimulatedCrash(step: WriteStep) : RuntimeException("simulated crash before $step")

fun isNoSpace(e: Throwable): Boolean {
    var t: Throwable? = e
    while (t != null) {
        if (t is NoSpaceException) return true
        val m = t.message ?: ""
        if ("ENOSPC" in m || "No space left" in m) return true
        t = t.cause
    }
    return false
}

fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/**
 * Crash-safe file replacement: temp file in the same directory → fsync → read back and compare →
 * atomic rename over the target. At any moment the target is either the old or the new complete
 * file, never half of one. Temp files start with [TEMP_PREFIX]; a crash can only leave those behind,
 * and [cleanTemps] removes them at the start of the next operation (never while one is writing —
 * callers hold the store lock, SAVE_SPEC §6.2 ⑨).
 */
object AtomicFiles {
    const val TEMP_PREFIX = ".tmp-"

    fun tempFor(target: File): File = File(target.parentFile, "$TEMP_PREFIX${target.name}-${System.nanoTime()}")

    /**
     * Writes [bytes] to [target]. When [previous] is given, an existing target is first copied there
     * (the "last good copy" of save states, SAVE_SPEC §5.3). On failure the temp file is removed and
     * the target is untouched; the exception is rethrown.
     */
    fun write(target: File, bytes: ByteArray, faults: FaultInjector = FaultInjector.None, previous: File? = null) {
        target.parentFile?.mkdirs()
        val tmp = tempFor(target)
        try {
            writeSynced(tmp, bytes, faults, target)
            faults.before(WriteStep.VERIFY, target)
            if (!tmp.readBytes().contentEquals(bytes)) throw IOException("verification failed for ${target.name}")
            // Keep the main file readable even if the final replacement fails after rotation.
            if (previous != null && target.exists()) copy(target, previous, faults)
            faults.before(WriteStep.RENAME, target)
            move(tmp, target)
        } catch (e: SimulatedCrash) {
            throw e // a crash leaves the temp file behind on purpose
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
    }

    /** Copies [source] to [target] the same way (used for backups and restores). */
    fun copy(source: File, target: File, faults: FaultInjector = FaultInjector.None) = write(target, source.readBytes(), faults)

    fun writeSynced(file: File, bytes: ByteArray, faults: FaultInjector, target: File = file) {
        faults.before(WriteStep.WRITE, target)
        FileOutputStream(file).use { out ->
            out.write(bytes)
            out.flush()
            faults.before(WriteStep.SYNC, target)
            out.fd.sync()
        }
    }

    fun move(from: File, to: File) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        DataEvents.changed(to)
    }

    /** Removes temp files left by an interrupted operation. Returns how many were removed. */
    fun cleanTemps(dir: File): Int {
        val leftovers = dir.listFiles { f -> f.isFile && f.name.startsWith(TEMP_PREFIX) } ?: return 0
        return leftovers.count { it.delete() }
    }
}

/** Minimal "key=value" text records (no external JSON library in a JVM module). */
object KeyValue {
    fun encode(map: Map<String, String>): ByteArray = map.entries.joinToString("\n") { (k, v) -> "$k=${escape(v)}" }.toByteArray(Charsets.UTF_8)

    fun decode(bytes: ByteArray): Map<String, String> = bytes.toString(Charsets.UTF_8).lineSequence()
        .filter { '=' in it }
        .associate { line -> line.substringBefore('=') to unescape(line.substringAfter('=')) }

    private fun escape(v: String) = v.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r")
    private fun unescape(v: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < v.length) {
            val c = v[i]
            if (c == '\\' && i + 1 < v.length) {
                sb.append(when (v[i + 1]) { 'n' -> '\n'; 'r' -> '\r'; else -> v[i + 1] }); i += 2
            } else { sb.append(c); i++ }
        }
        return sb.toString()
    }
}
