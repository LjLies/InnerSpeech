// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.ai

import io.github.ljlies.innerspeech.data.Mishearing
import io.github.ljlies.innerspeech.data.Words

/**
 * The glossary of misheard words, for the language model (docs/design.md, "A glossary of misheard
 * words"). Both wordings were tried with tools/glossary_test.py (docs/research.md §1).
 */
object GlossaryPrompt {
    // LLM PROMPT: tidying: words in the note that may have been misheard
    /**
     * Added to the tidying request, only for words that are in the note: a list of them all, in the
     * instructions, was ignored. The answer begins with what was meant ([decided]).
     */
    fun hint(pairs: List<Mishearing>): String = if (pairs.isEmpty()) "" else
        "\n\nSpeech recognition often mishears these words in this person's notes:\n" +
            pairs.joinToString("\n") { "\"${it.heard}\" can be \"${it.right}\"" } +
            "\nStart your answer, before TITLE, with a line for each that says what the speaker meant in this note, judging by what the sentence is about:\n" +
            pairs.joinToString("\n") { "$HEARD ${it.heard}: ${it.heard} or ${it.right}" } +
            "\nThen write the note with the word they meant."

    private const val HEARD = "HEARD"

    /**
     * Which of [pairs] the model put right in the note it wrote of [transcript], whose title and text
     * are [written]. Its line alone isn't enough: it sometimes names the other word and then, rightly,
     * writes the note with the one that was there ("I lose habits quickly"). The line decides only
     * when the right word was also said, so that finding it in the note says nothing.
     */
    fun replaced(answer: String, written: String, transcript: String, pairs: List<Mishearing>): List<Mishearing> {
        val said = decided(answer, pairs)
        // "aiutami" and "AiutaMi" differ only in how they're written; otherwise "kiwis" will do for "kiwi"
        fun Mishearing.isRightIn(text: String) = text.contains(right, ignoreCase = !heard.equals(right, ignoreCase = true))
        return pairs.filter { it.isRightIn(written) && (it in said || !it.isRightIn(transcript)) }
    }

    /** Which of [pairs] the [answer] says were misheard. */
    internal fun decided(answer: String, pairs: List<Mishearing>): List<Mishearing> = pairs.filter { p ->
        val said = Regex("(?mi)^[\\s*]*$HEARD\\s+[\"“]?${Regex.escape(p.heard)}[\"”]?[\\s*]*:(.*)$").find(answer)?.groupValues?.get(1) ?: return@filter false
        // As it's spelled: "aiutami" and "AiutaMi" are two answers
        val right = Words.find(p.right).findAll(said).any { it.value == p.right }
        right && Words.find(p.heard).findAll(said).none { it.value != p.right }
    }

    /** [answer] from the title on; while it's being written, nothing until then. */
    fun withoutDecisions(answer: String): String = answer.lines().dropWhile { line ->
        val l = line.trimStart(' ', '*').uppercase()
        l.isBlank() || l.startsWith(HEARD) || HEARD.startsWith(l)
    }.joinToString("\n")

    // LLM PROMPT: the glossary: whether a corrected word was misheard, or what it says changed
    val SYSTEM = """
        |The author of a voice note corrected a word in it. Say the old and the new word aloud and compare them.
        |MISHEARD: they sound almost the same, or are two spellings of one name. Speech recognition wrote it wrong, and may do so again in other notes.
        |FACT: they sound different. The word was heard right, but the author had it wrong or changed their mind: another day, number, place, person or thing. Two days, two numbers, two foods or two people with different names are always FACT.
        |
        |Was: Jon. Now: John. Answer: MISHEARD
        |Was: butter. Now: cheese. Answer: FACT
        |Was: pie chart. Now: PyTorch. Answer: MISHEARD
        |Was: Peter. Now: Lucy. Answer: FACT
        |
        |Answer with one word, MISHEARD or FACT.
    """.trimMargin()

    // LLM PROMPT: the glossary: the request for [SYSTEM]
    fun user(was: String, now: String): String = "Was: $was. Now: $now. Answer:"

    fun saidMisheard(answer: String): Boolean = answer.trim().uppercase().startsWith("MISHEARD")

    /** Room for the one word. */
    const val MAX_TOKENS = 6
}
