// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.gamedata

import xyz.goosegba.arc.core.model.Platform
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException

/**
 * What a stored emulator snapshot is. Only [SAVE_STATE] and [RESUME] use [StateContainer]; the
 * others are listed so every piece of per-game data has one name (batch 4 §6).
 */
enum class SaveKind {
    /** In-game battery save written by the game itself (raw chip image, `.sav`). */
    GAME_SAV,
    /** User save state in a slot (quick save = slot 0, slots 1–9). */
    SAVE_STATE,
    /** "Continue" point written when leaving the game. */
    RESUME,
    /** Historic copy of the SAV (multi-generation backup). */
    BACKUP,
    /** In-memory rewind snapshots; never written to disk. */
    REWIND,
}

/** Which core produced a snapshot. A snapshot is only ever loaded by exactly the same core and version. */
data class CoreStamp(val id: String, val name: String, val version: String, val abi: Int, val isTestCore: Boolean)

/** Header of a stored snapshot (format GooseyArc development state, version 1). */
data class StateHeader(
    val formatVersion: Int,
    val kind: SaveKind,
    val contentId: String,
    val gameTitle: String,
    val platform: Platform,
    val core: CoreStamp,
    val slot: Int,
    val createdAt: Long,
    val updatedAt: Long,
    val stateLength: Int,
    val stateSha256: String,
    val thumbMime: String,
    /**
     * Stable id of this snapshot (E2-C/E2-D): vault locks, names, tags and notes belong to it, never to the slot number.
     * Empty in snapshots written before E2: [stableId] then derives one from the snapshot checksum.
     */
    val saveId: String = "",
) {
    val stableId: String get() = saveId.ifEmpty { "h-" + stateSha256.take(24) }
}

data class StateFile(val header: StateHeader, val state: ByteArray, val thumbnail: ByteArray)

enum class StateProblem {
    /** Not a GooseyArc state file at all (wrong magic). */
    NOT_A_STATE,
    /** Newer or unknown format version. */
    UNSUPPORTED_FORMAT,
    /** Cut short. */
    TRUNCATED,
    /** Checksum over the file, or over the snapshot, does not match ("快照校验失败"). */
    CHECKSUM,
    /** Larger than the 48 MB limit (SAVE_SPEC §5.3). */
    TOO_LARGE,
    /** Header fields missing or unreadable. */
    BAD_HEADER,
}

sealed interface StateDecode {
    data class Ok(val file: StateFile) : StateDecode
    data class Invalid(val problem: StateProblem) : StateDecode
}

/** Can this snapshot be loaded into the running game / core? (batch 4 §6: never assume cross-core compatibility.) */
sealed interface StateCompat {
    data object Ok : StateCompat
    /** Belongs to another game ("这个存档属于'X'，不能导入到 Y"). */
    data class OtherGame(val title: String) : StateCompat
    /** Made by a different core (also: MockCore test state vs a real core, either way). */
    data class OtherCore(val coreName: String) : StateCompat
    /** Same core, different version: not loaded ("核心无法读取此快照"). */
    data class OtherCoreVersion(val version: String) : StateCompat
    /** Recorded for another platform than the running game (e.g. GB vs GBC): never loaded. */
    data class OtherPlatform(val platform: Platform) : StateCompat
}

/**
 * Binary container: magic "GASTDEV1" · u32 header length · header (key=value UTF-8) · u32 snapshot
 * length · snapshot · u32 thumbnail length · thumbnail · SHA-256 over everything before it.
 *
 * D-133 round 2: snapshots of at least [COMPRESS_FROM] bytes (NDS, about 19 MB per state) are stored deflated
 * (header `stateCodec=deflate`, `formatVersion=2`; `stateLength` / `stateSha256` still describe the snapshot itself, so
 * the check after inflating is the same). Smaller snapshots (GB / GBC / GBA) are written exactly as before (version 1),
 * so files of those platforms stay readable by older builds; an older build reports a version-2 file as an
 * unsupported format instead of loading it.
 *
 * This is the project's own internal development format (Q-F03: the released extension and format
 * are still open). It carries no key and claims no compatibility with any older product's files.
 */
object StateContainer {
    const val MAGIC = "GASTDEV1"
    const val FORMAT_VERSION = 1
    /** Highest version [decode] reads: 2 = deflated snapshot. */
    const val READ_VERSION = 2
    /** Snapshots from this size on are stored deflated (D-133 round 2). */
    const val COMPRESS_FROM = 1 shl 20
    const val CODEC_DEFLATE = "deflate"

