// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.data

import org.json.JSONObject

/**
 * What the speaker was looking at when they said note [noteId] to the assistant: the phone's
 * screen or a photo they took (docs/design.md, "Pointing at things"). One per note.
 */
data class Seen(
    val id: Long = 0,
    val noteId: Long = 0,
    /** The app that was open, and the page's title and address, as far as they're known. */
    val app: String = "",
    val title: String = "",
    val uri: String = "",
    /** The text pointed at, or all of it if nothing was; empty if there is only the picture. */
    val text: String = "",
    /** File name of the picture, of the part pointed at, in the folder of what was seen. */
    val picture: String? = null,
    /** The speaker pointed at it, or took the photo: the note is about it for sure. */
    val pointed: Boolean = false,
    val camera: Boolean = false,
    /** What the words meant by "this", named by the model. */
    val about: String = "",
    /** The model still has to tell whether the note is about it, and what it is. */
    val waiting: Boolean = true,
) {
    /** What was said, with what it was about, for the model to write the note from. */
    fun with(said: String): String = when {
        about.isBlank() || about == said -> said
        said.isBlank() -> about
        else -> said.trim() + " (" + about + ")"
    }

    /** What a search in the notes can find it by. */
    val searchText: String get() = if (waiting) "" else listOf(app, title, about.ifBlank { text }).filter { it.isNotBlank() }.joinToString("\n")

    fun toJson(): JSONObject = JSONObject().put("note", noteId).put("app", app).put("title", title).put("uri", uri).put("text", text)
        .put("picture", picture ?: JSONObject.NULL).put("pointed", pointed).put("camera", camera).put("about", about).put("waiting", waiting)

    companion object {
        fun fromJson(o: JSONObject) = Seen(
            0, o.getLong("note"), o.optString("app"), o.optString("title"), o.optString("uri"), o.optString("text"),
            if (o.isNull("picture")) null else o.getString("picture"), o.optBoolean("pointed"), o.optBoolean("camera"),
            o.optString("about"), o.optBoolean("waiting"),
        )
    }
}
