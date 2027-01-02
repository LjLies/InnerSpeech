// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.assist

import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.material3.FilledTonalButton
import kotlinx.coroutines.CancellationException
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.Image
import android.widget.Toast
import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ljlies.innerspeech.R
import io.github.ljlies.innerspeech.ai.Asker
import io.github.ljlies.innerspeech.ai.LoadedModel
import io.github.ljlies.innerspeech.ai.Model
import io.github.ljlies.innerspeech.data.Kind as NoteKind
import io.github.ljlies.innerspeech.data.Search
import io.github.ljlies.innerspeech.record.HeldRequest
import io.github.ljlies.innerspeech.record.RecordingService
import io.github.ljlies.innerspeech.record.RecordingState
import io.github.ljlies.innerspeech.store
import io.github.ljlies.innerspeech.ui.AnswerCard
import io.github.ljlies.innerspeech.ui.RecordScreen
import io.github.ljlies.innerspeech.ui.SoftCard
import io.github.ljlies.innerspeech.ui.formatWhen
import io.github.ljlies.innerspeech.voice.RequestDetector
import io.github.ljlies.innerspeech.voice.RequestDetector.Kind
import io.github.ljlies.innerspeech.voice.Speaker
import io.github.ljlies.innerspeech.work.Warmup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** To bring the camera to something, if the question was asked before opening it. */
private const val AIM_MS = 2000L

/** A request ends by itself once the words have stopped this long. */
private const val REQUEST_END_MS = 1500L

/** How many notes found a search shows. */
private const val MAX_FOUND = 10

/** How many titles of the notes found are read aloud. */
private const val SPOKEN_TITLES = 3

/**
 * Listens, and tells a note from a request as the words come ([RequestDetector]); then saves
 * the note, or answers the request.
 */
