// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.data

/**
 * What changed between two versions of a note's text, word by word, for the screen to mark. The
 * marks are private-use characters in the text itself, which ui/NoteText.kt turns into styles, so
 * that the note's little markup ("- ", "## ") is read as usual.
 */
object TextDiff {
    const val ADDED = '\uE000'
    const val ADDED_END = '\uE001'
    const val REMOVED = '\uE002'
    const val REMOVED_END = '\uE003'

    /** Two lines sharing at least this much are one line changed; else one went and another came. */
    private const val SAME_LINE = 0.4

    /** With more of the text than this changed (a translation), marks say nothing. */
    private const val TOO_MUCH = 0.6

    /** [new], with what was removed from [old] and added to it marked; plain [new] if nearly all of it changed. */
    fun marked(old: String, new: String): String {
        if (old == new) return new
        val a = old.lines()
        val b = new.lines()
        val out = mutableListOf<String>()
        var i = 0
        var j = 0
        for ((x, y) in common(a, b) + (a.size to b.size)) {
            val gone = a.subList(i, x).filter { it.isNotBlank() }.toMutableList()
            for (line in b.subList(j, y)) {
                val k = if (line.isBlank()) -1 else gone.indexOfFirst { shared(it, line) >= SAME_LINE }
                if (k >= 0) {
                    repeat(k) { out += mark(gone.removeAt(0), REMOVED, REMOVED_END) }
                    out += words(gone.removeAt(0), line)
                } else out += mark(line, ADDED, ADDED_END)
            }
            gone.forEach { out += mark(it, REMOVED, REMOVED_END) }
            if (y < b.size) out += b[y]
            i = x + 1
            j = y + 1
        }
        val text = out.joinToString("\n")
        val changed = Regex("[$ADDED$REMOVED]([^$ADDED_END$REMOVED_END]*)").findAll(text).sumOf { it.groupValues[1].length }
        return if (changed > TOO_MUCH * (old.length + new.length)) new else text
    }

    private val PREFIX = Regex("""^\s*(?:[-*•]\s+|#+\s*)?""")

    private fun mark(line: String, start: Char, end: Char): String {
        if (line.isBlank()) return line
        val prefix = PREFIX.find(line)?.value.orEmpty()
        return prefix + start + line.removePrefix(prefix) + end
    }

    private fun split(line: String) = line.split(' ').filter { it.isNotEmpty() }

    /** How much of their words two lines share, from 0 to 1. */
    private fun shared(a: String, b: String): Double {
        val x = split(a.removePrefix(PREFIX.find(a)?.value.orEmpty()))
        val y = split(b.removePrefix(PREFIX.find(b)?.value.orEmpty()))
        return if (x.isEmpty() || y.isEmpty()) 0.0 else 2.0 * common(x, y).size / (x.size + y.size)
    }

    private fun words(old: String, new: String): String {
        val prefix = PREFIX.find(new)?.value.orEmpty()
        val a = split(old.removePrefix(PREFIX.find(old)?.value.orEmpty()))
        val b = split(new.removePrefix(prefix))
        val out = mutableListOf<String>()
        var i = 0
        var j = 0
        for ((x, y) in common(a, b) + (a.size to b.size)) {
            if (x > i) out += REMOVED + a.subList(i, x).joinToString(" ") + REMOVED_END
            if (y > j) out += ADDED + b.subList(j, y).joinToString(" ") + ADDED_END
            if (y < b.size) out += b[y]
            i = x + 1
            j = y + 1
        }
        return prefix + out.joinToString(" ")
    }

    /** The longest common subsequence of [a] and [b], as pairs of indexes. */
    private fun common(a: List<String>, b: List<String>): List<Pair<Int, Int>> {
        val n = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
            n[i][j] = if (a[i] == b[j]) n[i + 1][j + 1] + 1 else maxOf(n[i + 1][j], n[i][j + 1])
        }
        val out = mutableListOf<Pair<Int, Int>>()
        var i = 0
        var j = 0
        while (i < a.size && j < b.size) when {
            a[i] == b[j] -> out += i++ to j++
            n[i + 1][j] >= n[i][j + 1] -> i++
            else -> j++
        }
        return out
    }
}
