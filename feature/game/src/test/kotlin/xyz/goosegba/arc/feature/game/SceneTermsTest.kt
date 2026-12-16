// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class SceneTermsTest {
    @Test fun japaneseRolesDoNotCrossScenes() {
        val s = "社の奥へ進んで。"
        for (cue in listOf("神主を待て。","鳥居を探せ。")) {
            assertEquals("Find the shrine.", SceneTerms.resolve("$cue\n$s",s,"ja","en","Find the company."))
        }
        for (cue in listOf("本社で会おう。","鳥居の隣の会社だ。","急いでね。")) {
            assertEquals("公司", SceneTerms.resolve("$cue\n$s",s,"ja","zh-CN","公司"))
        }
        assertEquals("魔女",SceneTerms.resolve("神主と魔女。\n巫女。","巫女。","ja","zh-CN","魔女"))
        assertEquals("La sacerdotisa",SceneTerms.resolve("参拝した。\n巫女だ。","巫女だ。","ja","es","La bruja"))
    }

    @Test fun conflictingAndMultipleMentionsAreUntouched() {
        for (bad in listOf("the company and another company", "a shrine company", "accompany me")) {
            assertEquals(bad,SceneTerms.resolve("祭りの日。\n社へ行け。","社へ行け。","ja","en",bad))
        }
        assertEquals("光线",SceneTerms.resolve("El barco.\nLa luz del faro.","La luz del faro.","es","zh-CN","光线"))
        assertEquals("灯塔",SceneTerms.resolve("En la costa.\nEl faro.","El faro.","es","zh-CN","车灯"))
        assertEquals("灯塔的灯光熄灭了。",SceneTerms.resolve("Mar abierto.\nEl faro se apagó.","El faro se apagó.","es","zh-CN","光线熄灭了。"))
        assertEquals("灯台の明かりが見える",SceneTerms.resolve("La isla.\nVeo un faro.","Veo un faro.","es","ja","光が見える"))
        assertEquals("Headlight",SceneTerms.resolve("El auto.\nEl faro.","El faro.","es","en","Light"))
        assertEquals("The light",SceneTerms.resolve("El auto en el puerto.\nEl faro.","El faro.","es","en","The light"))
        assertEquals("队伍",SceneTerms.resolve("Equip your shield.\nHelp your party.","Help your party.","en","zh-CN","派对"))
        assertEquals("歯車",SceneTerms.resolve("需要新零件。\n齿轮坏了。","齿轮坏了。","zh-CN","ja","カーテン"))
    }

    @Test fun mixedCluesMustNotRewriteAnimalTracksAsRails() {
        val line = "Wolves left tracks."
        for ((target, text) in listOf("ja" to "狼の足跡が残った。", "zh-CN" to "狼群留下了足迹。")) {
            assertEquals(text, SceneTerms.resolve("A train arrived.\n$line", line, "en", target, text))
        }
    }

    @Test fun mixedCluesMustNotRewriteRailsAsAnimalTracks() {
        for (vehicle in listOf("tram", "locomotive", "train")) {
            val line = "Check the $vehicle tracks."
            val original = "查看轨道。"
            assertEquals(original, SceneTerms.resolve("Fresh snow.\n$line", line, "en", "zh-CN", original))
        }
    }

    @Test fun ambiguousWordAloneDoesNotSupplyEvidence() {
        val line = "Check the tracks."
        val guess = "轨道"
        assertEquals(guess, SceneTerms.resolve("Track 3.\n$line", line, "en", "zh-CN", guess))
        assertEquals("铁轨", SceneTerms.resolve("The tram is here.\n$line", line, "en", "zh-CN", "足迹"))
        assertEquals("足迹", SceneTerms.resolve("The prey ran away.\n$line", line, "en", "zh-CN", guess))
    }

    @Test fun sameTranslationDifferentSceneDoesNotLeakBetweenPages() = runBlocking {
        val tracks = "Check the tracks."
        for ((hint,word) in listOf("There is snow." to "足跡","A train is coming." to "線路","Music is playing." to "トラック")) {
            val text = "$hint\n$tracks"
            val value = translateLiveLines(text,"en","ja") { if (it==tracks) "トラック" else "朝" }
            assertEquals("朝\n$word",value)
        }
        assertEquals("トラック",translateLiveLines(tracks,"en","ja") { "トラック" })
    }
}
