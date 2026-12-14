// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

/** E6-E: calculator, percentages, formulas, matrix, timers. */
class ToolCalcTest {
    private fun v(s: String, vars: Map<String, BigDecimal> = emptyMap()): String =
        when (val r = ToolCalc.eval(s, vars)) { is ToolCalc.Result.Value -> r.text; is ToolCalc.Result.Error -> "ERR:" + r.kind }

    @Test fun orderOfOperations() {
        assertEquals("14", v("2+3*4")); assertEquals("20", v("(2+3)*4")); assertEquals("2", v("8/2/2"))
        assertEquals("512", v("2^3^2")); assertEquals("-9", v("-3^2")); assertEquals("9", v("(-3)^2"))
        assertEquals("7", v("1 + 2 × 3")); assertEquals("2.5", v("5 ÷ 2")); assertEquals("1", v("10-4-5"))
    }

    @Test fun decimalsAndNegatives() {
        assertEquals("0.3", v("0.1+0.2")); assertEquals("0.3333333333333333", v("1/3")); assertEquals("-2.5", v("-5/2"))
        assertEquals("6", v("--6")); assertEquals("-1", v("2-+3")); assertEquals("0.5", v(".5")); assertEquals("100000", v("1e5"))
        assertEquals("1", v("0.1*10")); assertEquals("0", v("1.1-1.1"))
    }

    @Test fun errors() {
        assertEquals("ERR:DIV_ZERO", v("1/0")); assertEquals("ERR:DIV_ZERO", v("5/(2-2)")); assertEquals("ERR:DIV_ZERO", v("0^-1"))
        assertEquals("ERR:OVERFLOW", v("10^2000")); assertEquals("ERR:OVERFLOW", v("9e999*9e999")); assertEquals("ERR:OVERFLOW", v("1e99999"))
        assertEquals("ERR:OVERFLOW", v("0.1^-9999"))
        assertEquals("ERR:DOMAIN", v("sqrt(-1)")); assertEquals("ERR:DOMAIN", v("ln(0)")); assertEquals("ERR:DOMAIN", v("(-8)^0.5")); assertEquals("ERR:DOMAIN", v("tan(90)"))
        for (bad in listOf("2+", "*3", "(1+2", "1+2)", "1..2", "3 4", "sqrt()", "abc", "1+@", "max(", ")(")) assertTrue(bad, v(bad).startsWith("ERR:"))
        assertEquals("ERR:EMPTY", v("  ")); assertEquals("ERR:TOO_LONG", v("1+".repeat(300) + "1"))
        // nothing is ever run: names that look like code are just unknown names
        for (code in listOf("exec(1)", "Runtime(1)", "System", "java.lang")) assertTrue(code, v(code).startsWith("ERR:"))
    }

    @Test fun extremes() {
        assertEquals("1e999", v("10^999")); assertEquals("1e-999", v("10^-999"))
        assertEquals("1e300", v("1e200*1e100")); assertEquals("9999999999999999", v("9999999999999999"))
        assertTrue(v("(" .repeat(200) + "1" + ")".repeat(200)) == "1")
    }

    @Test fun functionsAndConstants() {
        assertEquals("3", v("sqrt(9)")); assertEquals("3.14", v("round(pi, 2)")); assertEquals("-3", v("floor(-2.5)")); assertEquals("1", v("max(1,0,-5)"))
        assertEquals("0.5", v("sin(30)")); assertEquals("0", v("cos(90)")); assertEquals("2", v("log(100)")); assertEquals("1", v("ln(e)"))
    }

    @Test fun percentages() {
        assertEquals("0.5", v("50%")); assertEquals("110", v("100+10%")); assertEquals("90", v("100-10%")); assertEquals("10", v("100*10%"))
        assertEquals("11", v("200*5%+1")); assertEquals("100.02", v("100+2%*1"))  // "x ± y%" only when y% stands alone
        assertEquals("30", ToolCalc.format(ToolCalc.Percent.of(BigDecimal(15), BigDecimal(200))))
        assertEquals("25", ToolCalc.format(ToolCalc.Percent.ratio(BigDecimal(5), BigDecimal(20))!!))
        assertEquals("-20", ToolCalc.format(ToolCalc.Percent.change(BigDecimal(50), BigDecimal(40))!!))
        assertNull(ToolCalc.Percent.ratio(BigDecimal.ONE, BigDecimal.ZERO)); assertNull(ToolCalc.Percent.change(BigDecimal.ZERO, BigDecimal.ONE))
    }

