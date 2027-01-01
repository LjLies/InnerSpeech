// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.work

import android.content.Context
import intime.Parts
import io.github.ljlies.innerspeech.MainActivity
import io.github.ljlies.innerspeech.Settings
import io.github.ljlies.innerspeech.ai.ActionPrompt.Action
import io.github.ljlies.innerspeech.ai.ChangeItemsPrompt
import io.github.ljlies.innerspeech.ai.ChangeItemsPrompt.Step
import io.github.ljlies.innerspeech.ai.ChangePrompt
import io.github.ljlies.innerspeech.ai.GlossaryPrompt
import io.github.ljlies.innerspeech.ai.NoteModel
import io.github.ljlies.innerspeech.ai.Timings
import io.github.ljlies.innerspeech.data.Change
import io.github.ljlies.innerspeech.data.Doable
import io.github.ljlies.innerspeech.data.Mishearing
import io.github.ljlies.innerspeech.data.Night
import io.github.ljlies.innerspeech.data.Note
import io.github.ljlies.innerspeech.data.NoteStore
import io.github.ljlies.innerspeech.data.Reminder
import io.github.ljlies.innerspeech.data.Todo
import io.github.ljlies.innerspeech.data.When
import io.github.ljlies.innerspeech.remind.Reminders
import io.github.ljlies.innerspeech.work.Understand.capitalized
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** Works what was said about a note later ([Change]) into its text, then into its reminders and to-dos. */
object Changing {
    /**
     * Writes the note's text again with [change] in it. [onRenamed] gets the text with a name
     * corrected as soon as the model has said which, long before it has written the whole note.
     */
    suspend fun text(context: Context, store: NoteStore, model: NoteModel, change: Change, onRenamed: (title: String, body: String) -> Unit) {
        val note = store.get(change.noteId) ?: return
        val body = note.displayBody
        if (body.length + change.text.length > ChangePrompt.MAX_CHARS) {
            store.updateChange(change.id) { it.copy(state = Change.State.TOO_LONG) }
            return
        }
        val language = Understand.languageOf(context, store, note.copy(transcript = body))
        var told = false
        val glossary = store.glossary.value.map { Mishearing(it.heard, it.right) }
        var answer = model.generate(
            ChangePrompt.SYSTEM, ChangePrompt.user(note.displayTitle, note.category, body, change.text, language), Timings.Kind.CHANGE,
        ) { text ->
            if (!told) ChangePrompt.renames(text, note.displayTitle, body, change.text, glossary).takeIf { it.isNotEmpty() }?.let {
                told = true
                onRenamed(ChangePrompt.rename(note.displayTitle, it), ChangePrompt.rename(body, it))
            }
        }
        if (ChangePrompt.sameList(answer, body)) {
            val again = model.generate(
                ChangePrompt.SYSTEM, ChangePrompt.userOfList(note.displayTitle, note.category, body, change.text, language), Timings.Kind.CHANGE,
            ) {}
            if (ChangePrompt.unlisted(again, body)) answer = again
        }
        val result = ChangePrompt.result(answer, note.title, note.category, note.tags, body, change.text, glossary)
        Timings.record(Timings.Kind.APPLIED, System.currentTimeMillis(), answer = result?.report ?: "the answer had no note in it")
        applyText(context, store, change, result)
        // A change done again, after a new tidying, was asked about the first time
        if (!change.seen) learn(store, model, change, result)
    }

    /** Which of the words corrected were misheard, and may be again: the bar offers to remember them. */
    private suspend fun learn(store: NoteStore, model: NoteModel, change: Change, result: ChangePrompt.Result?) {
        result ?: return
        val known = store.glossary.value
        val misheard = result.renames.filter { (heard, right) -> known.none { it.heard.equals(heard, ignoreCase = true) && it.right == right } }.filter { (heard, right) ->
            (heard to right) in result.spellings ||
                GlossaryPrompt.saidMisheard(model.generate(GlossaryPrompt.SYSTEM, GlossaryPrompt.user(heard, right), Timings.Kind.LEARN, maxTokens = GlossaryPrompt.MAX_TOKENS))
        }
        if (misheard.isNotEmpty()) store.updateChange(change.id) { c -> c.copy(learn = misheard.map { Mishearing(it.first, it.second) }) }
    }