@Composable
fun AssistScreen(
    micRefused: Boolean,
    unlock: (then: () -> Unit, failed: () -> Unit) -> Unit,
    onOpenNote: (Long) -> Unit,
    onSaved: () -> Unit,
    onClose: () -> Unit,
    /** Looks through the camera, or no longer; null if it can't. */
    onCamera: ((Boolean) -> Unit)? = null,
    /** Looking through the camera: the picture is taken by itself when the words end. */
    live: Boolean = false,
    /** Something is in front of the assistant: a request mustn't end meanwhile. */
    away: Boolean = false,
) {
    val context = LocalContext.current
    val glimpse by Look.current.collectAsState()
    var pointed by remember(glimpse) { mutableStateOf(Glimpse.Pointed()) }
    var pointedAt by remember { mutableLongStateOf(0L) }
    val scope = rememberCoroutineScope()
    val rec by RecordingService.state.collectAsState()
    var detected by remember { mutableStateOf(Kind.UNSURE) }
    // The user's own choice, by tapping the label: it wins over what was detected
    var chosen by remember { mutableStateOf<Kind?>(null) }
    val kind = chosen ?: detected
    // What it was when the listening ended: how the answer is given
    var ended by remember { mutableStateOf(Kind.UNSURE) }
    var listened by remember { mutableStateOf(false) }

    var spokeAt by remember { mutableLongStateOf(0L) }
    var wordsAt by remember { mutableLongStateOf(0L) }
    val camera = remember { LiveCamera() }
    val owner = LocalLifecycleOwner.current
    var taking by remember { mutableStateOf(false) }
    val stillLive by rememberUpdatedState(live && rec.phase == RecordingState.Phase.RECORDING)
    LaunchedEffect(live) {
        if (!live) return@LaunchedEffect
        // Words said before opening it: time to bring it to what they mean
        pointedAt = SystemClock.elapsedRealtime() + if (rec.text.isBlank()) 0 else AIM_MS
        try {
            camera.run(context, owner)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("AssistScreen", "No camera", e)
            Toast.makeText(context, R.string.look_no_camera, Toast.LENGTH_SHORT).show()
            onCamera?.invoke(false)
        }
    }
    LaunchedEffect(rec.text) {
        if (rec.phase == RecordingState.Phase.RECORDING && rec.text.isNotBlank()) {
            val now = SystemClock.elapsedRealtime()
            if (spokeAt == 0L) spokeAt = now
            wordsAt = now
            // From the first words, and not at all with something to look at: finding what to ask about, or
            // taking the photo, takes long without the words being a note (LjL's first test, 2 January 2027)
            detected = RequestDetector.next(detected, rec.text, if (glimpse != null || live || away) 0 else now - spokeAt)
        }
    }
    // The model starts loading as soon as it looks like a question, so the answer comes sooner. Once
    // it looks like a note, it also reads what a note needs, which a question would only wait for
    LaunchedEffect(kind) {
        if (kind.isRequest) Warmup.stop()
        if (kind == Kind.QUESTION) LoadedModel.warm(context, seeing = live || glimpse?.camera == true)
        if (kind == Kind.NOTE && rec.phase == RecordingState.Phase.RECORDING) Warmup.start(context)
    }
    LaunchedEffect(rec.phase) { if (rec.phase != RecordingState.Phase.IDLE) listened = true }
    // A note saved, or the recording thrown away (or too short): nothing left to show
    LaunchedEffect(rec.phase, rec.finishedNoteId, rec.request) {
        if (rec.phase != RecordingState.Phase.IDLE || rec.request != null) return@LaunchedEffect
        if (rec.finishedNoteId != null) {
            RecordingService.clearFinished()
            onSaved()
        } else if (listened) {
            onClose()
        }
    }

    // Reads what it is now, when called: a function made in an earlier composition (Compose
    // keeps lambdas and function references across recompositions) would see an old "kind"
    // and end a question as a note
    val done: () -> Unit = {
        val now = chosen ?: detected
        ended = now
        val looking = if (!live) glimpse else {
            val shot = camera.picture(wordsAt)?.let { Glimpse(it, camera = true) }
            Look.set(shot)
            onCamera?.invoke(false)
            shot
        }
        val at = if (looking === glimpse) pointed else Glimpse.Pointed()
        if (now.isRequest) RecordingService.request(context)
        else if (looking == null) RecordingService.stop(context)
        else {
            val note = rec.noteId
            scope.launch {
                // Before the recording ends: the note is written from both
                runCatching { withContext(Dispatchers.IO) { Look.save(context.store, note, looking, at) } }
                    .onFailure { Log.w("AssistScreen", "Couldn't keep what was seen", it) }
                RecordingService.stop(context)
            }
        }
    }

    val request = rec.request
    when {
        rec.phase != RecordingState.Phase.IDLE -> {
            BackHandler { if (rec.phase == RecordingState.Phase.RECORDING) done() }
            RecordScreen(
                rec,
                onDone = done,
                onDiscard = { RecordingService.discard(context) },
                top = {
                    AssistChips(
                        kind, compact = live || glimpse?.picture != null, whole = pointed.whole,
                        onWhole = if (live || glimpse?.picture == null || glimpse?.camera == true) null else ({ pointed = Glimpse.Pointed(whole = !pointed.whole) }),
                        live = live, onCamera = onCamera?.let { { it(!live) } },
                    ) {
                        chosen = if (kind.isRequest) {
                            Kind.NOTE
                        } else {
                            RequestDetector.read(rec.text).takeIf { it.isRequest } ?: Kind.QUESTION
                        }
                    }
                },
                // Touching something is still asking: the end is counted from the last touch
                autoDoneMs = if (kind.isRequest && !away && !taking) REQUEST_END_MS else null,
                busyAt = pointedAt,
                stageHint = if (live) R.string.look_hint_live else R.string.look_hint,
                stage = if (live) { modifier ->
                    LiveStage(
                        camera,
                        taking = taking,
                        onFreeze = {
                            taking = true
                            pointedAt = SystemClock.elapsedRealtime()
                            scope.launch {
                                val photo = try { camera.photo() } finally { taking = false }
                                // Unless the words ended meanwhile, with a picture of their own
                                if (photo != null && stillLive) {
                                    Look.set(Glimpse(photo, camera = true))
                                    pointedAt = SystemClock.elapsedRealtime()
                                    onCamera?.invoke(false)
                                }
                            }
                        },
                        modifier,
                    )
                } else glimpse?.takeIf { it.picture != null }?.let { g ->
                    { modifier ->
                        LookStage(g, pointed, { pointed = it; pointedAt = SystemClock.elapsedRealtime() }, modifier)
                    }
                },
            )
        }
        request != null -> {
            BackHandler(onBack = onClose)
            RequestView(request, if (ended.isRequest) ended else Kind.QUESTION, glimpse, pointed, unlock, onOpenNote, onSaved, onClose)
        }
        micRefused -> Message(stringResource(R.string.error_no_mic_permission), onClose)
        else -> Surface(Modifier.fillMaxSize()) {}
    }
}

