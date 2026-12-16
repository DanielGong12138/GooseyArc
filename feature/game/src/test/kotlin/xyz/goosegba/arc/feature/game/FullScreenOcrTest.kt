// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Test

class FullScreenOcrTest {
    // Same independent 5x7 alphabet as the homebrew GBA video probe. No game assets.
    private val strokes = arrayOf(
        intArrayOf(14, 17, 17, 31, 17, 17, 17),
        intArrayOf(30, 17, 17, 30, 17, 17, 30),
        intArrayOf(15, 16, 16, 16, 16, 16, 15),
        intArrayOf(30, 17, 17, 17, 17, 17, 30),
        intArrayOf(31, 16, 16, 30, 16, 16, 31),
        intArrayOf(31, 16, 16, 30, 16, 16, 16),
        intArrayOf(15, 16, 16, 19, 17, 17, 15),
        intArrayOf(17, 17, 17, 31, 17, 17, 17),
        intArrayOf(31, 4, 4, 4, 4, 4, 31),
        intArrayOf(7, 2, 2, 2, 2, 18, 12),
        intArrayOf(17, 18, 20, 24, 20, 18, 17),
        intArrayOf(16, 16, 16, 16, 16, 16, 31),
        intArrayOf(17, 27, 21, 21, 17, 17, 17),
        intArrayOf(17, 25, 25, 21, 19, 19, 17),
        intArrayOf(14, 17, 17, 17, 17, 17, 14),
        intArrayOf(30, 17, 17, 30, 16, 16, 16),
        intArrayOf(14, 17, 17, 17, 21, 18, 13),
        intArrayOf(30, 17, 17, 30, 20, 18, 17),
        intArrayOf(15, 16, 16, 14, 1, 1, 30),
        intArrayOf(31, 4, 4, 4, 4, 4, 4),
        intArrayOf(17, 17, 17, 17, 17, 17, 14),
        intArrayOf(17, 17, 17, 17, 17, 10, 4),
        intArrayOf(17, 17, 17, 21, 21, 27, 17),
        intArrayOf(17, 17, 10, 4, 10, 17, 17),
        intArrayOf(17, 17, 10, 4, 4, 4, 4),
        intArrayOf(31, 1, 2, 4, 8, 16, 31),
    )

    private fun checkFrame(labels: List<String>, columns: Int, rowsPerPanel: Int, dark: Boolean) {
        val pixels = IntArray(240 * 160) { 0xff000000.toInt() }
        val paper = if (dark) 0xff101830.toInt() else 0xfffff6dc.toInt()
        val ink = if (dark) -1 else 0xff172435.toInt()
        labels.forEachIndexed { index, text ->
            val row = index / columns
            val left = 4 + index % columns * 120
            val top = 2 + row * 13
            if (row % rowsPerPanel == 0) {
                repeat(13 * rowsPerPanel - 1) {
                    val start = (top + it) * 240 + left
                    pixels.fill(paper, start, start + 240 / columns - 8)
                }
            }
            text.forEachIndexed { k, ch ->
                if (ch != ' ') {
                    val x = left + 5 + k * (if (columns == 1) 7 else 6)
                    strokes[ch - 'A'].forEachIndexed { y, pattern ->
                        repeat(5) { dx ->
                            if (pattern and (16 shr dx) != 0) pixels[(top + 2 + y) * 240 + x + dx] = ink
                        }
                    }
                }
            }
        }
        val boxes = DialogueRegions.detect(AssistImage(240, 160, pixels))
        val actual = boxes.flatMap { box ->
            val tile = AssistImage(box.width, box.height, AssistRegion.crop(pixels, 240, 160, box))
            GlyphReader.compact(tile, "en")?.lines().orEmpty()
        }
        assertEquals(labels, actual)
    }

    @Test fun completeStoryAndInstructionsThroughTheLastLine() {
        checkFrame(listOf(
            "AT DUSK THE LAST FERRY LEFT", "THE HARBOR WITHOUT A SOUND",
            "AN OLD WOMAN ON THE BEACH", "HELD UP A LANTERN AND CALLED",
            "OUT THE NAME OF A SAILOR", "WHO HAD VANISHED YEARS AGO",
            "FOR A MOMENT THE WATER LIT", "UP LIKE A FIELD OF STARS",
            "THEN A VOICE ROSE FROM THE", "WAVES AND ASKED IF THE ROAD",
            "OVER THE HILL STILL LED TO", "THE HOUSE WITH THE RED DOOR",
        ), columns = 1, rowsPerPanel = 12, dark = false)
        checkFrame(listOf(
            "BEFORE YOU ENTER THE MINE", "WRAP A WET CLOTH AROUND YOUR",
            "FACE AND STAY CLOSE TO THE", "LEFT WALL OF THE LOWER SHAFT",
            "WHEN YOU REACH THE COPPER", "PIPES TURN BOTH VALVES TO",
            "THE RIGHT AND WAIT FOR THE", "STEAM TO CLEAR THE TUNNEL",
            "IF THE WARNING HORN SOUNDS", "LEAVE YOUR TOOLS BEHIND AND",
            "USE THE IRON LADDER TO REACH", "THE SURFACE BEFORE NIGHTFALL",
        ), columns = 1, rowsPerPanel = 4, dark = true)
    }

    @Test fun allTwentyFourCellsInReadingOrder() {
        checkFrame(listOf(
            "HERB POUCH", "SILK RIBBON", "CRYSTAL DUST", "IRON BUCKLE",
            "BEECH STAFF", "GOLDEN HORN", "HONEY CAKES", "ASHEN CLOAK",
            "PEARL BROOCH", "PINE NEEDLES", "COTTON ROPE", "GLASS FLASK",
            "SUMMER HAT", "LUNAR CHARM", "MIRROR SHARD", "FEATHER PEN",
            "LEATHER BELT", "LUCKY ACORN", "SANDALWOOD", "COPPER COIL",
            "MUSHROOM PIE", "SNAKE FANG", "REED BASKET", "SALT CRYSTAL",
        ), columns = 2, rowsPerPanel = 1, dark = false)
    }
}
