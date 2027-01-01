// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech

import io.github.ljlies.innerspeech.ai.GlossaryPrompt
import io.github.ljlies.innerspeech.ai.NotePrompt
import io.github.ljlies.innerspeech.data.Backup
import io.github.ljlies.innerspeech.data.Glossary
import io.github.ljlies.innerspeech.data.GlossaryEntry
import io.github.ljlies.innerspeech.data.Mishearing
import io.github.ljlies.innerspeech.data.Note
import io.github.ljlies.innerspeech.data.NoteStore
import io.github.ljlies.innerspeech.data.Replaced
import io.github.ljlies.innerspeech.data.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Words misheard before, in new notes; the model's answers are in the form Gemma 4 E2B gives (docs/results/glossary/hint/). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GlossaryTest {
    private val store = NoteStore(RuntimeEnvironment.getApplication(), name = null)
    private val cloud = Mishearing("cloud", "Claude")
    private fun entry(heard: String, right: String) = GlossaryEntry(1, heard, right, 0)
    private fun found(heard: String, right: String, text: String) = Glossary.of(listOf(entry(heard, right)), text).isNotEmpty()

    @Test
    fun thePromptsAreTheOnesTested() {
        assertEquals(javaClass.getResource("/glossary-tested-prompt.txt")!!.readText().trim(), GlossaryPrompt.SYSTEM.trim())
        assertEquals(
            "\n\nSpeech recognition often mishears these words in this person's notes:\n\"cloud\" can be \"Claude\"\n\"jamma\" can be \"Gemma\"\n" +
                "Start your answer, before TITLE, with a line for each that says what the speaker meant in this note, judging by what the sentence is about:\n" +
                "HEARD cloud: cloud or Claude\nHEARD jamma: jamma or Gemma\nThen write the note with the word they meant.",
            GlossaryPrompt.hint(listOf(cloud, Mishearing("jamma", "Gemma"))),
        )
        assertEquals("", GlossaryPrompt.hint(emptyList()))
    }

    @Test
    fun onlyWholeWordsThatAreNotRightAlready() {
        assertTrue(found("cloud", "Claude", "Ask Cloud to fix it."))
        assertTrue(!found("cloud", "Claude", "The sky is cloudy."))
        assertTrue(found("note red", "Node-RED", "ma Note Red non funziona"))
        assertTrue(!found("aiutami", "AiutaMi", "the AiutaMi app"))
        assertTrue(found("aiutami", "AiutaMi", "aiutami a portare la spesa"))
        // Undone in this note: not asked about again
        assertEquals(emptyList<Mishearing>(), Glossary.of(listOf(entry("cloud", "Claude")), "the cloud", listOf(Replaced("cloud", "Claude", undone = true))))
    }

    @Test
    fun theModelsDecisionIsRead() {
        fun decided(line: String, pair: Mishearing = cloud) = GlossaryPrompt.decided("$line\nTITLE: x", listOf(pair)).isNotEmpty()
        assertTrue(decided("HEARD cloud: Claude"))
        assertTrue(!decided("HEARD cloud: cloud"))
        assertTrue(!decided("HEARD cloud: cloud or Claude"))
        assertTrue(!decided(""))
        assertTrue(decided("HEARD Sara: Sarah", Mishearing("Sara", "Sarah")))
        assertTrue(decided("HEARD aiutami: AiutaMi", Mishearing("aiutami", "AiutaMi")))
        assertTrue(!decided("HEARD aiutami: aiutami", Mishearing("aiutami", "AiutaMi")))
    }

    @Test
    fun aWordIsPutRightOnlyIfTheModelWroteItSo() {
        fun replaced(line: String, written: String, transcript: String, pair: Mishearing) =
            GlossaryPrompt.replaced("$line\nTITLE: x", written, transcript, listOf(pair)).isNotEmpty()
        val habits = Mishearing("lose habits", "Loop Habits")
        // Gemma's own answers: the line says one thing, the note another
        assertTrue(!replaced("HEARD lose habits: Loop Habits", "I lose habits quickly when I travel.", "I lose habits quickly when I travel", habits))
        assertTrue(replaced("HEARD Gianni Cola: Gianni Cola", "Vediamoci al Gianicolo.", "Vediamoci al Gianni Cola", Mishearing("Gianni Cola", "Gianicolo")))
        // Changed in one place only: the app does the rest
        assertTrue(replaced("HEARD parrot: Parakeet", "Parakeet model\nThe parrot model is wrong", "the parrot model is wrong", Mishearing("parrot", "Parakeet")))
        assertTrue(replaced("HEARD key wee: kiwi", "- Kiwis", "some key wee", Mishearing("key wee", "kiwi")))
        // Both words were said: only the line can tell
        assertTrue(!replaced("HEARD cloud: cloud", "Claude saves to the cloud", "Claude saves to the cloud", cloud))
        assertTrue(!replaced("HEARD aiutami: aiutami", "Aiutami prima", "aiutami prima", Mishearing("aiutami", "AiutaMi")))
    }

    @Test
    fun theDecisionsAreNotPartOfTheNote() {
        val answer = "HEARD cloud: Claude\nTITLE: Bug for Claude\nCATEGORY: Work\nTAGS: bug\nREMINDERS: 0\nTODOS: 1\nNOTE:\nAsk Claude to fix the bug."
        val parsed = NotePrompt.parse(GlossaryPrompt.withoutDecisions(answer), emptyList())
        assertEquals("Bug for Claude", parsed.title)
        assertEquals("Ask Claude to fix the bug.", parsed.body)
        // Nor while they are being written
        for (n in 1..answer.indexOf("\nTITLE")) assertEquals("", GlossaryPrompt.withoutDecisions(answer.take(n)))
    }

    @Test
    fun undoPutsTheWordBackEverywhere() {
        val claude = Replaced("cloud", "Claude")
        val id = store.add(Note(0, 1, transcript = "Ask cloud", title = "Claude", body = "Ask Claude.", tags = listOf("claude"), stage = Stage.DONE, tidied = true, replaced = listOf(claude)))
        store.addTodo(id, "Ask Claude")
        assertEquals("Ask Claude", store.get(id)!!.corrected)
        store.undoReplaced(id, claude)
        val note = store.get(id)!!
        assertEquals("Ask cloud.", note.body)
        assertEquals("Ask cloud", note.corrected)
        assertEquals("Ask cloud", store.todos.value.single().text)
        assertTrue(note.replaced.single().undone)
    }

    @Test
    fun aMisheardWordStandsForOneThingAndIsInTheBackup() {
        store.addToGlossary("cloud", "Clod")
        store.addToGlossary("Cloud ", "Claude")
        assertEquals(listOf("Cloud" to "Claude"), store.glossary.value.map { it.heard to it.right })
        val id = store.add(Note(0, 1, transcript = "Ask cloud", stage = Stage.DONE, replaced = listOf(Replaced("cloud", "Claude"))))
        val zip = ByteArrayOutputStream().also { Backup.export(store, it) }.toByteArray()
        val other = NoteStore(RuntimeEnvironment.getApplication(), name = null)
        other.addToGlossary("jamma", "Gemma")
        repeat(2) { Backup.import(other, ByteArrayInputStream(zip)) }
        assertEquals(listOf("Claude", "Gemma"), other.glossary.value.map { it.right })
        assertEquals(store.get(id)!!.replaced, other.notes.value.single().replaced)
    }
}
