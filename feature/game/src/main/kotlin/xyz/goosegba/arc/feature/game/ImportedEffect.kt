// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.io.StringReader
import java.util.WeakHashMap
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import kotlin.math.roundToInt

/** Only local data selected through the document picker. No packaged third-party effects. */
class ImportedEffect internal constructor(
    val id: String,
    internal val lut: ImportedLut? = null,
    internal val shader: ShaderPass? = null,
) {
    @Volatile private var revoked = false

    internal fun forFrame(): ImportedEffect? = if (revoked) null else this

    // FilterImports serializes load/remove. A recording can outlive several
    // display reloads, so revoke every live copy without retaining their data.
    internal class Loaded {
        private val copies = WeakHashMap<ImportedEffect, Unit>()

        fun track(effect: ImportedEffect) { copies[effect] = Unit }

        fun revoke(id: String) {
            for (effect in copies.keys) if (effect.id == id) effect.revoked = true
        }
    }
}

internal data class ShaderPass(
    val vertex: String?, val fragment: String, val linear: Boolean,
    val scale: Float = 1f, val history: Int = 0,
) {
    init { require(history in 0..MAX_HISTORY) }
    companion object {
        const val MAX_HISTORY = 7
        const val MAX_ZOOM = 3f
    }

    // A number of old packs request up to 40x. Keep both live and still passes
    // bounded by our GPU budget and the size of the physical screen being sampled.
    fun zoom(factor: Float): Float = minOf(scale, factor.coerceIn(1f, MAX_ZOOM))

    fun previewScale(factors: Map<Int, Float>): Int =
        kotlin.math.ceil(zoom(factors.values.maxOrNull() ?: 2f)).toInt()

    // Shared by both NDS screens, screenshots and recording. Never pass wall time to a shader.
    val startNanos = System.nanoTime()
    fun elapsedSeconds(nowNanos: Long): Float = (nowNanos - startNanos).coerceAtLeast(0L) / 1_000_000_000f
}

/** Single-pass XML shader format. DTDs, includes, multipass dependencies and
 * dynamically unbounded programs are outside the local import format. */
internal object FilterFormat {
    const val DATA_LIMIT = 2 * 1024 * 1024
    const val SHADER_LIMIT = 32 * 1024
    val extensions = setOf("cube", "gpl", "shader")
    private val directives = setOf("version", "define", "ifdef", "ifndef", "if", "else", "elif", "endif", "undef")
    private val forbidden = Regex("""\b(while|for|do|discard|imageStore|atomic\w+)\b|\\[\r\n]|##""")
    private val historyName = Regex("""\bhistoryTexture\b""")
    private val historyDeclaration = Regex(
        """\buniform\s+(?:(?:lowp|mediump|highp)\s+)?sampler2D\s+historyTexture\s*\[\s*(\d)\s*]\s*;"""
    )
    private val historyLookup = Regex("""\bhistoryTexture\s*\[\s*(\d)\s*]""")
    private val comments = Regex("""(?s)/\*.*?\*/|//[^\r\n]*""")
    private val spaces = Regex("""\s+""")

    fun parse(id: String, ext: String, bytes: ByteArray): ImportedEffect {
        require(ext in extensions && bytes.size in 1..if (ext == "shader") SHADER_LIMIT else DATA_LIMIT)
        val text = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
        require('\u0000' !in text)
        return when (ext) {
            "shader" -> ImportedEffect(id, shader = shader(text))
            "gpl" -> ImportedEffect(id, lut = palette(text))
            else -> ImportedEffect(id, lut = cube(text))
        }
    }

