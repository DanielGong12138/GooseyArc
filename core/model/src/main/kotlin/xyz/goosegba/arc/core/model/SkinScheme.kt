// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/*
 * X-STUDIO-06: GooseyArc skin scheme, a versioned plain-text description of a player's skin (material and its
 * parameters, stickers and their layers), and the ".gaskin" pack: a zip holding exactly one scheme.txt and the sticker
 * PNGs it names, with a SHA-256 for each file. Packs are data only: nothing in them is ever run, loaded as code or
 * installed as a shader; unknown lines, unknown files, paths, oversized or malformed content make the import fail
 * as a whole (nothing half-imported). Other apps' skin packs are not a supported format.
 */

/** Body material (STUDIO-4 / STUDIO-5); NONE = the normal GooseyArc body. */
enum class SkinMaterial(val id: String) { NONE("none"), HOLO("holo"), CRYSTAL("crystal") }

/** Place of a body sticker in one screen direction: fractions of the whole machine area, size factor, degrees. */
data class StickerPose(val x: Float, val y: Float, val scale: Float, val rotation: Float)

/** Where a sticker sits: on a key ([target] = the key / custom key id) or on the body ([target] = "body"). */
data class StickerLayer(
    val id: String,
    val file: String,
    val target: String = BODY,
    val x: Float = 0.5f,          // body: fraction of the pad area; key: offset in key sizes (0.5 = centre)
    val y: Float = 0.5f,
    val scale: Float = 1f,
    val rotation: Float = 0f,     // degrees
    val alpha: Float = 1f,
    val hidden: Boolean = false,
    val locked: Boolean = false,
    val keepLabel: Boolean = true, // key stickers: the key's own letter stays on top
    /**
     * D-124 STUDIO-GAP-PORTRAIT: body stickers only, the place in portrait. Null = portrait follows [x] / [y] / [scale] /
     * [rotation] (the landscape place), exactly as every scheme did before; set only when the player places it in the
     * portrait preview or copies a direction. Key stickers never have one (they follow their key).
     */
    val portrait: StickerPose? = null,
) {
    /** The place used in this direction (portrait without its own place = the landscape place). */
    fun pose(portraitView: Boolean): StickerPose = if (portraitView) portrait ?: StickerPose(x, y, scale, rotation) else StickerPose(x, y, scale, rotation)

    /** This layer with [p] as its place in that direction; the other direction is left as it is. */
    fun withPose(portraitView: Boolean, p: StickerPose): StickerLayer =
        if (portraitView) copy(portrait = p) else copy(x = p.x, y = p.y, scale = p.scale, rotation = p.rotation, portrait = portrait ?: StickerPose(x, y, scale, rotation).takeIf { target == BODY && it != p })

    companion object { const val BODY = "body" }
}