    /** Puts the model's [result] in the note, and corrects the names in its items. */
    internal fun applyText(context: Context, store: NoteStore, change: Change, result: ChangePrompt.Result?) {
        if (store.change(change.id) == null) return // taken back while the model was writing
        val before = store.snapshot(change.noteId) ?: return
        store.actionTransaction {
            if (result != null) {
                store.update(change.noteId) {
                    val same = result.body.trim() == it.displayBody.trim()
                    it.copy(
                        title = result.title, category = result.category, tags = result.tags,
                        body = if (same) it.body else result.body, tidied = it.tidied || !same,
                    )
                }
                if (result.renames.isNotEmpty()) {
                    for (t in before.todos) ChangePrompt.rename(t.text, result.renames).let { if (it != t.text) store.setTodoText(t.id, it) }
                    for (r in before.reminders) ChangePrompt.rename(r.text, result.renames).let { if (it != r.text) store.setReminderText(r.id, it) }
                }
            }
        }
        // A request about the writing has nothing to do with the items; asking anyway found things
        // to do in "a shorter title" (docs/research.md §6)
        val writingOnly = result?.kinds == setOf(ChangePrompt.Kind.REWRITE)
        store.updateChange(change.id) { it.copy(before = before, state = Change.State.ITEMS) }
        if (writingOnly || !Settings(context).actions) finish(store, change.id)
    }

    /** Looks at what [change] does to the note's reminders and to-dos. */
    suspend fun items(context: Context, store: NoteStore, model: NoteModel, change: Change) {
        val note = store.get(change.noteId) ?: return
        if (Settings(context).actions) {
            val items = itemsOf(store, note)
            val noteLanguage = Understand.languageOf(context, store, note)
            val language = Understand.languageOf(context, store, note.copy(transcript = change.text), orElse = noteLanguage)
            val answer = model.generate(ChangeItemsPrompt.SYSTEM, ChangeItemsPrompt.user(items.map(::line), change.text, language), Timings.Kind.CHANGE_ITEMS)
            applyItems(context, store, change, items, ChangeItemsPrompt.parse(answer, items.map { it.text }), language)
        }
        finish(store, change.id)
    }

    /** Ends [id]: done, or, if the note is as it was, waiting for the user to say what to do with the words. */
    fun finish(store: NoteStore, id: Long) {
        val change = store.change(id) ?: return
        val after = store.snapshot(change.noteId) ?: return
        // Worked in again after a new tidying ([NoteStore.repeatChanges]): nothing to ask the user
        val nothing = !change.seen && change.before?.same(after) == true
        store.updateChange(id) { it.copy(state = if (nothing) Change.State.UNCHANGED else Change.State.DONE, after = after) }
    }

    /** The words as they are, at the end of the note: when the model couldn't work them in. */
    fun addAsText(store: NoteStore, change: Change) {
        val before = store.snapshot(change.noteId) ?: return
        store.update(change.noteId) { it.copy(body = ChangePrompt.append(it.displayBody, change.text), tidied = true) }
        store.updateChange(change.id) { it.copy(state = Change.State.DONE, before = before, after = store.snapshot(change.noteId), problem = null) }
    }

    /** The note's items not done, in the order the model sees them. */
    internal fun itemsOf(store: NoteStore, note: Note): List<Doable> =
        store.reminders.value.filter { it.noteId == note.id && it.open } + store.todos.value.filter { it.noteId == note.id && it.done == null }.sortedBy { it.id }

    /** "Reminder, Friday 1 January at 9:00: Dentist", "To-do: Buy milk". */
    internal fun line(item: Doable): String = when (item) {
        is Todo -> "To-do: ${item.text}"
        is Reminder -> local(item.at).let { t ->
            val day = t.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + t.dayOfMonth + " " + t.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
            "Reminder, $day at ${t.hour}:${"%02d".format(Locale.ROOT, t.minute)}: ${item.text}"
        }
    }

    private fun local(millis: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault())

