// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech

import android.graphics.Bitmap
import android.graphics.Rect
import io.github.ljlies.innerspeech.ai.SeenPrompt
import io.github.ljlies.innerspeech.assist.Glimpse
import io.github.ljlies.innerspeech.assist.Look
import io.github.ljlies.innerspeech.data.Backup
import io.github.ljlies.innerspeech.data.Night
import io.github.ljlies.innerspeech.data.Note
import io.github.ljlies.innerspeech.data.NoteStore
import io.github.ljlies.innerspeech.data.Seen
import io.github.ljlies.innerspeech.data.Stage
import io.github.ljlies.innerspeech.record.HeldRequest
import io.github.ljlies.innerspeech.record.RecordingState
import io.github.ljlies.innerspeech.work.Understand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SeenTest {
    private val context = RuntimeEnvironment.getApplication()
    private val said = LocalDateTime.of(2027, 1, 1, 23, 10)
    private val night = io.github.ljlies.innerspeech.Settings(context).night
    private val page = Glimpse(
        Bitmap.createBitmap(1000, 2000, Bitmap.Config.ARGB_8888),
        listOf(
            Glimpse.Piece("Radiohead", Rect(50, 300, 950, 400)),
            Glimpse.Piece("Saturday 20 March 2027, 21:00", Rect(50, 420, 950, 480)),
            Glimpse.Piece("Buy", Rect(50, 1800, 950, 1900)),
            Glimpse.Piece("A card with all of it", Rect(0, 250, 1000, 600)),
        ),
        app = "Firefox", title = "Radiohead in Bologna", uri = "https://example.org/r",
    )

    @Test
    fun thePromptsAreTheOnesTried() {
        val tried = javaClass.getResource("/seen-tested-prompt.txt")!!.readText().trim()
        assertEquals(tried, listOf(SeenPrompt.IS_IT, SeenPrompt.WHAT, SeenPrompt.ANSWER, SeenPrompt.WHAT_PICTURE, SeenPrompt.ANSWER_PICTURE).joinToString("\n\n"))
    }

    @Test
    fun aPictureIsAskedAboutAsOne() {
        val photo = Glimpse(page.picture, camera = true).seen(Glimpse.Pointed())
        assertEquals(SeenPrompt.ANSWER_PICTURE, SeenPrompt.answerSystem(photo))
        assertEquals(SeenPrompt.WHAT_PICTURE, SeenPrompt.whatSystem(photo))
        assertEquals("Now. They are looking at the picture.\n\nThe question: What is it?", SeenPrompt.question(photo, " What is it? ", "Now"))
        assertEquals("Their words: Ask Marco about this", SeenPrompt.what(photo, "Ask Marco about this"))
        val text = page.seen(Glimpse.Pointed(setOf(0)))
        assertEquals(SeenPrompt.ANSWER, SeenPrompt.answerSystem(text))
        assertEquals(SeenPrompt.WHAT, SeenPrompt.whatSystem(text))
    }

    @Test
    fun calledAgainTheAssistantGoesOnWithWhatItHad() {
        val photo = Glimpse(page.picture, camera = true)
        val recording = RecordingState(phase = RecordingState.Phase.RECORDING)
        Look.set(photo)
        Look.called(page, recording)
        assertEquals(photo, Look.current.value)
        Look.called(page, RecordingState(request = HeldRequest("What is it?", 0, 0, java.io.File("x"))))
        assertEquals(photo, Look.current.value)
        Look.called(page, RecordingState())
        assertEquals(page, Look.current.value)
        val other = Glimpse(page.picture)
        Look.called(other, recording)
        assertEquals(other, Look.current.value)
        Look.set(null)
    }

    @Test
    fun aTapPointsAtATextAndAnotherTakesItBack() {
        val one = page.tapped(Glimpse.Pointed(), 100, 350)
        assertEquals(setOf(0), one.pieces) // the smallest there, not the card around it
        val two = page.tapped(one, 100, 450)
        assertEquals(setOf(0, 1), two.pieces)
        assertEquals("Radiohead\nSaturday 20 March 2027, 21:00", page.seen(two).text)
        assertEquals(setOf(1), page.tapped(two, 100, 350).pieces)
    }

    @Test
    fun aTapJustBesideATextIsForIt() {
        assertEquals(setOf(2), page.tapped(Glimpse.Pointed(), 500, 1780).pieces)
        assertEquals(setOf(2), page.tapped(Glimpse.Pointed(), 980, 1850).pieces)
    }

    @Test
    fun whereThereIsNoTextAPartOfThePictureIsPointedAt() {
        val p = page.tapped(Glimpse.Pointed(), 500, 1200)
        assertEquals(Rect(300, 1000, 700, 1400), p.area)
        assertEquals("", page.seen(p).text)
        assertFalse(page.tapped(p, 500, 1200).any)
    }

    @Test
    fun aCircleTakesTheTextsMostlyInsideIt() {
        assertEquals(setOf(0, 1), page.circled(Rect(0, 290, 800, 470)).pieces)
        assertEquals(Rect(100, 1000, 300, 1200), page.circled(Rect(100, 1000, 300, 1200)).area)
        assertEquals(Rect(900, 1000, 1000, 1200), page.circled(Rect(900, 1000, 1300, 1200)).area)
    }

    @Test
    fun aScreenWithHardlyAnyTextIsAPicture() {
        val map = Glimpse(page.picture, listOf(Glimpse.Piece("Zoom in", Rect(0, 0, 100, 100))), app = "Maps")
        assertEquals("", map.seen(Glimpse.Pointed(whole = true)).text)
        assertTrue(map.seen(Glimpse.Pointed(whole = true)).pointed)
        assertFalse(map.seen(Glimpse.Pointed()).pointed)
        assertTrue(Glimpse(page.picture, camera = true).seen(Glimpse.Pointed()).pointed)
    }

    @Test
    fun theNoteIsWrittenFromTheWordsAndWhatTheyPointAt() {
        assertEquals("Ricordamelo (Radiohead, 20 marzo)", Seen(about = "Radiohead, 20 marzo").with("Ricordamelo "))
        assertEquals("Radiohead", Seen(about = "Radiohead").with(""))
        assertEquals("Buy milk", Seen().with("Buy milk"))
    }

    @Test
    fun theTimeOfWhatWasSeenIsTakenWhenTheWordsHaveNone() {
        fun time(about: String, words: String, language: String) = Understand.timeSeen(Seen(about = about), words, language, said, night)
        val train = "Trenitalia, Milano Centrale - Bologna Centrale, ven 15 gennaio 2027, Frecciarossa 9527, Partenza 14:35"
        val before = time(train, "Ricordamelo un'ora prima", "Italian")
        assertEquals(LocalDateTime.of(2027, 1, 15, 13, 35), before?.at)
        assertEquals(true, before?.check)
        assertEquals(LocalDateTime.of(2027, 3, 20, 21, 0), time("Radiohead, Unipol Arena, sabato 20 marzo 2027, ore 21:00", "Remind me about this", "English")?.at)
        assertNull(time("Organic Maps, 128 MB", "Remind me about this", "English"))
    }

    @Test
    fun whatWasSeenStaysWithItsNoteAndItsExport() {
        val store = NoteStore(context, name = null)
        val id = store.add(Note(0, 1000, transcript = "remind me about this", stage = Stage.DONE, understood = true))
        Look.save(store, id, page, page.tapped(Glimpse.Pointed(), 100, 350))
        val kept = store.seen.value.getValue(id)
        assertTrue(kept.waiting && kept.pointed)
        assertTrue(store.picture(kept)!!.length() > 0)
        store.setSeen(kept.copy(about = "Radiohead", waiting = false))
        assertEquals(1, store.seen.value.size)
        assertEquals(listOf(id), store.search("radiohead").toList())

        val bytes = ByteArrayOutputStream().also { Backup.export(store, it) }.toByteArray()
        val picture = store.picture(kept)!!
        store.delete(id)
        assertFalse(picture.exists())
        assertTrue(store.seen.value.isEmpty())

        val to = NoteStore(context, name = null)
        Backup.import(to, ByteArrayInputStream(bytes))
        val back = to.seen.value.values.single()
        assertEquals("Radiohead", back.about)
        assertEquals("https://example.org/r", back.uri)
        assertTrue(to.picture(back)!!.exists())
        to.deleteSeen(back.noteId)
        assertTrue(to.seen.value.isEmpty() && !to.picture(back)!!.exists())
    }

    /** From the version before: the notes stay, and the table is there. */
    @Test
    fun anOlderDatabaseGetsTheTable() {
        NoteStore(context, name = "old.db").add(Note(0, 1000, transcript = "old note", stage = Stage.DONE, understood = true))
        val file = context.getDatabasePath("old.db").path
        android.database.sqlite.SQLiteDatabase.openDatabase(file, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("DROP TABLE seen")
            it.version = 6
        }
        val store = NoteStore(context, name = "old.db")
        assertEquals("old note", store.notes.value.single().transcript)
        store.setSeen(Seen(noteId = store.notes.value.single().id, about = "x"))
        assertEquals(1, store.seen.value.size)
    }
}
