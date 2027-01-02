// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.voice

import io.github.ljlies.innerspeech.transcribe.TranscriptResult
import java.text.Normalizer

/**
 * The phrase that ends a recording when it's the last thing said, for when Done can't be pressed
 * (docs/design.md, "Ending a note by saying so"). The user chooses it, in any language. Capitals,
 * accents, punctuation and how the engine splits the words don't matter, nor a letter heard wrong in
 * a long one.
 */
object EndPhrase {
    /** How long nothing more must be said after it: time to go on, if it was only mentioned. */
    const val PAUSE_MS = 2000L

    /** Phrases from what is written in the settings, with commas between them. */
    fun parse(setting: String): List<String> = setting.split(',').map { it.trim() }.filter { p -> p.count { it.isLetter() } >= MIN_LETTERS }

    /** Whether the last words of [text] are one of [phrases]. */
    fun endsWith(text: String, phrases: List<String>): Boolean = start(text, phrases) != null

    /** [text] without the phrase at its end, if there is one. */
    fun strip(text: String, phrases: List<String>): String = start(text, phrases)?.let { cut(text, it) } ?: text

    /** The same with the times of its words. */
    fun strip(result: TranscriptResult, phrases: List<String>): TranscriptResult {
        val at = start(result.text, phrases) ?: return result
        var left = result.text.substring(at).count { it.isLetterOrDigit() }
        val segments = result.segments.toMutableList()
        while (left > 0 && segments.isNotEmpty()) {
            val last = segments.removeAt(segments.lastIndex)
            val letters = last.text.count { it.isLetterOrDigit() }
            if (letters > left) {
                var keep = letters - left
                val end = last.text.indices.first { i -> last.text[i].isLetterOrDigit() && --keep == 0 } + 1
                // The words' own letters, as many as stay
                var room = letters - left
                val words = last.words.takeWhile { w -> room > 0 && run { room -= w.text.count { it.isLetterOrDigit() }; true } }
                segments += last.copy(text = last.text.substring(0, end), words = words)
            }
            left -= letters
        }
        return TranscriptResult(cut(result.text, at), segments)
    }

    /** Where in [text] the phrase begins that ends it, or null. */
    private fun start(text: String, phrases: List<String>): Int? {
        // The letters and where each was. Only the end of a long note matters
        val letters = StringBuilder()
        val from = mutableListOf<Int>()
        for (i in maxOf(0, text.length - TAIL) until text.length) for (c in plain(text[i].toString())) {
            letters.append(c)
            from += i
        }
        for (phrase in phrases) {
            val p = plain(phrase)
            if (p.isEmpty()) continue
            val wrong = p.length / LETTERS_PER_MISTAKE
            // The nearest length first, so that no letter of the note goes with it
            for (n in (p.length - wrong..p.length + wrong).sortedBy { kotlin.math.abs(it - p.length) }) {
                val at = letters.length - n
                if (at < 0 || !begins(text, from[at])) continue
                if (distance(p, letters.substring(at)) <= wrong) return from[at]
            }
        }
        return null
    }

    /** A word begins at [i]; in a script without spaces, any letter may be the first of one. */
    private fun begins(text: String, i: Int): Boolean =
        i == 0 || !text[i - 1].isLetterOrDigit() || Character.isIdeographic(text[i].code) || Character.UnicodeScript.of(text[i].code).let {
            it == Character.UnicodeScript.HIRAGANA || it == Character.UnicodeScript.KATAKANA || it == Character.UnicodeScript.THAI
        }

    private fun plain(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKD).filter { it.isLetterOrDigit() }.lowercase()

    /** Without the pause before the phrase, but with the full stop that ends the sentence before it. */
    private fun cut(text: String, at: Int): String = text.substring(0, at).trimEnd { it.isWhitespace() || it in ",;:-–—(\"“«¡¿" }

    private fun distance(a: String, b: String): Int {
        var row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val next = IntArray(b.length + 1)
            next[0] = i
            for (j in 1..b.length) next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            row = next
        }
        return row[b.length]
    }

    private const val MIN_LETTERS = 3
    private const val LETTERS_PER_MISTAKE = 8
    private const val TAIL = 200
}
