// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ljlies.innerspeech.R
import io.github.ljlies.innerspeech.data.GlossaryEntry
import io.github.ljlies.innerspeech.store

/** The words the speech engine mishears, and what they stand for: seen, added, changed and removed. */
@Composable
fun GlossaryScreen(onBack: () -> Unit) {
    val store = LocalContext.current.store
    val entries by store.glossary.collectAsState()
    GlossaryList(
        entries, onBack,
        onSave = { old, heard, right ->
            if (old != null) store.removeFromGlossary(old.id)
            store.addToGlossary(heard, right, old?.created ?: System.currentTimeMillis())
        },
        onRemove = { store.removeFromGlossary(it.id) },
    )
}

@Composable
fun GlossaryList(entries: List<GlossaryEntry>, onBack: () -> Unit, onSave: (GlossaryEntry?, String, String) -> Unit, onRemove: (GlossaryEntry) -> Unit) {
    // The entry being changed; 0 for a new one
    var editing by rememberSaveable { mutableStateOf<Long?>(null) }
    Scaffold(
        topBar = {
            BackTopBar(stringResource(R.string.glossary), onBack) {
                IconButton(onClick = { editing = 0 }) { Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.glossary_add)) }
            }
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            item {
                Text(
                    stringResource(R.string.glossary_desc), Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(entries, key = { it.id }) { e -> Row2(e.right, stringResource(R.string.glossary_heard_as, e.heard)) { editing = e.id } }
        }
    }
    editing?.let { id ->
        val old = entries.firstOrNull { it.id == id }
        EntryDialog(old, onSave = { heard, right -> onSave(old, heard, right); editing = null }, onRemove = { old?.let(onRemove); editing = null }) { editing = null }
    }
}

@Composable
private fun EntryDialog(old: GlossaryEntry?, onSave: (String, String) -> Unit, onRemove: () -> Unit, onDismiss: () -> Unit) {
    var heard by rememberSaveable { mutableStateOf(old?.heard.orEmpty()) }
    var right by rememberSaveable { mutableStateOf(old?.right.orEmpty()) }
    val whole = remember(heard, right) { heard.isNotBlank() && right.isNotBlank() && heard.trim() != right.trim() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (old == null) R.string.glossary_add else R.string.glossary_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(heard, { heard = it.replace('\n', ' ') }, label = { Text(stringResource(R.string.glossary_heard)) }, singleLine = true)
                OutlinedTextField(right, { right = it.replace('\n', ' ') }, label = { Text(stringResource(R.string.glossary_right)) }, singleLine = true)
                if (old != null) TextButton(onClick = onRemove) { Text(stringResource(R.string.glossary_remove)) }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(heard.trim(), right.trim()) }, enabled = whole) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
