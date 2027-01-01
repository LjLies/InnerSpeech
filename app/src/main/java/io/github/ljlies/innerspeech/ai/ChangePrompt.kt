// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.ai

import io.github.ljlies.innerspeech.data.Mishearing
import io.github.ljlies.innerspeech.data.Words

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

    // LLM PROMPT: changing a note: added to the request the second time ([sameList])
    private const val LIST = "\n\nThe note is a list. If the author doesn't want a list, write it as sentences, without \"- \"."

    /** [user], for a note that is a list and came back as the same one ([sameList]). */
    fun userOfList(title: String, category: String, body: String, change: String, language: String): String =
        user(title, category, body.trim() + LIST, change, language)

    /**
     * Whether the author asked about the writing of a note that is a list ([body]), and [answer] has the same
     * list again. "This shouldn't be a list" often gets that: the instructions only name the
     * opposite, and naming both made other changes worse (docs/research.md §6).
     */
    fun sameList(answer: String, body: String): Boolean {
        if (kinds(CHANGE.find(answer)?.groupValues?.get(1).orEmpty()) != setOf(Kind.REWRITE)) return false
        val new = noteOf(answer)
        if (!isList(body) || !isList(new) || items(new).size != items(body).size) return false
        val there = Regex("[\\p{L}\\p{N}]+").findAll(body).map { it.value }.toSet()
        val written = Regex("[\\p{L}\\p{N}]+").findAll(new).map { it.value }.toList()
        return written.count { it in there } >= KEPT * written.size // not translated, nor in capitals
    }

    /** Whether [answer], to [userOfList], has all of [body] and no list any more. */
    fun unlisted(answer: String, body: String): Boolean =
        noteOf(answer).let { new -> new.isNotBlank() && items(new).none { it.startsWith("- ") } && !loses(body, new) }

    private fun noteOf(answer: String) = NotePrompt.parse(answer.replace(CHANGE, ""), emptyList()).body

    private fun items(text: String) = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

    private fun isList(text: String) = items(text).let { l -> l.isNotEmpty() && l.all { it.startsWith("- ") } }

    /**
     * Longer notes can't be written again: the instructions, the note and its new version share the
     * model's 4096 tokens, and answers are cut at about 4096 characters.
     */
    const val MAX_CHARS = 3200

    enum class Kind { ADD, REMOVE, CORRECT, REWRITE }

    /** What the note becomes. [renames]: the words corrected everywhere, for the items too. */
    data class Result(
        val title: String, val category: String, val tags: List<String>, val body: String,
        val kinds: Set<Kind>, val renames: List<kotlin.Pair<String, String>>,
        /** Those of [renames] that were surely misheard: spelled out, or only written another way. */
        val spellings: List<kotlin.Pair<String, String>> = emptyList(),
        /** What the app did with the answer, for the log; in English. */
        val report: String = "",
    )

    private val CHANGE = Regex("""(?m)^[\s*#]*CHANGE[\s*]*:(.*)$""")
    private val PAIR = Regex("""([^,]+?)\s*=>\s*([^,]+)""")

    /**
     * A correction the answer announced, [old] => [model], and the word to put instead: [new], or
     * null if it can't be trusted. [spelling]: it's the same word written another way, or the author
     * spelled it out, so it was surely misheard.
     */
    private class Pair(val old: String, val model: String, val new: String?, val spelling: Boolean)

    /**
     * What [answer] announces on its first line, once that is complete. A correction is trusted if
     * the wrong word is in the note ([title], [body]) and the right one is among those the author
     * said, whatever the hyphens and spaces. What the author said otherwise settles it: letters said
     * one by one, or a word of the [glossary] ("correct cloud nine the proper way"), which the model
     * isn't told about.
     */
    private fun pairs(answer: String, title: String, body: String, change: String, glossary: List<Mishearing>): List<Pair> {
        val line = CHANGE.find(answer)?.takeIf { it.range.last < answer.trimEnd().length - 1 || answer.endsWith("\n") }?.groupValues?.get(1) ?: return emptyList()
        if (Kind.CORRECT !in kinds(line)) return emptyList()
        val note = "$title\n$body"
        val spelled = SPELLED.findAll(change).map { unspelled(it.value) }.distinctBy { it.lowercase() }.toList()
        val said = change + "\n" + SPELLED.replace(change) { unspelled(it.value) }
        fun clean(w: String) = w.trim().trim('"', '\'', '“', '”').trim()
        val announced = announced(line.replace(Regex("""\bCORRECT\b\s*:"""), ""), note).map { clean(it.first) to clean(it.second) }
        return announced.map { (named, model) ->
            val old = if (named.isEmpty() || word(named).containsMatchIn(note)) named else nearest(named, note).takeUnless { same(it, model) }.orEmpty()
            if (old.isEmpty()) return@map Pair(named, model, null, false)
            val letters = spelled.firstOrNull { same(it, model) }
                // "I didn't say jam, I said G-E-M-M-A", and the model took "jam"
                ?: spelled.singleOrNull()?.takeIf { announced.size == 1 && !same(it, old) && !word(it).containsMatchIn(note) }
            val isSaid = model.any { it.isLetterOrDigit() } && loose(model).containsMatchIn(said)
            val known = if (isSaid && !same(old, model)) null else glossary.firstOrNull { same(it.heard, old) || same(it.right, old) }?.right
            val new = when {
                letters != null -> if (model != model.uppercase() && same(letters, model)) model else casedAs(old, letters)
                known != null -> known
                isSaid -> model
                else -> null
            }?.takeIf { it != old }
            Pair(old, model, new, new != null && (letters != null || same(old, new)))
        }
    }

    /** The "wrong => right" in [line]. One of whole sentences becomes the words that differ. */
    private fun announced(line: String, note: String): List<kotlin.Pair<String, String>> {
        val sides = line.split("=>").map { it.trim() }
        val whole = sides.size == 2 && sides[0].count { it == ' ' } >= SENTENCE && sides[0] in note
        if (!whole) return PAIR.findAll(line).map { it.groupValues[1] to it.groupValues[2] }.toList()
        var (old, new) = sides.map { it.split(Regex("\\s+")) }
        while (old.size > 1 && new.size > 1 && old.first() == new.first()) { old = old.drop(1); new = new.drop(1) }
        while (old.size > 1 && new.size > 1 && old.last() == new.last()) { old = old.dropLast(1); new = new.dropLast(1) }
        return listOf(old.joinToString(" ") to new.joinToString(" "))
    }

    /**
     * The words of [note] that are nearly [named], if only some are: the speech engine often writes
     * the wrong word in another wrong way when the author corrects it aloud ("It's not Jamma", of a
     * note that says "Jemma").
     */
    private fun nearest(named: String, note: String): String {
        val target = bare(named)
        if (target.length < 4) return ""
        val words = Regex("[\\p{L}\\p{N}]+").findAll(note).map { it.range }.toList()
        val count = named.trim().split(Regex("[^\\p{L}\\p{N}]+")).size
        return (maxOf(1, count - 1)..count + 1).flatMap { n -> words.windowed(n).map { note.substring(it.first().first, it.last().last + 1) } }
            .filter { '\n' !in it && distance(bare(it), target) <= target.length * NEAR }
            .distinctBy(::bare).singleOrNull().orEmpty()
    }

    /** How many letters to add, drop or change to make [b] of [a]. */
    private fun distance(a: String, b: String): Int {
        var row = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val next = IntArray(b.length + 1).also { it[0] = i + 1 }
            for (j in b.indices) next[j + 1] = minOf(next[j] + 1, row[j + 1] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
            row = next
        }
        return row[b.length]
    }

    /** The corrections of names and words that [answer] announces and that can be trusted ([pairs]). */
    fun renames(answer: String, title: String, body: String, change: String, glossary: List<Mishearing> = emptyList()): List<kotlin.Pair<String, String>> =
        pairs(answer, title, body, change, glossary).mapNotNull { p -> p.new?.let { p.old to it } }

    /** [letters] said one by one, written with the capitals of the word they replace. */
    private fun casedAs(old: String, letters: String): String = when {
        old.length > 1 && old == old.uppercase() -> letters.uppercase()
        old.first().isUpperCase() -> letters.lowercase().replaceFirstChar { it.titlecase() }
        else -> letters.lowercase()
    }

    private fun bare(w: String) = w.filter { it.isLetterOrDigit() }.lowercase()

    /** The same letters, whatever the capitals, spaces and hyphens. */
    private fun same(a: String, b: String) = bare(a) == bare(b)

    /** [w] as whole words, whatever the capitals, spaces and hyphens: "F Droid" for "F-Droid". */
    private fun loose(w: String) = Regex(
        "(?<![\\p{L}\\p{N}])" + bare(w).map { Regex.escape(it.toString()) }.joinToString("[^\\p{L}\\p{N}]*") + "(?![\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )

    /** [text] with [renames] applied. */
    fun rename(text: String, renames: List<kotlin.Pair<String, String>>): String =
        renames.fold(text) { t, (old, new) ->
            // The same word written another way: the model may have written it a third ("f-droid")
            (if (same(old, new)) loose(new) else word(old)).replace(t) { new }
        }

    /** Letters said one by one: "D-O-N-E", "S. A. R. A. H"; not the s of "it's G-E-M-M-A", nor the a of "a G E M". */
    private val SPELLED = Regex("""(?<![\p{L}\p{N}'’])(?:\p{Lu}(?:[-. ]+\p{Lu}){2,}|\p{Ll}(?:[-. ]+\p{Ll}){2,})(?![\p{L}\p{N}])""")

    private fun unspelled(s: String) = s.filter { it.isLetter() }

    private fun word(w: String) = Words.find(w)

    private fun kinds(line: String): Set<Kind> = Kind.entries.filter { Regex("\\b${it.name}\\b").containsMatchIn(line) }.toSet()

    /**
     * The note that [answer] makes of the old one ([title], [category], [tags], [body]) for what the
     * author said ([change]); null if the answer has no note in it.
     * - The title and tags are the old ones, corrected, unless the author asked about the writing.
     * - The category changes only to one the author named.
     * - An answer that was only to add or correct, but lost something else, isn't used: the words
     *   are corrected in the old text, or the addition is put at its end as said.
     * - Nor is one that was only to correct, but announced a word that can't be trusted, or has the
     *   author's request in it: what else it did is a guess too ("cloud nine is a single word" made
     *   "code base" one). If no correction is left, the note stays as it was, and the user is asked.
     */
    fun result(answer: String, title: String, category: String, tags: List<String>, body: String, change: String, glossary: List<Mishearing> = emptyList()): Result? {
        val line = CHANGE.find(answer)?.groupValues?.get(1).orEmpty()
        val kinds = kinds(line)
        val pairs = pairs(answer, title, body, change, glossary)
        val renames = pairs.mapNotNull { p -> p.new?.let { p.old to it } }
        // "CHANGE: CATEGORY: Passwords": the category, in the wrong place
        val parsed = NotePrompt.parse(answer.replace(CHANGE) { m -> if ("CATEGORY" in m.value) "CATEGORY" + m.value.substringAfter("CATEGORY") else "" }, listOf(category))
        if (parsed.body.isBlank()) return null
        val rewrite = Kind.REWRITE in kinds
        var text = rename(parsed.body, renames)
        if (!rewrite && Kind.REMOVE !in kinds && loses(rename(body, renames), text)) {
            if (renames.isNotEmpty()) text = rename(body, renames)
            if (Kind.ADD in kinds) text = append(rename(body, renames), change)
        }
        // A number may be written another way than it was said: "cinquemila", 5.000
        val guessed = pairs.any { p -> p.new != p.model && p.model.none { it.isDigit() } }
        val request = change.trim().let { it in parsed.body && it !in body }
        if (kinds == setOf(Kind.CORRECT) && (guessed || request)) text = rename(body, renames)
        return Result(
            title = if (rewrite || title.isBlank()) parsed.title.ifBlank { title } else rename(title, renames),
            category = parsed.category.takeIf { it.isNotBlank() && word(it).containsMatchIn(change) } ?: category,
            tags = if (rewrite) parsed.tags.ifEmpty { tags } else tags.map { rename(it, renames) },
            body = text, kinds = kinds, renames = renames,
            spellings = pairs.filter { it.spelling }.map { it.old to it.new!! },
            report = (pairs.map { p -> if (p.new == null) "not trusted: ${p.old} => ${p.model}" else "corrected: ${p.old} => ${p.new}" + if (p.new != p.model) " (the model said ${p.model})" else "" } +
                if (text == rename(parsed.body, renames)) "used the text the model wrote" else "didn't use the text the model wrote").joinToString("\n"),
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
    private const val NEAR = 0.25
    private const val SENTENCE = 4
}
