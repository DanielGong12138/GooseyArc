// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.backup

/**
 * A small strict JSON reader / writer for the backup manifest (no third-party library in this JVM module). Values are
 * Map<String, Any?> / List<Any?> / String / Long / Double / Boolean / null. Depth and size are bounded so a hostile
 * manifest cannot exhaust the stack or memory.
 */
object MiniJson {
    class ParseException(msg: String) : Exception(msg)

    private const val MAX_DEPTH = 32

    fun parse(text: String): Any? {
        val p = Parser(text)
        p.ws()
        val v = p.value(0)
        p.ws()
        if (p.i != text.length) throw ParseException("trailing data at ${p.i}")
        return v
    }

    private class Parser(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i] in " \t\r\n") i++ }
        fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw ParseException("too deep")
            if (i >= s.length) throw ParseException("unexpected end")
            return when (s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> num()
            }
        }
        fun lit(w: String, v: Any?): Any? { if (!s.startsWith(w, i)) throw ParseException("bad literal at $i"); i += w.length; return v }
        fun obj(depth: Int): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>(); i++; ws()
            if (i < s.length && s[i] == '}') { i++; return m }
            while (true) {
                ws(); if (i >= s.length || s[i] != '"') throw ParseException("key expected at $i")
                val k = str(); ws()
                if (i >= s.length || s[i] != ':') throw ParseException(": expected at $i"); i++; ws()
                if (m.containsKey(k)) throw ParseException("duplicate key $k")
                m[k] = value(depth + 1); ws()
                if (i >= s.length) throw ParseException("unexpected end")
                when (s[i]) { ',' -> i++; '}' -> { i++; return m }; else -> throw ParseException(", or } expected at $i") }
            }
        }
        fun arr(depth: Int): List<Any?> {
            val l = ArrayList<Any?>(); i++; ws()
            if (i < s.length && s[i] == ']') { i++; return l }
            while (true) {
                ws(); l += value(depth + 1); ws()
                if (i >= s.length) throw ParseException("unexpected end")
                when (s[i]) { ',' -> i++; ']' -> { i++; return l }; else -> throw ParseException(", or ] expected at $i") }
            }
        }
        fun str(): String {
            val b = StringBuilder(); i++
            while (true) {
                if (i >= s.length) throw ParseException("unterminated string")
                val c = s[i++]
                when {
                    c == '"' -> return b.toString()
                    c == '\\' -> {
                        if (i >= s.length) throw ParseException("bad escape")
                        when (val e = s[i++]) {
                            '"' -> b.append('"'); '\\' -> b.append('\\'); '/' -> b.append('/')
                            'b' -> b.append('\b'); 'f' -> b.append('\u000C'); 'n' -> b.append('\n'); 'r' -> b.append('\r'); 't' -> b.append('\t')
                            'u' -> { if (i + 4 > s.length) throw ParseException("bad \\u"); b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                            else -> throw ParseException("bad escape \\$e")
                        }
                    }
                    c < ' ' -> throw ParseException("control character in string")
                    else -> b.append(c)
                }
            }
        }
        fun num(): Any {
            val st = i
            if (i < s.length && s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
            val t = s.substring(st, i)
            if (t.isEmpty() || t == "-") throw ParseException("number expected at $st")
            return t.toLongOrNull() ?: t.toDoubleOrNull() ?: throw ParseException("bad number $t")
        }
    }

    fun quote(s: String): String = buildString {
        append('"')
        for (c in s) when (c) {
            '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
        append('"')
    }

    /** Writes maps, lists, strings, numbers, booleans and null; maps keep their insertion order. */
    fun write(v: Any?, indent: Int = 0, step: Int = 1): String = buildString { write(this, v, indent, step) }

    private fun write(b: StringBuilder, v: Any?, indent: Int, step: Int) {
        fun nl(n: Int) { if (step > 0) { b.append('\n'); repeat(n) { b.append(' ') } } }
        when (v) {
            null -> b.append("null")
            is String -> b.append(quote(v))
            is Boolean, is Int, is Long -> b.append(v.toString())
            is Number -> b.append(v.toString())
            is Map<*, *> -> {
                if (v.isEmpty()) { b.append("{}"); return }
                b.append('{'); var first = true
                for ((k, x) in v) { if (!first) b.append(','); first = false; nl(indent + step); b.append(quote(k.toString())).append(':'); write(b, x, indent + step, step) }
                nl(indent); b.append('}')
            }
            is List<*> -> {
                if (v.isEmpty()) { b.append("[]"); return }
                b.append('['); var first = true
                for (x in v) { if (!first) b.append(','); first = false; nl(indent + step); write(b, x, indent + step, step) }
                nl(indent); b.append(']')
            }
            else -> b.append(quote(v.toString()))
        }
    }
}

internal fun Map<*, *>.str(k: String): String? = this[k] as? String
internal fun Map<*, *>.long(k: String): Long? = (this[k] as? Number)?.toLong()
internal fun Map<*, *>.bool(k: String): Boolean? = this[k] as? Boolean
@Suppress("UNCHECKED_CAST") internal fun Map<*, *>.list(k: String): List<Any?>? = this[k] as? List<Any?>
