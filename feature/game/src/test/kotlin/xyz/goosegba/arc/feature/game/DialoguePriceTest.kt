// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class DialoguePriceTest {
    @Test fun keepsThePrintedUnitAndFractionWithoutInferringAGameCurrency() {
        fun restore(source: String, output: String) =
            TranslationEcho.Price.preserve(source, output, "zh-CN", "ja")
        assertEquals("一皿は17.25元です。", restore("每盘17.25 元。", "一皿は1725ユーロです。"))
        assertEquals("2個で35元。", restore("2个共35元。", "2個で35円。"))
        assertEquals("4.8元。", restore("4.8元。", "4,8ドル。"))
        assertEquals("56元。", TranslationEcho.Price.preserve("56 元。", "56円。", "zh-TW", "ja"))
    }

    @Test fun keepsWonAndYenDistinct() {
        assertEquals("价格1,700韩元。", TranslationEcho.Price.preserve("가격은 1,700원입니다.", "价格1700元。", "ko", "zh-CN"))
        assertEquals("需付840日圓。", TranslationEcho.Price.preserve("840円です。", "需付840美元。", "ja", "zh-TW"))
        assertEquals("600韓元", TranslationEcho.Price.preserve("600원", "600元", "ko", "zh-TW"))
    }

    @Test fun doesNotGuessWhenAmountsConflictOrHaveNoClearCounterpart() {
        for ((source, output) in listOf(
            "每本36元。" to "35円です。",
            "原价6元，现价5元。" to "5円です。",
            "添购两瓶要15元。" to "15円と10円です。",
            "开销为60元。" to "60人です。",
            "4元素。" to "4ユーロ。",
            "199元年。" to "199ドル。",
            "90元件。" to "90円。",
            "￥580元。" to "580円。",
            "1,20元。" to "120ドル。",
            "12.5000元。" to "125000円。",
            "6元。" to "US$6ドル。",
            "12元。" to "12:12ドル。",
            "1~2元。" to "2ドル。",
        )) assertEquals(source, output, TranslationEcho.Price.preserve(source, output, "zh-CN", "ja"))
        assertEquals("2元", TranslationEcho.Price.preserve("2원숭이", "2元", "ko", "zh-CN"))
        assertEquals("450円", TranslationEcho.Price.preserve("450元", "450円", "en", "ja"))
    }

    @Test fun correctsOnlyTheMatchingClauseAtTheLiveBoundary() = runBlocking {
        val seen = mutableListOf<String>()
        val result = translateLiveLines("每张门票47.95元。", "zh-CN", "ja") { request ->
            seen.add(request)
            "入場券は4795ドルです。"
        }
        assertEquals(listOf("每张门票47.95元。"), seen)
        assertEquals("入場券は47.95元です。", result)
    }
}
