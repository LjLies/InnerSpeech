// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech

import io.github.ljlies.innerspeech.ai.ActionPrompt.Action
import io.github.ljlies.innerspeech.ai.ChangeItemsPrompt
import io.github.ljlies.innerspeech.ai.ChangeItemsPrompt.Step
import io.github.ljlies.innerspeech.ai.ChangePrompt
import io.github.ljlies.innerspeech.data.Backup
import io.github.ljlies.innerspeech.data.Change
import io.github.ljlies.innerspeech.data.Mishearing
import io.github.ljlies.innerspeech.data.Note
import io.github.ljlies.innerspeech.data.NoteStore
import io.github.ljlies.innerspeech.data.Reminder
import io.github.ljlies.innerspeech.data.Stage
import io.github.ljlies.innerspeech.data.TextDiff
import io.github.ljlies.innerspeech.work.Changing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/** Changing a note by saying so; the model's answers are ones Gemma 4 E2B gave (docs/results/change/). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChangeTest {
    private val context = RuntimeEnvironment.getApplication()
    private val store = NoteStore(context, name = null)
    private val zone = ZoneId.systemDefault()
    private fun at(day: Int, hour: Int, minute: Int = 0, month: Int = 1) =
        LocalDateTime.of(if (month == 12) 2026 else 2027, month, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun note(title: String, body: String, category: String = "Work") =
        store.add(Note(0, at(28, 10, month = 12), transcript = "said", title = title, body = body, category = category, stage = Stage.DONE, tidied = true, understood = true))

    /** [text] said about note [id] on Tuesday 29 December 2026 at 10:00. */
    private fun change(id: Long, text: String) = store.change(store.addChange(Change(0, id, at(29, 10, month = 12), text)))!!

    private fun result(answer: String, title: String, body: String, change: String, category: String = "Work") =
        ChangePrompt.result(answer, title, category, listOf("old"), body, change)!!

    private fun resource(name: String) = javaClass.classLoader!!.getResource(name)!!.readText().trim()

    @Test
    fun thePromptsAreTheOnesTested() {
        assertEquals(resource("change-tested-prompt.txt"), ChangePrompt.SYSTEM.trim())
        assertEquals(resource("change-items-tested-prompt.txt"), ChangeItemsPrompt.SYSTEM.trim())
    }

    @Test
    fun aNameIsCorrectedEverywhereThoughTheModelForgotSome() {
        val body = "Give the Transport Amy session information on the missing emoji."
        val r = result(
            "CHANGE: CORRECT: TransportAmy => TransportAmi\nTITLE: Reminder for the Transport Amy session\nCATEGORY: Work\nTAGS: a\nNOTE:\n$body",
            "Reminder for the Transport Amy session", body, "TransportAmi, one word, it's the app's name.",
        )
        assertEquals("Reminder for the TransportAmi session", r.title)
        assertEquals("Give the TransportAmi session information on the missing emoji.", r.body)
    }

    @Test
    fun spelledOutWordsAreWrittenAsWords() {
        assertEquals(listOf("Jon" to "John"), ChangePrompt.renames("CHANGE: CORRECT: Jon => J-O-H-N\nTITLE:", "", "Jon wants it", "J-O-H-N."))
        assertEquals(listOf("down" to "Done"), ChangePrompt.renames("CHANGE: CORRECT: down => Done, D-O-N-E\n", "", "the down button", "It's Done, D-O-N-E, not down"))
        // Not before the line is complete
        assertEquals(emptyList<Any>(), ChangePrompt.renames("CHANGE: CORRECT: Jon => Jo", "", "Jon", "John"))
    }

    @Test
    fun hyphensCapitalsAndSpelledLettersAreCorrections() {
        fun renames(line: String, note: String, change: String) = ChangePrompt.renames("CHANGE: CORRECT: $line\n", "", note, change)
        assertEquals(listOf("F Droid" to "F-Droid"), renames("F Droid => F-Droid", "an F droid client", "F Droid is written with a hyphen between F and Droid."))
        assertEquals(listOf("IBAN" to "iBan"), renames("IBAN => iBan", "the IBAN app", "Write iBan, not IBAN."))
        assertEquals(emptyList<Any>(), renames("IBAN => IBAN", "the IBAN app", "IBAN has a small i"))
        assertEquals("Make an F-Droid client", result("CHANGE: CORRECT: F Droid => F-Droid\nNOTE:\nMake an f-droid client", "", "Make an F droid client", "F Droid has a hyphen").body)
        // The letters win over the word that was not said, and aren't shouted
        assertEquals(listOf("Jem" to "Gemma"), renames("Jem => Jam", "by Jem", "I didn't say jam, I said jamma. G-E-M-M-A."))
        assertEquals(listOf("Jam" to "Gemma"), renames("Jam => GEMMA", "by Jam", "I didn't say jam. G E M M A is what I said."))
        assertEquals(listOf("Jam" to "Gemma"), result("CHANGE: CORRECT: Jam => GEMMA\nNOTE:\nby GEMMA", "", "by Jam", "G E M M A").spellings)
    }

    @Test
    fun aListThatCameBackTheSameIsAskedAboutAgain() {
        val body = "- Test the old engine against the new one.\n- Also understand why it is being replaced."
        fun same(text: String, kind: String = "REWRITE", of: String = body) = ChangePrompt.sameList("CHANGE: $kind\nTITLE: A\nNOTE:\n$text", of)
        assertTrue(same("- Test the old engine against the new one.\n- Understand why it is being replaced."))
        // Done: unlisted, translated, in capitals, shorter; or something else was asked
        assertFalse(same("Test the old engine against the new one. Also understand why it is being replaced."))
        assertFalse(same("- Prova il vecchio motore con quello nuovo.\n- Capire perché viene sostituito."))
        assertFalse(same(body.uppercase()))
        assertFalse(same("- Test the old engine"))
        assertFalse(same(body, kind = "ADD"))
        assertFalse(same("- Milk\n- Eggs", of = "Milk and eggs"))

        fun unlisted(text: String) = ChangePrompt.unlisted("CHANGE: REWRITE\nTITLE: A\nNOTE:\n$text", body)
        assertTrue(unlisted("Test the old engine against the new one. Also understand why it is being replaced."))
        assertFalse(unlisted(body))
        assertFalse(unlisted("Test the old engine."))
    }

    @Test
    fun theWrongWordMayBeMisheardAgain() {
        fun renames(line: String, note: String, change: String) = ChangePrompt.renames("CHANGE: CORRECT: $line\n", "", note, change)
        assertEquals(listOf("Jemma" to "Gemma"), renames("Jamma => Gemma", "the Jemma model", "It's not Jamma, it's G-E-M-M-A"))
        assertEquals(listOf("Trans Portami" to "TrasportaMi"), renames("Trasportami => TrasportaMi", "l'app Trans Portami", "Non Trasportami, TrasportaMi"))
        // Two such words, or none near enough: not touched
        assertEquals(emptyList<Any>(), renames("Jamma => Gemma", "Jemma and Jimma", "It's not Jamma, it's Gemma"))
        assertEquals(emptyList<Any>(), renames("Claude => Claudius", "ask Cloud", "It was Claude, as in Claudius"))
    }

    @Test
    fun aWholeSentenceCorrectedIsTheWordsThatDiffer() {
        val body = "Ho installato trasporta mi sul telefono nuovo, e funziona."
        val right = "Ho installato TrasportaMi sul telefono nuovo, e funziona."
        val r = result("CHANGE: CORRECT: $body => $right\nNOTE:\n$right", "", body, "Non trasporto mi, TrasportaMi.")
        assertEquals(listOf("trasporta mi" to "TrasportaMi"), r.renames)
        assertEquals(right, r.body)
    }

    @Test
    fun theGlossarySaysTheProperWay() {
        val body = "Look into the cloud nine code base."
        val known = listOf(Mishearing("cloud nine", "CloudNine"))
        fun body(pair: String, text: String, change: String) = ChangePrompt.result("CHANGE: CORRECT: $pair\nNOTE:\n$text", "T", "Work", emptyList(), body, change, known)!!.body
        val right = "Look into the CloudNine code base."
        assertEquals(right, body("cloud nine => cloud ten", "Look into the cloud ten code base.", "Can you correct cloud nine the proper way?"))
        assertEquals(right, body("cloud nine => cloud nine", "Look into the cloud nine codebase. Remember, cloud nine is a single word.", "Remember, cloud nine is a single word."))
        // What the author says now counts more
        assertEquals("Look into the Cloudine code base.", body("cloud nine => Cloudine", "Look into the Cloudine code base.", "It's Cloudine"))
    }

    @Test
    fun whatAnUntrustedCorrectionChangedIsNotKept() {
        val body = "Tell Cloud about the LGL app."
        val r = result("CHANGE: CORRECT: LGL => LJL, CORRECT: Claude => Claudius\nNOTE:\nTell Claudius about the LJL app.", "", body, "That was LJL, not LGL. And it was Claude. As in Claudius.")
        assertEquals("Tell Cloud about the LJL app.", r.body)
        assertEquals("corrected: LGL => LJL\nnot trusted: Claude => Claudius\ndidn't use the text the model wrote", r.report)
        assertEquals("Costa 5.000 euro", result("CHANGE: CORRECT: 4.000 => 5.000\nNOTE:\nCosta 5.000 euro", "", "Costa 4.000 euro", "Cinquemila, non quattromila").body)
    }

    @Test
    fun aCorrectionTheAuthorDidntSayIsNotApplied() {
        assertEquals(emptyList<Any>(), ChangePrompt.renames("CHANGE: CORRECT: maggio => aprile\n", "", "il lancio a maggio", "Alla fine abbiamo deciso maggio."))
        assertEquals(emptyList<Any>(), ChangePrompt.renames("CHANGE: CORRECT: March => May\n", "", "the launch", "in May"))
    }

    @Test
    fun anAdditionThatLosesSomethingIsPutAtTheEndInstead() {
        val body = "- The Remains of the Day\n- Piranesi\n- Middlemarch"
        val r = result("CHANGE: ADD\nTITLE: Books\nCATEGORY: Ideas\nNOTE:\n- The Remains of the Day\n- The Dispossessed\n- Middlemarch", "Books to read", body, "And The Dispossessed by Le Guin.")
        assertEquals("$body\n- And The Dispossessed by Le Guin.", r.body)
        // The title wasn't asked about
        assertEquals("Books to read", r.title)
        assertEquals(listOf("old"), r.tags)
    }

    @Test
    fun theCategoryChangesOnlyWhenNamed() {
        val body = "The password is Bobby1978."
        assertEquals("Passwords", result("CHANGE: CATEGORY: Passwords\nTITLE: Wifi\nNOTE: $body", "Wifi", body, "Put it in the category Passwords.").category)
        assertEquals("Work", result("CHANGE: REWRITE\nTITLE: Wifi\nCATEGORY: Home\nNOTE:\n$body", "Wifi", body, "Make it shorter").category)
        assertEquals(body, result("CHANGE: CATEGORY: Passwords\nTITLE: Wifi\nNOTE: $body", "Wifi", body, "Put it in the category Passwords.").body)
    }

    @Test
    fun theDiffMarksWhatChanged() {
        fun plain(s: String) = s.replace(TextDiff.ADDED, '[').replace(TextDiff.ADDED_END, ']').replace(TextDiff.REMOVED, '<').replace(TextDiff.REMOVED_END, '>')
        assertEquals("Dentist on <Wednesday> [Thursday] at 15:00", plain(TextDiff.marked("Dentist on Wednesday at 15:00", "Dentist on Thursday at 15:00")))
        assertEquals("- Milk\n- <Eggs>\n- Bread\n- [Glue]", plain(TextDiff.marked("- Milk\n- Eggs\n- Bread", "- Milk\n- Bread\n- Glue")))
        assertEquals("same", TextDiff.marked("same", "same"))
        assertEquals("Il treno parte", TextDiff.marked("The train leaves", "Il treno parte"))
    }

    @Test
    fun theItemsAnswerWithoutItsEchoes() {
        val items = listOf("Take the car to the garage", "Buy a present")
        assertEquals(
            listOf(Step.Time(1, "{\"day\": \"friday\"}"), Step.Done(2), Step.New(Action.Todo("Buy glue"))),
            ChangeItemsPrompt.parse("TIME 1: {\"day\": \"friday\"}\nDONE 2\nREMOVE 2\nTODO: Buy glue\nTODO 2: Buy a present\nTODO: buy a present\nDONE 7", items),
        )
        assertEquals(emptyList<Step>(), ChangeItemsPrompt.parse("NONE", items))
    }

    private fun move(text: String, step: String, language: String = "English"): Reminder {
        val id = note("Dentist", "Dentist")
        store.addReminder(id, "Dentist", at(30, 15, month = 12), "wednesday")
        val c = change(id, text)
        Changing.applyItems(context, store, c, Changing.itemsOf(store, store.get(id)!!), listOf(Step.Time(1, step)), language)
        return store.reminders.value.single { it.noteId == id }
    }

    @Test
    fun aReminderMovesKeepingWhatWasntSaid() {
        move("Actually the dentist is on Thursday, not Wednesday.", "{\"day\": \"thursday\"}").let {
            assertEquals(at(31, 15, month = 12), it.at)
            assertEquals(Reminder.State.PENDING, it.state)
        }
        assertEquals(at(30, 17, month = 12), move("È alle cinque, non alle tre.", "{\"clock\": \"17\"}", "Italian").at)
        assertEquals(at(30, 16, month = 12), move("It's at 4 pm.", "{\"clock\": \"16\"}").at)
        // "An hour before": before the reminder's time, not in an hour
        assertEquals(at(30, 14, month = 12), move("Remind me an hour before.", "{\"in\": {\"hours\": 1}}").at)
        // No time in what was said: the model made it up
        assertEquals(at(30, 15, month = 12), move("The hotel costs 80 euros.", "{\"day\": \"friday\"}").at)
        // A language InTime doesn't read: the model's reading, kept as sure as for a note
        assertEquals(at(31, 15, month = 12), move("É na quinta-feira.", "{\"day\": \"thursday\"}", "Portuguese").at)
    }

    @Test
    fun aNewReminderCountsFromWhenItWasSaid() {
        val id = note("Report", "Send the report")
        store.update(id) { it.copy(pinned = false) }
        val c = change(id, "Remind me tomorrow at nine to send it.")
        Changing.applyItems(context, store, c, emptyList(), listOf(Step.New(Action.Remind("{\"day\": \"tomorrow\", \"clock\": \"9\"}", "send it"))), "English")
        assertEquals(at(30, 9, month = 12), store.reminders.value.single().at)
        // Asked for, so it rings
        assertTrue(store.get(id)!!.pinned)
    }

    @Test
    fun undoPutsTheNoteAndItsItemsBack() {
        val id = note("Meeting with Sara", "Sara will handle it.")
        store.addTodo(id, "Call Sara")
        val done = store.addTodo(id, "Write the agenda")
        store.setTodoDone(done, true)
        val c = change(id, "Her name is spelled Sarah, with an h.")
        Changing.applyText(context, store, c, result("CHANGE: CORRECT: Sara => Sarah\nTITLE: x\nNOTE:\nSarah will handle it.", "Meeting with Sara", "Sara will handle it.", c.text))
        assertEquals("Call Sarah", store.todos.value.first { it.done == null }.text)
        Changing.finish(store, c.id)
        val after = store.change(c.id)!!
        assertEquals(Change.State.DONE, after.state)
        assertEquals("Meeting with Sarah", store.get(id)!!.title)
        assertTrue(store.canUndo(after))

        // Not once something else changed the note
        store.update(id) { it.copy(body = "Edited") }
        assertFalse(store.canUndo(after))
        assertFalse(store.undoChange(after))
        store.update(id) { it.copy(body = "Sarah will handle it.") }

        assertTrue(store.undoChange(after))
        assertEquals("Meeting with Sara", store.get(id)!!.title)
        assertEquals("Sara will handle it.", store.get(id)!!.body)
        assertEquals(setOf("Call Sara" to false, "Write the agenda" to true), store.todos.value.map { it.text to (it.done != null) }.toSet())
        assertNull(store.change(c.id))
    }

    @Test
    fun aChangeThatDidNothingWaitsForTheUser() {
        val id = note("Toner", "Il toner arriva giovedì.")
        val c = change(id, "Il toner è arrivato.")
        Changing.applyText(context, store, c, result("CHANGE: CORRECT: toner => toner\nTITLE: Toner\nNOTE:\nIl toner arriva giovedì.", "Toner", "Il toner arriva giovedì.", c.text))
        Changing.finish(store, c.id)
        assertEquals(Change.State.UNCHANGED, store.change(c.id)!!.state)
        Changing.addAsText(store, store.change(c.id)!!)
        assertEquals("Il toner arriva giovedì.\n\nIl toner è arrivato.", store.get(id)!!.body)
        assertTrue(store.canUndo(store.change(c.id)!!))
    }

    @Test
    fun oneTakenBackWhileTheModelWritesChangesNothing() {
        val id = note("A", "Jon wants it.")
        val c = change(id, "John")
        store.cancelChange(c.id)
        Changing.applyText(context, store, c, result("CHANGE: CORRECT: Jon => John\nNOTE:\nJohn wants it.", "A", "Jon wants it.", c.text))
        assertEquals("Jon wants it.", store.get(id)!!.body)
    }

    @Test
    fun whatWasSaidLaterIsFoundAndKeptInBackups() {
        val id = note("Books", "- Dune")
        File(store.audioDir, "change-1.wav").writeBytes(byteArrayOf(1, 2))
        store.addChange(Change(0, id, 5000, "and Piranesi", audio = "change-1.wav", state = Change.State.DONE))
        assertEquals(listOf(id), store.search("piranesi"))
        val bytes = ByteArrayOutputStream().also { Backup.export(store, it) }.toByteArray()

        store.delete(id)
        assertTrue(store.changes.value.isEmpty())
        assertFalse(File(store.audioDir, "change-1.wav").exists())
        Backup.import(store, ByteArrayInputStream(bytes))
        val c = store.changes.value.single()
        assertEquals("and Piranesi", c.text)
        assertEquals(store.notes.value.single().id, c.noteId)
        assertTrue(store.audioFile(c)!!.readBytes().contentEquals(byteArrayOf(1, 2)))
    }

    @Test
    fun tidyingAgainWorksTheChangesInAgain() {
        val id = note("Books", "- Dune")
        val c = store.addChange(Change(0, id, 5000, "and Piranesi", state = Change.State.DONE))
        store.repeatChanges(id, items = false)
        assertEquals(Change.State.WAITING, store.change(c)!!.state)
        store.repeatChanges(id, items = true) // only those done
        assertEquals(Change.State.WAITING, store.change(c)!!.state)
    }
}
