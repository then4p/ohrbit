package com.ohrbit.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhraseSearchTest {
    private val paras = listOf(
        ReadAlongParagraph("Chapter One", heading = true, spans = emptyList()),
        ReadAlongParagraph(
            "“Don’t go,” she said. The lighthouse was dark.",
            heading = false,
            spans = listOf(SentenceSpan(10, 0, 21), SentenceSpan(11, 22, 46)),
        ),
    )

    private fun find(q: String) = PhraseSearch.find(paras, 3, PhraseSearch.prepare(q))

    @Test fun ignoresCaseAndCurlyQuotes() {
        val hits = find("DON'T  go")
        assertEquals(listOf(TextHit(3, 1, 1, 9, 10)), hits)
    }

    @Test fun jumpsToTheSentenceHoldingTheMatch() {
        assertEquals(11, find("lighthouse").single().sentence)
    }

    @Test fun matchInAnUnnarratedHeadingJumpsToTheNextNarratedSentence() {
        assertEquals(10, find("chapter one").single().sentence)
    }

    @Test fun findsEveryOccurrence() {
        assertEquals(2, find("he").size) // "she", "The"
    }

    @Test fun foldingKeepsLength() {
        val s = "“Héllo”—‘world’ x"
        assertEquals(s.length, PhraseSearch.fold(s).length)
        assertTrue(find("").isEmpty())
    }
}
