// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DialogueRegionsTest {
    private val dark = 0xff102030.toInt()
    private val light = 0xfff4faef.toInt()
    private val image = AssistImage(240, 160, IntArray(240 * 160) { dark })

    private fun fill(left: Int, top: Int, right: Int, bottom: Int, colour: Int) {
        for (y in top until bottom) image.argb.fill(colour, y * image.width + left, y * image.width + right)
    }

    // Hand-drawn 5 x 7 "HI"; no Android graphics or system font required.
    private fun hi(x: Int, y: Int, colour: Int = light, scale: Int = 1) {
        val rows = listOf("10001011111", "10001000100", "10001000100", "11111000100",
            "10001000100", "10001000100", "10001011111")
        for ((j, row) in rows.withIndex()) for (i in row.indices) {
            if (row[i] == '1') fill(x + i * scale, y + j * scale, x + (i + 1) * scale, y + (j + 1) * scale, colour)
        }
    }

    @Test fun compactBoundsOnPlainBackground() {
        hi(60, 112)
        assertEquals(listOf(PxRect(59, 111, 72, 120)), DialogueRegions.detect(image))
    }

    @Test fun groupsShortLineBreaksButSeparatesColumnsAndDistantMenus() {
        hi(10, 6)
        hi(25, 6)
        hi(160, 6)
        hi(12, 16)
        hi(160, 16)
        hi(10, 48)
        assertEquals(listOf(PxRect(9, 5, 37, 24), PxRect(159, 5, 172, 24), PxRect(9, 47, 22, 56)),
            DialogueRegions.detect(image))
    }

    @Test fun oppositePolarityPanelsOnTexturedScene() {
        for (i in image.argb.indices) image.argb[i] = 0xff000000.toInt() or (i * 7919 and 0xffffff)
        fill(8, 96, 208, 152, light)
        fill(150, 5, 235, 90, dark)
        hi(14, 103, dark, scale = 2)
        hi(14, 123, dark, scale = 2)
        hi(182, 32)
        assertEquals(listOf(PxRect(181, 31, 194, 40), PxRect(13, 102, 37, 138)), DialogueRegions.detect(image))
    }

    @Test fun keepsFullCharacterWordSpacesOnGradientScene() {
        for (i in image.argb.indices) {
            val x = (i % image.width) / 8
            val y = (i / image.width) / 8
            image.argb[i] = 0xff000020.toInt() or (x shl 19) or (y shl 11)
        }
        fill(12, 98, 228, 156, dark)
        for (y in listOf(109, 130)) {
            hi(28, y, scale = 2)
            hi(64, y, scale = 2)
        }
        assertEquals(listOf(PxRect(27, 108, 87, 145)), DialogueRegions.detect(image))
    }

    @Test fun clipsAtFrameEdges() {
        hi(0, 0)
        hi(229, 153)
        assertEquals(listOf(PxRect(0, 0, 12, 8), PxRect(228, 152, 240, 160)), DialogueRegions.detect(image))
    }

    @Test fun rejectsLowContrastBarsBlankAndMalformedFrames() {
        assertTrue(DialogueRegions.detect(image).isEmpty())
        hi(34, 81, 0xff334445.toInt())
        fill(10, 40, 30, 51, light)
        fill(33, 40, 58, 51, light)
        assertTrue(DialogueRegions.detect(image).isEmpty())
        assertTrue(DialogueRegions.detect(AssistImage(240, 160, IntArray(0))).isEmpty())
        assertTrue(DialogueRegions.detect(AssistImage(Int.MAX_VALUE, Int.MAX_VALUE, IntArray(1))).isEmpty())
    }

    @Test fun capsNumberOfOcrRequestsInReadingOrder() {
        repeat(8) { hi(5 + it * 29, 10); hi(5 + it * 29, 120) }
        val blocks = DialogueRegions.detect(image)
        assertEquals(12, blocks.size)
        assertEquals(PxRect(4, 9, 17, 18), blocks.first())
        assertEquals(PxRect(91, 119, 104, 128), blocks.last())
    }
}