    private fun checkSource(s: String, history: Int = 0): String {
        val clean = comments.replace(s, " ")
        require(clean.contains(Regex("""\bvoid\s+main\s*\(""")) && !forbidden.containsMatchIn(clean))
        require(clean.count { it == '#' } <= 64 && clean.count { it == ';' } <= 512)
        // Only statically indexed fragment samplers from the selected screen.
        if (history == 0) {
            require(!historyName.containsMatchIn(clean))
        } else {
            val declaration = historyDeclaration.findAll(clean).singleOrNull()
            require(declaration != null && declaration.groupValues[1].toInt() == history)
            val body = clean.removeRange(declaration.range)
            require(historyLookup.containsMatchIn(body))
            val rest = historyLookup.replace(body) {
                require(it.groupValues[1].toInt() < history)
                " "
            }
            require(!historyName.containsMatchIn(rest))
        }
        for (line in clean.lineSequence()) {
            val trimmed = line.trimStart()
            if ('#' in trimmed) {
                require(trimmed.startsWith('#') && '#' !in trimmed.drop(1))
                require(trimmed.drop(1).trimStart().takeWhile { it.isLetter() } in directives)
            }
        }
        return s.trim()
    }

    private fun shader(text: String): ShaderPass {
        require("<!DOCTYPE" !in text && "<!ENTITY" !in text)
        var vertex: String? = null
        var fragment: String? = null
        var linear = false
        var scale = 1f
        var history = 0
        var depth = 0
        val data = StringBuilder()
        val parser = SAXParserFactory.newInstance().newSAXParser()
        parser.parse(InputSource(StringReader(text)), object : DefaultHandler() {
            override fun resolveEntity(publicId: String?, systemId: String?): InputSource = error("External entity")
            override fun startElement(uri: String?, localName: String?, q: String, a: Attributes) {
                require(depth < 2 && a.length <= 4)
                a.getValue("history")?.let {
                    val n = it.toInt()
                    require(n in 0..ShaderPass.MAX_HISTORY && (n == 0 || q == "fragment"))
                    if (q == "fragment") history = n
                }
                when (depth++) {
                    0 -> require(q == "shader" && a.getValue("language") == "GLSL")
                    1 -> {
                        require(q == "vertex" || q == "fragment")
                        data.clear()
                        if (q == "fragment") {
                            val filter = a.getValue("filter") ?: "nearest"
                            require(filter == "linear" || filter == "nearest")
                            linear = filter == "linear"
                            val x = a.getValue("output_width")
                            val y = a.getValue("output_height")
                            require(x == y)
                            if (x != null) {
                                require(x.endsWith("%"))
                                scale = x.dropLast(1).toFloat() / 100f
                                require(scale in 1f..64f)
                            } else if (linear) {
                                // A 1:1 intermediate samples texel centres only, discarding
                                // the requested interpolation before the final nearest draw.
                                scale = ShaderPass.MAX_ZOOM
                            }
                        }
                    }
                }
            }
            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (depth == 2) data.append(ch, start, length)
            }
            override fun endElement(uri: String?, localName: String?, q: String) {
                if (--depth == 1) {
                    if (q == "vertex") {
                        require(vertex == null)
                        vertex = checkSource(data.toString())
                    } else {
                        require(fragment == null)
                        fragment = checkSource(data.toString(), history)
                    }
                }
            }
        })
        return ShaderPass(vertex, requireNotNull(fragment), linear, scale, history)
    }

    private fun palette(text: String): ImportedLut {
        val lines = text.lineSequence().iterator()
        require(lines.next().trim() == "GIMP Palette")
        val colors = mutableListOf<Int>()
        for (entry in lines) {
            val s = entry.substringBefore('#').trim()
            if (s.isEmpty() || s.startsWith("Name:") || s.startsWith("Columns:")) continue
            require(s.length <= 1024 && colors.size < 256)
            val rgb = s.split(spaces, 4)
            require(rgb.size >= 3)
            var v = 0
            for (k in 0..2) v = (v shl 8) or rgb[k].toInt().also { require(it in 0..255) }
            colors.add(v)
        }
        require(colors.size >= 2)
        return ImportedLut(IntArray(256) { colors[it * colors.size / 256] }, 1)
    }

    private fun cube(text: String): ImportedLut {
        var dim = 1
        var rangeIs3D: Boolean? = null
        var count = 0
        var table = IntArray(0)
        for (line in text.lineSequence()) {
            val s = line.substringBefore('#').trim()
            if (s.isEmpty()) continue
            require(s.length <= 512)
            val parts = s.split(spaces, 5)
            when (parts[0]) {
                "TITLE" -> require(count == 0)
                "DOMAIN_MIN", "DOMAIN_MAX" -> {
                    val bound = if (parts[0] == "DOMAIN_MIN") 0f else 1f
                    require(count == 0 && parts.size == 4 && (1..3).all { parts[it].toFloat() == bound })
                }
                "LUT_1D_INPUT_RANGE", "LUT_3D_INPUT_RANGE" -> {
                    // A single normalized range may precede or follow the size header.
                    require(count == 0 && rangeIs3D == null && parts.size == 3)
                    require(parts[1].toFloat() == 0f && parts[2].toFloat() == 1f)
                    rangeIs3D = parts[0] == "LUT_3D_INPUT_RANGE"
                }
                "LUT_1D_SIZE", "LUT_3D_SIZE" -> {
                    require(parts.size == 2 && table.isEmpty())
                    val n = parts[1].toInt()
                    if (parts[0] == "LUT_3D_SIZE") {
                        require(n in 2..33)
                        dim = n
                    } else require(n in 2..65536)
                    table = IntArray(n * dim * dim)
                }
                else -> {
                    require(parts.size == 3 && count < table.size)
                    var v = 0
                    for (value in parts) {
                        val f = value.toFloat()
                        require(f.isFinite())
                        v = (v shl 8) or (f.coerceIn(0f, 1f) * 255f).roundToInt()
                    }
                    table[count++] = v
                }
            }
        }
        require(count == table.size && count > 0)
        require(rangeIs3D == null || rangeIs3D == (dim > 1))
        return ImportedLut(table, dim, false)
    }
}