    /** Deflates [state] (fastest level: a 19 MB NDS state is mostly zero pages and repeated tables). */
    fun deflate(state: ByteArray): ByteArray {
        val d = java.util.zip.Deflater(java.util.zip.Deflater.BEST_SPEED)
        try {
            d.setInput(state); d.finish()
            val out = ByteArrayOutputStream(maxOf(64, state.size / 4))
            val buf = ByteArray(256 * 1024)
            while (!d.finished()) { val n = d.deflate(buf); out.write(buf, 0, n) }
            return out.toByteArray()
        } finally { d.end() }
    }

    /** Inflates exactly [length] bytes; null when the data is damaged or of another length. */
    fun inflate(data: ByteArray, length: Int): ByteArray? {
        if (length < 0 || length > MAX_UNPACKED) return null
        val inf = java.util.zip.Inflater()
        try {
            inf.setInput(data)
            val out = ByteArray(length)
            var at = 0
            while (at < length) {
                val n = inf.inflate(out, at, length - at)
                if (n == 0 && (inf.finished() || inf.needsInput() || inf.needsDictionary())) break
                at += n
            }
            if (at != length) return null
            // the stream must end exactly here: more data means another length (never cut it off silently)
            if (!inf.finished() && inf.inflate(ByteArray(1)) != 0) return null
            return if (inf.finished()) out else null
        } catch (e: java.util.zip.DataFormatException) {
            return null
        } finally { inf.end() }
    }

    /**
     * Space to reserve for one slot of a game whose snapshot is [state] (SAVE_SPEC §7): the raw size for snapshots that
     * are stored as they are; for deflated ones twice the deflated size of this snapshot (room for a game whose memory
     * fills up later), never more than the raw size.
     */
    fun reserveSizeFor(state: ByteArray): Int =
        if (state.size < COMPRESS_FROM) state.size else minOf(state.size.toLong(), 2L * deflate(state).size + 64 * 1024).toInt()

    /** Upper bound for an inflated snapshot (a melonDS DS state is about 19.2 MB). */
    const val MAX_UNPACKED = 64 * 1024 * 1024
    /** Internal development extension until Q-F03 is decided. */
    const val EXTENSION = "gadevstate"
    const val MAX_BYTES = 48L * 1024 * 1024

    fun encode(f: StateFile): ByteArray {
        val h = f.header
        val packed = if (f.state.size >= COMPRESS_FROM) deflate(f.state) else null
        val header = KeyValue.encode(
            linkedMapOf(
                "format" to "GooseyArc development state",
                "formatVersion" to (if (packed != null) 2 else h.formatVersion).toString(),
                "kind" to h.kind.name,
                "contentId" to h.contentId,
                "gameTitle" to h.gameTitle,
                "platform" to h.platform.name,
                "coreId" to h.core.id,
                "coreName" to h.core.name,
                "coreVersion" to h.core.version,
                "coreAbi" to h.core.abi.toString(),
                "testCore" to h.core.isTestCore.toString(),
                "slot" to h.slot.toString(),
                "createdAt" to h.createdAt.toString(),
                "updatedAt" to h.updatedAt.toString(),
                "stateLength" to f.state.size.toString(),
                "stateSha256" to sha256(f.state),
                "thumbMime" to h.thumbMime,
            ).also {
                if (h.saveId.isNotEmpty()) it["saveId"] = h.saveId
                if (packed != null) { it["stateCodec"] = CODEC_DEFLATE; it["storedLength"] = packed.size.toString() }
            },
        )
        val body = ByteArrayOutputStream()
        DataOutputStream(body).use { o ->
            o.write(MAGIC.toByteArray(Charsets.US_ASCII))
            o.writeInt(header.size); o.write(header)
            val stored = packed ?: f.state
            o.writeInt(stored.size); o.write(stored)
            o.writeInt(f.thumbnail.size); o.write(f.thumbnail)
        }
        val bytes = body.toByteArray()
        return bytes + java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
    }

