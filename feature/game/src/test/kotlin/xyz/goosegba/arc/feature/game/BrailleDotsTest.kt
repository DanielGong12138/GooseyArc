// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrailleDotsTest {
    private val dark = 0xff16212c.toInt()
    private val light = 0xffe9f4ff.toInt()
    private val hello = "\u2813\u2811\u2807\u2807\u2815"
    private val abc = "\u2801\u2803\u2809"

    private fun blank(paper: Int = dark) = AssistImage(256, 192, IntArray(256 * 192) { paper })

    private fun draw(
        image: AssistImage, text: String, x: Int = 10, y: Int = 14, ink: Int = light,
        d: Int = 3, dx: Int = 5, dy: Int = 5, advance: Int = 14, outline: Boolean = false,
        round: Boolean = false,
    ) {
        for ((i, c) in text.withIndex()) for (column in 0..1) for (row in 0..2) {
            val on = c.code and (1 shl (row + 3 * column)) != 0
            val left = x + i * advance + column * dx
            val top = y + row * dy
            for (v in 0 until d) for (u in 0 until d) {
                val edgeX = u == 0 || u == d - 1
                val edgeY = v == 0 || v == d - 1
                if (round && edgeX && edgeY) continue
                if (on || outline && (edgeX || edgeY)) image.argb[(top + v) * image.width + left + u] = ink
            }
        }
    }

    @Test fun solidDotsWithoutPlaceholders() {
        val image = blank()
        draw(image, hello)
        assertEquals(listOf(BrailleDots.Line(hello, PxRect(10, 14, 74, 27))), BrailleDots.detect(image))
    }

    @Test fun darkHollowRingsAreInactiveAndPreserveAWordSpace() {
        val image = blank(light)
        val text = hello + "\u2800" + abc
        draw(image, text, ink = dark, d = 5, dx = 7, dy = 8, advance = 18, outline = true, round = true)
        assertEquals(listOf(BrailleDots.Line(text, PxRect(10, 14, 166, 35))), BrailleDots.detect(image))
    }

    @Test fun detectsBlankCellsFromPitchAndKeepsRowsSeparate() {
        val image = blank()
        val text = hello + "\u2800" + hello
        draw(image, abc, y = 86)
        draw(image, text, y = 48, d = 2, dx = 4, dy = 4, advance = 12)
        assertEquals(listOf(
            BrailleDots.Line(text, PxRect(10, 48, 136, 58)),
            BrailleDots.Line(abc, PxRect(10, 86, 46, 99)),
        ), BrailleDots.detect(image))
    }

    @Test fun recordsSixBitsInColumnOrderOnTwoOppositePanels() {
        val image = blank()
        for (y in 63..118) image.argb.fill(light, y * 256 + 8, y * 256 + 252)
        val text = "\u2801\u2802\u2804\u2808\u2810\u2820\u283f"
        draw(image, text, outline = true)
        draw(image, hello, y = 74, ink = dark)
        assertEquals(listOf(text, hello), BrailleDots.detect(image).map { it.text })
    }

    @Test fun recognizesSmallRegularSquarePixelsAtTheCorner() {
        val image = blank()
        draw(image, hello, x = 0, y = 0, d = 1, dx = 2, dy = 2, advance = 5)
        assertEquals(listOf(BrailleDots.Line(hello, PxRect(0, 0, 23, 5))), BrailleDots.detect(image))
    }

    @Test fun noReadingForBlankUnvaryingPatternsAndInvalidImages() {
        val image = blank()
        assertTrue(BrailleDots.detect(image).isEmpty())
        draw(image, "\u283f".repeat(7))
        draw(image, "\u2800".repeat(7), y = 48, outline = true)
        assertTrue(BrailleDots.detect(image).isEmpty())
        assertTrue(BrailleDots.detect(AssistImage(50, 10, IntArray(5))).isEmpty())
        assertTrue(BrailleDots.detect(AssistImage(Int.MAX_VALUE, 4, IntArray(0))).isEmpty())
    }

    @Test fun doesNotInventExtraCellsOnAnEvenlyDivisiblePitch() {
        val image = blank()
        val text = "\u2820\u2820\u2815\u280f\u2811\u281d"
        draw(image, text, d = 1, dx = 3, dy = 3, advance = 9)
        assertEquals(text, BrailleDots.detect(image).single().text)
    }

    @Test fun rejectsLowContrastOrBrokenGeometry() {
        val image = blank()
        draw(image, hello, ink = 0xff223344.toInt())
        draw(image, hello, y = 100)
        for (row in 100 until 113) {
            val from = row * image.width + 38
            image.argb.copyInto(image.argb, from + 1, from, from + 8)
            image.argb[from] = dark
        }
        assertTrue(BrailleDots.detect(image).isEmpty())
    }
}
