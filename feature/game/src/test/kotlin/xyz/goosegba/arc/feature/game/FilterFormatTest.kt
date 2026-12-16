// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class FilterFormatTest {
    private fun effect(ext: String, data: String) = FilterFormat.parse("test", ext, data.toByteArray())
    private fun reject(ext: String, data: String) {
        assertTrue(runCatching { effect(ext, data) }.isFailure)
    }

    @Test fun trilinearRedChangesFastestAndAlphaIsPreserved() {
        val table = buildString {
            append("TITLE \"test\"\nDOMAIN_MIN 0 0 0\nDOMAIN_MAX 1 1 1\nLUT_3D_SIZE 2\n")
            for (b in 0..1) for (g in 0..1) for (r in 0..1) append("$b $g $r\n")
        }
        val lut = effect("cube", table).lut!!
        val colors = intArrayOf(0x7fff0000, 0x007f8066, 0x000000ff, -1)
        lut.apply(colors, 0f)
        assertEquals(0x7fff0000, colors[0])
        lut.apply(colors, 1f)
        assertArrayEquals(intArrayOf(0x7f0000ff, 0x0066807f, 0x00ff0000, -1), colors)
    }

    @Test fun curveAndGimpPalette() {
        val c = intArrayOf(0, 0xffffff, 0x0100ff00)
        effect("cube", "\uFEFFLUT_1D_SIZE 2\n1 1 1\n0 0 0").lut!!.apply(c, 1f)
        assertArrayEquals(intArrayOf(0xffffff, 0, 0x01ff00ff), c)
        effect("gpl", "GIMP Palette\n# test\nName: local\nColumns: 2\n0 0 0 dark\n255 16 3 light").lut!!.apply(c, 1f)
        assertArrayEquals(intArrayOf(0xff1003, 0, 0x01000000), c)
    }

    @Test fun normalizedCubeInputRangesSurviveFolderAndZipImportAndTransformPixels() {
        val curve = "LUT_1D_SIZE 2\nLUT_1D_INPUT_RANGE 0.0 1.0 # full\n1 1 1\n0 0 0"
        val table = buildString {
            append("LUT_3D_INPUT_RANGE 0 1\nLUT_3D_SIZE 2\n")
            for (b in 0..1) for (g in 0..1) for (r in 0..1) append("$b $g $r\n")
        }
        val files = mapOf("reverse.CUBE" to curve.toByteArray(),
            "colors.zip" to pack("collection/blue.cube" to table.toByteArray()))
        val pixels = mutableMapOf<String, Int>()
        val scanner = FilterScanner { name, ext, bytes ->
            val parsed = runCatching { FilterFormat.parse(name, ext, bytes) }.getOrNull()
                ?: return@FilterScanner null
            val sample = intArrayOf(0x7f112233)
            parsed.lut!!.apply(sample, 1f)
            pixels[name] = sample.single()
            ImportedFilter(name, name, false)
        }
        files.keys.forEach { scanner.addFile(it, it) }
        scanner.visitFiles { id, name, more -> scanner.readDocument(name, files.getValue(id).inputStream(), more) }
        assertEquals(listOf("reverse", "blue"), scanner.result.imported.map { it.name })
        assertEquals(0, scanner.result.skipped)
        assertEquals(mapOf("reverse" to 0x7feeddcc, "blue" to 0x7f332211), pixels)
    }

    @Test fun cubeInputRangeNeedsMatchingDimensionAndNormalizedBoundsBeforeData() {
        val range = "LUT_1D_INPUT_RANGE 0 1"
        val curve = "LUT_1D_SIZE 2\n0 0 0\n1 1 1"
        for (bad in listOf("LUT_3D_INPUT_RANGE 0 1", "LUT_1D_INPUT_RANGE -1 1",
            "LUT_1D_INPUT_RANGE 0 2", "LUT_1D_INPUT_RANGE NaN 1", "$range 0", "$range\n$range"))
            reject("cube", "$bad\n$curve")
        reject("cube", "$curve\n$range")
        reject("cube", "$range\nDOMAIN_MAX 1 2 1\n$curve")
    }

    @Test fun rejectUnsupportedSizeDomainAndMissingEntries() {
        for (s in listOf("3D_SIZE 65", "3D_SIZE 2\n0 0 0", "1D_SIZE 0", "1D_SIZE 2\n1 1 1\nNaN 0 0",
            "1D_SIZE 2\n0 0 0\n1 1 1\n1 1 1", "1D_SIZE 2\nDOMAIN_MIN -1 0 0\n1 1 1\n0 0 0")) reject("cube", "LUT_$s")
        reject("gpl", "GIMP Palette\n-1 1 2\n2 2 2")
    }

    @Test fun xmlIsSinglePassAndNeverReadsExternalEntities() {
        val frag = """<fragment filter="linear" output_width="200%" output_height="200%"><![CDATA[void main(){ }]]></fragment>"""
        val good = """<shader language="GLSL">$frag</shader>"""
        val pass = effect("shader", good).shader!!
        assertNull(pass.vertex)
        assertTrue(pass.linear)
        assertEquals(2f, pass.scale)
        reject("shader", "<!DOCTYPE shader>$good")
        reject("shader", good.replace(frag, frag + frag))
        reject("shader", good.replace("main(){", "main(){ while(true){}"))
        reject("shader", good.replace("void", "#include <other>\nvoid"))
        reject("shader", good.replace("GLSL", "other"))
        reject("shader", good.replace("200%", "Infinity%"))
    }

    @Test fun timeUsesSecondsSinceLoadAndUndeclaredHistoryIsRejectedBeforeApplying() {
        val source = """<shader language="GLSL"><fragment history="0"><![CDATA[
            precision mediump float;
            uniform sampler2D rubyTexture;
            uniform float rubyTime;
            varying vec2 vTexCoord;
            // No historyTexture needed.
            void main() { gl_FragColor = texture2D(rubyTexture, vTexCoord) * fract(rubyTime); }
        ]]></fragment></shader>"""
        val pass = effect("shader", source).shader!!
        assertEquals(0f, pass.elapsedSeconds(pass.startNanos), 0f)
        assertEquals(1.25f, pass.elapsedSeconds(pass.startNanos + 1_250_000_000L), 0f)
        for (count in listOf("7", "-1", "invalid"))
            reject("shader", source.replace("history=\"0\"", "history=\"$count\""))
        reject("shader", source.replace("// No historyTexture needed.", "uniform sampler2D historyTexture[2];"))
    }

    @Test fun linearPassWithoutOutputSizeCanInterpolateWhileExplicitOneToOneIsRespected() {
        fun pass(attrs: String) = effect("shader",
            """<shader language="GLSL"><fragment $attrs>void main(){ }</fragment></shader>""").shader!!
        val linear = pass("""filter="linear"""")
        assertEquals(1f, linear.zoom(.75f))
        assertEquals(2.25f, linear.zoom(2.25f))
        assertEquals(3f, linear.zoom(6f))
        assertEquals(1f, pass("").zoom(6f))
        assertEquals(1f, pass("""filter="linear" output_width="100%" output_height="100%"""").zoom(6f))
    }

    @Test fun previewUsesVisibleScreenDensityAndKeepsBothShaderAndDeviceBounds() {
        fun pass(percent: Int) = effect("shader",
            """<shader language="GLSL"><fragment output_width="$percent%" output_height="$percent%">void main(){ }</fragment></shader>""")
            .shader!!
        val large = pass(4000)
        val screens = mapOf(1 to .75f, 0 to 2.375f)
        assertEquals(3, large.previewScale(screens))
        assertEquals(1f, large.zoom(screens.getValue(1)))
        assertEquals(2.375f, large.zoom(screens.getValue(0)))
        assertEquals(2, large.previewScale(emptyMap()))
        assertEquals(3, large.previewScale(mapOf(0 to 5f)))
        assertEquals(1, large.previewScale(mapOf(1 to .7f)))
        assertEquals(2, pass(200).previewScale(screens))
        assertEquals(1, pass(100).previewScale(screens))
    }

    @Test fun historyRequiresBoundedLiteralLookupsAndOneMatchingFragmentDeclaration() {
        fun source(attr: String, size: Int, index: String) = """<shader language="GLSL"><fragment $attr><![CDATA[
            precision mediump float;
            uniform sampler2D rubyTexture;
            uniform lowp sampler2D historyTexture [$size];
            varying vec2 vTexCoord;
            void main() {
                gl_FragColor = mix(texture2D(rubyTexture, vTexCoord),
                    texture2D(historyTexture[ $index ], vTexCoord), 0.5);
            }
        ]]></fragment></shader>"""
        val attr = """history="7""""
        val good = source(attr, 7, "6")
        assertEquals(7, effect("shader", good).shader!!.history)
        assertEquals(1, effect("shader", source("""history="1"""", 1, "0")).shader!!.history)
        reject("shader", source("", 1, "0"))
        reject("shader", source(attr, 6, "0"))
        reject("shader", source("""history="8"""", 8, "7"))
        reject("shader", good.replace("fragment", "vertex"))
        reject("shader", good.replace("uniform lowp", "uniform sampler2D historyTexture[7]; uniform lowp"))
        for (index in listOf("-1", "7", "i", "0 + 1")) reject("shader", source(attr, 7, index))
    }

    @Test fun sevenFrameHistoryIsScreenLocalAndStarvesNeitherPausedNorSkippedFrames() {
        val top = FrameHistory(7)
        val bottom = FrameHistory(7)
        val frames = IntArray(8) { -1 }
        for (i in 0..23) {
            val no = i * 3L
            top.advance(no, 0)
            val here = top.slot(0)
            frames[here] = i
            top.advance(no, 0)
            assertEquals(here, top.slot(0))
            for (age in 0..7) assertEquals((i - age).coerceAtLeast(0), frames[top.slot(age)])
            assertEquals(0, bottom.slot(0))
        }
        top.advance(72L, 1) // Monotonic frame number after restore.
        assertTrue((1..7).all { top.slot(it) == top.slot(0) })
        top.advance(73L, 1)
        assertNotEquals(top.slot(1), top.slot(0))
        top.advance(7L, 1)
        assertTrue((1..7).all { top.slot(it) == top.slot(0) })
        top.advance(8L, 1)
        top.reset() // Hidden, resized or switched source.
        top.advance(9L, 1)
        assertTrue((1..7).all { top.slot(it) == top.slot(0) })
    }

    @Test fun removingShaderRevokesAllCopiesEvenIfReimportedBeforeRecorderResumes() {
        val loaded = ImportedEffect.Loaded()
        val source = """<shader language="GLSL"><fragment>void main(){ }</fragment></shader>"""
        fun copy() = effect("shader", source).also(loaded::track)
        val recording = copy()
        val preview = copy()
        assertNotNull(recording.forFrame()?.shader)
        loaded.revoke(preview.id)
        val reimported = copy()
        assertNull(recording.forFrame())
        assertNull(preview.forFrame())
        assertSame(reimported, reimported.forFrame())
    }

    @Test fun recordingFallsBackToUnfilteredPixelsOnlyWhenItsOwnLutIsDeleted() {
        val loaded = ImportedEffect.Loaded()
        val recording = effect("cube", "LUT_1D_SIZE 2\n1 1 1\n0 0 0").also(loaded::track)
        fun frame() = intArrayOf(0x7f112233).also { recording.forFrame()?.lut?.apply(it, 1f) }.single()
        loaded.revoke("different")
        assertEquals(0x7feeddcc, frame())
        loaded.revoke(recording.id)
        assertEquals(0x7f112233, frame())
    }

    private fun archive(vararg names: String): ByteArrayInputStream {
        val data = ByteArrayOutputStream()
        ZipOutputStream(data).use { zip ->
            for (name in names) {
                zip.putNextEntry(ZipEntry(name))
                zip.write("LUT_1D_SIZE 2\n0 0 0\n1 1 1".toByteArray())
                zip.closeEntry()
            }
        }
        return data.toByteArray().inputStream()
    }

    private fun pack(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test fun fullShaderPackKeepsAllNamesSearchableWithoutCreatingExtraPrograms() {
        // Synthetic pack. Three of the 67 filenames refer to identical content under other names.
        fun source(i: Int) = """<shader language="GLSL"><fragment>// local effect $i
            void main(){ gl_FragColor=vec4(1.); }</fragment></shader>""".toByteArray()
        val entries = List(64) { i -> "assets/Effect_$i.shader" to source(i) } +
            listOf("assets/Tube-Glow.shader" to source(7), "assets/LCD Screen.shader" to source(7),
                "assets/格栅.shader" to source(27))
        val scan = FilterScanner { label, ext, bytes ->
            val id = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
            ImportedFilter(id, label, FilterFormat.parse(id, ext, bytes).shader != null)
        }
        scan.readDocument("Local.APK.1", pack(*entries.toTypedArray()).inputStream())
        val result = scan.result
        val items = result.imported
        assertEquals(64, items.size)
        assertEquals(0, result.skipped)
        assertFalse(result.limited)
        assertTrue(items.all { it.isShader })
        assertEquals(3, result.aliases.values.sumOf { it.size })
        fun find(query: String) = items.matchingFilters(query, result.aliases)
        assertEquals(items, find("  "))
        assertEquals(listOf(items[7]), find(" TuBE gLow "))
        assertEquals(listOf(items[7]), find("lcd_screen"))
        assertEquals(listOf(items[27]), find("格栅"))
        assertEquals(listOf(items[27]), find("effect 27"))
        assertEquals(listOf(items[27]), find(items[27].id.take(12).uppercase()))
        assertTrue(find("missing").isEmpty())
        assertEquals("Effect_7", items[7].name)
    }

    @Test fun additionalImportsKeepEarlierLabelsWithoutChangingTheFilterOrExposingPaths() {
        val saved = ImportedFilter("a".repeat(64), "Classic", true)
        val newLabels = listOf("Pearl", "淡色", "Pearl")
        val previous = listOf("Neon", "Pearl", "../file", "path\\filter", "\u202eQuiet", " ", "x\nname", "x".repeat(81))
        val labels = filterAliases(newLabels, previous)
        assertEquals(listOf("Pearl", "淡色", "Neon"), labels)
        val lookup = mapOf(saved.id to labels)
        for (name in listOf("Classic", "Pearl", "淡色", "Neon")) {
            assertEquals(listOf(saved), listOf(saved).matchingFilters(name, lookup))
        }
        assertTrue(listOf(saved).matchingFilters("path", lookup).isEmpty())
        assertEquals(labels, filterAliases(newLabels, labels))
    }

    @Test fun manyAlternateNamesRemainBoundedAndMakeRoomForTheLatestImport() {
        val labels = List(1000) { "curve-$it" }
        val saved = filterAliases(labels, emptyList())
        assertEquals(labels.take(64), saved)
        assertEquals(listOf("latest") + saved.take(63), filterAliases(listOf("latest"), saved))
    }

    @Test fun alternateLabelsKeepStoredIdentityAndCannotDisguiseShaderAsData() {
        val stored = ImportedFilter("abcdef".repeat(10) + "1234", "Stored", true)
        val scan = FilterScanner { _, _, _ -> stored }
        scan.readDocument("pack.zip", archive("x/Rename.shader", "y/Rename.shader", "bad.cube",
            "../outside.shader", "bin/\u202EAlternate.shader"))
        assertEquals(listOf(stored), scan.result.imported)
        assertEquals(listOf("Rename", "Alternate"), scan.result.aliases[stored.id])
        assertEquals(1, scan.result.skipped)
        assertTrue(scan.result.imported.matchingFilters("rename", emptyMap()).isEmpty())
    }

    @Test fun collidingNamesFromNestedPacksKeepTheirIdentitiesDuringSearchAndRemoval() {
        val curves = listOf("0 0 0\n1 1 1", "1 1 1\n0 0 0", "0 0 0\n1 0 0")
            .map { "LUT_1D_SIZE 2\n$it".toByteArray() }
        val inner = pack("same/Glow.CuBe" to curves[0], "other/Glow.cube" to curves[1])
        val outer = pack("same/set.ZIP" to inner, "more/glow.CUBE" to curves[2],
            "other/Neutral.cube" to curves[0])
        val scanner = FilterScanner { name, ext, data ->
            val id = java.security.MessageDigest.getInstance("SHA-256").digest(data)
                .joinToString("") { "%02x".format(it) }
            ImportedFilter(id, name, FilterFormat.parse(id, ext, data).shader != null)
        }
        scanner.readDocument("filters.zip", outer.inputStream())
        val items = scanner.result.imported
        val labels = items.filterDisplayNames()
        assertEquals(3, labels.values.distinct().size)
        assertEquals(labels, items.reversed().filterDisplayNames())
        for (item in items) {
            val label = labels.getValue(item.id)
            assertEquals("${item.id.take(8)} · ${item.name}", label)
            assertEquals(listOf(item), items.matchingFilters(label.substringBefore(' '), emptyMap()))
        }
        assertEquals(listOf(items.first()), items.matchingFilters("Neutral", scanner.result.aliases))
        assertEquals("Glow", items.take(1).filterDisplayNames().getValue(items.first().id))
    }

    @Test fun collidingDigestPrefixesExtendOnlyForAmbiguousNames() {
        val first = ImportedFilter("a".repeat(64), "Sky", false)
        val second = ImportedFilter("a".repeat(12) + "b".repeat(52), "Sky", false)
        val unique = ImportedFilter("b".repeat(64), "Morning", false)
        val labels = listOf(first, second, unique).filterDisplayNames()
        assertNotEquals(labels.getValue(first.id), labels.getValue(second.id))
        assertEquals(unique.name, labels.getValue(unique.id))
    }

    @Test fun nestedContainersUseTheSameParserAndDeduplicateFilterContent() {
        val curve = "LUT_1D_SIZE 2\n1 1 1\n0 0 0".toByteArray()
        val palette = "GIMP Palette\n0 0 0\n255 255 255".toByteArray()
        val nested = pack("assets/one.cube" to curve, "classes.dex" to palette, "../escape.cube" to curve)
        val inner = pack("bag.APK.1" to nested, "safe.gpl" to palette)
        val outer = pack("data/set.ZIP.1" to inner, "duplicate.cube" to curve, "../unsafe.zip" to nested)
        val scanned = mutableListOf<String>()
        val scan = FilterScanner { name, ext, bytes ->
            scanned += name
            val effect = FilterFormat.parse(name, ext, bytes)
            assertNotNull(effect.lut)
            ImportedFilter(bytes.contentHashCode().toString(), name, false)
        }
        scan.readDocument("all.zip", outer.inputStream())
        assertEquals(listOf("one", "safe", "duplicate"), scanned)
        assertEquals(2, scan.result.imported.size)
        assertEquals(2, scan.result.skipped)
        assertFalse(scan.result.limited)
    }

    @Test fun nestedArchiveDepthAndDamageDoNotHideOuterEntries() {
        val nested = archive("deep.cube").readBytes()
        val overDepth = pack("sub.zip" to pack("more.zip" to nested))
        val outer = pack("levels.zip" to overDepth, "broken.zip" to nested.copyOf(13),
            "valid.zip" to archive("good.cube").readBytes())
        val scan = FilterScanner { name, _, _ -> ImportedFilter(name, name, false) }
        scan.readDocument("all.zip", outer.inputStream())
        assertEquals(listOf("good"), scan.result.imported.map { it.name })
        assertEquals(1, scan.result.skipped)
        assertTrue(scan.result.limited)
    }

    @Test fun oversizedNestedMemberAndCancellationNeverEnableAnInnerFilter() {
        val inner = archive("inside.cube").readBytes()
        val tooLarge = inner.copyOf(4 * 1024 * 1024 + 1)
        val outer = pack("large.zip" to tooLarge, "normal.zip" to archive("good.cube").readBytes())
        val scan = FilterScanner { name, _, _ -> ImportedFilter(name, name, false) }
        scan.readDocument("set.zip", outer.inputStream())
        assertEquals(listOf("good"), scan.result.imported.map { it.name })
        assertTrue(scan.result.limited)

        val cancel = FilterScanner { _, _, _ -> fail("cancelled nested entry"); null }
        var checks = 0
        cancel.checkActive = {
            // Outer member, data, EOF, inner member.
            if (++checks == 4) throw java.util.concurrent.CancellationException()
        }
        val failure = runCatching {
            cancel.readDocument("filters.zip", pack("inner.zip" to inner).inputStream())
        }.exceptionOrNull()
        assertTrue(failure is java.util.concurrent.CancellationException)
        assertTrue(cancel.result.imported.isEmpty())
    }

    @Test fun nestedExpansionCountsAgainstSharedArchiveAndTreeBudgets() {
        val busy = archive(*Array(2100) { "ignored$it.txt" }).readBytes()
        val scan = FilterScanner { name, _, _ -> ImportedFilter(name, name, false) }
        scan.readDocument("first.zip", pack("inner.zip" to busy, "hidden.cube" to byteArrayOf(1)).inputStream(), more = true)
        scan.readDocument("second.zip", archive("usable.cube"))
        assertEquals("usable", scan.result.imported.single().name)
        assertTrue(scan.result.limited)
    }

    @Test fun nestedIgnoredDataCannotExhaustLaterDocuments() {
        val compressed = ByteArrayOutputStream()
        ZipOutputStream(compressed).use { out ->
            out.putNextEntry(ZipEntry("unrelated.bin"))
            val block = ByteArray(64 * 1024)
            repeat(513) { out.write(block) }
        }
        val scan = FilterScanner { name, _, _ -> ImportedFilter(name, name, false) }
        val first = pack("inner.zip" to compressed.toByteArray(), "hidden.cube" to byteArrayOf(1))
        scan.readDocument("first.zip", first.inputStream(), more = true)
        scan.readDocument("second.zip", archive("usable.cube"))
        assertEquals("usable", scan.result.imported.single().name)
        assertTrue(scan.result.limited)
    }

    @Test fun archiveByMagicDeduplicatesAndNeverExtractsPaths() {
        val seen = mutableListOf<String>()
        val scan = FilterScanner { name, ext, bytes ->
            seen += name
            effect(ext, bytes.decodeToString())
            ImportedFilter("same", name, false)
        }
        scan.readDocument("content.apk.1", archive("classes.dex", "assets/set/one.cube", "../outside.cube",
            "in/folder.zip", "other/two.cube", "/path.cube", "a\\b.cube"))
        assertEquals(listOf("one", "two"), seen)
        assertEquals(1, scan.result.imported.size)
        assertEquals(3, scan.result.skipped)
        assertFalse(scan.limited)
    }

    @Test fun mixedFolderPrioritisesLooseFiltersAndRenamedApksOverOtherArchives() {
        val scan = FilterScanner { name, _, _ -> ImportedFilter(name, name, false) }
        scan.addFile("root/a.zip", "a.zip")
        scan.addFile("root/ignore", "cart.gba")
        scan.addFile("root/sub/b", "b.APK.1")
        scan.addFile("root/sub/c", "c.CuBe")
        scan.visitFiles { id, name, more ->
            val stream = when (id) {
                "root/sub/c" -> "LUT_1D_SIZE 2\n0 0 0\n1 1 1".byteInputStream()
                "root/sub/b" -> archive("classes.dex", "assets/b.cube")
                "root/a.zip" -> archive("filters/nested/a.cube")
                else -> error("unrelated file was opened")
            }
            scan.readDocument(name, stream, more)
        }
        assertEquals(listOf("c", "b", "a"), scan.result.imported.map { it.name })
        assertFalse(scan.result.limited)
    }

    @Test fun busyArchiveCannotConsumeTheEntireFolderEntryBudget() {
        val scan = FilterScanner { name, _, _ -> ImportedFilter(name, name, false) }
        scan.addFile("unrelated", "a.apk")
        scan.addFile("selected", "b.apk.1")
        scan.visitFiles { id, name, more ->
            val stream = if (id == "unrelated") archive(*Array(4100) { "res/$it.bin" })
                else archive("assets/usable.cube")
            scan.readDocument(name, stream, more)
        }
        assertEquals("usable", scan.result.imported.single().name)
        assertTrue(scan.result.limited)
    }

    @Test fun oversizedLooseShaderDoesNotDrainTheFolderOrHideRenamedZips() {
        val large = ByteArray(FilterFormat.SHADER_LIMIT * 4).inputStream()
        val scan = FilterScanner { name, _, _ -> ImportedFilter(name, name, false) }
        scan.addFile("pack", "Library.ZIP.1")
        scan.addFile("large", "huge.shader")
        scan.visitFiles { id, name, more ->
            if (id == "large") scan.readDocument(name, large, more)
            else scan.readDocument(name, archive("effects/usable.cube"), more)
        }
        assertTrue(large.available() > 0)
        assertEquals(1, scan.result.skipped)
        assertEquals("usable", scan.result.imported.single().name)
        assertFalse(scan.result.limited)
    }

    @Test fun largeIgnoredEntryLeavesRoomForLaterArchivesAndNeverDrainsTheRest() {
        val data = ByteArrayOutputStream()
        ZipOutputStream(data).use { zip ->
            zip.putNextEntry(ZipEntry("classes.dex"))
            val block = ByteArray(64 * 1024)
            repeat(513) { zip.write(block) }
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("must-not-be-read.cube"))
            zip.closeEntry()
        }
        val scan = FilterScanner { name, _, _ -> ImportedFilter(name, name, false) }
        scan.readDocument("first.apk", data.toByteArray().inputStream(), more = true)
        scan.readDocument("second.zip", archive("assets/usable.cube"))
        assertEquals("usable", scan.result.imported.single().name)
        assertTrue(scan.result.limited)
    }

    @Test fun cancellingAnArchiveScanStopsBeforeStorage() {
        val scan = FilterScanner { _, _, _ -> fail("cancelled entry"); null }
        var checks = 0
        scan.checkActive = {
            if (++checks == 2) throw java.util.concurrent.CancellationException()
        }
        val failure = runCatching {
            scan.readDocument("user.zip", archive("lut.cube", "other.cube"))
        }.exceptionOrNull()
        assertTrue(failure is java.util.concurrent.CancellationException)
        assertTrue(scan.result.imported.isEmpty())
    }

    @Test fun archiveSizeLimitAndCancelledEnumeration() {
        val scan = FilterScanner { _, _, _ -> fail("oversized entry"); null }
        scan.readDocument("big.shader", ByteArray(FilterFormat.SHADER_LIMIT + 1).inputStream())
        assertEquals(1, scan.result.skipped)
        repeat(4096) { assertTrue(scan.next()) }
        assertFalse(scan.next())
        assertTrue(scan.limited)
    }
}
