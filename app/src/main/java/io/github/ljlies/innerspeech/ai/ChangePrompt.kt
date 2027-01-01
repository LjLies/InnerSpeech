// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.ai

/**
 * Asks the language model to work into a finished note what its author says about it later: an
 * addition, a correction, or a request about how it's written (docs/plan.md H4). It writes the whole
 * note again, after saying which of those it understood; that lets the app check the answer and make
 * good what small models get wrong: a name corrected in one place and not in another, a line lost
 * while adding one. The wording was tried with tools/change_test.py (docs/research.md §6).
 */
object ChangePrompt {
    // LLM PROMPT: changing a note: the instructions
    val SYSTEM = """
        |You update a note with what its author says about it later. The author's words come from speech recognition or from typing.
        |
        |Answer with the whole updated note, in exactly this format, with these English labels:
        |CHANGE: what the author wants, as one of these:
        |  ADD, for something more to say in the note
        |  REMOVE, for something to take out of it
        |  CORRECT: wrong => right, for a wrong word, name or fact, with the word as it is in the note and the right one. Words that are spelled out, or said with their spelling, are names that speech recognition misheard: find the word in the note that sounds like it
        |  REWRITE, for a request about how the note is written: as a list (each thing on its own line, starting with "- "), shorter, with another title, in another language
        |TITLE: a short title, at most 8 words
        |CATEGORY: the note's category, unchanged unless the author asks to change it
        |TAGS: up to 4 short tags, separated by commas, or nothing
        |NOTE:
        |the note
        |
        |Rules:
        |- The updated note reads as if it had been right from the start. Never copy the author's request or correction into it, and never mention it.
        |- A wrong word is corrected everywhere it occurs, in the title too. A request is done on the whole note.
        |- Keep everything else as it was, word for word: every sentence, list item, fact, name, number, date and place.
        |
        |Example 1
        |NOTE:
        |Call Mario about the roof. Mario knows a good builder.
        |What the author says now:
        |it's Maria, with an A
        |Answer:
        |CHANGE: CORRECT: Mario => Maria
        |TITLE: Roof repair with Maria
        |CATEGORY: Home
        |TAGS: roof, builder
        |NOTE:
        |Call Maria about the roof. Maria knows a good builder.
        |
        |Example 2
        |NOTE:
        |The train leaves at 9 from platform 4.
        |What the author says now:
        |put it in French
        |Answer:
        |CHANGE: REWRITE
        |TITLE: Départ du train
        |CATEGORY: Travel
        |TAGS: train, horaire
        |NOTE:
        |Le train part à 9 heures du quai 4.
        |
        |Example 3
        |NOTE:
        |- Water the plants
        |- Screws
        |What the author says now:
        |and some glue
        |Answer:
        |CHANGE: ADD
        |TITLE: Things to do at home
        |CATEGORY: Home
        |TAGS: plants, shopping
        |NOTE:
        |- Water the plants
        |- Screws
        |- Glue
    """.trimMargin()

    // LLM PROMPT: changing a note: the request
    /** [language]: the note's language in English ("Italian"). */
    fun user(title: String, category: String, body: String, change: String, language: String): String =
        "The note, in $language:\nTITLE: $title\nCATEGORY: $category\nNOTE:\n${body.trim()}\n\nWhat the author says now:\n${change.trim()}"

    /**
     * Longer notes can't be written again: the instructions, the note and its new version share the
     * model's 4096 tokens, and answers are cut at about 4096 characters.
     */
    const val MAX_CHARS = 3200

    enum class Kind { ADD, REMOVE, CORRECT, REWRITE }

    /** What the note becomes. [renames]: the words corrected everywhere, for the items too. */
    data class Result(
        val title: String, val category: String, val tags: List<String>, val body: String,
        val kinds: Set<Kind>, val renames: List<Pair<String, String>>,
    )

    private val CHANGE = Regex("""(?m)^[\s*#]*CHANGE[\s*]*:(.*)$""")
    private val PAIR = Regex("""([^,]+?)\s*=>\s*([^,]+)""")

