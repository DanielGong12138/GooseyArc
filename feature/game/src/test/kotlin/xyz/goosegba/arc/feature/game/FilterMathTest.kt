// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** E4-C (X-DISPLAY-03, D-105): the filter arithmetic and the stored choice, pixel by pixel on generated test patterns. */
class FilterMathTest {
    /** Every grey level, a hue ramp and a few saturated colours, with varied alpha. */
    private val pattern = IntArray(256 * 3) { i ->
        val v = i % 256
        when (i / 256) {
            0 -> (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            1 -> (0x80 shl 24) or (v shl 16) or ((255 - v) shl 8) or ((v * 7) and 255)
            else -> (0xFF shl 24) or FilterMath.hsl(v * 360f / 256f, 0.9f, 0.5f)
        }
    }
    private fun run(f: DisplayFilter, s: Float) = IntArray(pattern.size).also { FilterMath.apply(FilterMath.colorTable(f, s), pattern, it, pattern.size) }
    private fun ch(p: Int, shift: Int) = (p shr shift) and 255

    @Test fun t01_rawAndZeroStrengthAreTheOriginal() {
        assertArrayEquals(pattern, run(DisplayFilter.RAW, 1f))
        for (f in DisplayFilter.entries) assertArrayEquals(f.key, pattern, run(f, 0f))
    }

    @Test fun t02_alphaIsKept() {
        for (f in DisplayFilter.entries) { val o = run(f, 1f); for (i in pattern.indices) assertEquals(pattern[i] ushr 24, o[i] ushr 24) }
    }

    @Test fun t03_clearKeepsBlackWhiteAndGreysNeutral() {
        val o = run(DisplayFilter.CLEAR, 1f)
        assertEquals(0xFF000000.toInt(), o[0]); assertEquals(-1, o[255])
        for (v in 0..255) { val p = o[v]; assertEquals(ch(p, 16), ch(p, 8)); assertEquals(ch(p, 8), ch(p, 0)) } // greys stay grey
        assertTrue(ch(o[64], 0) < 64 && ch(o[192], 0) > 192) // a little more mid-tone contrast
    }

    @Test fun t04_nightLiftsDarkAndHoldsBright() {
        val o = run(DisplayFilter.NIGHT, 1f)
        assertEquals(13, ch(o[0], 16)); assertEquals(235, ch(o[255], 16))
        for (v in 1..255) assertTrue(ch(o[v], 16) >= ch(o[v - 1], 16)) // monotonic: no banding reversal
    }

    @Test fun t05_palettesUseExactlyFourColours() {
        for ((f, lv) in listOf(DisplayFilter.PEA to FilterMath.PEA_LEVELS, DisplayFilter.POCKET to FilterMath.POCKET_LEVELS)) {
            val used = run(f, 1f).map { it and 0xFFFFFF }.toSet()
            assertEquals(lv.toSet(), used)
            // darker input never gives a lighter level
            val greys = run(f, 1f).take(256).map { lv.indexOf(it and 0xFFFFFF) }
            for (v in 1..255) assertTrue(greys[v] >= greys[v - 1])
        }
    }

    @Test fun t06_strengthMixesLinearly() {
        val full = run(DisplayFilter.PAPER, 1f); val half = run(DisplayFilter.PAPER, 0.5f)
        for (i in pattern.indices) for (sft in intArrayOf(16, 8, 0)) {
            val mid = (ch(pattern[i], sft) + ch(full[i], sft)) / 2.0
            assertEquals(mid, ch(half[i], sft).toDouble(), 1.01)
        }
    }

    @Test fun t07_paperIsWarmAndLessSaturated() {
        val o = run(DisplayFilter.PAPER, 1f)
        val g = o[128]; assertTrue(ch(g, 16) > ch(g, 0)) // grey turns warm
        val spread = { p: Int -> maxOf(ch(p, 16), ch(p, 8), ch(p, 0)) - minOf(ch(p, 16), ch(p, 8), ch(p, 0)) }
        var less = 0; for (i in 512 until 768) if (spread(o[i]) < spread(pattern[i])) less++
        assertTrue(less > 240)
    }

    @Test fun t08_preScaleKeepsTheFinalStretchShort() {
        assertEquals(1, FilterMath.preScale(Smoothing.NEAREST, 4.7f))
        for (f in listOf(1f, 1.5f, 2.3f, 4.7f, 7.99f)) {
            val k = FilterMath.preScale(Smoothing.SHARP, f); assertTrue(f / k in 1f..2f)
            assertTrue(FilterMath.preScale(Smoothing.SOFT, f) <= k)
        }
        assertEquals(1, FilterMath.preScale(Smoothing.SHARP, 0.8f)) // smaller than native: no enlargement
    }

    @Test fun t10_patternsAreAlignedAndSkippedWhenTooSmall() {
        assertNull(FilterMath.patternTile(Pattern.GRID, 2, 1f)); assertNull(FilterMath.patternTile(Pattern.ROWS, 1, 1f))
        assertNull(FilterMath.patternTile(Pattern.GRID, 6, 0f))
        val g = FilterMath.patternTile(Pattern.GRID, 5, 1f)!!
        for (y in 0 until 5) for (x in 0 until 5) assertEquals(x == 4 || y == 4, (g[y * 5 + x] ushr 24) > 0)
        val r = FilterMath.patternTile(Pattern.ROWS, 8, 1f)!!
        assertEquals(0, r[0] ushr 24) // the top of each row is untouched
        assertTrue((r[7 * 8] ushr 24) > (r[5 * 8] ushr 24)) // darker toward the lower edge
        assertTrue((r[7 * 8] ushr 24) <= (0.42f * 255).toInt() + 1)
    }

    @Test fun t11_defaultStrengthsAreTheOwnersSuggestion() {
        val want = mapOf("clear" to 70, "crisp" to 100, "paper" to 70, "night" to 60, "lattice" to 60, "soft" to 70, "crt" to 65, "pea" to 100, "pocket" to 100)
        assertEquals(want, DisplayFilter.entries.filter { it.hasStrength }.associate { it.key to it.defaultPercent })
        assertEquals(listOf("raw", "clear", "crisp", "paper", "night", "lattice", "soft", "crt", "pea", "pocket"), DisplayFilter.entries.map { it.key })
        assertEquals(listOf(DisplayFilter.CLEAR), DisplayFilter.entries.filter { it.recommended })
        assertEquals(DisplayFilter.RAW, DisplayConfig().filter) // the default is raw pixels, not the recommended filter
    }

    @Test fun t12_configKeepsEachFiltersOwnStrength() {
        val c = DisplayConfig(ScaleMode.INTEGER, 4).copy(filter = DisplayFilter.CRT).withStrength(DisplayFilter.CRT, 40).withStrength(DisplayFilter.CLEAR, 85)
        val back = DisplayConfig.fromJson(c.toJson())
        assertEquals(c, back)
        assertEquals(40, back.strengthOf(DisplayFilter.CRT)); assertEquals(85, back.strengthOf(DisplayFilter.CLEAR))
        assertEquals(60, back.strengthOf(DisplayFilter.LATTICE)) // never changed: its default
        // switching filter and back restores the earlier strength
        assertEquals(40, back.copy(filter = DisplayFilter.PAPER).copy(filter = DisplayFilter.CRT).strengthOf(DisplayFilter.CRT))
        val reset = back.filtersReset()
        assertEquals(DisplayFilter.RAW, reset.filter); assertTrue(reset.strengths.isEmpty()); assertEquals(ScaleMode.INTEGER, reset.scale); assertEquals(4, reset.maxMultiple)
    }

    @Test fun t13_oldAndBrokenJsonFallBack() {
        // E4-A JSON (before filters) and the default config are written exactly as before
        assertEquals("{\"v\":1,\"scale\":\"aspect\",\"max\":0}", DisplayConfig().toJson())
        assertEquals(DisplayConfig(ScaleMode.INTEGER, 3), DisplayConfig.fromJson("{\"v\":1,\"scale\":\"integer\",\"max\":3}"))
        val odd = DisplayConfig.fromJson("{\"v\":1,\"scale\":\"aspect\",\"max\":0,\"filter\":\"shiny\",\"fs\":{\"clear\":150,\"crt\":-3,\"raw\":20,\"pea\":55,\"x\":9}}")
        assertEquals(DisplayFilter.RAW, odd.filter)
        assertEquals(mapOf(DisplayFilter.PEA to 55), odd.strengths)
    }

    @Test fun t14_sharpNeedsNoBlendAtWholeFactorsAndStaysInBudget() {
        for (f in listOf(1f, 2f, 3f, 5f, 6f)) { assertEquals(1, FilterMath.preScale(Smoothing.SHARP, f, 240, 160)); assertTrue(!FilterMath.visibleAt(DisplayFilter.CRISP, f)) }
        assertTrue(FilterMath.visibleAt(DisplayFilter.CRISP, 4.5f))
        for (f in listOf(1.5f, 4.5f, 6.75f, 9.3f)) for ((w, h) in listOf(240 to 160, 160 to 144, 256 to 192)) {
            val k = FilterMath.preScale(Smoothing.SHARP, f, w, h)
            assertTrue(w.toLong() * k * h * k <= FilterMath.UP_BUDGET)
            assertTrue(k >= 1)
        }
        assertEquals(5, FilterMath.preScale(Smoothing.SHARP, 6.75f, 240, 160)) // 6 would exceed the budget
        assertEquals(4, FilterMath.preScale(Smoothing.SHARP, 6.75f, 256, 192))
        assertTrue(!FilterMath.visibleAt(DisplayFilter.LATTICE, 2.4f) && FilterMath.visibleAt(DisplayFilter.LATTICE, 3f))
        assertTrue(!FilterMath.visibleAt(DisplayFilter.CRT, 1.2f) && FilterMath.visibleAt(DisplayFilter.CRT, 2f))
        assertTrue(!FilterMath.visibleAt(DisplayFilter.SOFT, 1f) && FilterMath.visibleAt(DisplayFilter.SOFT, 3f))
    }

    @Test fun t15_fourLevelModesUseFourLevelsOnEveryInput() {
        // every RGB on a 6-step cube: at 100 % exactly the four levels, nothing in between
        val cube = IntArray(216) { i -> (0xFF shl 24) or ((i / 36 * 51) shl 16) or ((i / 6 % 6 * 51) shl 8) or (i % 6 * 51) }
        for ((f, lv) in listOf(DisplayFilter.PEA to FilterMath.PEA_LEVELS, DisplayFilter.POCKET to FilterMath.POCKET_LEVELS)) {
            val o = IntArray(cube.size).also { FilterMath.apply(FilterMath.colorTable(f, 1f), cube, it, cube.size) }
            assertEquals(4, o.map { it and 0xFFFFFF }.toSet().size)
            assertTrue(lv.toSet().containsAll(o.map { it and 0xFFFFFF }.toSet()))
        }
    }

    // ---- E4-D (X-DISPLAY-04): colour adjustment ----------------------------------------------------------------------
    private fun adj(a: ColorAdjust, f: DisplayFilter = DisplayFilter.RAW, s: Float = 1f) =
        IntArray(pattern.size).also { FilterMath.apply(FilterMath.colorTable(f, s, a), pattern, it, pattern.size) }
    private fun lum(p: Int) = FilterMath.luma(ch(p, 16), ch(p, 8), ch(p, 0))
    private fun grey(v: Int) = pattern[v] // the first 256 entries are the grey ramp

    @Test fun t16_neutralAdjustmentIsExactlyTheOriginal() {
        assertTrue(ColorAdjust().neutral)
        assertArrayEquals(pattern, adj(ColorAdjust()))
        for (f in DisplayFilter.entries) assertArrayEquals(f.key, run(f, 0.6f), adj(ColorAdjust(), f, 0.6f))
        assertTrue(FilterMath.colorTable(DisplayFilter.RAW, 1f, ColorAdjust()).identity)
        assertTrue(!FilterMath.colorTable(DisplayFilter.RAW, 1f, ColorAdjust(brightness = 10)).identity)
    }

    @Test fun t17_eachParameterMovesTheRightWay() {
        val mid = grey(128)
        // temperature: warm = more red than blue, cool the reverse, a grey keeps about its brightness
        val warm = adj(ColorAdjust(temperature = 100))[128]; val cool = adj(ColorAdjust(temperature = -100))[128]
        assertTrue(ch(warm, 16) > ch(warm, 0) + 20); assertTrue(ch(cool, 0) > ch(cool, 16) + 20)
        assertTrue(kotlin.math.abs(lum(warm) - lum(mid)) <= 3); assertTrue(kotlin.math.abs(lum(cool) - lum(mid)) <= 3)
        // brightness: ±25 % offset
        assertEquals(128 + 64, ch(adj(ColorAdjust(brightness = 100))[128], 8)); assertEquals(128 - 64, ch(adj(ColorAdjust(brightness = -100))[128], 8))
        // contrast around mid-grey: dark darker / bright brighter when raised, both toward grey when lowered
        val hi = adj(ColorAdjust(contrast = 100)); val lo = adj(ColorAdjust(contrast = -100))
        assertTrue(ch(hi[64], 8) < 64 && ch(hi[192], 8) > 192); assertTrue(ch(lo[64], 8) > 64 && ch(lo[192], 8) < 192)
        // saturation: −100 is grey (R = G = B), +100 spreads the channels further apart
        val sat = 256 * 2 + 40; val p0 = pattern[sat]
        val gr = adj(ColorAdjust(saturation = -100))[sat]; assertEquals(ch(gr, 16), ch(gr, 8)); assertEquals(ch(gr, 8), ch(gr, 0))
        val up = adj(ColorAdjust(saturation = 60))[256 * 2 + 100]; val o = pattern[256 * 2 + 100]
        fun spread(q: Int) = maxOf(ch(q, 16), ch(q, 8), ch(q, 0)) - minOf(ch(q, 16), ch(q, 8), ch(q, 0))
        assertTrue(spread(up) >= spread(o)); assertTrue(p0 != gr)
        // gamma: + lifts the mid-tones, − lowers them, black and white stay
        for (g in listOf(100, -100)) { val q = adj(ColorAdjust(gamma = g)); assertEquals(grey(0), q[0]); assertEquals(grey(255), q[255]) }
        assertTrue(ch(adj(ColorAdjust(gamma = 100))[128], 8) > 160); assertTrue(ch(adj(ColorAdjust(gamma = -100))[128], 8) < 100)
        // greyscale: every pixel R = G = B
        for (q in adj(ColorAdjust(grey = true))) { assertEquals(ch(q, 16), ch(q, 8)); assertEquals(ch(q, 8), ch(q, 0)) }
    }

    @Test fun t18_fixedOrderAndMonotonicCurves() {
        // brightness then contrast (not the reverse): mid-grey 128 + 25 % = 192, then contrast 1.6 around 127.5
        val q = adj(ColorAdjust(brightness = 100, contrast = 100))[128]
        val expect = (((0.5f + ((128 / 255f + 0.25f).coerceIn(0f, 1f) - 0.5f) * 1.6f).coerceIn(0f, 1f)) * 255f).let { kotlin.math.round(it).toInt() }
        assertEquals(expect, ch(q, 8))
        // saturation before gamma: greyscale + gamma equals gamma of the luma grey
        val a = ColorAdjust(gamma = 50, grey = true); val o = adj(a)
        for (i in 256 * 2 until 256 * 3 step 17) { val l = lum(adj(ColorAdjust(grey = true))[i]); assertEquals(ch(adj(ColorAdjust(gamma = 50))[l], 8), ch(o[i], 8)) }
        // every single-channel curve is monotonic (no banding inversions) at the extremes
        for (p in AdjustParam.entries) for (v in listOf(-100, -40, 40, 100)) {
            val g = adj(ColorAdjust().with(p, v)); for (i in 1 until 256) assertTrue("$p $v $i", ch(g[i], 8) >= ch(g[i - 1], 8))
        }
    }

    @Test fun t19_adjustmentThenFilterAndStrengthMixesFromTheAdjustedPicture() {
        val a = ColorAdjust(temperature = 40, contrast = 30)
        // strength 0: the adjusted picture, not the original
        assertArrayEquals(adj(a), adj(a, DisplayFilter.NIGHT, 0f))
        // a palette filter sees the adjusted colours: four levels picked from the adjusted luma
        val pea = adj(ColorAdjust(brightness = 100), DisplayFilter.PEA, 1f)
        assertEquals(FilterMath.PEA_LEVELS[3], pea[200] and 0xFFFFFF)
        // the alpha channel is kept for every combination
        for (f in DisplayFilter.entries) { val o = adj(a, f, 0.7f); for (i in pattern.indices) assertEquals(pattern[i] ushr 24, o[i] ushr 24) }
    }

    @Test fun t20_configStoresAdjustmentOnlyWhenChanged() {
        assertEquals("{\"v\":1,\"scale\":\"aspect\",\"max\":0}", DisplayConfig().toJson())
        val c = DisplayConfig(filter = DisplayFilter.CLEAR).withStrength(DisplayFilter.CLEAR, 55).copy(adj = ColorAdjust(-20, 15, 0, 35, -60, grey = true))
        val back = DisplayConfig.fromJson(c.toJson())
        assertEquals(c, back)
        assertTrue(back.processed); assertTrue(DisplayConfig(adj = ColorAdjust(gamma = 1)).processed); assertTrue(!DisplayConfig().processed)
        // the two resets are independent
        val r1 = back.filtersReset(); assertEquals(back.adj, r1.adj); assertEquals(DisplayFilter.RAW, r1.filter)
        val r2 = back.adjustReset(); assertTrue(r2.adj.neutral); assertEquals(DisplayFilter.CLEAR, r2.filter); assertEquals(55, r2.strengthOf(DisplayFilter.CLEAR))
        // out-of-range or broken values fall back to neutral, the rest is kept
        val odd = DisplayConfig.fromJson("{\"v\":1,\"scale\":\"aspect\",\"max\":0,\"adj\":{\"t\":150,\"b\":-40,\"c\":\"x\",\"grey\":2}}")
        assertEquals(ColorAdjust(brightness = -40), odd.adj)
        assertEquals(ColorAdjust(100, -100), ColorAdjust(500, -500).clamped())
        assertEquals(ColorAdjust(contrast = 100), ColorAdjust().with(AdjustParam.CONTRAST, 300))
    }

    // ---- E4-D supplement: greyscale with the filters, the two resets, field patches ---------------------------------
    @Test fun t21_greyscaleWithEachFilter() {
        val g = ColorAdjust(grey = true)
        fun isGrey(o: IntArray) = pattern.indices.all { ch(o[it], 16) == ch(o[it], 8) && ch(o[it], 8) == ch(o[it], 0) }
        // greyscale comes first: these filters keep the picture black, white and grey at full strength
        for (f in listOf(DisplayFilter.RAW, DisplayFilter.CLEAR, DisplayFilter.CRISP, DisplayFilter.NIGHT, DisplayFilter.LATTICE, DisplayFilter.SOFT, DisplayFilter.CRT))
            assertTrue("${f.key} + greyscale stays grey", isGrey(adj(g, f, 1f)))
        // these colour the grey picture again: paper warm (red over blue), four-level green / grey from their palettes
        for (f in listOf(DisplayFilter.PAPER, DisplayFilter.PEA, DisplayFilter.POCKET)) assertTrue("${f.key} colours the grey picture", !isGrey(adj(g, f, 1f)))
        val paper = adj(g, DisplayFilter.PAPER, 1f); assertTrue((0 until 256).count { ch(paper[it], 16) > ch(paper[it], 0) } > 200)
        // with greyscale on, temperature and saturation no longer change the colours; the grey level moves by at most
        // ±3, except near white where the warm red gain is clipped at 255 (up to 8 levels darker; computed max ≈ 6)
        val plain = adj(g); val warm = adj(g.copy(temperature = 100, saturation = 100))
        assertTrue(isGrey(warm))
        for (v in 0 until 256) {
            val d = kotlin.math.abs(ch(plain[v], 8) - ch(warm[v], 8))
            assertTrue("t+s under greyscale, grey $v moved $d", d <= if (v < 224) 3 else 8)
        }
        // brightness, contrast and gamma still apply
        assertTrue(lum(adj(g.copy(brightness = 40))[128]) >= lum(plain[128]) + 24) // +0.25·0.4 = +25.5 levels
        assertTrue(lum(adj(g.copy(gamma = 60))[100]) > lum(plain[100]) + 10)
    }

    @Test fun t22_resetsAndPatchesKeepOtherFields() {
        val full = DisplayConfig(ScaleMode.INTEGER, 3, DisplayFilter.CRT).withStrength(DisplayFilter.CRT, 40).withStrength(DisplayFilter.CLEAR, 90)
            .copy(adj = ColorAdjust(30, -10, 20, 0, 15))
        // 恢复色彩默认: only the colour adjustment
        val a = full.adjustReset()
        assertEquals(full.copy(adj = ColorAdjust()), a)
        // 恢复默认 (filter): filter and strengths, never the colour adjustment or the scaling
        val f = full.filtersReset()
        assertEquals(full.adj, f.adj); assertEquals(ScaleMode.INTEGER, f.scale); assertEquals(3, f.maxMultiple); assertEquals(DisplayFilter.RAW, f.filter)
        // a sheet change is applied as a change of its own fields to the value stored when writing: a field changed
        // elsewhere meanwhile is kept
        val stale = full; val storedMeanwhile = full.copy(scale = ScaleMode.ASPECT, filter = DisplayFilter.PAPER)
        val colourPatch: DisplayPatch = { it.copy(adj = ColorAdjust(gamma = -20)) }
        val written = colourPatch(storedMeanwhile)
        assertEquals(ScaleMode.ASPECT, written.scale); assertEquals(DisplayFilter.PAPER, written.filter); assertEquals(ColorAdjust(gamma = -20), written.adj)
        assertTrue(colourPatch(stale) != written)
        val strengthPatch: DisplayPatch = { it.withStrength(DisplayFilter.CRT, 75) }
        assertEquals(full.adj, strengthPatch(full).adj); assertEquals(90, strengthPatch(full).strengthOf(DisplayFilter.CLEAR))
    }
}
