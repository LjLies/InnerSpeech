// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.work

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import io.github.ljlies.innerspeech.ai.LoadedModel
import io.github.ljlies.innerspeech.ai.NoteModel
import io.github.ljlies.innerspeech.ai.SeenPrompt
import io.github.ljlies.innerspeech.ai.Timings
import io.github.ljlies.innerspeech.data.Note
import io.github.ljlies.innerspeech.data.NoteStore
import io.github.ljlies.innerspeech.data.Seen
import kotlinx.coroutines.CancellationException

/** Works out what a note said while looking at something is about, before the note is written. */
object Seeing {
    private const val TAG = "Seeing"

    /** Room for "YES" or "NO": a model that says more has said enough. */
    private const val YES_NO_TOKENS = 5

    /** Returns the note, whose words are what was pointed at if nothing was said. */
    suspend fun run(context: Context, store: NoteStore, note: Note): Note {
        val seen = store.seen.value[note.id]?.takeIf { it.waiting } ?: return note
        try {
            if (!seen.pointed && !isAbout(context, seen, note.corrected)) {
                store.deleteSeen(note.id)
                return note
            }
            val about = name(context, store, seen, note.corrected)
            // Removed from the note meanwhile
            if (store.seen.value[note.id] == null) return note
            store.setSeen(seen.copy(about = about, waiting = false))
            if (note.transcript.isBlank() && about.isNotBlank()) return store.update(note.id) { it.copy(transcript = about) } ?: note
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Throwable: as when writing the note, a model that can't load. The note goes on without it
            Log.e(TAG, "Looking at what was seen failed", e)
            if (seen.pointed) store.setSeen(seen.copy(waiting = false)) else store.deleteSeen(note.id)
        }
        return note
    }

    /** Whether [words], said with nothing pointed at, are about what was on the screen. */
    suspend fun isAbout(context: Context, seen: Seen, words: String): Boolean = words.isNotBlank() && LoadedModel.use(context) { m ->
        SeenPrompt.saidYes(m.generate(SeenPrompt.IS_IT, SeenPrompt.isIt(seen, words), Timings.Kind.SEEN, maxTokens = YES_NO_TOKENS))
    }

    private suspend fun name(context: Context, store: NoteStore, seen: Seen, words: String): String {
        // A few words pointed at name themselves, exactly
        if (seen.pointed && seen.text.isNotBlank() && seen.text.length <= SHORT) return seen.text.lines().joinToString(", ") { it.trim() }
        val name = SeenPrompt.clean(ask(context, seen, seen.picture?.let { store.picture(seen)?.readBytes() }, SeenPrompt.whatSystem(seen), SeenPrompt.what(seen, words)))
        // Now and then it only says the words again: then the page's own title is the better name
        return if (name.equals(SeenPrompt.clean(words), ignoreCase = true)) seen.title.ifBlank { seen.text.lines().first() }.trim() else name
    }

    /** Sends [prompt] with the text seen, or with the picture if there is no text. */
    suspend fun ask(context: Context, seen: Seen, picture: ByteArray?, system: String, prompt: String, detail: Int = NoteModel.PICTURE_TOKENS, onText: (String) -> Unit = {}): String {
        val needed = picture.takeIf { seen.text.isBlank() }
        return LoadedModel.use(context, seeing = needed != null) { m ->
            val logged = if (needed == null) prompt else "$prompt\n(picture: ${size(needed)}, $detail tokens)"
            m.generate(system, prompt, Timings.Kind.SEEN, logged = logged, picture = needed, detail = detail, onText = onText)
        }
    }

    private fun size(jpeg: ByteArray): String {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o)
        return "${o.outWidth}×${o.outHeight}"
    }

    private const val SHORT = 120
}
