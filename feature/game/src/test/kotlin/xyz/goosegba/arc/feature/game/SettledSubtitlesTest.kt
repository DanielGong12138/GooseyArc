// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettledSubtitlesTest {
    private val screens = LiveRegion.split(256, 384, true)
    private var ms = 0L
    private fun now() = ms * 1_000_000L
    private fun row(text: String, screen: Int = 0, at: Long = ms): Replacement {
        val pixels = AssistImage(8, 8, IntArray(64) { if (it in 10..14) 0 else -1 })
        val box = screens[screen].subregion(PxRect(2, 2, 10, 10))
        return Replacement(requireNotNull(TextTile(pixels, text, at * 1_000_000L).at(box)), text)
    }

    @Test fun aGrowingLineResetsOnlyItsOwnDeadline() = runBlocking {
        var drawn = emptyList<Replacement>()
        val gate = SettledSubtitles(this, { drawn = it }, ::now)
        val other = row("Blue", 1)
        gate.replace(listOf(row("B"), other))
        ms = 70
        val part = row("Blu")
        gate.replace(listOf(part, other))
        ms = 109
        gate.replace(listOf(part, other))
        assertTrue(drawn.isEmpty())
        ms = 110
        val final = row("Blue")
        gate.replace(listOf(final, other))
        assertEquals(listOf(other), drawn)
        ms = 219
        gate.replace(listOf(final, other))
        assertEquals(listOf(other), drawn)
        ms = 220
        gate.replace(listOf(final, other))
        assertEquals(listOf(final, other), drawn)
    }

    @Test fun freshPixelsKeepTheSameTextButNeverReuseThePreviousPageAfterBlank() = runBlocking {
        var drawn = emptyList<Replacement>()
        val gate = SettledSubtitles(this, { drawn = it }, ::now)
        gate.replace(listOf(row("Continue")))
        ms = 110
        val newer = row("Continue")
        gate.replace(listOf(newer))
        assertEquals(listOf(newer), drawn)
        gate.replace(emptyList())
        gate.replace(listOf(row("Continue")))
        assertTrue(drawn.isEmpty())
        gate.replace(emptyList())
    }

    @Test fun repeatedBackgroundDuringInferenceKeepsOriginalTimeAndLatestPixels() = runBlocking {
        val translated = CompletableDeferred<Unit>()
        var drawn = emptyList<Replacement>()
        val latest = row("Carry on.", at = 160).reading
        val gate = SettledSubtitles(this, { drawn = it }, ::now)
        try {
            var calls = 0
            watchPages(flow {
                emit(listOf(row("Carry on.").reading))
                ms = 90
                emit(listOf(row("Carry on.").reading))
                ms = 160
                emit(listOf(latest))
                ms = 170
                translated.complete(Unit)
            }, "en", translate = { _, _ ->
                calls++
                translated.await()
                "继续。"
            }, show = gate::replace)
            assertEquals(1, calls)
            assertEquals("继续。", drawn.singleOrNull()?.translation)
            assertTrue(latest.image === drawn.single().reading.image)
        } finally {
            gate.replace(emptyList())
        }
    }

    @Test fun blankTextChangeAndScreenChangeResetPendingAge() = runBlocking {
        for (interruption in listOf("blank", "change", "swap")) {
            ms = 0
            val translated = CompletableDeferred<Unit>()
            var drawn = emptyList<Replacement>()
            val gate = SettledSubtitles(this, { drawn = it }, ::now)
            val current = row("Please wait.", if (interruption == "swap") 1 else 0, 160)
            try {
                watchPages(flow {
                    emit(listOf(row("Please wait.").reading))
                    ms = 95
                    if (interruption == "blank") emit(emptyList())
                    if (interruption == "change") emit(listOf(row("New page").reading))
                    ms = 160
                    emit(listOf(current.reading))
                    ms = 170
                    translated.complete(Unit)
                }, "en", translate = { _, _ -> translated.await(); "请稍候。" }, show = gate::replace)
                assertTrue(interruption, drawn.isEmpty())
                ms = 270
                gate.replace(listOf(current))
                assertEquals(interruption, current, drawn.single())
            } finally {
                gate.replace(emptyList())
            }
        }
    }

    @Test fun inferenceTimeCountsTowardTheQuietInterval() = runBlocking {
        var drawn = emptyList<Replacement>()
        val gate = SettledSubtitles(this, { drawn = it }, ::now)
        val text = row("Leave by the west gate.")
        watchPages(flow { emit(listOf(text.reading)) }, "en", translate = { _, _ ->
            ms = 180
            "从西门出去。"
        }, show = gate::replace)
        assertEquals("从西门出去。", drawn.single().translation)
    }

    @Test fun staticFrameWakesWithoutAnotherReadingAndNeverShowsSupersededText() = runBlocking {
        val drawn = mutableListOf<String>()
        val ready = CompletableDeferred<Unit>()
        val gate = SettledSubtitles(this, { rows ->
            rows.forEach { drawn.add(it.translation) }
            if (rows.isNotEmpty()) ready.complete(Unit)
        }, ::now)
        gate.replace(listOf(row("Wait")))
        ms = 80
        gate.replace(listOf(row("Wait here.")))
        assertTrue(drawn.isEmpty())
        ms = 190
        withTimeout(2_000) { ready.await() }
        assertEquals(listOf("Wait here."), drawn)
    }

    @Test fun clearingOrLeavingTheSessionCannotReviveASubtitle() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val drawn = mutableListOf<String>()
        val gate = SettledSubtitles(scope, { rows -> rows.forEach { drawn.add(it.translation) } }, ::now)
        try {
            gate.replace(listOf(row("One")))
            gate.replace(emptyList())
            ms = 120
            delay(140)
            assertTrue(drawn.isEmpty())
            gate.replace(listOf(row("Two")))
        } finally {
            scope.cancel()
        }
        ms = 250
        delay(140)
        assertTrue(drawn.isEmpty())
    }
}