data class SkinScheme(
    val name: String = "",
    val material: SkinMaterial = SkinMaterial.NONE,
    val params: Map<String, Float> = emptyMap(),
    val layers: List<StickerLayer> = emptyList(), // bottom first
) {
    fun toText(): String = buildString {
        // a scheme without portrait places stays version 1, readable by earlier builds exactly as before
        append("GASKIN ").append(if (layers.any { it.portrait != null }) VERSION else 1).append('\n')
        append("name\t").append(esc(name)).append('\n')
        append("material\t").append(material.id).append('\n')
        for ((k, v) in params.toSortedMap()) append("param\t").append(k).append('\t').append(v).append('\n')
        for (l in layers) {
            append("layer\t").append(l.id).append('\t').append(l.file).append('\t').append(l.target).append('\t')
                .append(l.x).append('\t').append(l.y).append('\t').append(l.scale).append('\t').append(l.rotation).append('\t').append(l.alpha).append('\t')
                .append(if (l.hidden) 'h' else '-').append(if (l.locked) 'l' else '-').append(if (l.keepLabel) 'k' else '-').append('\n')
        }
        for (l in layers) l.portrait?.let { p ->
            append("portrait\t").append(l.id).append('\t').append(p.x).append('\t').append(p.y).append('\t').append(p.scale).append('\t').append(p.rotation).append('\n')
        }
    }

    class Invalid(val reason: String) : Exception(reason)

    companion object {
        /** 2 = "portrait" lines (D-124); version 1 files are read unchanged. */
        const val VERSION = 2
        const val MAX_LAYERS = 32
        const val MAX_PARAMS = 32
        const val MAX_NAME = 40
        const val MAX_TEXT = 64 * 1024
        private val ID = Regex("[A-Za-z0-9_-]{1,32}")
        val FILE = Regex("[a-z0-9_-]{1,40}\\.png")
        private val PARAM = Regex("[a-z][a-zA-Z0-9]{0,23}")

        private fun esc(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")
        private fun unesc(s: String): String { val b = StringBuilder(); var i = 0
            while (i < s.length) { val c = s[i]; if (c == '\\' && i + 1 < s.length) { b.append(when (s[i + 1]) { 't' -> '\t'; 'n' -> '\n'; else -> s[i + 1] }); i += 2 } else { b.append(c); i++ } }
            return b.toString() }

        /** Strict reader: any unknown line, field or value out of range → [Invalid]. Never a half-read scheme. */
        fun parse(text: String): SkinScheme {
            if (text.length > MAX_TEXT) throw Invalid("too_long")
            val lines = text.replace("\r\n", "\n").split('\n').filter { it.isNotEmpty() }
            val head = lines.firstOrNull() ?: throw Invalid("empty")
            val v = head.removePrefix("GASKIN ").toIntOrNull() ?: throw Invalid("not_a_skin")
            if (v > VERSION) throw Invalid("newer_version")
            if (v < 1) throw Invalid("bad_version")
            var name = ""; var material = SkinMaterial.NONE
            val params = LinkedHashMap<String, Float>(); val layers = ArrayList<StickerLayer>()
            fun num(s: String, lo: Float, hi: Float): Float = s.toFloatOrNull()?.takeIf { it.isFinite() && it in lo..hi } ?: throw Invalid("bad_number")
            for (line in lines.drop(1)) {
                val f = line.split('\t')
                when (f[0]) {
                    "name" -> { if (f.size != 2) throw Invalid("bad_name"); name = unesc(f[1]).take(MAX_NAME) }
                    "material" -> { if (f.size != 2) throw Invalid("bad_material"); material = SkinMaterial.entries.firstOrNull { it.id == f[1] } ?: throw Invalid("unknown_material") }
                    "param" -> {
                        if (f.size != 3 || !PARAM.matches(f[1])) throw Invalid("bad_param")
                        params[f[1]] = num(f[2], -1000f, 1000f)
                        if (params.size > MAX_PARAMS) throw Invalid("too_many_params")
                    }
                    "layer" -> {
                        if (f.size != 10 || !ID.matches(f[1]) || !FILE.matches(f[2]) || !(f[3] == StickerLayer.BODY || ID.matches(f[3]))) throw Invalid("bad_layer")
                        val flags = f[9]; if (flags.length != 3 || flags.any { it !in "hlk-" }) throw Invalid("bad_layer")
                        layers += StickerLayer(f[1], f[2], f[3], num(f[4], -2f, 3f), num(f[5], -2f, 3f), num(f[6], 0.05f, 8f), num(f[7], -360f, 360f), num(f[8], 0f, 1f),
                            flags[0] == 'h', flags[1] == 'l', flags[2] == 'k')
                        if (layers.size > MAX_LAYERS) throw Invalid("too_many_layers")
                    }
                    "portrait" -> {
                        if (v < 2 || f.size != 6) throw Invalid("bad_portrait")
                        val i = layers.indexOfFirst { it.id == f[1] }
                        if (i < 0 || layers[i].target != StickerLayer.BODY || layers[i].portrait != null) throw Invalid("bad_portrait")
                        layers[i] = layers[i].copy(portrait = StickerPose(num(f[2], -2f, 3f), num(f[3], -2f, 3f), num(f[4], 0.05f, 8f), num(f[5], -360f, 360f)))
                    }
                    else -> throw Invalid("unknown_field")
                }
            }
            if (layers.map { it.id }.toSet().size != layers.size) throw Invalid("duplicate_layer")
            return SkinScheme(name, material, params, layers)
        }
    }
}

/**
 * ".gaskin" packs: write and strictly read. Limits are checked against the bytes actually read (never the sizes the
 * zip claims), so a zip bomb stops at the limit; nested paths, "..", directories, duplicates, files the scheme does not
 * name, non-PNG data, images over [MAX_SIDE] and hash mismatches all reject the pack.
 */
object SkinPack {
    const val SCHEME = "scheme.txt"
    const val SUMS = "sha256.txt"
    const val MAX_ENTRIES = SkinScheme.MAX_LAYERS + 2
    const val MAX_FILE = 4L * 1024 * 1024
    const val MAX_TOTAL = 24L * 1024 * 1024
    const val MAX_SIDE = 2048
    const val MAX_RATIO = 200 // uncompressed / compressed, per entry

    class Rejected(val reason: String) : Exception(reason)

    data class Pack(val scheme: SkinScheme, val files: Map<String, ByteArray>)

    fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** Writes the scheme, the images it names and their hashes. Images must be PNG. */
    fun write(scheme: SkinScheme, files: Map<String, ByteArray>, out: OutputStream) {
        val used = scheme.layers.map { it.file }.toSet()
        require(used.all { it in files }) { "missing image" }
        ZipOutputStream(out).use { z ->
            val text = scheme.toText().toByteArray()
            val sums = StringBuilder().append(SCHEME).append('\t').append(sha256(text)).append('\n')
            z.putNextEntry(ZipEntry(SCHEME)); z.write(text); z.closeEntry()
            for (name in used.sorted()) {
                val b = files.getValue(name); require(pngSize(b) != null) { "not png: $name" }
                z.putNextEntry(ZipEntry(name)); z.write(b); z.closeEntry()
                sums.append(name).append('\t').append(sha256(b)).append('\n')
            }
            z.putNextEntry(ZipEntry(SUMS)); z.write(sums.toString().toByteArray()); z.closeEntry()
        }
    }

    /** Reads a pack; [compressedSize] = the pack file's size (for the ratio check). Throws [Rejected] with a reason id. */
    fun read(input: InputStream, compressedSize: Long): Pack {
        if (compressedSize <= 0 || compressedSize > MAX_TOTAL) throw Rejected("pack_size")
        val got = LinkedHashMap<String, ByteArray>()
        var total = 0L
        try {
            ZipInputStream(input).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val n = e.name
                    if (e.isDirectory || n.contains('/') || n.contains('\\') || n.contains("..") || n.startsWith(".")) throw Rejected("bad_path")
                    if (n != SCHEME && n != SUMS && !SkinScheme.FILE.matches(n)) throw Rejected("bad_name")
                    if (n in got) throw Rejected("duplicate")
                    if (got.size >= MAX_ENTRIES) throw Rejected("too_many_files")
                    val bytes = readLimited(z, minOf(MAX_FILE, MAX_TOTAL - total))
                    total += bytes.size
                    if (e.compressedSize > 0 && bytes.size / e.compressedSize.toDouble() > MAX_RATIO) throw Rejected("ratio")
                    got[n] = bytes
                }
            }
        } catch (x: Rejected) { throw x } catch (x: Exception) { throw Rejected("corrupt") }
        if (total.toDouble() / compressedSize > MAX_RATIO) throw Rejected("ratio")
        val text = got[SCHEME] ?: throw Rejected("no_scheme")
        val sums = got[SUMS]?.toString(Charsets.UTF_8) ?: throw Rejected("no_sums")
        val declared = sums.split('\n').filter { it.isNotEmpty() }.associate { l -> l.split('\t').let { if (it.size != 2) throw Rejected("bad_sums"); it[0] to it[1] } }
        val scheme = try { SkinScheme.parse(text.toString(Charsets.UTF_8)) } catch (x: SkinScheme.Invalid) { throw Rejected("scheme_" + x.reason) }
        val needed = scheme.layers.map { it.file }.toSet()
        val images = got.filterKeys { it != SCHEME && it != SUMS }
        if (images.keys != needed) throw Rejected(if (images.keys.containsAll(needed)) "extra_file" else "missing_file")
        if (declared.keys != images.keys + SCHEME) throw Rejected("bad_sums")
        for ((n, b) in images + (SCHEME to text)) if (declared[n] != sha256(b)) throw Rejected("hash")
        for ((_, b) in images) { val (w, h) = pngSize(b) ?: throw Rejected("not_png"); if (w < 1 || h < 1 || w > MAX_SIDE || h > MAX_SIDE) throw Rejected("image_size") }
        return Pack(scheme, images)
    }

    private fun readLimited(i: InputStream, limit: Long): ByteArray {
        val out = ByteArrayOutputStream(); val buf = ByteArray(16 * 1024)
        while (true) {
            val r = i.read(buf); if (r < 0) break
            out.write(buf, 0, r)
            if (out.size() > limit) throw Rejected(if (limit < MAX_FILE) "too_large_total" else "too_large_file")
        }
        return out.toByteArray()
    }

    /** Width and height from a PNG header (signature + IHDR), or null when it is not a PNG. */
    fun pngSize(b: ByteArray): Pair<Int, Int>? {
        val sig = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A)
        if (b.size < 24 || !b.copyOfRange(0, 8).contentEquals(sig)) return null
        if (String(b, 12, 4, Charsets.US_ASCII) != "IHDR") return null
        fun be(o: Int) = ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)
        return be(16) to be(20)
    }
}
