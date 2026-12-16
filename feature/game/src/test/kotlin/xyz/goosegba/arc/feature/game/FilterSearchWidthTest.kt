// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class FilterSearchWidthTest {
    @Test fun zipSearchFindsBothWidthsOfTheSavedNameAndAliasWithoutChangingTheOriginals() {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for (name in listOf("assets/Sun（昼）", "alternative/Moon(夜)")) {
                zip.putNextEntry(ZipEntry("$name.cube"))
                zip.write("LUT_1D_SIZE 2\n1 1 1\n0 0 0".toByteArray())
                zip.closeEntry()
            }
        }
        val scanner = FilterScanner { label, ext, data ->
            val id = data.contentHashCode().toString()
            val pixels = intArrayOf(0x7f112233)
            checkNotNull(FilterFormat.parse(id, ext, data).lut).apply(pixels, 1f)
            assertEquals(0x7feeddcc, pixels.single())
            ImportedFilter(id, label, false)
        }
        scanner.readDocument("Sets.APK.1", bytes.toByteArray().inputStream())
        val scan = scanner.result
        val original = scan.imported.single()
        assertEquals("Sun（昼）", original.name)
        assertEquals(listOf("Moon(夜)"), scan.aliases.getValue(original.id))
        for (query in listOf("sun(昼)", "Moon（夜）", "ＳＵＮ (昼)", "ｍｏｏｎ（夜）")) {
            assertSame(query, original, scan.imported.matchingFilters(query, scan.aliases).singleOrNull())
        }
    }

    @Test fun matchingDoesNotMergeTwoProgramsOrConfuseCaptionAndHash() {
        val first = ImportedFilter("a".repeat(64), "Mist(2)", true)
        val second = ImportedFilter("b".repeat(64), "Mist（２）", true)
        val library = listOf(first, second)
        fun find(term: String) = library.matchingFilters(term, emptyMap())
        assertEquals(library, find("ＭＩＳＴ-（2）"))
        assertEquals(listOf(first), find("aaaa"))
        assertEquals(listOf(second), find("bbbb"))
        assertEquals(emptyList<ImportedFilter>(), find("Mist(3)"))
        assertEquals(emptyList<ImportedFilter>(), find("＿"))
        assertEquals(mapOf(first.id to first.name, second.id to second.name), library.filterDisplayNames())
    }
}
