// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.ljlies.innerspeech.R
import io.github.ljlies.innerspeech.data.Change
import io.github.ljlies.innerspeech.data.GlossaryEntry
import io.github.ljlies.innerspeech.data.Mishearing
import io.github.ljlies.innerspeech.data.Reminder
import io.github.ljlies.innerspeech.record.RecordingService
import io.github.ljlies.innerspeech.remind.Reminders
import java.io.File

/** What the bar under a note does with a [Change]; [NoteScreen] gives it the store's. */
class ChangeBarActions(
    val send: (String) -> Unit,
    /** Starts recording what to change. */
    val speak: () -> Unit,
    /** Takes the change back, done or not, and returns its words to the box. */
    val undo: (Change) -> Unit,
    val addAsText: (Change) -> Unit,
    val close: (Change) -> Unit,
    /** Adds a misheard word to the glossary. */
    val remember: (Mishearing) -> Unit = {},
)

/**
 * At the bottom of a note, always: the box to say or type what to add or correct; or, while a
 * change is being made, its words, and afterwards what it did, with Undo (LjL's mockup A).
 */
@Composable
fun ChangeBar(change: Change?, draft: String, onDraft: (String) -> Unit, enabled: Boolean, undoable: Boolean, actions: ChangeBarActions, glossary: List<GlossaryEntry> = emptyList()) {
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.navigationBarsPadding().imePadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
            when {
                change == null -> ChangeField(draft, onDraft, enabled, actions)
                change.waiting -> BarRow(change, onClose = { actions.undo(change) }, close = R.string.cancel, working = true)
                change.stuck -> {
                    val why = when (change.state) {
                        Change.State.TOO_LONG -> stringResource(R.string.change_too_long)
                        Change.State.UNCHANGED -> stringResource(R.string.change_unchanged)
                        else -> stringResource(R.string.change_failed, change.problem.orEmpty())
                    }
                    BarRow(change, onClose = { actions.undo(change) }, close = R.string.cancel, message = why) {
                        if (change.text.isNotBlank()) TextButton(onClick = { actions.addAsText(change) }) { Text(stringResource(R.string.change_add_as_text)) }
                    }
                }
                else -> BarRow(change, onClose = { actions.close(change) }, close = R.string.close, message = stringResource(R.string.change_done), lines = itemLines(change)) {
                    if (undoable) TextButton(onClick = { actions.undo(change) }) { Text(stringResource(R.string.undo)) }
                }
            }
            if (change?.state == Change.State.DONE) change.learn.forEach { m ->
                if (glossary.any { it.heard.equals(m.heard, ignoreCase = true) && it.right == m.right }) Text(
                    stringResource(R.string.glossary_remembered, m.heard, m.right), Modifier.padding(vertical = 12.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                ) else Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.glossary_offer, m.heard, m.right), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { actions.remember(m) }) { Text(stringResource(R.string.glossary_remember)) }
                }
            }
        }
    }
}

@Composable
private fun ChangeField(draft: String, onDraft: (String) -> Unit, enabled: Boolean, actions: ChangeBarActions) {
    val send = { if (draft.isNotBlank()) actions.send(draft.trim()) }
    TextField(
        draft, { onDraft(it.replace('\n', ' ')) }, enabled = enabled, maxLines = 5, modifier = Modifier.fillMaxWidth(),
        placeholder = { Text(stringResource(R.string.change_hint)) },
        trailingIcon = {
            if (draft.isBlank()) IconButton(onClick = actions.speak, enabled = enabled) {
                Icon(Icons.Filled.Mic, contentDescription = stringResource(R.string.change_speak))
            } else IconButton(onClick = send, enabled = enabled) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.change_send))
            }
        },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { send() }),
        shape = MaterialTheme.shapes.extraLarge,
        // As the search box
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, disabledIndicatorColor = Color.Transparent,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    )
}

@Composable
private fun BarRow(
    change: Change, onClose: () -> Unit, close: Int, message: String? = null, lines: List<String> = emptyList(), working: Boolean = false,
    action: @Composable () -> Unit = {},
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (working) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Column(Modifier.weight(1f)) {
            if (message != null) Text(message, style = MaterialTheme.typography.bodyMedium)
            lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (change.text.isNotBlank()) Text(
                "“${change.text}”", style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        action()
        IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = stringResource(close)) }
    }
}

/** What [change] did to the note's reminders and to-dos, a line each. */
@Composable
private fun itemLines(change: Change): List<String> {
    val context = LocalContext.current
    return remember(change) { itemChanges(context, change) }
}

internal fun itemChanges(context: Context, change: Change): List<String> {
    val before = change.before ?: return emptyList()
    val after = change.after ?: return emptyList()
    val out = mutableListOf<String>()
    fun named(r: Reminder) = Reminders.format(context, r.at) + ": " + r.text
    val gone = before.reminders.filter { it.open }.toMutableList()
    for (r in after.reminders.filter { it.open }) {
        val old = gone.firstOrNull { it.text == r.text && it.at == r.at } ?: gone.firstOrNull { it.text == r.text }
        if (old == null) out += "+ " + named(r)
        else {
            gone -= old
            if (old.at != r.at) out += context.getString(R.string.change_moved, r.text, Reminders.format(context, old.at), Reminders.format(context, r.at))
        }
    }
    val done = after.reminders.filter { !it.open }.map { it.text } + after.todos.filter { it.done != null }.map { it.text }
    fun ended(text: String) = (if (text in done) "✓ " else "− ") + text
    gone.forEach { out += ended(it.text) }
    val open = before.todos.filter { it.done == null }.map { it.text }.toMutableList()
    for (t in after.todos.filter { it.done == null }) if (!open.remove(t.text)) out += "+ " + t.text
    // A to-do that got a time shows as the new reminder
    open.filter { text -> after.reminders.none { it.open && it.text == text } }.forEach { out += ended(it) }
    return out
}

/** Starts recording a change to note [noteId], asking for the microphone first if needed. */
@Composable
fun rememberSpeakChange(noteId: Long): () -> Unit {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) RecordingService.start(context, changing = noteId)
    }
    return {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            RecordingService.start(context, changing = noteId)
        } else ask.launch(Manifest.permission.RECORD_AUDIO)
    }
}

/** Under "What you said": what was said about the note later, with its recordings. */
@Composable
fun ChangeList(changes: List<Change>, file: (Change) -> File?, undoable: (Change) -> Boolean, onUndo: (Change) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (c in changes) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(formatWhen(c.at), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(c.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val audio = remember(c.audio) { file(c)?.takeIf { it.exists() } }
            if (audio != null) {
                val playback = rememberPlayback(audio)
                IconButton(onClick = { playback.toggle() }, enabled = playback.prepared) {
                    Icon(
                        if (playback.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = stringResource(if (playback.playing) R.string.pause else R.string.play),
                    )
                }
            }
            if (undoable(c)) TextButton(onClick = { onUndo(c) }) { Text(stringResource(R.string.undo)) }
        }
    }
}