/** 1D RGB transfer, luma palette, or trilinear RGB lookup with red moving fastest. */
internal class ImportedLut(private val colors: IntArray, private val size: Int, private val palette: Boolean = true) {
    private val levels = if (size > 1) size else colors.size
    private val low = IntArray(256) { minOf(levels - 2, it * (levels - 1) / 255) }
    private val weight = IntArray(256) { ((it * (levels - 1) - low[it] * 255) * 256 + 127) / 255 }
    private val curve = if (size == 1 && !palette)
        IntArray(256) { mix(colors[low[it]], colors[low[it] + 1], weight[it]) } else colors

    private fun mix(a: Int, b: Int, w: Int): Int {
        val rb = ((a and 0xff00ff) * (256 - w) + (b and 0xff00ff) * w + 0x800080) ushr 8
        val g = ((a and 0xff00) * (256 - w) + (b and 0xff00) * w + 0x8000) ushr 8
        return (rb and 0xff00ff) or (g and 0xff00)
    }

    private fun plane(i: Int, x: Int, y: Int) =
        mix(mix(colors[i], colors[i + 1], x), mix(colors[i + size], colors[i + size + 1], x), y)

    fun apply(pixels: IntArray, strength: Float) {
        val w = (strength.coerceIn(0f, 1f) * 256f).roundToInt()
        if (w == 0) return
        for (k in pixels.indices) {
            val p = pixels[k]
            val r = (p ushr 16) and 255
            val g = (p ushr 8) and 255
            val b = p and 255
            val rgb = when {
                size > 1 -> {
                    val i = low[r] + (low[g] + low[b] * size) * size
                    mix(plane(i, weight[r], weight[g]), plane(i + size * size, weight[r], weight[g]), weight[b])
                }
                palette -> colors[FilterMath.luma(r, g, b)]
                else -> (curve[r] and 0xff0000) or (curve[g] and 0xff00) or (curve[b] and 255)
            }
            pixels[k] = (p and -0x1000000) or if (w == 256) rgb else mix(p, rgb, w)
        }
    }
}
