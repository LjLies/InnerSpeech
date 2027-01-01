// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.ljlies.innerspeech.data.Note
import io.github.ljlies.innerspeech.data.Stage
import io.github.ljlies.innerspeech.ui.InnerSpeechTheme
import io.github.ljlies.innerspeech.ui.NoteOrder
import io.github.ljlies.innerspeech.ui.NotesScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h1600dp-mdpi")
class NoteOrderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun note(title: String, created: Long, seconds: Long) =
        Note(0, created, durationMs = seconds * 1000, title = title, body = "x", transcript = "x", category = "Home", stage = Stage.DONE, tidied = true)

    private fun top(title: String) = compose.onNodeWithText(title).fetchSemanticsNode().boundsInRoot.top

    @Test
    fun equalLengthsKeepTheirOrder() {
        val notes = listOf(note("a", 4, 10), note("b", 3, 2100), note("c", 2, 10), note("d", 1, 60))
        assertEquals(listOf("b", "d", "a", "c"), NoteOrder.LONGEST.sort(notes).map { it.title })
        assertEquals(listOf("a", "c", "d", "b"), NoteOrder.SHORTEST.sort(notes).map { it.title })
        assertEquals(listOf("d", "c", "b", "a"), NoteOrder.OLDEST.sort(notes).map { it.title })
        assertEquals(notes, NoteOrder.NEWEST.sort(notes))
    }

    @Test
    fun titlesSortAsWords() {
        val notes = listOf("zucchini", "", "Éclairs", "apples", "Flour", "Dentist").map { note(it, 1, 1).copy(transcript = "") }
        assertEquals(listOf("apples", "Dentist", "Éclairs", "Flour", "zucchini", ""), NoteOrder.TITLE.sort(notes).map { it.title })
    }

    @Test
    fun longestFirstUntilTheNextNote() {
        val store = RuntimeEnvironment.getApplication().store
        store.add(note("Left on", 1_000, 2100))
        store.add(note("Short", 2_000, 5))
        compose.setContent { InnerSpeechTheme { NotesScreen(onRecord = {}, onOpen = {}, onSettings = {}) } }
        assertTrue(top("Short") < top("Left on"))

        compose.onNodeWithContentDescription("Sort the notes").performClick()
        compose.onNodeWithText("Newest first").assertIsSelected()
        compose.onNodeWithText("Longest recording first").performClick()
        compose.waitForIdle()
        assertTrue(top("Left on") < top("Short"))

        // A new note shows at the top, so the usual order comes back
        store.add(note("New", 3_000, 20))
        compose.waitForIdle()
        assertTrue(top("New") < top("Short"))
        assertTrue(top("Short") < top("Left on"))

        // The to-dos have an order of their own
        compose.onNodeWithText("To do").performClick()
        compose.onAllNodesWithContentDescription("Sort the notes").assertCountEquals(0)
    }
}
