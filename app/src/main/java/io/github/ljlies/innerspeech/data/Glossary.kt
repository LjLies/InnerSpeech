// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.data

import org.json.JSONArray
import org.json.JSONObject

/** Words the speech engine wrote ([heard]) when the user said others ([right]), which may happen again. */
data class Mishearing(val heard: String, val right: String)

/** An entry of the glossary (docs/design.md, "A glossary of misheard words"). */
data class GlossaryEntry(val id: Long, val heard: String, val right: String, val created: Long)

/**
 * A known mishearing that the model found in a note, and that was put right in it. [undone]: the
 * user said that the word was the one written, so it stays so when the note is tidied again.
 */
data class Replaced(val heard: String, val right: String, val undone: Boolean = false)

object Glossary {
    /** More than these in one note aren't asked about: each is two lines of the request. */
    private const val MAX_ASKED = 6

    /** The entries whose misheard words are in [text], and weren't undone in this note ([replaced]). */
    fun of(entries: List<GlossaryEntry>, text: String, replaced: List<Replaced> = emptyList()): List<Mishearing> =
        entries.filter { e -> e isIn text && replaced.none { it.undone && it.heard == e.heard && it.right == e.right } }
            .map { Mishearing(it.heard, it.right) }.take(MAX_ASKED)

    /** Whether the words of [heard] are in [text], other than as [right] is written ("note red", "Node-RED"). */
    private infix fun GlossaryEntry.isIn(text: String): Boolean = Words.find(heard).findAll(text).any { it.value != right }

    fun toJson(list: List<Replaced>): String = JSONArray().apply {
        list.forEach { put(JSONObject().put("heard", it.heard).put("right", it.right).put("undone", it.undone)) }
    }.toString()

    fun fromJson(json: String?): List<Replaced> = runCatching {
        JSONArray(json ?: "[]").let { a -> List(a.length()) { a.getJSONObject(it) } }
            .map { Replaced(it.getString("heard"), it.getString("right"), it.optBoolean("undone")) }
    }.getOrDefault(emptyList())
}

/** Finding and replacing whole words, as when correcting a name. */
object Words {
    /** [words] as whole words, in any case; spaces in them don't count ("TransportAmy" for "Transport Amy"). */
    fun find(words: String) = Regex(
        "(?<![\\p{L}\\p{N}])" + words.filterNot { it.isWhitespace() }.map { Regex.escape(it.toString()) }.joinToString("\\s*") + "(?![\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )

    fun replace(text: String, old: String, new: String): String = find(old).replace(text) { new }
}
