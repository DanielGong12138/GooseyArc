// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * E6-E calculator: a small hand-written parser over decimal numbers. It only knows numbers, the four operations,
 * `%`, `^`, brackets, a fixed list of functions and the names the player defined; nothing is ever run as a script
 * or command. Decimal arithmetic (34 significant digits) so 0.1 + 0.2 = 0.3; results beyond ±1e1000 are "too large".
 *
 * Grammar: expr = term (('+'|'-') term)* ; term = unary (('*'|'/'|'×'|'÷') unary)* ;
 * unary = ('-'|'+') unary | power ; power = postfix ('^' unary)? ; postfix = atom '%'? ;
 * atom = number | name | name '(' args ')' | '(' expr ')'.
 * `a % ` on its own is a / 100; `x + y%` and `x - y%` mean x ± x·y/100 (the usual calculator rule).
 */
object ToolCalc {
    val MC: MathContext = MathContext.DECIMAL128
    private val LIMIT = BigDecimal.ONE.scaleByPowerOfTen(1000)
    const val MAX_LENGTH = 500

    sealed class Result {
        data class Value(val v: BigDecimal) : Result() { val text: String get() = format(v) }
        data class Error(val kind: Kind, val at: Int = -1) : Result()
    }
    enum class Kind { EMPTY, INVALID, DIV_ZERO, OVERFLOW, DOMAIN, UNKNOWN_NAME, TOO_LONG }

    val FUNCTIONS = listOf("sqrt", "abs", "round", "floor", "ceil", "min", "max", "ln", "log", "sin", "cos", "tan")
    private val RESERVED = FUNCTIONS.toSet() + setOf("pi", "e")
    fun validName(n: String) = n.matches(Regex("[A-Za-z_\\u4e00-\\u9fff][A-Za-z0-9_\\u4e00-\\u9fff]{0,23}")) && n.lowercase() !in RESERVED

    private class Fail(val kind: Kind, val at: Int) : Exception(null, null, false, false)

    fun eval(src: String, vars: Map<String, BigDecimal> = emptyMap()): Result {
        if (src.length > MAX_LENGTH) return Result.Error(Kind.TOO_LONG)
        if (src.isBlank()) return Result.Error(Kind.EMPTY)
        return try { Result.Value(P(src, vars).run()) } catch (f: Fail) { Result.Error(f.kind, f.at) }
    }

    /** Plain text for a value: no exponent for ordinary sizes, trailing zeros removed. */
    fun format(v: BigDecimal): String {
        val r = v.round(MathContext(16, RoundingMode.HALF_EVEN)).stripTrailingZeros()
        val exp = r.precision() - r.scale() - 1
        return if (r.signum() == 0) "0" else if (exp in -7..20) r.toPlainString() else r.toString().replace("E+", "e").replace("E", "e")
    }

    private fun check(v: BigDecimal, at: Int): BigDecimal { if (v.abs() > LIMIT) throw Fail(Kind.OVERFLOW, at); return v }

    private class P(val s: String, val vars: Map<String, BigDecimal>) {
        var i = 0
        fun run(): BigDecimal { val v = expr(); ws(); if (i < s.length) throw Fail(Kind.INVALID, i); return v }
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun eat(vararg c: Char): Char? { ws(); if (i < s.length && s[i] in c) return s[i++]; return null }

        fun expr(): BigDecimal {
            var v = term()
            while (true) {
                val op = eat('+', '-', '−') ?: return v
                val at = i
                val r = term()
                val rhs = if (termWasPct) v.multiply(r, MC) else r   // x ± y% = x ± x·y/100 (r is already y/100)
                v = check(if (op == '+') v.add(rhs, MC) else v.subtract(rhs, MC), at)
            }
        }
        /** The last factor parsed ended in "%" (and nothing was applied to it since). */
        var pctFlag = false
        /** The last term was a lone "y%" (no other factor, sign or power). */
        var termWasPct = false

