// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TerrainDirectionsTest {
    @Test fun directionsKeepTheActionAndPolarityAcrossAllLanguagePairs() {
        val routes = listOf(
            "Don't run along the canal!", "運河に沿って走るな！", "不要沿着运河跑！", "不要沿著運河跑！",
            "¡No corras junto al canal!", "Ne cours pas le long du canal !", "Renn nicht den Kanal entlang!", "운하를 따라 달리지 마!",
        )
        for ((i, text) in routes.withIndex()) {
            val language = MenuTerms.languages[i]
            assertEquals(language, GameLanguage.detect(text, GameLanguage.AUTO))
            for ((j, expected) in routes.withIndex()) if (i != j) {
                val target = MenuTerms.languages[j]
                assertEquals(expected, TerrainDirections.translate(text, language, target))
            }
        }
    }

    @Test fun combineTerrainAndVerbsWithoutDroppingOtherClauses() = runBlocking {
        val signs = "WALK ALONG THE STREAM\nRun along the railway\nDon’t walk along the wall."
        assertEquals("小川に沿って歩け\n線路に沿って走れ\n壁に沿って歩くな。",
            translateLiveLines(signs, "en", "ja") { error("unexpected model request") })
        assertEquals("Geh die Küste entlang", TerrainDirections.translate("沿著海岸走", "zh-TW", "de"))
        assertEquals("沿着河流跑", TerrainDirections.translate("강을 따라 달려", "ko", "zh-CN"))
        assertEquals("不要沿着树篱跑！", TerrainDirections.translate("Ne cours pas le long de la haie !", "fr", "zh-CN"))
        for (line in listOf("Don't walk along the path", "If you run along the cliff", "Walk along the Wall",
                "Walk along the river and turn", "Run along the fence?", "Never walk along the hedge")) {
            assertNull(TerrainDirections.translate(line, "en", "ja"))
        }
    }
}
