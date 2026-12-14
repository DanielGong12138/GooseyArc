// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Test
import org.junit.Assert.*

class LatinBrailleTest {
    @Test fun capitalAndNumber() {
        assertEquals("Go to 12.", LatinBraille.decode("⠠⠛⠕⠀⠞⠕⠀⠼⠁⠃⠲", false))
        assertEquals("OPEN", LatinBraille.decode("⠠⠠⠕⠏⠑⠝", false))
    }
    @Test fun accentsAndInvertedMarks() {
        assertEquals("¿Dónde?", LatinBraille.decode("⠢⠨⠙⠬⠝⠙⠑⠢", true))
        assertEquals("niño", LatinBraille.decode("⠝⠊⠻⠕", true))
        assertEquals("ábéíóúü", LatinBraille.decode("⠷⠃⠮⠌⠬⠾⠳", true))
    }
    @Test fun unknown() {
        assertNull(LatinBraille.decode("⠠",false))
        assertNull(LatinBraille.decode("⠛⠼",false))
        assertNull(LatinBraille.decode("⠛⠨",true))
        assertNull(LatinBraille.decode("⠛⠻",false))
    }
}