/** Under what is being looked at: what the words look like so far, the whole screen, the camera. */
@Composable
internal fun AssistChips(
    kind: Kind, compact: Boolean, whole: Boolean, onWhole: (() -> Unit)?, live: Boolean, onCamera: (() -> Unit)?, onKind: () -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
        KindChip(kind, hint = !compact, onClick = onKind)
        if (onWhole != null) FilterChip(selected = whole, onClick = onWhole, label = { Text(stringResource(R.string.look_whole)) })
        if (onCamera != null) FilterChip(
            selected = live, onClick = onCamera, label = { Text(stringResource(R.string.look_camera)) },
            leadingIcon = { Icon(Icons.Filled.PhotoCamera, contentDescription = null, Modifier.size(FilterChipDefaults.IconSize)) },
        )
    }
}

/** What the words look like so far; a tap switches between a note and a request. */
@Composable
internal fun KindChip(kind: Kind, hint: Boolean = true, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilterChip(
            selected = kind.isRequest,
            onClick = onClick,
            label = {
                Text(
                    stringResource(
                        when (kind) {
                            Kind.QUESTION -> R.string.assist_kind_question
                            Kind.SEARCH -> R.string.assist_kind_search
                            else -> R.string.assist_kind_note
                        },
                    ),
                )
            },
        )
        if (hint) Text(
            stringResource(R.string.assist_kind_hint), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
    }
}

