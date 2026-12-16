// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** New dialogue, independent of the OCR evaluation corpus. Check input to the
 * model and original line attribution without relying on a particular translation. */
class DialogueBoundaryTest {
    private suspend fun checkGroups(vararg groups: String) {
        val source = groups.joinToString("\n")
        val calls = mutableListOf<String>()
        val parts = translatePageParts(source, "en", "fr") { calls.add(it); "[$it]" }
        val joined = groups.map { it.replace('\n', ' ') }
        assertEquals(source, groups.toList(), parts.map { it.source })
        assertEquals(source, joined, calls)
        assertEquals(source, joined.joinToString("\n") { "[$it]" }, parts.renderTranslation())
    }

    @Test fun unpunctuatedQuestionsKeepIndependentAnswersAndLineOrder() = runBlocking {
        checkGroups("WHERE DID HE HIDE", "BENEATH THE PIER")
        checkGroups("Which entrance", "Beside the sundial")
        checkGroups("How did she cross", "With a raft")
        checkGroups("WHEN SHOULD WE MEET", "AFTER THE SECOND BELL")
        checkGroups("WHY DID IT FALL", "BECAUSE IT WAS ROTTEN")
        checkGroups("MAY WE REST HERE", "I CAN WAIT")
    }

    @Test fun denseTextDoesNotForceAnswersOrNewQuestionsIntoThePreviousTurn() = runBlocking {
        checkGroups("WHERE DID SHE LAND", "ON THE FROZEN LAKE",
            "WHEN DID YOU ARRIVE", "BEFORE THE SUN ROSE")
        checkGroups("OUR BASKETS ARE FULL", "MIGHT WE STAY LONGER",
            "WE STILL HAVE TIME", "SHALL WE DANCE AGAIN")
        checkGroups("THE CARAVAN PASSED A BAKER\nWHO HAD JUST MOVED TO TOWN",
            "THEN IT CROSSED A RIVER\nWHICH WAS STILL FROZEN")
    }

    @Test fun identifyAQuestionAcrossRowsAndKeepItsWrappedAnswerTogether() = runBlocking {
        checkGroups("WHERE CAN I FIND THE\nLAST TOKEN", "BEHIND THE\nSTONE ALTAR")
        checkGroups("WHEN DID YOU SEE THE\nPURPLE COMET", "AFTER THE\nRAIN STOPPED")
    }

    @Test fun modifiersAndOrdinaryLineWrapsAreNotReplies() = runBlocking {
        checkGroups("CAN WE WAIT\nUNDER THE ARCH")
        checkGroups("How did it happen\nin the first place?")
        checkGroups("WHEN DID YOU WORK\nAT THE MILL?")
        checkGroups("WHICH ONE\nOF THE THREE")
        checkGroups("HOW MANY\nOF THEM ESCAPED")
        checkGroups("CAN WE LEAVE\nWHEN THE TIDE TURNS")
        checkGroups("THEY SLEPT\nBENEATH A WILLOW")
        checkGroups("WE HAD JUST EATEN\nWHEN IT STARTED")
    }

    @Test fun questionPunctuationIsForTheModelOnly() {
        for ((source, input) in listOf(
            "MAY WE LEAVE EARLY" to "May we leave early?",
            "SHALL I COOK" to "Shall I cook?",
            "MIGHT THEY AGREE" to "Might they agree?",
            "WHEN DID IT END" to "When did it end?",
            "WHEN WE WERE YOUNG" to "When we were young",
            "MAY THE SUN SHINE" to "May the sun shine",
            "HAVE IT READY" to "Have it ready",
            "Could we speak" to "Could we speak",
        )) assertEquals(source, input, GameEnglish.multilingualInput(source))
    }
}
