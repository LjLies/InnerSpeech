// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ljlies.innerspeech.R
import io.github.ljlies.innerspeech.data.Seen
import io.github.ljlies.innerspeech.store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the note was said about: its picture, which grows with a tap, where it was, and the way back to the page. */
@Composable
fun SeenCard(seen: Seen, picture: ImageBitmap?, onOpen: (() -> Unit)?, onRemove: () -> Unit) {
    var large by rememberSaveable(seen.noteId) { mutableStateOf(false) }
    SoftCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (picture != null && !large) Image(
                    picture, contentDescription = stringResource(if (seen.camera) R.string.look_photo else R.string.look_screen),
                    contentScale = ContentScale.Crop, modifier = Modifier.size(72.dp).clip(SHAPE).clickable { large = true },
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        if (seen.camera) stringResource(R.string.look_photo)
                        else listOf(seen.app, seen.title).filter { it.isNotBlank() }.joinToString("  ·  ").ifBlank { stringResource(R.string.look_from) },
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    val about = seen.about.ifBlank { if (seen.pointed) seen.text else "" }
                    if (about.isNotBlank()) Text(
                        about, style = MaterialTheme.typography.bodyMedium,
                        maxLines = if (large) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().clickable { large = !large },
                    )
                }
                IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.look_remove)) }
            }
            if (picture != null && large) Image(
                picture, contentDescription = stringResource(if (seen.camera) R.string.look_photo else R.string.look_screen),
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp).clip(SHAPE).clickable { large = false },
            )
            if (onOpen != null) TextButton(onClick = onOpen) { Text(stringResource(R.string.look_open)) }
        }
    }
}

private val SHAPE = RoundedCornerShape(12.dp)

/** [SeenCard] with the picture from the store. */
@Composable
fun SeenCard(context: Context, seen: Seen, onRemove: () -> Unit) {
    val picture by produceState<ImageBitmap?>(null, seen.picture) {
        value = withContext(Dispatchers.IO) { context.store.picture(seen)?.let { BitmapFactory.decodeFile(it.path) }?.asImageBitmap() }
    }
    val page = remember(seen.uri) { Uri.parse(seen.uri).takeIf { it.scheme == "https" || it.scheme == "http" } }
    SeenCard(
        seen, picture,
        onOpen = page?.let {
            {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, it))
                } catch (_: ActivityNotFoundException) {
                    // No browser: nothing to open it with
                }
            }
        },
        onRemove = onRemove,
    )
}