    fun decode(bytes: ByteArray): StateDecode {
        if (bytes.size > MAX_BYTES) return StateDecode.Invalid(StateProblem.TOO_LARGE)
        if (bytes.size < MAGIC.length || String(bytes, 0, MAGIC.length, Charsets.US_ASCII) != MAGIC) {
            return StateDecode.Invalid(if (bytes.size >= 4 && String(bytes, 0, 4, Charsets.US_ASCII) == "GAST") StateProblem.UNSUPPORTED_FORMAT else StateProblem.NOT_A_STATE)
        }
        if (bytes.size < MAGIC.length + 32 + 12) return StateDecode.Invalid(StateProblem.TRUNCATED)
        val body = bytes.copyOf(bytes.size - 32)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(body)
        if (!digest.contentEquals(bytes.copyOfRange(bytes.size - 32, bytes.size))) return StateDecode.Invalid(StateProblem.CHECKSUM)
        return try {
            val i = DataInputStream(body.inputStream())
            i.skipBytes(MAGIC.length)
            val headerBytes = ByteArray(i.readInt().also { if (it < 0 || it > body.size) throw EOFException() }).also { i.readFully(it) }
            val stored = ByteArray(i.readInt().also { if (it < 0 || it > body.size) throw EOFException() }).also { i.readFully(it) }
            val thumb = ByteArray(i.readInt().also { if (it < 0 || it > body.size) throw EOFException() }).also { i.readFully(it) }
            val m = KeyValue.decode(headerBytes)
            val version = m["formatVersion"]?.toIntOrNull() ?: return StateDecode.Invalid(StateProblem.BAD_HEADER)
            if (version > READ_VERSION) return StateDecode.Invalid(StateProblem.UNSUPPORTED_FORMAT)
            val state = when (m["stateCodec"]) {
                null -> stored
                CODEC_DEFLATE -> {
                    if (m["storedLength"]?.toIntOrNull() != stored.size) return StateDecode.Invalid(StateProblem.CHECKSUM)
                    val n = m["stateLength"]?.toIntOrNull() ?: return StateDecode.Invalid(StateProblem.BAD_HEADER)
                    if (n > MAX_UNPACKED) return StateDecode.Invalid(StateProblem.TOO_LARGE)
                    inflate(stored, n) ?: return StateDecode.Invalid(StateProblem.CHECKSUM)
                }
                else -> return StateDecode.Invalid(StateProblem.UNSUPPORTED_FORMAT)
            }
            if (m["stateSha256"] != sha256(state) || m["stateLength"]?.toIntOrNull() != state.size) return StateDecode.Invalid(StateProblem.CHECKSUM)
            val header = StateHeader(
                formatVersion = version,
                kind = SaveKind.valueOf(m.getValue("kind")),
                contentId = m.getValue("contentId"),
                gameTitle = m["gameTitle"] ?: "",
                platform = Platform.valueOf(m.getValue("platform")),
                core = CoreStamp(m.getValue("coreId"), m["coreName"] ?: "", m.getValue("coreVersion"), m["coreAbi"]?.toIntOrNull() ?: 0, m["testCore"] == "true"),
                slot = m.getValue("slot").toInt(),
                createdAt = m.getValue("createdAt").toLong(),
                updatedAt = m.getValue("updatedAt").toLong(),
                stateLength = state.size,
                stateSha256 = m.getValue("stateSha256"),
                thumbMime = m["thumbMime"] ?: "",
                saveId = m["saveId"]?.takeIf { VaultStore.ID.matches(it) } ?: "",
            )
            StateDecode.Ok(StateFile(header, state, thumb))
        } catch (e: EOFException) {
            StateDecode.Invalid(StateProblem.TRUNCATED)
        } catch (e: NoSuchElementException) {
            StateDecode.Invalid(StateProblem.BAD_HEADER)
        } catch (e: IllegalArgumentException) {
            StateDecode.Invalid(StateProblem.BAD_HEADER)
        }
    }

    /** Game first, then platform, then exact core id, then exact core version (batch 4 §6). */
    fun compat(h: StateHeader, contentId: String, core: CoreStamp, platform: Platform? = null): StateCompat = when {
        h.contentId != contentId -> StateCompat.OtherGame(h.gameTitle)
        platform != null && h.platform.filterGroup != platform.filterGroup -> StateCompat.OtherPlatform(h.platform)
        h.core.id != core.id || h.core.isTestCore != core.isTestCore -> StateCompat.OtherCore(h.core.name.ifEmpty { h.core.id })
        h.core.version != core.version || h.core.abi != core.abi -> StateCompat.OtherCoreVersion(h.core.version)
        else -> StateCompat.Ok
    }
}
