// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech

import io.github.ljlies.innerspeech.data.Segment
import io.github.ljlies.innerspeech.data.Word
import io.github.ljlies.innerspeech.transcribe.TranscriptResult
import io.github.ljlies.innerspeech.voice.EndPhrase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndPhraseTest {
    private val phrases = EndPhrase.parse("end of note, fine nota, 笔记结束, così è tutto")

    @Test
    fun theLastWordsEndIt() {
        for ((said, left) in listOf(
            "Buy milk. End of note." to "Buy milk.",
            "Buy milk, end of note" to "Buy milk",
            "Buy milk end of notes" to "Buy milk", // one letter heard wrong
            "Comprare il latte. Fine nota!" to "Comprare il latte.",
            "Comprare il latte, cosi e tutto" to "Comprare il latte",
            "明天买牛奶。笔记结束。" to "明天买牛奶。",
            "End of note" to "",
        )) {
            assertTrue(said, EndPhrase.endsWith(said, phrases))
            assertEquals(left, EndPhrase.strip(said, phrases))
        }
    }

    @Test
    fun otherWordsDont() {
        for (said in listOf(
            "Saying end of note closes the recording", "Put it at the end of the note", "The end", "Weekend of note", "A definite note",
            "Add a fine nota bene", "", "Note",
        )) {
            assertFalse(said, EndPhrase.endsWith(said, phrases))
            assertEquals(said, EndPhrase.strip(said, phrases))
        }
        assertFalse(EndPhrase.endsWith("Buy milk. End of note.", EndPhrase.parse(" ,")))
    }

    @Test
    fun itsWordsGoFromTheTimesToo() {
        val result = TranscriptResult(
            "Buy milk. And bread end of note.",
            listOf(
                Segment(0, 900, "Buy milk."),
                Segment(1000, 2500, "And bread end of", words = listOf(Word(1000, "And"), Word(1200, "bread"), Word(2000, "end"), Word(2200, "of"))),
                Segment(2500, 3000, "note."),
            ),
        )
        val left = EndPhrase.strip(result, phrases)
        assertEquals("Buy milk. And bread", left.text)
        assertEquals(listOf("Buy milk.", "And bread"), left.segments.map { it.text })
        assertEquals(listOf("And", "bread"), left.segments.last().words.map { it.text })
    }
}
