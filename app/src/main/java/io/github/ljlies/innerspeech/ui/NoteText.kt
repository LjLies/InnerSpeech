// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.github.ljlies.innerspeech.data.TextDiff

/** A line of a note, as [parseNote] reads it. */
sealed interface NoteLine {
    data class Heading(val text: String) : NoteLine
    data class Bullet(val text: String, val level: Int) : NoteLine
    data class Paragraph(val text: String) : NoteLine
    data object Gap : NoteLine
}

/** Reads the little markup the notes use: "## " headings, "- " bullets (indented for sub-bullets). */
fun parseNote(text: String): List<NoteLine> {
    val out = mutableListOf<NoteLine>()
    for (raw in text.lines()) {
        val t = raw.trimStart()
        val indent = raw.length - t.length
        when {
            t.isBlank() -> if (out.isNotEmpty() && out.last() != NoteLine.Gap) out += NoteLine.Gap
            t.startsWith("#") -> out += NoteLine.Heading(t.trimStart('#').trim())
            t.startsWith("- ") || t.startsWith("* ") || t.startsWith("• ") ->
                out += NoteLine.Bullet(t.substring(2).trim(), (indent / 2).coerceAtMost(3))
            else -> out += NoteLine.Paragraph(t)
        }
    }
    while (out.lastOrNull() == NoteLine.Gap) out.removeAt(out.size - 1)
    return out
}

/** **bold** spans, and the marks of [TextDiff] for what a change added and removed. */
private fun inline(text: String, added: SpanStyle, removed: SpanStyle): AnnotatedString = buildAnnotatedString {
    var mark: SpanStyle? = null
    fun marked(part: String) {
        var from = 0
        for (i in 0..part.length) {
            val c = part.getOrNull(i)
            if (c != null && c !in TextDiff.ADDED..TextDiff.REMOVED_END) continue
            val piece = part.substring(from, i)
            mark?.let { withStyle(it) { append(piece) } } ?: append(piece)
            from = i + 1
            if (c != null) mark = when (c) {
                TextDiff.ADDED -> added
                TextDiff.REMOVED -> removed
                else -> null
            }
        }
    }
    val parts = text.split("**")
    parts.forEachIndexed { i, part ->
        if (i % 2 == 1 && i < parts.size - 1) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { marked(part) }
        else marked(part)
    }
}

@Composable
fun NoteText(text: String, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.bodyLarge
    val added = SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
    val removed = SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant, textDecoration = TextDecoration.LineThrough)
    fun inline(text: String) = inline(text, added, removed)
    SelectionContainer(modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (line in parseNote(text)) when (line) {
                is NoteLine.Heading -> Text(
                    inline(line.text), style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp),
                )
                is NoteLine.Bullet -> Row(Modifier.padding(start = (line.level * 20).dp)) {
                    Text(if (line.level == 0) "•" else "◦", style = style, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(10.dp))
                    Text(inline(line.text), style = style)
                }
                is NoteLine.Paragraph -> Text(inline(line.text), style = style)
                NoteLine.Gap -> Spacer(Modifier.height(6.dp))
            }
        }
    }
}
