// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.*
import org.junit.Test

class ParagraphSizeTest {
    @Test fun fullPageBuildsJustOneLayoutIfAllRowsFitAtTheMetricLimit() {
        val built = mutableListOf<Int>()
        val size = fitParagraphSize(150, true, { it <= 119 }) { built.add(it); it }
        assertEquals(119, size)
        assertEquals(listOf(119), built)
    }

    @Test fun wrappingAndTinyAreasKeepTheExactOriginalBinarySearchResult() {
        // Deliberately test unequal widths and line heights, including impossible fits.
        for (upper in 2..35) for (ceiling in 1..upper) for (widthLimit in 1..upper) {
            var lo = 2
            var hi = upper
            var expected: Int? = null
            var previousBuilds = 0
            while (lo <= hi) {
                val size = (lo + hi) / 2
                if (size <= ceiling) previousBuilds++
                if (size <= ceiling && size <= widthLimit) {
                    expected = size
                    lo = size + 1
                } else hi = size - 1
            }
            for (heightFirst in listOf(false, true)) {
                val built = mutableSetOf<Int>()
                val size = fitParagraphSize(upper, heightFirst, { it <= ceiling }) {
                    assertTrue(built.add(it))
                    it.takeIf { n -> n <= widthLimit }
                }
                assertEquals(expected, size)
                if (!heightFirst) assertEquals(previousBuilds, built.size)
                else assertTrue(built.size <= previousBuilds + 1)
            }
        }
    }
}
