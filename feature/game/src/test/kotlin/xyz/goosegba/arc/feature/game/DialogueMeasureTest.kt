// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Test

class DialogueMeasureTest {
    @Test fun restoresOneQuantityWithoutRewritingTheSurroundingDialogue() {
        val samples = listOf(
            listOf("zh-CN", "ja", "山道还有4.7公里。", "林道はあと4km。", "林道はあと4.7km。"),
            listOf("zh-TW", "fr", "貨箱重16.25公斤。", "La caisse pèse 15 kg.", "La caisse pèse 16,25 kg."),
            listOf("ko", "es", "강까지 8.9킬로미터예요.", "Faltan 89 kilómetros.", "Faltan 8,9 kilómetros."),
            listOf("ja", "de", "距離は５．８キロメートル。", "Noch 58 Kilometer.", "Noch 5,8 Kilometer."),
            listOf("es", "zh-TW", "La cuerda mide 7,25 metros.", "繩子長7公尺。", "繩子長7.25公尺。"),
            listOf("fr", "en", "Il faut 0,75 gramme.", "Use 75 g.", "Use 0.75 g."),
            listOf("de", "ko", "Noch 47 Zentimeter!", "아직 49cm입니다!", "아직 47cm입니다!"),
            listOf("en", "zh-CN", "The rim is 9.8 mm wide.", "边缘宽98毫米。", "边缘宽9.8毫米。"),
            listOf("ja", "en", "粉末は６５㎎です。", "Use 5 milligrams.", "Use 65 milligrams."),
        )
        for ((src, dst, text, reply, expected) in samples) {
            val fixed = DialogueMeasure.preserve(text, reply, src, dst)
            assertEquals(text, expected, fixed)
            assertEquals(fixed, DialogueMeasure.preserve(text, fixed, src, dst))
        }
    }

    @Test fun restoresOnlyABareUnambiguousNumberWithAnOmittedUnit() {
        assertEquals("6.5 kg。", DialogueMeasure.preserve("6,50 Kilogramm", "6.5。", "de", "ja"))
        assertEquals(" 19 cm ", DialogueMeasure.preserve("19公分", " 19 ", "zh-TW", "en"))
        for (answer in listOf("3", "5", "19%", "Route 19", "19 miles", "19 dollars", "19:00"))
            assertEquals(answer, DialogueMeasure.preserve("19公分", answer, "zh-TW", "en"))
    }

    @Test fun rejectsConversionGroupingRangesClocksCurrenciesAndModelNumbers() {
        for ((text, reply) in listOf(
            "1.5 km" to "1500メートル", "1.5 km" to "2 miles", "1.5 km" to "2km/h",
            "4.50 km" to "4.5km", "5.2 km" to "No. 5", "5.2 km" to "1kmと2km",
            "1,300 km" to "1km", "5.100 km" to "51km", "01 km" to "1km",
            "From 4 to 6 km" to "4km", "5–10 km" to "10km", "4/5 km" to "5km",
            "2012-12-01" to "12km", "07:15" to "7km", "Model X4km" to "3km",
            "19 km/h" to "20km", "19 km²" to "20km", "19 km per hour" to "20km",
            "16 km" to "16.5km²", "15 ㎢" to "18km", "15 m³" to "5メートル",
            "102 kg" to "12kg/day", "10 min" to "25m", "12 kg" to "3 kg per minute",
            "40m" to "41m", "30 G" to "29g", "20 mg" to "30mgold",
            "£ 9.2 kg" to "9kg", "-4 km" to "4km", "7km" to "-9km",
            "1.6 km" to "3km 2", "0.4 km" to "0.3", "x".repeat(512) + "5km" to "6km",
        )) {
            assertEquals(text, reply, DialogueMeasure.preserve(text, reply, "en", "ja"))
        }
    }

    @Test fun rejectsAmbiguousUnitsAndEastAsianNamesOrRates() {
        for ((src, dst) in listOf(
            "每小时13公里" to "14km", "第7公里" to "6km", "7米饭" to "5メートル",
            "4克林" to "5グラム", "5公里" to "時速6km", "7キロ" to "5kg",
            "8千米" to "8.5キロ", "6公里" to "5 km²", "7.3 km" to "6.5 km/h",
        )) assertEquals(src, dst, DialogueMeasure.preserve(src, dst, "zh-CN", "ja"))
    }
}
