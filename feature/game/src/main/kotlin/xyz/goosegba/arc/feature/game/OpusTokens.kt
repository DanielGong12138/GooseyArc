// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** GAO1 for the pinned Helsinki-NLP OPUS bilingual models.
 *  Read an authenticated tokens.gam once on a worker. No model or network access.
 */
internal class OpusTokens @JvmOverloads constructor(
    stream: DataInputStream,
    private val fromChinese: Boolean = false,
) {
    private val graph: IntArray
    private val symbols: ByteArray
    private val ids = HashMap<String, Int>(43000)
    private val scores: FloatArray
    private val words: Array<String>
    private val unknown: Float
    private val longest: Int

    init {
        require(stream.readInt() == 0x47414f31 && stream.readInt() == 65001)
        val count = stream.readInt()
        require(count == (if (fromChinese) 65039 else 65004) && stream.readInt() == 237538)
        val norm = ByteBuffer.wrap(ByteArray(237538).also(stream::readFully)).order(ByteOrder.LITTLE_ENDIAN)
        require(norm.int == 177152)
        graph = IntArray(177152 / 4) { norm.int }
        symbols = ByteArray(norm.remaining()).also { norm.get(it) }

        scores = FloatArray(count)
        val raw = ByteArray(48)
        var min = 0f
        var width = 0
        words = Array(count) { id ->
            val score = stream.readFloat()
            val length = stream.readUnsignedByte()
            require(length in 1..raw.size)
            stream.readFully(raw, 0, length)
            val piece = String(raw, 0, length, Charsets.UTF_8)
            if (score.isFinite()) {
                scores[id] = score
                ids[piece] = id
                min = minOf(min, score)
                width = maxOf(width, piece.length)
            }
            piece
        }
        require(ids.size == 31997 && words[0] == "</s>" && words[1] == "<unk>" &&
            words[5] == (if (fromChinese) "." else ">>cmn_Hans<<") && words[65000] == "<pad>")
        longest = width
        unknown = min - 10f
    }

    private fun offset(node: Int) = (node ushr 10) shl (if ((node and 512) != 0) 8 else 0)

    // Use the pinned nmt_nfkc byte trie instead of Android's OS-dependent Unicode tables.
    private fun normalized(text: String): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream(bytes.size)
        var start = 0
        while (start < bytes.size) {
            var base = offset(graph[0])
            var end = start
            var ptr = 0
            for (at in start until bytes.size) {
                val next = bytes[at].toInt() and 255
                val edge = base xor next
                val node = graph[edge]
                if ((node and (Int.MIN_VALUE or 255)) != next) break
                base = edge xor offset(node)
                if ((node and 256) != 0) {
                    end = at + 1
                    ptr = graph[base] and Int.MAX_VALUE
                }
            }
            if (end != start) {
                while (symbols[ptr].toInt() != 0) out.write(symbols[ptr++].toInt())
            } else {
                end++
                while (end < bytes.size && (bytes[end].toInt() and 192) == 128) end++
                out.write(bytes, start, end - start)
            }
            start = end
        }
        return buildString {
            var space = true
            for (c in out.toString("UTF-8")) {
                if (c == ' ') space = true else {
                    if (space) append('\u2581')
                    append(c)
                    space = false
                }
            }
        }
    }

    /** Both models take EOS. Only en-zh takes the target-language prefix. */
    fun encode(text: String): IntArray? {
        if (text.isEmpty() || text.length > 512) return null
        val s = normalized(text)
        if (s.length !in 1..513) return null
        val cost = FloatArray(s.length + 1) { Float.NEGATIVE_INFINITY }
        val parent = IntArray(cost.size)
        val piece = IntArray(cost.size)
        cost[0] = 0f
        for (i in s.indices) {
            if (!cost[i].isFinite()) continue
            val next = i + Character.charCount(s.codePointAt(i))
            for (end in next..minOf(i + longest, s.length)) {
                val id = ids[s.substring(i, end)]
                if (id == null && end != next) continue
                val score = cost[i] + (if (id == null) unknown else scores[id])
                if (score > cost[end]) {
                    cost[end] = score
                    parent[end] = i
                    piece[end] = id ?: -1
                }
            }
        }
        val result = IntArray(s.length + 2)
        var cursor = result.lastIndex // zero-initialized EOS
        var j = s.length
        while (j > 0) {
            val id = piece[j]
            var i = parent[j]
            result[--cursor] = when {
                id < 0 -> {
                    while (i > 0 && piece[i] < 0) i = parent[i]
                    idsForUnknown(s.substring(i, j))
                }
                id > 65000 -> 1 // Some source-only pieces are absent from the joint vocabulary.
                else -> id
            }
            j = i
        }
        if (!fromChinese) result[--cursor] = 5
        val minimum = if (fromChinese) 2 else 3
        return if (result.size - cursor in minimum..256) result.copyOfRange(cursor, result.size) else null
    }

    // Marian looks up merged unknown surfaces in the shared source/target vocabulary.
    private fun idsForUnknown(surface: String): Int {
        val id = words.indexOf(surface)
        return if (id in 2..64999 && !surface.startsWith(">>")) id else 1
    }

    /** Decoder output excludes the initial PAD=65000 and terminal EOS=0. */
    fun decode(output: IntArray): String? {
        if (output.size !in 1..256) return null
        val result = StringBuilder()
        for (id in output) {
            if (id !in 2..64999) return null
            val word = words[id]
            if (word.startsWith(">>") && word.endsWith("<<")) return null
            result.append(word)
        }
        return result.toString().replace('\u2581', ' ').trim().ifBlank { null }
    }
}

// This model treats bracketed numerals as removable annotations. Use a
// reversible word per protected span. Never accept a lost or repeated name.
internal class EnglishInput(text: String) {
    private val markers = mutableListOf<String>()
    val source: String
    init {
        val input = GameEnglish.bilingualInput(text)
        source = if ("Qz" in input || marker.findAll(input).count() > aliases.size) input
        else marker.replace(input) {
            markers.add(it.value)
            aliases[markers.lastIndex]
        }
    }

    fun restore(text: String): String? {
        var result = text
        for ((index, original) in markers.withIndex()) {
            val key = aliases[index]
            if (result.indexOf(key) < 0 || result.indexOf(key) != result.lastIndexOf(key)) return null
            result = result.replace(key, original)
        }
        // Greedy decoding can repeat the same final Han clause. Do not collapse
        // emphasis, names, punctuation, or repetition present in the source.
        if (markers.isEmpty() && ' ' in result) {
            val phrase = result.trimEnd('。', '.', '！', '!').substringAfterLast(' ')
            val head = result.substringBefore(' ')
            if (phrase.length >= 2 && phrase.all { it in '一'..'鿿' } && head.endsWith(phrase) &&
                result.startsWith("$head $phrase $phrase") && result.trimEnd('。', '.', '！', '!').substringAfter(' ').split(' ').all { it == phrase }
            ) {
                val words = source.lowercase().trimEnd('.', '?', '!').split(' ')
                if (words.size == words.distinct().size) return head
            }
        }
        return result
    }

    private companion object {
        val aliases = listOf("Qzx", "Qzy", "Qzw", "Qzv", "Qzu", "Qzt", "Qzs", "Qzr")
        val marker = Regex("""\[5[1-9]\d{2}]""")
    }
}
