// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.ai

import io.github.ljlies.innerspeech.data.Seen

/**
 * What the language model is asked about what the speaker is looking at. The wording was tried with
 * tools/seen_test.py (docs/research.md §9).
 */
object SeenPrompt {
    // LLM PROMPT: whether words said with nothing pointed at are about the screen
    /**
     * Only asked when nothing was pointed at. It misses about one in six; it seldom takes the
     * screen for meant when it wasn't, which would be worse, also when someone thinks aloud at length.
     */
    val IS_IT = """
        A person dictates to their phone while an app is open on it. You get the words they said, and what was open on the screen. To understand the words later, would one need to see that screen?

        - YES if they ask for something to be done with what is on the screen, or ask about it: "remind me of this", "save the address", "when does it start?", "translate it".
        - NO if they tell something, think aloud or make a plan of their own. People often say "it" or "that" about things in their own life: that isn't the screen.
        - NO if the words name by themselves everything that is meant, or ask what the person noted, said or planned earlier.

        Answer only YES or NO.
    """.trimIndent()

    // LLM PROMPT: what the words of a note point at
    val WHAT = """
        A person looks at something on their phone and speaks a note to themselves. You get the text on the screen and the words they said. Tell what on the screen their words are about, so that the note can be understood later without the screen.

        Answer with one line: its name first, then the details from the screen that matter for the words (date and time, place, price, number or code, list of things), separated by commas. Copy names, numbers and dates exactly as they are written. Leave out the rest of the screen: buttons, menus, advertising, other items. Don't repeat the words, don't add advice.
    """.trimIndent()

    // LLM PROMPT: what a picture kept with a note shows
    /** Doesn't ask what in it the words are about: then the answer was about the words, not the picture. */
    val WHAT_PICTURE = """
        You get a picture of something that a person looked at while speaking a note to themselves. Say in one line what the picture shows, so that the note can be understood later without the picture: what it is, its name if it is written or you know it, then any dates, prices, addresses or numbers in it that matter, copied exactly. Say only what is there. Don't add advice.
    """.trimIndent()

    // LLM PROMPT: a question about what is seen
    val ANSWER = """
        A person looks at something, on their phone or through its camera, and asks you about it. You get what they are looking at, as text or as a picture, and their question.

        Answer in one to three short sentences, in the language of the question: the answer may be read aloud, so no lists, headings or symbols. Take the answer from what they are looking at, and copy names, numbers, dates and times exactly. If they ask what something means or is, or to explain, translate or sum it up, you may use what you know. If the answer isn't there and you don't know it, say so; don't guess.
    """.trimIndent()

    // LLM PROMPT: a question about a picture
    val ANSWER_PICTURE = """
        A person looks at something and asks you about it. You get a picture of it and their question.

        Answer in one to three short sentences: the answer may be read aloud, so no lists, headings or symbols. Use the language of the question, unless they ask for another one. Take the answer from the picture, and copy names, numbers, dates and times exactly. If they ask what something means or is, you may use what you know. If they name a language, as in "what does it say in French?", translate what is written there into it, or the main points if it is long. If the answer isn't there and you don't know it, say so; don't guess.
    """.trimIndent()

    fun isIt(seen: Seen, words: String): String =
        "Open on the screen, in " + seen.app.ifBlank { "an app" } + (if (seen.title.isBlank()) "" else ": " + seen.title) + "\n\nThe person said: " + words.trim()

    fun saidYes(answer: String): Boolean = answer.trimStart(' ', '*', '"').startsWith("YES", ignoreCase = true)

    /** Without a text seen, its picture goes before these words. */
    fun what(seen: Seen, words: String): String =
        (if (seen.text.isBlank()) "Their words: " else looking(seen) + "\n\nThe words: ") + words.trim().ifBlank { KEEP }

    /** [now]: the date and time, which a question may be about ("how long until then?"). */
    fun question(seen: Seen, question: String, now: String): String = now + ". " + (if (seen.text.isBlank()) "They are looking at the picture." else looking(seen)) + "\n\nThe question: " + question.trim()

    /** The instructions for [what], and for [question]. */
    fun whatSystem(seen: Seen): String = if (seen.text.isBlank()) WHAT_PICTURE else WHAT
    fun answerSystem(seen: Seen): String = if (seen.text.isBlank()) ANSWER_PICTURE else ANSWER

    /** The text seen, and where. */
    private fun looking(seen: Seen): String {
        val where = if (seen.app.isBlank()) "On the screen" else "On the screen, in " + seen.app
        return where + (if (seen.title.isBlank()) "" else " (" + seen.title + ")") + ":\n" + seen.text.take(MAX_CHARS)
    }

    /** One line, without the label or quotes the model sometimes puts round it. */
    fun clean(answer: String): String = answer.lines().map { it.trim().trim('*', '"', '-', ' ') }.filter { it.isNotEmpty() }.joinToString(", ")
        .trimEnd('.', ',', ' ').take(MAX_ABOUT)

    /** The words for something pointed at without a word. */
    private const val KEEP = "Keep this."

    /** About 1500 tokens: with the instructions and the answer, well within the model's 4096. */
    const val MAX_CHARS = 5000
    private const val MAX_ABOUT = 700
}
