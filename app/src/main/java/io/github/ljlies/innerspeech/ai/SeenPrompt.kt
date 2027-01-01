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
     * Only asked when nothing was pointed at. It misses about one in four; it seldom takes the
     * screen for meant when it wasn't, which would be worse.
     */
    val IS_IT = """
        A person speaks to their phone. You get the words they said, and what was open on the screen at that moment. Were they talking about what was open on the screen?

        Think of someone who hears only the words, without seeing the screen:
        - If they would ask "which one?", "what do you mean?" or "where?", because the words leave out what they are about, the person was talking about the screen. Answer YES.
        - If the words ask about something that the open app or page would show, answer YES.
        - If the words name by themselves everything that is meant, or ask what the person noted, said or planned earlier, answer NO.

        Answer only YES or NO.
    """.trimIndent()

    // LLM PROMPT: what the words of a note point at
    val WHAT = """
        A person looks at something on their phone and speaks a note to themselves. You get the text on the screen and the words they said. Tell what on the screen their words are about, so that the note can be understood later without the screen.

        Answer with one line: its name first, then the details from the screen that matter for the words (date and time, place, price, number or code, list of things), separated by commas. Copy names, numbers and dates exactly as they are written. Leave out the rest of the screen: buttons, menus, advertising, other items. Don't repeat the words, don't add advice.
    """.trimIndent()

    // LLM PROMPT: a question about what is seen
    val ANSWER = """
        A person looks at something, on their phone or through its camera, and asks you about it. You get what they are looking at, as text or as a picture, and their question.

        Answer in one to three short sentences, in the language of the question: the answer may be read aloud, so no lists, headings or symbols. Take the answer from what they are looking at, and copy names, numbers, dates and times exactly. If they ask what something means or is, or to explain, translate or sum it up, you may use what you know. If the answer isn't there and you don't know it, say so; don't guess.
    """.trimIndent()

    fun isIt(seen: Seen, words: String): String =
        "Open on the screen, in " + seen.app.ifBlank { "an app" } + (if (seen.title.isBlank()) "" else ": " + seen.title) + "\n\nThe person said: " + words.trim()

    fun saidYes(answer: String): Boolean = answer.trimStart(' ', '*', '"').startsWith("YES", ignoreCase = true)

    fun what(seen: Seen, words: String): String = looking(seen) + "\n\nThe words: " + words.trim().ifBlank { KEEP }

    /** [now]: the date and time, which a question may be about ("how long until then?"). */
    fun question(seen: Seen, question: String, now: String): String = now + ". " + looking(seen) + "\n\nThe question: " + question.trim()

    /** The text seen, and where; with a picture, which goes before these words, only that. */
    private fun looking(seen: Seen): String {
        if (seen.text.isBlank()) return if (seen.camera) "What they are looking at: the photo." else "What they are looking at: the picture of the screen."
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
