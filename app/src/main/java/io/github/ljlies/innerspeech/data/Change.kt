// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Something said or typed about note [noteId] after it was written: an addition, a correction or a
 * request about how it's written, which the language model works into the note (docs/design.md,
 * "Changing a note by saying so"). Kept with its words and recording, as the note's own are.
 */
data class Change(
    val id: Long,
    val noteId: Long,
    /** When it was said: its "tomorrow" counts from here, not from the note's day. */
    val at: Long,
    val text: String,
    /** File name of its recording in the audio folder; null if it was typed. */
    val audio: String? = null,
    val state: State = State.WAITING,
    /** The note before and after it, for Undo and for marking what changed. */
    val before: Snapshot? = null,
    val after: Snapshot? = null,
    /** Whether the user has closed the bar that tells what it did. */
    val seen: Boolean = false,
    /** What went wrong, when [state] is FAILED. */
    val problem: String? = null,
    /** Corrections in it that look like mishearings, which the user may have remembered (the glossary). */
    val learn: List<Mishearing> = emptyList(),
) {
    enum class State {
        /** Its recording waits to be transcribed. */
        TRANSCRIBING,

        /** Waits for the model to change the text. */
        WAITING,

        /** The text is changed; the note's reminders and to-dos are still to be looked at. */
        ITEMS,

        DONE,

        /** The model changed nothing: the user decides what to do with the words. */
        UNCHANGED,

        /** The note is too long to be written again in one answer. */
        TOO_LONG,

        FAILED,
    }

    /** Still to be worked on, unless nothing can be. */
    val waiting: Boolean get() = state == State.TRANSCRIBING || state == State.WAITING || state == State.ITEMS

    /** It did nothing, and its words wait for the user to say what to do with them. */
    val stuck: Boolean get() = state == State.UNCHANGED || state == State.TOO_LONG || state == State.FAILED

    /** What a change can touch in a note. */
    data class Snapshot(
        val title: String, val body: String, val category: String, val tags: List<String>, val tidied: Boolean, val pinned: Boolean,
        val todos: List<Todo>, val reminders: List<Reminder>,
    ) {
        /** Whether [other] is the same note: items are compared by what they say, not by their ids. */
        fun same(other: Snapshot): Boolean = title == other.title && body == other.body && category == other.category &&
            todos.map { it.text to (it.done != null) } == other.todos.map { it.text to (it.done != null) } &&
            reminders.map { Triple(it.text, it.at, it.open) } == other.reminders.map { Triple(it.text, it.at, it.open) }

        fun toJson(): String = JSONObject().put("title", title).put("body", body).put("category", category).put("tags", JSONArray(tags))
            .put("tidied", tidied).put("pinned", pinned)
            .put("todos", JSONArray().apply { todos.forEach { put(Backup.todoJson(it)) } })
            .put("reminders", JSONArray().apply { reminders.forEach { put(Backup.reminderJson(it)) } })
            .toString()

        companion object {
            fun of(note: Note, todos: List<Todo>, reminders: List<Reminder>) = Snapshot(
                note.title, note.body, note.category, note.tags, note.tidied, note.pinned,
                todos.filter { it.noteId == note.id }.sortedBy { it.id }, reminders.filter { it.noteId == note.id }.sortedWith(compareBy({ it.at }, { it.id })),
            )

            fun fromJson(json: String?): Snapshot? = json?.let {
                runCatching {
                    val o = JSONObject(it)
                    fun <T> list(key: String, read: (JSONObject) -> T) = o.getJSONArray(key).let { a -> List(a.length()) { i -> read(a.getJSONObject(i)) } }
                    Snapshot(
                        o.getString("title"), o.getString("body"), o.getString("category"), Note.tagsFromJson(o.getJSONArray("tags").toString()),
                        o.getBoolean("tidied"), o.getBoolean("pinned"), list("todos", Backup::todoFrom), list("reminders", Backup::reminderFrom),
                    )
                }.getOrNull()
            }
        }
    }
}
