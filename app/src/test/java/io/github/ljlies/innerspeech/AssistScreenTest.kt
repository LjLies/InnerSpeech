// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech

import android.Manifest
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import io.github.ljlies.innerspeech.assist.AssistScreen
import io.github.ljlies.innerspeech.record.RecordingService
import io.github.ljlies.innerspeech.record.RecordingState
import io.github.ljlies.innerspeech.ui.InnerSpeechTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AssistScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /**
     * A question heard, then silence: the assistant ends it as a request, not a note. (The first
     * version ended it with the "kind" of an earlier composition, so as a note: LjL's ci211.)
     */
    @Test
    fun aQuestionEndsByItselfAsARequest() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val service = Robolectric.buildService(RecordingService::class.java).create().get()
        service.onStartCommand(Intent(app, RecordingService::class.java).setAction("start"), 0, 1)
        // As with a speech engine, which there isn't here
        val field = RecordingService::class.java.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val state = field.get(null) as MutableStateFlow<RecordingState>
        state.value = state.value.copy(transcribing = true)
        compose.setContent { InnerSpeechTheme { AssistScreen(false, { then, _ -> then() }, {}, {}, {}) } }
        compose.runOnUiThread { service.onText("A che ora devo andare dal dentista?") }
        compose.waitForIdle()
        compose.onNodeWithText("Question").assertExists()
        while (shadowOf(app).nextStartedService != null) Unit
        compose.mainClock.autoAdvance = false
        repeat(15) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(200))
            compose.mainClock.advanceTimeBy(200)
        }
        assertEquals("request", shadowOf(app).nextStartedService?.action)
        service.onStartCommand(Intent(app, RecordingService::class.java).setAction("discard"), 0, 2)
    }

    /**
     * A question said long after the listening began, while something was looked for on the screen, is
     * still a question: "What is this exactly?" was kept as a note (LjL's ci763).
     */
    @Test
    fun aQuestionAfterLookingAroundIsStillAQuestion() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val service = Robolectric.buildService(RecordingService::class.java).create().get()
        service.onStartCommand(Intent(app, RecordingService::class.java).setAction("start"), 0, 1)
        io.github.ljlies.innerspeech.assist.Look.set(
            io.github.ljlies.innerspeech.assist.Glimpse(android.graphics.Bitmap.createBitmap(90, 160, android.graphics.Bitmap.Config.ARGB_8888)),
        )
        compose.setContent { InnerSpeechTheme { AssistScreen(false, { then, _ -> then() }, {}, {}, {}) } }
        ShadowSystemClock.advanceBy(Duration.ofSeconds(20))
        compose.runOnUiThread { service.onText("What is") }
        compose.waitForIdle()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(18))
        compose.runOnUiThread { service.onText("What is this exactly?") }
        compose.waitForIdle()
        compose.onNodeWithText("Question").assertExists()
        service.onStartCommand(Intent(app, RecordingService::class.java).setAction("discard"), 0, 2)
        io.github.ljlies.innerspeech.assist.Look.set(null)
    }

    /** A note whose last words are the phrase that ends it is ended; if more is said in time, it isn't. */
    @Test
    fun sayingThePhraseEndsANote() {
        var ended = 0
        val state = androidx.compose.runtime.mutableStateOf(
            RecordingState(RecordingState.Phase.RECORDING, startedAt = android.os.SystemClock.elapsedRealtime(), transcribing = true),
        )
        compose.mainClock.autoAdvance = false
        compose.setContent { InnerSpeechTheme { io.github.ljlies.innerspeech.ui.RecordScreen(state.value, onDone = { ended++ }, onDiscard = {}) } }
        fun hear(text: String, ms: Long) {
            compose.runOnUiThread { state.value = state.value.copy(text = text) }
            repeat((ms / 200).toInt()) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(200))
                compose.mainClock.advanceTimeBy(200)
            }
        }
        hear("Buy milk", 5000)
        hear("Buy milk end of note", 1000)
        hear("Buy milk end of note is what I say", 5000)
        assertEquals(0, ended)
        hear("Buy milk end of note is what I say. End of note.", 3000)
        assertEquals(1, ended)
    }

    /** Both of the app's phrases work, and the one to tell of is in the language spoken. */
    @Test
    fun thePhraseToldIsInTheNotesLanguage() {
        val settings = Settings(RuntimeEnvironment.getApplication())
        assertEquals(listOf("end of note", "fine nota"), settings.endPhrases)
        assertEquals("fine nota", settings.endPhraseFor("Italian"))
        assertEquals("end of note", settings.endPhraseFor("English"))
        assertEquals("end of note", settings.endPhraseFor("German"))
        settings.endPhrase = "over and out, fine nota"
        assertEquals("fine nota", settings.endPhraseFor("Italian"))
        assertEquals("over and out", settings.endPhraseFor("English"))
        settings.endPhrase = ""
        assertEquals(null, settings.endPhraseFor("English"))
    }

    @Test
    fun theHintFollowsTheLanguageSpoken() {
        compose.setContent {
            InnerSpeechTheme {
                io.github.ljlies.innerspeech.ui.RecordScreen(
                    RecordingState(RecordingState.Phase.RECORDING, transcribing = true, text = "Domani devo ricordarmi di portare la macchina dal meccanico e di comprare il pane"),
                    onDone = {}, onDiscard = {},
                )
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(androidx.compose.ui.test.hasText("fine nota", substring = true)).fetchSemanticsNodes().isNotEmpty() }
    }
}