    /**
     * Does [steps] to the note's [items]. Times count from when the change was said. With one time
     * in the answer, InTime reads it in the words, as for a note's one reminder; what wasn't said
     * ("Thursday, not Wednesday" has no hour) stays as the reminder had it. Any other time waits
     * to be checked.
     */
    internal fun applyItems(context: Context, store: NoteStore, change: Change, items: List<Doable>, steps: List<Step>, language: String?) {
        val said = local(change.at)
        val night = Settings(context).night
        val times = steps.count { it is Step.Time || it is Step.New && it.action is Action.Remind }
        val reading = if (times == 0) null else Understand.readTimes(change.text, language, said)
        val readable = Understand.readsLanguage(language)
        var reminders = false
        store.actionTransaction {
            if (store.change(change.id) == null) return@actionTransaction
            for (step in steps) when (step) {
                is Step.Done -> when (val item = items[step.n - 1]) {
                    is Todo -> store.setTodoDone(item.id, true)
                    is Reminder -> store.setReminderState(item.id, Reminder.State.DONE)
                }
                is Step.Remove -> when (val item = items[step.n - 1]) {
                    is Todo -> store.deleteTodo(item.id)
                    is Reminder -> store.deleteReminder(item.id)
                }
                is Step.Time -> {
                    val item = items[step.n - 1]
                    val old = (item as? Reminder)?.let { local(it.at) }
                    val earlier = reading?.advanceReminders?.singleOrNull()?.takeIf { it.anchor == null }
                    val at = when {
                        // "An hour before": before the time the reminder has
                        old != null && earlier != null && times == 1 -> At(
                            old.plusMinutes(earlier.offset.totalMinutes), true, earlier.matchedText(change.text).orEmpty(),
                        )
                        else -> time(change.text, language, said, night, old, step.whenText, times == 1, readable)
                    }
                    if (at != null && at.at != old) {
                        val state = if (at.sure && at.at > said) Reminder.State.PENDING else Reminder.State.CHECK
                        if (item is Reminder) store.moveReminder(item.id, millis(at.at), at.words, state)
                        else {
                            store.deleteTodo(item.id)
                            store.addReminder(change.noteId, item.text, millis(at.at), at.words, state)
                        }
                        reminders = true
                    }
                }
                is Step.New -> when (val a = step.action) {
                    is Action.Todo -> store.addTodo(change.noteId, a.text.capitalized(), change.at)
                    is Action.Remind -> {
                        val at = time(change.text, language, said, night, null, a.whenText, times == 1, readable)
                            ?: At(said.toLocalDate().plusDays(1).atTime(night.end).plusMinutes(Night.AFTER_NIGHT_MINUTES), false, a.whenText)
                        val text = a.what.ifBlank { store.get(change.noteId)?.displayTitle.orEmpty() }
                        store.addReminder(change.noteId, text.capitalized(), millis(at.at), at.words, if (at.sure && a.sure) Reminder.State.PENDING else Reminder.State.CHECK)
                        // Asked for in words: it must ring, also on a card of suggestions
                        store.update(change.noteId) { it.copy(pinned = true) }
                        reminders = true
                    }
                    is Action.Done -> Unit
                }
            }
        }
        // The card shows it; away from the app, a notification does, as for a new note. Its Undo
        // would take all the note's items away, so this one has none.
        if (reminders && !MainActivity.shown) Reminders.found(context, change.noteId, store = store, undo = false)
    }

    private class At(val at: LocalDateTime, val sure: Boolean, val words: String)

    /** The time meant for an item now at [old] (null: a new one); null if none was said after all. */
    private fun time(
        text: String, language: String?, said: LocalDateTime, night: Night.Window, old: LocalDateTime?, whenText: String, only: Boolean, readable: Boolean,
    ): At? {
        val found = if (only) Understand.inTime(text, language, said, night) else null
        if (found != null) {
            val p = Parts.fromJson(found.parts)
            val placed = Night.place(found.at, found.how, night)
            val day = p.day != null || p.inSpan != null || p.anchor != null
            val clock = p.clock != null || p.partOfDay != null || p.inSpan?.hasTime == true || (p.sameTime && old == null)
            val at = merged(old, placed.at, day, clock)
            return At(at, !found.check && !(placed.check && clock), found.words)
        }
        // InTime reads the language and found no time in it: the model made the change up
        if (only && readable && old != null) return null
        val fields = When.fields(whenText)?.let { Understand.asSlept(it, said, night) } ?: return null
        val placed = Night.place(When.at(fields, said) ?: return null, Night.saidOf(fields), night)
        val day = fields.daysLater > 0 || fields.weeksLater > 0 || fields.weekday.isNotBlank() || fields.date.isNotBlank() || fields.hoursLater > 0 || fields.minutesLater > 0
        val clock = fields.clock.isNotBlank() || fields.partOfDay.isNotBlank() || fields.hoursLater > 0 || fields.minutesLater > 0 || (fields.sameTime && old == null)
        return At(merged(old, placed.at, day, clock), !readable && only, whenText)
    }

    /** [at], with the day or the hour of [old] for the one that wasn't said. */
    private fun merged(old: LocalDateTime?, at: LocalDateTime, day: Boolean, clock: Boolean): LocalDateTime = when {
        old == null || day == clock -> at
        day -> at.toLocalDate().atTime(old.toLocalTime())
        else -> old.toLocalDate().atTime(at.toLocalTime())
    }

    private fun millis(at: LocalDateTime) = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
}
