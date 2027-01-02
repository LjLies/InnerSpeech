// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Notes saved to one zip file, and read back: `notes.json` (the notes, their to-dos and
 * reminders) and the recordings under `audio/`. Search vectors aren't saved: they're made again.
 * Importing adds the notes not already there (same time and same words), so importing the same
 * file twice, or into a phone that has some of the notes, doesn't make copies.
 */
object Backup {
    const val FORMAT = 1
    private const val JSON = "notes.json"
    private const val AUDIO = "audio/"
    private const val SEEN = "seen/"

    data class Result(val added: Int, val skipped: Int)

    fun export(store: NoteStore, out: OutputStream, withAudio: Boolean = true): Int = synchronized(store.audioLock) {
        val notes = store.notes.value.filter { it.stage != Stage.RECORDING }
        val ids = notes.map { it.id }.toSet()
        val json = JSONObject()
            .put("format", FORMAT)
            .put("app", "InnerSpeech")
            .put("exported", System.currentTimeMillis())
            .put("notes", JSONArray().apply { notes.forEach { put(noteJson(it)) } })
            .put("todos", JSONArray().apply { store.todos.value.filter { it.noteId in ids }.forEach { put(todoJson(it)) } })
            .put("reminders", JSONArray().apply { store.reminders.value.filter { it.noteId in ids }.forEach { put(reminderJson(it)) } })
            .put("changes", JSONArray().apply { store.changes.value.filter { it.noteId in ids }.forEach { put(changeJson(it)) } })
            .put("seen", JSONArray().apply { store.seen.value.values.filter { it.noteId in ids }.forEach { put(it.toJson()) } })
            .put("glossary", JSONArray().apply {
                store.glossary.value.forEach { put(JSONObject().put("heard", it.heard).put("right", it.right).put("created", it.created)) }
            })
        ZipOutputStream(out.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry(JSON))
            zip.write(json.toString(1).toByteArray())
            zip.closeEntry()
            if (withAudio) for (audio in notes.map { store.audioFile(it) } + store.changes.value.filter { it.noteId in ids }.map { store.audioFile(it) }) {
                val file = audio?.takeIf { it.exists() } ?: continue
                zip.putNextEntry(ZipEntry(AUDIO + file.name))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            for (seen in store.seen.value.values) if (seen.noteId in ids) {
                val file = store.picture(seen)?.takeIf { it.exists() } ?: continue
                zip.putNextEntry(ZipEntry(SEEN + file.name))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        notes.size
    }

    /** Reads a file made by [export]. Throws [IllegalArgumentException] if it isn't one. */
    fun import(store: NoteStore, input: InputStream): Result {
        var json: JSONObject? = null
        val audio = HashMap<String, File>() // name in the zip to a temporary copy
        val tmp = File(store.audioDir, ".import").apply { deleteRecursively(); mkdirs() }
        try {
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    when {
                        e.name == JSON -> json = JSONObject(zip.readBytes().toString(Charsets.UTF_8))
                        (e.name.startsWith(AUDIO) || e.name.startsWith(SEEN)) && !e.isDirectory -> {
                            val name = File(e.name).name
                            if (name.isBlank() || name.startsWith(".")) continue
                            val f = File(tmp, name)
                            f.outputStream().use { zip.copyTo(it) }
                            audio[name] = f
                        }
                    }
                }
            }
            val root = json ?: throw IllegalArgumentException("No $JSON")
            if (root.optInt("format", 0) !in 1..FORMAT) throw IllegalArgumentException("Unknown format")
            return add(store, root, audio)
        } finally {
            tmp.deleteRecursively()
        }
    }

    private fun add(store: NoteStore, root: JSONObject, audio: Map<String, File>): Result {
        val have = store.notes.value.map { it.created to it.transcript }.toSet()
        val newId = HashMap<Long, Long>()
        var added = 0
        var skipped = 0
        val notes = root.getJSONArray("notes")
        for (i in 0 until notes.length()) {
            val n = noteFrom(notes.getJSONObject(i))
            if ((n.created to n.transcript) in have) {
                skipped++
                continue
            }
            val name = n.audio?.let { audio[it] }?.let { copyIn(store, it) }
            val stage = if (n.stage == Stage.RECORDING) Stage.TRANSCRIBING else n.stage
            newId[n.id] = store.add(n.copy(audio = name, stage = stage, choices = emptyList()))
            added++
        }
        val now = System.currentTimeMillis()
        root.optJSONArray("todos")?.let { a ->
            for (i in 0 until a.length()) {
                val t = todoFrom(a.getJSONObject(i))
                val note = newId[t.noteId] ?: continue
                store.insertTodo(t.copy(noteId = note, doneBy = t.doneBy?.let { newId[it] }))
            }
        }
        root.optJSONArray("reminders")?.let { a ->
            for (i in 0 until a.length()) {
                val r = reminderFrom(a.getJSONObject(i))
                val note = newId[r.noteId] ?: continue
                // One whose time went by while it was in the file shows as due, without ringing
                val state = if (r.state == Reminder.State.PENDING && r.at < now) Reminder.State.RINGING else r.state
                store.insertReminder(r.copy(noteId = note, state = state, doneBy = r.doneBy?.let { newId[it] }))
            }
        }
        root.optJSONArray("changes")?.let { a ->
            for (i in 0 until a.length()) {
                val c = changeFrom(a.getJSONObject(i))
                val note = newId[c.noteId] ?: continue
                store.addChange(c.copy(noteId = note, audio = c.audio?.let { audio[it] }?.let { copyIn(store, it) }))
            }
        }
        root.optJSONArray("seen")?.let { a ->
            for (i in 0 until a.length()) {
                val s = Seen.fromJson(a.getJSONObject(i))
                val note = newId[s.noteId] ?: continue
                val picture = s.picture?.let { audio[it] }?.let { src -> "seen-$note.jpg".also { src.copyTo(File(store.seenDir, it), overwrite = true) } }
                store.setSeen(s.copy(noteId = note, picture = picture))
            }
        }
        root.optJSONArray("glossary")?.let { a ->
            val known = store.glossary.value.map { it.heard.lowercase() }.toSet()
            for (i in 0 until a.length()) a.getJSONObject(i).let { o ->
                if (o.getString("heard").lowercase() !in known) store.addToGlossary(o.getString("heard"), o.getString("right"), o.optLong("created"))
            }
        }
        return Result(added, skipped)
    }

