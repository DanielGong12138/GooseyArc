// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePagesTest {
    private val screens = LiveRegion.split(256, 384, true)
    private fun pixels() = AssistImage(8, 8, IntArray(64) { if (it in 10..14) 0 else -1 })
    private fun region(i: Int) = screens[i].subregion(PxRect(2, 2, 10, 10))
    private fun row(text: String, i: Int = 0) = requireNotNull(TextTile(pixels(), text).at(region(i)))

    @Test fun failedCompactMaskBelongsOnlyToItsCapture() = runBlocking {
        val image = pixels()
        val prepared = requireNotNull(GlyphReader.compactMask(image, "auto"))
        val tile = TextTile(image, null, prepared = prepared)
        val seen = mutableListOf<GlyphReader.PreparedMask?>()
        readPreparedPages(flow { emit(listOf(TileAt(region(0), tile))) }) { crop, mask ->
            assertSame(image, crop)
            seen.add(mask)
            "Found"
        }.collect { }
        assertSame(prepared, seen.single())
        assertTrue(tile.resolved && tile.pendingMask == null)
        assertTrue(TextTile(pixels(), null, prepared = prepared).pendingMask == null)
        assertTrue(TextTile(image, "known", prepared = prepared).pendingMask == null)
        image.argb.fill(-1)
        val blank = requireNotNull(GlyphReader.compactMask(image, "auto"))
        assertTrue(blank.bits == null && prepared.bits != null)
        assertTrue(GlyphReader.compact(blank, "auto") == null)
        assertTrue(GlyphReader.compactMask(image, "zh-CN") == null)
    }

    @Test fun recoveredRowsNeverBorrowTheParagraphMask() = runBlocking {
        val pixels = IntArray(40 * 31) { i -> if (i % 40 in 6..25 && (i / 40 in 2..10 || i / 40 in 17..25)) 0 else -1 }
        val img = AssistImage(40, 31, pixels)
        val prepared = requireNotNull(GlyphReader.compactMask(img, "en"))
        val tile = TextTile(img, null, prepared = prepared)
        val seen = mutableListOf<GlyphReader.PreparedMask?>()
        readPreparedPages(flow { emit(listOf(TileAt(screens[0].subregion(PxRect(0, 0, 40, 31)), tile))) }) { crop, mask ->
            seen.add(mask)
            if (crop === img) null else "line"
        }.collect { }
        assertEquals(listOf(prepared, null, null), seen)
        assertTrue(tile.resolved && tile.pendingMask == null)
    }

    @Test fun oneUnreadableRowDoesNotHideTheOthersOrReceiveTheirTranslation() = runBlocking {
        val px = IntArray(40 * 31) { -1 }
        for (first in listOf(1,11,21)) for (y in first..first+7)
            for (x in 2..28 step 3) px[y*40 + x] = 0
        val tile = TextTile(AssistImage(40,31,px), null)
        val top = screens[0].subregion(PxRect(5,10,45,41))
        val bottom = screens[1].subregion(PxRect(23,70,63,101))
        var calls = 0
        var result = emptyList<Reading>()
        readPages(flow { emit(listOf(TileAt(top,tile), TileAt(bottom,tile))) }) {
            when (++calls) {
                2 -> "Read the book."
                3 -> error("unreadable middle line")
                4 -> "Go west."
                else -> null
            }
        }.collect { result = it }
        assertEquals(4, calls)
        assertEquals(listOf("Read the book.", "Go west.", "Read the book.", "Go west."), result.map { it.text })
        assertEquals(listOf(10,30,262,282), result.map { it.region.crop.top })
        assertEquals(listOf(6,6,24,24), result.map { it.region.crop.left })
        assertTrue(result.all { it.region.fits(256,384) && it.image.height == 10 })
        assertSame(result[0].image, result[2].image)
        val stale = result.first().image.argb.clone().apply { this[1] = 0 }
        assertTrue(!result.first().region.matchesCrop(result.first().image, stale))
    }

    @Test fun targetLanguageFooterDoesNotHideTheForeignParagraphInItsCrop() = runBlocking {
        val paragraph = "The gate at the end\nof the road is open."
        val text = "$paragraph\nA/B:返回"
        val seen = mutableListOf<Pair<String, String>>()
        var drawn: String? = null
        watchPages(flow { emit(listOf(row(text))) }, GameLanguage.AUTO, translate = { part, lang ->
            seen.add(lang to part)
            if (lang == "en") "路尽头的门开了。" else null
        }) { drawn = it.singleOrNull()?.translation }
        assertEquals(listOf("en" to paragraph, "zh-CN" to "A/B:返回"), seen)
        assertEquals("路尽头的门开了。\nA/B:返回", drawn)
        assertEquals(listOf(text), GameLanguage.scriptBlocks(text, "en"))
        val mixed = "今日\nあの村に行こう\nA/B:戻る"
        assertEquals(listOf(mixed), GameLanguage.scriptBlocks(mixed, GameLanguage.AUTO))
    }

    @Test fun neighbouringScriptsUseSeparateSourcesAndKeepTheirRowsWhenOneFails() = runBlocking {
        val text = "Du bist hier.\nWe need your help!\nIl est ici.\n먼저 가세요.\nもう行く。"
        val seen = mutableListOf<String>()
        var drawn: String? = null
        watchPages(flow { emit(listOf(row(text))) }, GameLanguage.AUTO, translate = { _, src ->
            seen.add(src)
            if (src == "fr") null else src
        }) { drawn = it.singleOrNull()?.translation }
        assertEquals(listOf("de", "en", "fr", "ko", "ja"), seen)
        assertEquals("de\nen\nIl est ici.\nko\nja", drawn)
    }

    @Test fun freshTranslationPublishesImmediatelyAndHiddenResultsCannotReattach() {
        val draws = mutableListOf<LiveFramePainter?>()
        val view = LivePresentation { draws += it }
        view.show(true)
        val first = listOf(Replacement(row("Follow me!"), "跟我来！"))
        view.replace(first)
        assertEquals(first, draws.last()?.crops?.rows)
        val count = draws.size
        view.replace(first)
        assertEquals(count, draws.size)
        view.show(false)
        val second = listOf(Replacement(row("Hold on."), "等等。"))
        view.replace(second)
        assertEquals(null, draws.last())
        view.show(true)
        assertEquals(second, draws.last()?.crops?.rows)
        view.replace(emptyList())
        assertEquals(null, draws.last())
    }

    @Test fun slowFontSearchDoesNotBlockAnotherScreenAndMovesWithPixels() = runBlocking {
        val fast = TextTile(pixels(), "Start")
        val other = TextTile(pixels(), null)
        val called = CompletableDeferred<Unit>()
        val moved = CompletableDeferred<Unit>()
        val frames = flow {
            emit(listOf(TileAt(region(0), fast), TileAt(region(1), other)))
            called.await()
            moved.await()
            emit(listOf(TileAt(region(0), other)))
        }
        var attempts = 0
        val visible = mutableListOf<Reading>()
        withTimeout(2000) {
            readPages(frames) {
                attempts++
                called.complete(Unit)
                moved.await()
                yield()
                "Done"
            }.collect {
                visible.addAll(it)
                if (it.any { r -> r.text == "Start" }) moved.complete(Unit)
            }
        }
        assertEquals(1, attempts)
        assertEquals("Start", visible.first().text)
        assertEquals("Done", visible.last().text)
        assertEquals(region(0), visible.last().region)
        assertSame(other.image, visible.last().image)
    }

    @Test fun cancellationDropsObsoleteResultWhileUnchangedAndRepeatedLabelsRemain() = runBlocking {
        val obsolete = CompletableDeferred<Unit>()
        val seen = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val frames = flow {
            emit(listOf(row("old"), row("new", 1)))
            seen.await()
            obsolete.await()
            emit(listOf(row("new"), row("new", 1)))
            stopped.await()
        }
        val calls = mutableListOf<String>()
        val pages = mutableListOf<List<Replacement>>()
        withTimeout(2000) {
            watchPages(frames, "en", null, { text, _ ->
                calls.add(text)
                if (text == "old") {
                    obsolete.complete(Unit)
                    try { awaitCancellation() } finally { stopped.complete(Unit) }
                }
                "ok"
            }) {
                pages.add(it)
                if (it.size == 1) seen.complete(Unit)
            }
        }
        assertEquals(1, calls.count { it == "new" })
        assertTrue(pages.flatten().none { it.reading.text == "old" })
        assertEquals(listOf(region(0), region(1)), pages.last().map { it.reading.region })
    }

    @Test fun dialogueRunsBeforeSmallFragmentsWithoutChangingScreenOrder() = runBlocking {
        val first = TileAt(region(0), TextTile(pixels(), null))
        val wide = TileAt(screens[0].subregion(PxRect(0, 16, 80, 24)),
            TextTile(AssistImage(80, 8, IntArray(640) { if (it in 90..150) 0 else -1 }), null))
        val order = mutableListOf<Int>()
        var last = emptyList<String>()
        readPages(flow { emit(listOf(first, wide)) }) {
            order += it.width
            it.width.toString()
        }.collect { rows -> last = rows.map { it.text } }
        assertEquals(listOf(80, 8), order)
        assertEquals(listOf("8", "80"), last)
    }

    @Test fun lookupReusesTextNotGeometryAndEvictsOldEntries() = runBlocking {
        val calls = mutableListOf<String>()
        val rendered = mutableListOf<Replacement>()
        val frames = flow {
            for (key in listOf("a", "b", "a") + (1..128).map { "n$it" } + "a") {
                emit(listOf(row(key, if (calls.size == 2) 1 else 0)))
                yield()
            }
        }
        watchPages(frames, "en", null, { text, _ -> calls.add(text); "translated $text" }) { rendered.addAll(it) }
        assertEquals(2, calls.count { it == "a" })
        assertEquals(region(1), rendered[2].reading.region)
        assertEquals("translated a", rendered.last().translation)
    }

    @Test fun failedLookupCanRecoverWhenTextReturns() = runBlocking {
        var tries = 0
        var last = emptyList<Replacement>()
        val frames = flow {
            emit(listOf(row("Ready")))
            yield()
            emit(listOf(row("Ready", 1)))
            emit(emptyList())
            emit(listOf(row("Ready")))
        }
        watchPages(frames, "en", null, { _, _ -> if (++tries == 1) null else "就绪" }) { last = it }
        assertEquals(2, tries)
        assertEquals("就绪", last.single().translation)
    }

    @Test fun oneBadFontDoesNotCancelAnotherBlockOrTheNextFrame() = runBlocking {
        val broken = TextTile(pixels(), null)
        val clean = TextTile(pixels(), null)
        var last = emptyList<Reading>()
        readPages(flow { emit(listOf(TileAt(region(0), broken), TileAt(region(1), clean))) }) {
            if (it === broken.image) error("Font unavailable")
            "Ready"
        }.collect { last = it }
        assertSame(clean.image, last.single().image)
        assertTrue(broken.resolved)
    }

    @Test fun separateScreenHintsDisambiguateOnlyWeakReadings() {
        val rows = listOf(
            row("Un secret"), row("Je suis ici"), row("Nous avons une chance"),
            row("Un secret", 1), row("Buenos días", 1), row("Tengo una llave", 1),
            row("Take the long road", 0),
        )
        assertEquals(listOf("fr", "fr", "fr", "es", "es", "es", "en"), GameLanguage.sources(rows, "auto"))
        assertEquals(List(rows.size) { "en" }, GameLanguage.sources(rows, "en"))
        val han = listOf(row("天空"), row("打開背包"), row("關門"), row("打開地圖"), row("开门"))
        assertEquals(listOf("zh-TW", "zh-TW", "zh-TW", "zh-TW", "zh-CN"), GameLanguage.sources(han, "auto"))
    }

    @Test fun contextChangesDoNotReuseAnOldLanguage() = runBlocking {
        val pages = flow {
            emit(listOf(row("Un secret"), row("Tu as une clé"), row("Ils sont dans la maison")))
            yield()
            emit(listOf(row("Un secret"), row("Tengo una llave"), row("Estamos en el pueblo")))
        }
        val observed = mutableListOf<String>()
        watchPages(pages, "auto", null, { text, lang ->
            if (text == "Un secret") observed.add(lang)
            lang
        }) {}
        assertEquals(listOf("fr", "es"), observed)
    }

    @Test fun anUnrelatedSlowMatchCannotHoldAReadyTileIndefinitely() = runBlocking {
        val fast = TextTile(pixels(), null)
        val slow = TextTile(pixels(), null)
        val seen = CompletableDeferred<Unit>()
        val frames = flow { emit(listOf(TileAt(region(0), fast), TileAt(region(0), slow))) }
        withTimeout(1500) {
            readPages(frames) {
                if (it === fast.image) "Quick" else { seen.await(); null }
            }.collect { if (it.singleOrNull()?.text == "Quick") seen.complete(Unit) }
        }
        assertTrue(seen.isCompleted)
    }

    @Test fun finishingAnotherScreenDoesNotPublishAnIncompleteGroup() = runBlocking {
        val top = TextTile(pixels(), null)
        val bottom = TextTile(pixels(), null)
        val late = TextTile(pixels(), null)
        val frames = flow {
            emit(listOf(TileAt(region(0), top), TileAt(region(1), bottom), TileAt(region(0), late)))
        }
        val release = CompletableDeferred<Unit>()
        var first = emptyList<Reading>()
        var last = emptyList<Reading>()
        withTimeout(1500) {
            readPages(frames) {
                when {
                    it === top.image -> "Un secret"
                    it === bottom.image -> "Go down"
                    else -> { release.await(); "Ouvrez la porte" }
                }
            }.collect { page ->
                if (page.isNotEmpty() && first.isEmpty()) {
                    first = page
                    release.complete(Unit)
                }
                last = page
            }
        }
        assertEquals(listOf("Go down"), first.map { it.text })
        assertEquals(listOf("Un secret", "Go down", "Ouvrez la porte"), last.map { it.text })
    }

    @Test fun eachReadySiblingJoinsTheSameInferenceTurn() = runBlocking {
        val worker = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        val batches = mutableListOf<List<Int>>()
        val batch = TranslationBatch(worker, dense = false) { inputs, _ ->
            batches.add(inputs.map { it.first() })
            Array(inputs.size) { inputs[it] }
        }
        val group = (1..8).map { row(it.toString()) }
        var result = emptyList<Replacement>()
        withTimeout(1500) {
            watchPages(flow { emit(group + group.first()) }, "en", worker, { text, _ ->
                batch.submit(intArrayOf(text.toInt()))?.first()?.toString()
            }) { result = it }
        }
        assertEquals(listOf((1..8).toList()), batches)
        assertEquals(9, result.size)
    }

    @Test fun aRepeatedCachedPageDoesNotScheduleAnEmptyBatch() = runBlocking {
        val loop = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        var dispatches = 0
        val worker = object : CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                dispatches++
                loop.dispatch(context, block)
            }
        }
        val ready = CompletableDeferred<Unit>()
        var translated = 0
        withTimeout(2000) {
            watchPages(flow {
                emit(listOf(row("North"), row("South", 1)))
                ready.await()
                val before = dispatches
                repeat(6) { emit(listOf(row("North"), row("South", 1))) }
                assertEquals(before, dispatches)
            }, "en", worker, { text, _ -> translated++; "done $text" }) {
                if (it.size == 2) ready.complete(Unit)
            }
        }
        assertEquals(2, translated)
    }

    @Test fun rejectedSegmentsAreNeverCached() {
        val cache = RecentTranslations()
        for (invalid in listOf(" ", "a<unk>b", "�")) cache["part"] = invalid
        assertEquals(null, cache["part"])
        cache["part"] = "片段"
        assertEquals("片段", cache["part"])
    }

    @Test fun repeatedClausesShareOnlyMatchingTokensAndKeepIndependentReplies() = runBlocking {
        val worker = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        val a = intArrayOf(1, 32)
        val b = intArrayOf(2, 1)
        assertEquals(a.contentHashCode(), b.contentHashCode())
        val runs = mutableListOf<List<Int>>()
        val batch = TranslationBatch(worker, dense = false) { inputs, _ ->
            runs += inputs.map { it.first() }
            Array(inputs.size) { index -> inputs[index].takeUnless { it.first() == 2 } }
        }
        val requests = listOf(a, a, b, intArrayOf(3), b, a, a, a, a)
            .map { tokens -> async { batch.submit(tokens.copyOf()) } }
        val results = requests.map { it.await() }
        // Eight callers are admitted per turn. A duplicate must never jump the queue.
        assertEquals(listOf(listOf(1, 2, 3), listOf(1)), runs)
        assertEquals(listOf(1, 1, null, 3, null, 1, 1, 1, 1), results.map { it?.first() })
        results.first()!![0] = 9
        assertEquals(1, results[1]!!.first())
    }

    @Test fun cancellingSharedClausesStopsInferenceOnlyAfterTheLastWaiter() = runBlocking {
        val worker = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        val requests = mutableListOf<kotlinx.coroutines.Deferred<IntArray?>>()
        val observed = mutableListOf<Pair<Int, Boolean>>()
        val batch = TranslationBatch(worker, dense = true) { inputs, stop ->
            requests.first().cancel()
            observed += inputs.size to stop.get()
            if (requests.size == 3) {
                requests.drop(1).forEach { it.cancel() }
                observed += inputs.size to stop.get()
            }
            Array(inputs.size) { inputs[it] }
        }
        repeat(2) { requests += async { batch.submit(intArrayOf(8)) } }
        assertEquals(8, requests.last().await()!!.first())
        assertTrue(requests.first().isCancelled)
        requests.clear()
        repeat(3) { requests += async { batch.submit(intArrayOf(9)) } }
        requests.forEach { it.join() }
        assertTrue(requests.all { it.isCancelled })
        assertEquals(listOf(1 to false, 1 to false, 1 to true), observed)
    }

    @Test fun pageBatchKeepsOrdinalsSkipsObsoleteRequestsAndDrainsRemainder() = runBlocking {
        val sizes = mutableListOf<Int>()
        val worker = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        val batch = TranslationBatch(worker, dense = false) { inputs, _ ->
            sizes.add(inputs.size)
            Array(inputs.size) { inputs[it].takeIf { ids -> ids[0] != 3 } }
        }
        val pending = (1..12).map { i -> async { batch.submit(intArrayOf(i))?.first() } }
        yield()
        pending[1].cancel()
        val actual = pending.filterNot { it.isCancelled }.map { it.await() }
        assertEquals(listOf(1, null, 4, 5, 6, 7, 8, 9, 10, 11, 12), actual)
        assertEquals(listOf(8, 3), sizes)
    }

    @Test fun densePagesRespectTokenBudgetAndNeverMovePastLongInputs() = runBlocking {
        val worker = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        suspend fun check(sizes: List<Int>, expected: List<Int>) {
            val runs = mutableListOf<Int>()
            val batch = TranslationBatch(worker, dense = true) { inputs, _ ->
                runs.add(inputs.size)
                Array(inputs.size) { inputs[it] }
            }
            val pending = sizes.mapIndexed { i, size -> async { batch.submit(IntArray(size) { i })?.first() } }
            assertEquals(sizes.indices.toList(), pending.map { it.await() })
            assertEquals(expected, runs)
        }
        check(List(25) { 5 }, listOf(24, 1))
        check(List(16) { 16 }, listOf(10, 6))
        check(List(21) { if (it == 12) 17 else 3 }, listOf(12, 8, 1))
        check(List(20) { if (it == 0) 17 else 4 }, listOf(8, 12))
    }

    @Test fun longManualSelectionPreservesRowsAndNeverSplitsAName() = runBlocking {
        val lines = (1..28).map { "The gate will close in $it seconds." }
        val src = lines.joinToString("\n")
        assertTrue(src.length > 512)
        assertEquals(src, translatePage(src, "en", "ja") { it })
        assertEquals(null, translatePage("A".repeat(514), "en", "ja") { "truncated" })
    }
}
