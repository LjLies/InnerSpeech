// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.ljlies.innerspeech.data.Note
import io.github.ljlies.innerspeech.data.Stage
import io.github.ljlies.innerspeech.transcribe.CompareService
import io.github.ljlies.innerspeech.transcribe.SpeechCompare
import io.github.ljlies.innerspeech.transcribe.SpeechCompare.Comparison
import io.github.ljlies.innerspeech.transcribe.SpeechCompare.Heard
import io.github.ljlies.innerspeech.transcribe.SpeechCompare.Pair
import io.github.ljlies.innerspeech.transcribe.SpeechCompare.Run
import io.github.ljlies.innerspeech.transcribe.SpeechCompare.State
import io.github.ljlies.innerspeech.transcribe.SpeechCompare.Verdict
import io.github.ljlies.innerspeech.ui.CompareSpeechContent
import io.github.ljlies.innerspeech.ui.InnerSpeechTheme
import io.github.ljlies.innerspeech.ui.JudgeContent
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Two speech models compared on the user's recordings ([SpeechCompare]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class SpeechCompareTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun run(name: String, vararg texts: String) =
        Run(name, texts.mapIndexed { i, t -> i + 1L to Heard(t, 1000) }.toMap())

    private val state = State(
        first = run("Ultra", "Devo comprare il pane.", "Call the dentist", "Buy milk", "La rosa"),
        second = run("Nano", "devo comprare il cane", "Call the dentist.", "Buy silk", "La posa"),
        languages = mapOf(1L to "Italian", 2L to "English", 3L to "English", 4L to "Italian"),
        seed = 7,
    )

    private fun models(s: State) = Comparison(s, Pair.MODELS)

    private fun judged(vararg v: kotlin.Pair<Long, Verdict>) = mapOf(Pair.MODELS to mapOf(*v))

    private fun marked(text: String, ranges: List<IntRange>) = ranges.map { text.substring(it) }

    @Test
    fun marksOnlyTheWordsThatDiffer() {
        val a = "Allora, devo comprare il pane domani."
        val b = "allora devo comprare del pane integrale domani"
        val (onlyA, onlyB) = SpeechCompare.differences(a, b)
        assertEquals(listOf("il"), marked(a, onlyA))
        assertEquals(listOf("del", "integrale"), marked(b, onlyB))
        assertEquals(listOf("one", "two"), marked("one two", SpeechCompare.differences("one two", "").first))
    }

    @Test
    fun accentsCountButCapitalsAndPunctuationDont() {
        assertTrue(SpeechCompare.sameWords("Sì, è vero.", "sì è vero"))
        assertFalse(SpeechCompare.sameWords("è vero", "e vero"))
        assertTrue(SpeechCompare.sameWords("Мы идём домой.", "мы идём домой"))
    }

    @Test
    fun judgesOnlyTextsWhoseWordsDiffer() {
        assertEquals(setOf(1L, 3L, 4L), models(state).different.toSet())
        val after = state.copy(verdicts = judged(1L to Verdict.SECOND))
        assertEquals(models(state).different - 1L, models(after).toJudge)
    }

    @Test
    fun scoresByLanguage() {
        val s = models(state.copy(verdicts = judged(1L to Verdict.SECOND, 3L to Verdict.FIRST, 4L to Verdict.NEITHER)))
        val italian = s.scores().first { it.language == "Italian" }
        assertEquals(listOf(2, 0, 0, 1, 1), listOf(italian.total, italian.alike, italian.first, italian.second, italian.neither))
        val all = s.total()
        assertEquals(listOf(4, 1, 1, 1, 1), listOf(all.total, all.alike, all.first, all.second, all.neither))
        assertFalse(all.clear)
    }

    @Test
    fun oneLanguageCanBeJudgedOnItsOwn() {
        assertEquals(listOf("English", "Italian"), state.languagesOf(Pair.MODELS))
        val after = state.copy(verdicts = judged(1L to Verdict.SECOND, 3L to Verdict.FIRST))
        val italian = Comparison(after, Pair.MODELS, "Italian")
        assertEquals(setOf(1L, 4L), italian.both)
        assertEquals(listOf(4L), italian.toJudge)
        assertEquals(listOf("Italian"), italian.scores().map { it.language })
        assertEquals(listOf(0, 1), italian.total().let { listOf(it.first, it.second) })
        // What was picked counts the same with all the languages, and each text keeps its place
        assertEquals(listOf(1, 1), models(after).total().let { listOf(it.first, it.second) })
        for (id in 1L..4L) assertEquals(models(after).swapped(id), italian.swapped(id))
    }

    @Test
    fun picksALanguageToJudge() {
        var language: String? = null
        compose.setContent {
            InnerSpeechTheme {
                CompareSpeechContent(
                    state, null, null, engine = "Marmalade STT", remaining = { 0 }, durations = emptyMap(), onBack = {},
                    comparison = Comparison(state, Pair.MODELS, language), onLanguage = { language = it },
                )
            }
        }
        compose.onNodeWithText("Listen and choose: 3 left").assertExists()
        compose.onNodeWithText("Italian").performScrollTo().performClick()
        assertEquals("Italian", language)
    }

    @Test
    fun signTestValues() {
        assertEquals(1.0, SpeechCompare.signTest(0, 0), 1e-9)
        assertEquals(1.0, SpeechCompare.signTest(5, 5), 1e-9)
        assertEquals(2.0 / 1024, SpeechCompare.signTest(0, 10), 1e-9)
        assertEquals(112.0 / 1024, SpeechCompare.signTest(8, 2), 1e-9)
        assertTrue(SpeechCompare.signTest(400, 600) < 0.001)
    }

    @Test
    fun noticesTheModelWasNotChanged() {
        val texts = Array(5) { "note number $it." }
        assertTrue(models(State(run("a", *texts), run("b", *texts))).suspiciouslyAlike)
        assertFalse(models(State(run("a", *texts), run("b", *texts.copyOf(4).requireNoNulls()))).suspiciouslyAlike)
        assertFalse(models(state).suspiciouslyAlike)
    }

    @Test
    fun failedRecordingsArentCompared() {
        val failed = state.copy(second = Run("Nano", mapOf(1L to Heard("", 5, "The speech service is busy"), 3L to Heard("Buy silk", 5))))
        assertEquals(setOf(3L), models(failed).both)
    }

    @Test
    fun keptInAFileAndForgetsDeletedNotes() {
        val s = state.copy(
            verdicts = judged(1L to Verdict.SECOND) + (Pair.ORIGINAL_SECOND to mapOf(1L to Verdict.FIRST)),
            original = run("", "devo comprare il pane", "", "", ""),
            second = state.second!!.copy(heard = state.second.heard + (4L to Heard("", 9, "busy"))),
        )
        assertEquals(s, SpeechCompare.fromJson(SpeechCompare.toJson(s)))
        assertEquals(State(), SpeechCompare.fromJson(SpeechCompare.toJson(State())))
        val left = SpeechCompare.only(s, setOf(2L))
        assertFalse(SpeechCompare.toJson(left).contains("pane"))
        assertEquals(setOf(2L), models(left).both)
    }

    @Test
    fun readsAComparisonFromBeforeTheOriginals() {
        val old = """{"first":{"name":"Ultra","heard":{"1":{"text":"a","took":5}}},"verdicts":{"1":"SECOND"},"languages":{},"seed":3}"""
        assertEquals(judged(1L to Verdict.SECOND), SpeechCompare.fromJson(old).verdicts)
    }

    @Test
    fun theOriginalTextsAreComparedAndStayAsTheyWere() {
        fun note(id: Long, text: String, stage: Stage = Stage.DONE) = Note(id, 1000, transcript = text, stage = stage, body = "Tidied", tidied = true)
        val notes = listOf(note(1, "Devo comprare il pane"), note(2, "Call a dentist"), note(3, "Buy", Stage.TRANSCRIBING), note(9, "Not compared"))
        val s = SpeechCompare.withOriginals(state, notes)
        assertEquals(mapOf(1L to "Devo comprare il pane", 2L to "Call a dentist"), s.original!!.heard.mapValues { it.value.text })
        assertEquals(listOf(Pair.MODELS, Pair.ORIGINAL_FIRST, Pair.ORIGINAL_SECOND), s.pairs)
        assertEquals(listOf(2L), Comparison(s, Pair.ORIGINAL_FIRST).different)
        assertEquals(setOf(1L, 2L), Comparison(s, Pair.ORIGINAL_SECOND).different.toSet())
        // Transcribed again since: what was compared doesn't change
        val again = SpeechCompare.withOriginals(s, listOf(note(1, "Something else")))
        assertEquals("Devo comprare il pane", again.original!!.heard.getValue(1).text)
        // With one model only, the originals can already be compared with it
        assertEquals(listOf(Pair.ORIGINAL_FIRST), s.copy(second = null).pairs)
    }

    @Test
    fun aNoteTakesTheEngineFromTheComparison() = runBlocking {
        val busy = MutableStateFlow(false)
        assertEquals("text", CompareService.unlessBusy(busy) { "text" })
        var dropped = false
        launch { delay(50); busy.value = true }
        assertNull(CompareService.unlessBusy<String>(busy) { try { awaitCancellation() } finally { dropped = true } })
        assertTrue(dropped)
    }

    @Test
    fun picksCountForTheModelThatWroteTheText() {
        // What stands as text 1 is the second model's when swapped
        assertEquals(setOf(true, false), (1L..40L).map { models(state).swapped(it) }.toSet())
        var picked: Verdict? = null
        compose.setContent { InnerSpeechTheme { JudgeContent(models(state), Note(1, 1000), {}, { picked = it }) {} } }
        compose.onNodeWithText("1 is better").performClick()
        assertEquals(if (models(state).swapped(1)) Verdict.SECOND else Verdict.FIRST, picked)
        compose.onNodeWithText("2 is better").performClick()
        assertEquals(if (models(state).swapped(1)) Verdict.FIRST else Verdict.SECOND, picked)
        // Not told which model wrote which
        compose.onNodeWithText("Ultra", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Nano", substring = true).assertDoesNotExist()
    }

    @Test
    fun opensTheSpeechAppToChangeModel() {
        var opened = 0
        compose.setContent {
            InnerSpeechTheme {
                CompareSpeechContent(
                    State(first = state.first), null, null, engine = "Marmalade STT", remaining = { if (it) 4 else 0 },
                    durations = emptyMap(), onBack = {}, openApp = { opened++ },
                )
            }
        }
        compose.onNodeWithText("Open Marmalade STT").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, opened)
        compose.onNodeWithText("Transcribe 4 recordings").assertExists()
    }
}