    /** Copies a recording in, under a name not taken, which it returns. */
    private fun copyIn(store: NoteStore, src: File): String = synchronized(store.audioLock) {
        store.freeName(src.name).also { src.copyTo(File(store.audioDir, it)) }
    }

    private fun changeJson(c: Change) = JSONObject().put("note", c.noteId).put("at", c.at).put("text", c.text)
        .put("audio", c.audio ?: JSONObject.NULL).put("state", c.state.name)

    /** Without what Undo needs: the imported note is as the change left it, and stays so. */
    private fun changeFrom(o: JSONObject) = Change(
        0, o.getLong("note"), o.getLong("at"), o.getString("text"), audio = if (o.isNull("audio")) null else o.getString("audio"),
        state = runCatching { Change.State.valueOf(o.optString("state")) }.getOrDefault(Change.State.DONE), seen = true,
    )

    private fun noteJson(n: Note) = JSONObject()
        .put("id", n.id).put("created", n.created).put("duration", n.durationMs).put("audio", n.audio ?: JSONObject.NULL)
        .put("transcript", n.transcript).put("segments", JSONArray(Note.segmentsToJson(n.segments)))
        .put("title", n.title).put("body", n.body).put("category", n.category).put("tags", JSONArray(n.tags))
        .put("stage", n.stage.name).put("tidied", n.tidied).put("kind", n.kind.name).put("understood", n.understood)
        .put("pinned", n.pinned).put("expectedReminders", n.expectedReminders).put("expectedTodos", n.expectedTodos)
        .put("replaced", JSONArray(Glossary.toJson(n.replaced)))

    private fun noteFrom(o: JSONObject) = Note(
        id = o.getLong("id"), created = o.getLong("created"), durationMs = o.optLong("duration"),
        audio = o.optString("audio").takeIf { !o.isNull("audio") && it.isNotBlank() },
        transcript = o.optString("transcript"), segments = Note.segmentsFromJson(o.optJSONArray("segments")?.toString()),
        title = o.optString("title"), body = o.optString("body"), category = o.optString("category"),
        tags = Note.tagsFromJson(o.optJSONArray("tags")?.toString()),
        stage = runCatching { Stage.valueOf(o.optString("stage")) }.getOrDefault(Stage.DONE),
        tidied = o.optBoolean("tidied"), kind = runCatching { Kind.valueOf(o.optString("kind")) }.getOrDefault(Kind.NOTE),
        // Not looked at again: "tomorrow" in an old note isn't tomorrow
        understood = true,
        pinned = o.optBoolean("pinned", true),
        expectedReminders = o.optInt("expectedReminders", -1), expectedTodos = o.optInt("expectedTodos", -1),
        replaced = Glossary.fromJson(o.optJSONArray("replaced")?.toString()),
    )

    internal fun todoJson(t: Todo) = JSONObject().put("note", t.noteId).put("text", t.text).put("created", t.created)
        .put("done", t.done ?: JSONObject.NULL).put("doneBy", t.doneBy ?: JSONObject.NULL)

    internal fun todoFrom(o: JSONObject) = Todo(
        0, o.getLong("note"), o.getString("text"), o.optLong("created"),
        done = if (o.isNull("done")) null else o.getLong("done"), doneBy = if (o.isNull("doneBy")) null else o.getLong("doneBy"),
    )

    internal fun reminderJson(r: Reminder) = JSONObject().put("note", r.noteId).put("text", r.text).put("at", r.at)
        .put("said", r.said).put("state", r.state.name).put("doneBy", r.doneBy ?: JSONObject.NULL)

    internal fun reminderFrom(o: JSONObject) = Reminder(
        0, o.getLong("note"), o.getString("text"), o.getLong("at"), o.optString("said"),
        runCatching { Reminder.State.valueOf(o.optString("state")) }.getOrDefault(Reminder.State.PENDING),
        doneBy = if (o.isNull("doneBy")) null else o.getLong("doneBy"),
    )
}