    /**
     * The corrections of names and words that [answer] announces and that can be trusted: the wrong
     * word is in the note ([title], [body]) and the right one is among those the author said,
     * perhaps spelled out. Found as soon as the answer's first line is complete.
     */
    fun renames(answer: String, title: String, body: String, change: String): List<Pair<String, String>> {
        val line = CHANGE.find(answer)?.takeIf { it.range.last < answer.trimEnd().length - 1 || answer.endsWith("\n") }?.groupValues?.get(1) ?: return emptyList()
        if (Kind.CORRECT !in kinds(line)) return emptyList()
        val said = change + "\n" + SPELLED.replace(change) { unspelled(it.value) }
        return PAIR.findAll(line.replace(Regex("""\bCORRECT\b\s*:"""), "")).mapNotNull { m ->
            val old = m.groupValues[1].trim().trim('"', '\'', '“', '”').trim()
            var new = m.groupValues[2].trim().trim('"', '\'', '“', '”').trim()
            if (SPELLED.matchEntire(new) != null) new = unspelled(new).let { w ->
                when {
                    old.length > 1 && old == old.uppercase() -> w.uppercase()
                    old.first().isUpperCase() -> w.lowercase().replaceFirstChar { it.titlecase() }
                    else -> w.lowercase()
                }
            }
            if (old.isEmpty() || new.isEmpty() || old.equals(new, ignoreCase = true)) null
            else (old to new).takeIf { word(old).containsMatchIn("$title\n$body") && word(new).containsMatchIn(said) }
        }.toList()
    }

    /** [text] with [renames] applied. */
    fun rename(text: String, renames: List<Pair<String, String>>): String =
        renames.fold(text) { t, (old, new) -> word(old).replace(t) { new } }

    /** Letters said one by one: "D-O-N-E", "S. A. R. A. H". */
    private val SPELLED = Regex("""(?<![\p{L}\p{N}])\p{L}(?:[-. ]+\p{L}){2,}(?![\p{L}\p{N}])""")

    private fun unspelled(s: String) = s.filter { it.isLetter() }

    /** [w] as a whole word; spaces in it don't count ("TransportAmy" for "Transport Amy"). */
    private fun word(w: String) = Regex(
        "(?<![\\p{L}\\p{N}])" + w.filterNot { it.isWhitespace() }.map { Regex.escape(it.toString()) }.joinToString("\\s*") + "(?![\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )

    private fun kinds(line: String): Set<Kind> = Kind.entries.filter { Regex("\\b${it.name}\\b").containsMatchIn(line) }.toSet()

    /**
     * The note that [answer] makes of the old one ([title], [category], [tags], [body]) for what the
     * author said ([change]); null if the answer has no note in it.
     * - The title and tags are the old ones, corrected, unless the author asked about the writing.
     * - The category changes only to one the author named.
     * - An answer that was only to add or correct, but lost something else, isn't used: the words
     *   are corrected in the old text, or the addition is put at its end as said.
     */
    fun result(answer: String, title: String, category: String, tags: List<String>, body: String, change: String): Result? {
        val line = CHANGE.find(answer)?.groupValues?.get(1).orEmpty()
        val kinds = kinds(line)
        val renames = renames(answer, title, body, change)
        // "CHANGE: CATEGORY: Passwords": the category, in the wrong place
        val parsed = NotePrompt.parse(answer.replace(CHANGE) { m -> if ("CATEGORY" in m.value) "CATEGORY" + m.value.substringAfter("CATEGORY") else "" }, listOf(category))
        if (parsed.body.isBlank()) return null
        val rewrite = Kind.REWRITE in kinds
        var text = rename(parsed.body, renames)
        if (!rewrite && Kind.REMOVE !in kinds && loses(rename(body, renames), text)) {
            if (renames.isNotEmpty()) text = rename(body, renames)
            if (Kind.ADD in kinds) text = append(rename(body, renames), change)
        }
        return Result(
            title = if (rewrite || title.isBlank()) parsed.title.ifBlank { title } else rename(title, renames),
            category = parsed.category.takeIf { it.isNotBlank() && word(it).containsMatchIn(change) } ?: category,
            tags = if (rewrite) parsed.tags.ifEmpty { tags } else tags.map { rename(it, renames) },
            body = text, kinds = kinds, renames = renames,
        )
    }

    /** [body] with [addition] at its end as it was said, in the list if it ends with one. */
    fun append(body: String, addition: String): String = when {
        body.isBlank() -> addition.trim()
        body.trimEnd().lines().last().startsWith("- ") -> body.trimEnd() + "\n- " + addition.trim()
        else -> body.trimEnd() + "\n\n" + addition.trim()
    }

    /** Whether some line of [old] has lost much of its words in [new]. */
    private fun loses(old: String, new: String): Boolean {
        val there = words(new).toSet()
        return old.lines().any { line -> words(line).let { w -> w.isNotEmpty() && w.count { it in there } < KEPT * w.size } }
    }

    private fun words(text: String) = Regex("[\\p{L}\\p{N}]+").findAll(text.lowercase()).map { it.value }.toList()

    private const val KEPT = 0.6
}