        fun term(): BigDecimal {
            var v = unary()
            termWasPct = pctFlag
            while (true) {
                val op = eat('*', '/', '×', '÷') ?: return v
                termWasPct = false
                val at = i
                val r = unary()
                v = when (op) {
                    '*', '×' -> v.multiply(r, MC)
                    else -> { if (r.signum() == 0) throw Fail(Kind.DIV_ZERO, at); v.divide(r, MC) }
                }
                check(v, at)
            }
        }
        fun unary(): BigDecimal {
            val c = eat('-', '+', '−') ?: return power()
            val v = unary(); pctFlag = false
            return if (c == '+') v else v.negate()
        }
        fun power(): BigDecimal {
            val base = postfix()
            if (eat('^') == null) return base
            val at = i
            val e = unary(); pctFlag = false
            return pow(base, e, at)
        }
        fun postfix(): BigDecimal {
            val v = atom()
            pctFlag = eat('%') != null
            return if (pctFlag) v.divide(HUNDRED, MC) else v
        }
        fun atom(): BigDecimal {
            ws()
            if (i >= s.length) throw Fail(Kind.INVALID, i)
            val c = s[i]
            if (c == '(') { i++; val v = expr(); if (eat(')') == null) throw Fail(Kind.INVALID, i); return v }
            if (c.isDigit() || c == '.') return number()
            if (c.isLetter() || c == '_') {
                val st = i
                while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) i++
                val name = s.substring(st, i)
                if (eat('(') != null) {
                    val args = ArrayList<BigDecimal>()
                    ws(); if (eat(')') == null) { do args += expr() while (eat(',') != null); if (eat(')') == null) throw Fail(Kind.INVALID, i) }
                    return fn(name.lowercase(), args, st)
                }
                vars[name]?.let { return it }
                return when (name.lowercase()) { "pi", "π" -> PI; "e" -> E; else -> throw Fail(Kind.UNKNOWN_NAME, st) }
            }
            if (c == 'π') { i++; return PI }
            throw Fail(Kind.INVALID, i)
        }
        fun number(): BigDecimal {
            val st = i
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            if (i < s.length && (s[i] == 'e' || s[i] == 'E') && i + 1 < s.length && (s[i + 1].isDigit() || ((s[i + 1] == '-' || s[i + 1] == '+') && i + 2 < s.length && s[i + 2].isDigit()))) {
                i += 2; while (i < s.length && s[i].isDigit()) i++
            }
            val t = s.substring(st, i)
            if (t.count { it == '.' } > 1 || t == ".") throw Fail(Kind.INVALID, st)
            val v = try { BigDecimal(t, MC) } catch (_: Exception) { throw Fail(Kind.INVALID, st) }
            if (v.scale() < -10_000 || v.scale() > 10_000) throw Fail(Kind.OVERFLOW, st)
            return check(v, st)
        }
        fun fn(n: String, a: List<BigDecimal>, at: Int): BigDecimal {
            fun need(k: Int) { if (a.size != k) throw Fail(Kind.INVALID, at) }
            fun dbl(f: (Double) -> Double): BigDecimal {
                need(1); val r = f(a[0].toDouble())
                if (r.isNaN()) throw Fail(Kind.DOMAIN, at); if (r.isInfinite()) throw Fail(Kind.OVERFLOW, at)
                return BigDecimal(r, MathContext(15)).stripTrailingZeros()
            }
            return when (n) {
                "sqrt" -> { need(1); if (a[0].signum() < 0) throw Fail(Kind.DOMAIN, at); a[0].sqrt(MC) }
                "abs" -> { need(1); a[0].abs() }
                "round" -> { if (a.size !in 1..2) throw Fail(Kind.INVALID, at); a[0].setScale(digits(a.getOrNull(1), at), RoundingMode.HALF_UP) }
                "floor" -> { need(1); a[0].setScale(0, RoundingMode.FLOOR) }
                "ceil" -> { need(1); a[0].setScale(0, RoundingMode.CEILING) }
                "min" -> { if (a.isEmpty()) throw Fail(Kind.INVALID, at); a.min() }
                "max" -> { if (a.isEmpty()) throw Fail(Kind.INVALID, at); a.max() }
                "ln" -> { if (a.size == 1 && a[0].signum() <= 0) throw Fail(Kind.DOMAIN, at); dbl(Math::log) }
                "log" -> { if (a.size == 1 && a[0].signum() <= 0) throw Fail(Kind.DOMAIN, at); dbl(Math::log10) }
                "sin" -> dbl { Math.sin(Math.toRadians(it)) }.let { clean(it) }
                "cos" -> dbl { Math.cos(Math.toRadians(it)) }.let { clean(it) }
                "tan" -> { need(1); if (a[0].remainder(BigDecimal(180)).abs().compareTo(BigDecimal(90)) == 0) throw Fail(Kind.DOMAIN, at); clean(dbl { Math.tan(Math.toRadians(it)) }) }
                else -> throw Fail(Kind.UNKNOWN_NAME, at)
            }
        }
        /** Trig in degrees: values within 1e-12 of a whole number are snapped (sin 30 = 0.5, cos 90 = 0). */
        fun clean(v: BigDecimal): BigDecimal {
            val r = v.setScale(12, RoundingMode.HALF_UP).stripTrailingZeros()
            return if (r.signum() == 0) BigDecimal.ZERO else r
        }
        fun digits(d: BigDecimal?, at: Int): Int {
            if (d == null) return 0
            if (d.stripTrailingZeros().scale() > 0 || d.abs() > BigDecimal(20)) throw Fail(Kind.DOMAIN, at)
            return d.toInt()
        }
        fun pow(b: BigDecimal, e: BigDecimal, at: Int): BigDecimal {
            val whole = e.stripTrailingZeros().scale() <= 0
            if (whole && e.abs() <= BigDecimal(9999)) {
                val k = e.toInt()
                if (b.signum() == 0 && k < 0) throw Fail(Kind.DIV_ZERO, at)
                // estimate the size first so 10^9999 does not build a huge number
                if (b.signum() != 0) {
                    val mag = (b.precision() - b.scale() - 1).toLong() * k
                    if (mag > 1100) throw Fail(Kind.OVERFLOW, at)
                }
                return check(if (k >= 0) b.pow(k, MC) else BigDecimal.ONE.divide(b.pow(-k, MC), MC), at)
            }
            if (b.signum() < 0) throw Fail(Kind.DOMAIN, at)
            if (b.signum() == 0) { if (e.signum() <= 0) throw Fail(Kind.DIV_ZERO, at); return BigDecimal.ZERO }
            val r = Math.pow(b.toDouble(), e.toDouble())
            if (r.isInfinite() || r.isNaN()) throw Fail(Kind.OVERFLOW, at)
            return check(BigDecimal(r, MathContext(15)).stripTrailingZeros(), at)
        }
    }

    private val HUNDRED = BigDecimal(100)
    private val PI = BigDecimal("3.141592653589793238462643383279503")
    private val E = BigDecimal("2.718281828459045235360287471352662")

    // ---- percentages ---------------------------------------------------------------------------------------------

    /** The three common percentage questions; null when the question has no answer (division by zero). */
    object Percent {
        fun of(pct: BigDecimal, base: BigDecimal): BigDecimal = base.multiply(pct, MC).divide(HUNDRED, MC)
        fun ratio(part: BigDecimal, whole: BigDecimal): BigDecimal? = if (whole.signum() == 0) null else part.multiply(HUNDRED, MC).divide(whole, MC)
        fun change(from: BigDecimal, to: BigDecimal): BigDecimal? = if (from.signum() == 0) null else to.subtract(from, MC).multiply(HUNDRED, MC).divide(from.abs(), MC)
    }

    // ---- saved formulas ---------------------------------------------------------------------------------------

    /** A formula the player wrote with named parameters ("atk * mult - def"); values are typed in each time. */
    data class Formula(val name: String, val expression: String, val params: List<String>) {
        fun eval(values: Map<String, BigDecimal>): Result = ToolCalc.eval(expression, values)
    }

    /** Names used in [expression] that are not functions or constants, in order of appearance (the parameters). */
    fun paramsOf(expression: String): List<String> {
        val out = LinkedHashSet<String>()
        Regex("[A-Za-z_\\u4e00-\\u9fff][A-Za-z0-9_\\u4e00-\\u9fff]*(\\s*\\()?").findAll(expression).forEach { m ->
            val n = m.value.trimEnd('(', ' ')
            val isCall = m.value.endsWith("(")
            // skip exponent letters inside numbers (1e5): preceded by a digit
            val prev = expression.getOrNull(m.range.first - 1)
            if (!isCall && n.lowercase() !in RESERVED && !(prev != null && (prev.isDigit() || prev == '.'))) out += n
        }
        return out.toList()
    }
}