/** A request heard: once unlocked, the notes found, and the answer to a question, read aloud. */
@Composable
private fun RequestView(
    request: HeldRequest,
    kind: Kind,
    glimpse: Glimpse?,
    pointed: Glimpse.Pointed,
    unlock: (then: () -> Unit, failed: () -> Unit) -> Unit,
    onOpenNote: (Long) -> Unit,
    onSaved: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val notes by context.store.notes.collectAsState()
    // Read from the file, not the screens' state, which may not be filled in yet
    val asQuestion = remember(kind) { kind == Kind.QUESTION && Model.writer(context).installed(context) }
    var unlocked by remember { mutableStateOf<Boolean?>(null) }
    var results by remember { mutableStateOf<Search.Results?>(null) }
    var searched by remember { mutableStateOf(false) }
    // From what is on the screen or the photo, or from the notes; null: the model is finding out
    var fromSeen by remember { mutableStateOf<Boolean?>(if (glimpse == null || !asQuestion) false else if (pointed.any || glimpse.camera) true else null) }
    // A photo is first read quickly, then closely if asked to
    var closer by remember { mutableStateOf(false) }
    val askState by Asker.state.collectAsState()
    LaunchedEffect(request) { unlock({ unlocked = true }, { unlocked = false }) }
    val found = remember(results, notes) {
        val byId = notes.filter { it.kind == NoteKind.NOTE }.associateBy { it.id }
        results?.all.orEmpty().mapNotNull { byId[it] }.take(MAX_FOUND)
    }
    val foundSpoken = if (found.isEmpty()) {
        stringResource(R.string.assist_found_none)
    } else {
        pluralStringResource(R.plurals.assist_found_spoken, found.size, found.size, found.take(SPOKEN_TITLES).joinToString(", ") { it.displayTitle })
    }
    LaunchedEffect(unlocked, fromSeen, closer) {
        if (unlocked != true || request.text.isBlank()) return@LaunchedEffect
        if (fromSeen != false && glimpse != null) {
            val picture = withContext(Dispatchers.Default) { glimpse.jpeg(pointed) }
            Asker.askSeen(context, request.text, glimpse.seen(pointed), picture, sure = fromSeen == true, closer = closer) { fromSeen = false }
            return@LaunchedEffect
        }
        val query = if (kind == Kind.SEARCH) RequestDetector.query(request.text) else request.text
        val r = Search.run(context, query)
        results = r
        searched = true
        if (asQuestion) {
            Asker.ask(context, request.text, r, byVoice = true)
        }
    }
    // A search says what it found, once the list is there
    LaunchedEffect(searched, found.isEmpty()) {
        if (searched && !asQuestion && Speaker.wanted(context, byVoice = true)) Speaker.speak(context, foundSpoken)
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp)
                // A tap anywhere stops the reading
                .pointerInput(Unit) { detectTapGestures { Speaker.stop() } },
        ) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Spacer(Modifier.height(16.dp))
                Text(
                    request.text.ifBlank { stringResource(R.string.assist_nothing_heard) },
                    style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary,
                )
                // The picture was taken by itself: whether it's the right one shows at once
                val photo = glimpse?.takeIf { it.camera }?.picture
                if (photo != null) Image(
                    remember(photo) { photo.asImageBitmap() }, contentDescription = stringResource(R.string.look_photo),
                    contentScale = ContentScale.Fit, modifier = Modifier.heightIn(max = 220.dp).clip(RoundedCornerShape(16.dp)),
                )
                when {
                    request.text.isBlank() -> Unit
                    unlocked == false -> {
                        Text(stringResource(R.string.assist_unlock), style = MaterialTheme.typography.bodyLarge)
                        Button(onClick = { unlock({ unlocked = true }, { unlocked = false }) }) { Text(stringResource(R.string.assist_unlock_button)) }
                    }
                    asQuestion && fromSeen != false -> AnswerCard(askState?.takeIf { it.question == request.text }, notes, onAsk = {}, onOpen = onOpenNote,
                        progress = if (glimpse?.camera == true) R.string.look_thinking_photo else R.string.look_thinking_screen)
                    !searched -> CircularProgressIndicator()
                    asQuestion -> AnswerCard(askState?.takeIf { it.question == request.text }, notes, onAsk = {}, onOpen = onOpenNote)
                    else -> {
                        Text(
                            if (found.isEmpty()) stringResource(R.string.assist_found_none) else pluralStringResource(R.plurals.assist_found, found.size, found.size),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        for (n in found) SoftCard(onClick = { onOpenNote(n.id) }) {
                            Text(n.displayTitle, style = MaterialTheme.typography.titleMedium)
                            Text(formatWhen(n.created), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                val answered = askState as? Asker.State.Answered
                if (glimpse?.camera == true && fromSeen == true && !closer && answered?.seen == true && answered.question == request.text) {
                    FilledTonalButton(onClick = { Speaker.stop(); closer = true }) { Text(stringResource(R.string.look_closer)) }
                }
                // The model's guess, or the finger's, may be wrong: the other place to look is one tap away
                if (asQuestion && glimpse != null && unlocked == true && request.text.isNotBlank()) TextButton(
                    onClick = {
                        Asker.clear()
                        searched = false
                        // Found out already: said again, this time surely
                        fromSeen = fromSeen == false
                    },
                ) {
                    Text(stringResource(if (fromSeen != false) R.string.look_ask_notes else if (glimpse.camera) R.string.look_ask_photo else R.string.look_ask_screen))
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedButton(
                    onClick = {
                        Speaker.stop()
                        request.keep(context) { id -> if (glimpse != null) runCatching { Look.save(context.store, id, glimpse, pointed) } }
                        RecordingService.clearRequest()
                        onSaved()
                    },
                    modifier = Modifier.weight(1f).height(56.dp), contentPadding = PaddingValues(horizontal = 12.dp),
                ) { Text(stringResource(R.string.assist_save_note), maxLines = 1) }
                Button(onClick = onClose, modifier = Modifier.weight(1f).height(56.dp)) { Text(stringResource(R.string.assist_close)) }
            }
        }
    }
}

@Composable
private fun Message(text: String, onClose: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(text, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(16.dp))
            Button(onClick = onClose) { Text(stringResource(R.string.assist_close)) }
        }
    }
}