    @Test fun formulasWithParameters() {
        val f = "atk * mult - def / 2"
        assertEquals(listOf("atk", "mult", "def"), ToolCalc.paramsOf(f))
        assertEquals(listOf("x"), ToolCalc.paramsOf("sqrt(x) + pi + 2e3"))
        assertEquals("145", v(f, mapOf("atk" to BigDecimal(100), "mult" to BigDecimal("1.5"), "def" to BigDecimal(10))))
        assertEquals("ERR:UNKNOWN_NAME", v(f, mapOf("atk" to BigDecimal.ONE)))
        assertTrue(ToolCalc.validName("攻击") && ToolCalc.validName("lv_2") && !ToolCalc.validName("sqrt") && !ToolCalc.validName("2x"))
    }

    @Test fun matrix() {
        var m = ToolMatrix.blank("test", 3, 4)
        assertEquals(BigDecimal.ONE, m.at(2, 3))
        m = m.set(0, 1, BigDecimal(2)).set(0, 2, BigDecimal("0.5")).renameRow(0, "攻\t方").renameCol(1, "A")
        assertEquals("攻 方", m.rows[0]); assertEquals(0, BigDecimal.ONE.compareTo(m.combine(0, listOf(1, 2))))
        assertEquals(0, BigDecimal(4).compareTo(m.combine(0, listOf(1, 1))))
        assertEquals(m, ToolMatrix.fromText(m.toText()))
        val big = m.resize(30, 1); assertEquals(ToolMatrix.MAX, big.rows.size); assertEquals(1, big.cols.size); assertEquals(BigDecimal(1), big.at(0, 0))
        assertNull(ToolMatrix.parseCell("1e10")); assertNull(ToolMatrix.parseCell("0.1234567")); assertNull(ToolMatrix.parseCell("x")); assertEquals(BigDecimal("-0.25"), ToolMatrix.parseCell(" -0.25 "))
        assertNull(ToolMatrix.fromText("garbage")); assertNull(ToolMatrix.fromText(null))
    }

    @Test fun stopwatch() {
        var s = Stopwatch().start(1000)
        assertEquals(500, s.elapsed(1500))
        s = s.lap(1500).pause(2000)
        assertEquals(1000, s.elapsed(99_999))          // paused: does not move
        s = s.start(10_000).lap(10_300)
        assertEquals(listOf(500L, 1300L), s.laps); assertEquals(listOf(500L, 800L), s.lapTimes)
        assertEquals(s, Stopwatch.fromText(s.toText()))       // rotation / process restore
        assertEquals(1300 + 3_600_000L, Stopwatch.fromText(s.toText()).elapsed(10_300 + 3_600_000))   // background for an hour
        assertEquals(Stopwatch(), s.reset()); assertEquals(Stopwatch(), Stopwatch.fromText("junk"))
        assertEquals(Stopwatch(), Stopwatch().lap(5))
    }

    @Test fun countdown() {
        var c = Countdown().set(60_000).start(0)
        assertEquals(45_000, c.remaining(15_000)); assertEquals(60_000L, c.finishedAt)
        c = c.pause(15_000); assertEquals(45_000, c.remaining(1_000_000))
        c = c.start(100_000); assertEquals(145_000L, c.finishedAt)
        assertTrue(c.finished(145_000)); assertEquals(0, c.remaining(999_999))
        assertEquals(c, Countdown.fromText(c.toText()))
        assertEquals(60_000, c.reset().remaining(0)); assertTrue(!c.reset().running)
        assertEquals(Countdown().set(0), Countdown().set(0).start(5))    // nothing to count
        assertEquals(90_000L, Countdown.parse("1:30")); assertEquals(3_723_000L, Countdown.parse("1:02:03")); assertEquals(45_000L, Countdown.parse("45"))
        for (bad in listOf("", "0", "1:60", "a", "1::2", "100:00:00", "1:2:3:4", "-5")) assertNull(bad, Countdown.parse(bad))
        assertEquals(Countdown.MAX, Countdown().set(Long.MAX_VALUE).total)
    }

    @Test fun timeLog() {
        var l = emptyList<TimeEntry>()
        repeat(TimeLog.MAX + 5) { l = TimeLog.add(l, TimeEntry("stopwatch", it * 1000L, 1_700_000_000_000 + it, "run\t$it\n", listOf(1, 2))) }
        assertEquals(TimeLog.MAX, l.size); assertEquals(TimeLog.MAX + 4L, l[0].ms / 1000)
        val back = TimeLog.fromText(TimeLog.toText(l))
        assertEquals(l.size, back.size); assertEquals("run ${TimeLog.MAX + 4} ", back[0].label); assertEquals(listOf(1L, 2L), back[0].laps)
        assertEquals(emptyList<TimeEntry>(), TimeLog.fromText("v2\nx")); assertEquals(1, TimeLog.fromText("v1\nbad\ncountdown\t5\t6\t\t").size)
        assertEquals("1:02:03.45", TimeLog.format(3_723_450)); assertEquals("0:05.09", TimeLog.format(5_099))
    }
}
