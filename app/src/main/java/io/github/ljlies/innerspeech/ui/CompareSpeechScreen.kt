// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import io.github.ljlies.innerspeech.R
import io.github.ljlies.innerspeech.Settings
import io.github.ljlies.innerspeech.data.Note
import io.github.ljlies.innerspeech.store
import io.github.ljlies.innerspeech.transcribe.CompareService
import io.github.ljlies.innerspeech.transcribe.Engines
import io.github.ljlies.innerspeech.transcribe.SpeechCompare
import io.github.ljlies.innerspeech.transcribe.Suggestions
import io.github.ljlies.innerspeech.transcribe.SpeechCompare.Verdict
import java.util.Locale

/** Two speech models compared on the user's recordings ([SpeechCompare]). */
@Composable
fun CompareSpeechScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = context.store
    val state by SpeechCompare.state.collectAsState()
    val progress by CompareService.progress.collectAsState()
    val problem by CompareService.problem.collectAsState()
    val notes by store.notes.collectAsState()
    LaunchedEffect(notes, state.first) {
        SpeechCompare.update { s -> SpeechCompare.withOriginals(SpeechCompare.only(s, notes.map { it.id }.toSet()), notes) }
    }
    // The phone may sleep with the screen off, and the transcribing with it
    if (progress != null) KeepScreenOn()
    var judging by rememberSaveable { mutableStateOf(false) }
    var picked by rememberSaveable { mutableStateOf(SpeechCompare.Pair.MODELS) }
    val pair = state.pairs.let { if (picked in it) picked else it.firstOrNull() ?: picked }
    var pickedLanguage by rememberSaveable { mutableStateOf<String?>(null) }
    val language = remember(state, pair, pickedLanguage) { pickedLanguage?.takeIf { it in state.languagesOf(pair) } }
    val comparison = remember(state, pair, language) { SpeechCompare.Comparison(state, pair, language) }
    val next = comparison.toJudge.firstOrNull()?.let { id -> notes.firstOrNull { it.id == id } }
    if (judging && next != null) {
        BackHandler { judging = false }
        JudgeContent(comparison, next, onBack = { judging = false }, onVerdict = { SpeechCompare.judge(pair, next.id, it) }) {
            val file = store.audioFile(next)?.takeIf { it.exists() }
            // key: a new player for each recording
            if (file != null) key(next.id) { Player(rememberPlayback(file)) }
        }
        return
    }
    LaunchedEffect(judging, next == null) { if (next == null) judging = false }
    val engine = remember { Engines.find(context, Settings(context).engine) }
    val pkg = remember { engine?.let { Engines.packageOf(context, it) } }
    val models = remember { pkg?.let { Suggestions.modelsIntent(context, it) } }
    CompareSpeechContent(
        state, progress, problem,
        engine = engine?.let { engineLabel(it) },
        openApp = if (models == null) null else fun() { runCatching { context.startActivity(models) } },
        where = pkg?.let { Suggestions.modelsWhere(it) },
        remaining = { second -> CompareService.remaining(store, state, second).size },
        durations = notes.associate { it.id to it.durationMs },
        onBack = onBack,
        onRun = { second, name -> CompareService.start(context, second, name) },
        onStop = { CompareService.stop(context) },
        comparison = comparison,
        onPair = { picked = it },
        onLanguage = { pickedLanguage = it },
        onJudge = { judging = true },
        onRedoSecond = { SpeechCompare.dropSecond() },
        onStartOver = { SpeechCompare.startOver() },
    )
}

@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

@Composable
fun CompareSpeechContent(
    state: SpeechCompare.State,
    progress: CompareService.Progress?,
    problem: String?,
    /** The speech engine chosen, or null if there's none. */
    engine: String?,
    /** How many recordings the first or second run still has to transcribe. */
    remaining: (second: Boolean) -> Int,
    durations: Map<Long, Long>,
    onBack: () -> Unit,
    /** Opens the speech app where its model is chosen, if there's a way in. */
    openApp: (() -> Unit)? = null,
    /** Where in the speech app the models are (a string resource), if it can't be opened right there. */
    where: Int? = null,
    onRun: (second: Boolean, name: String) -> Unit = { _, _ -> },
    onStop: () -> Unit = {},
    comparison: SpeechCompare.Comparison = SpeechCompare.Comparison(state, SpeechCompare.Pair.MODELS),
    onPair: (SpeechCompare.Pair) -> Unit = {},
    /** Only the recordings in this language are to be judged, or all with null. */
    onLanguage: (String?) -> Unit = {},
    onJudge: () -> Unit = {},
    onRedoSecond: () -> Unit = {},
    onStartOver: () -> Unit = {},
) {
    var asking by rememberSaveable { mutableStateOf(false) }
    if (asking) ConfirmDialog(
        stringResource(R.string.compare_start_over_confirm), yes = stringResource(R.string.compare_start_over),
        onYes = { asking = false; onStartOver() }, onNo = { asking = false },
    )
    Scaffold(topBar = { BackTopBar(stringResource(R.string.compare_title), onBack) }) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.compare_desc), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (problem != null) SoftCard(container = MaterialTheme.colorScheme.errorContainer) {
                Text(stringResource(R.string.compare_stopped, problem), color = MaterialTheme.colorScheme.onErrorContainer)
            }
            if (engine == null) {
                Text(stringResource(R.string.compare_no_engine), style = MaterialTheme.typography.bodyLarge)
                return@Column
            }
            RunCard(false, state.first, engine, progress, remaining(false), locked = state.second != null, durations, openApp, where, onRun, onStop)
            if (state.first?.ok?.isNotEmpty() == true && progress?.second != false) {
                RunCard(true, state.second, engine, progress, remaining(true), locked = false, durations, openApp, where, onRun, onStop)
            }
            if (remember(state) { SpeechCompare.Comparison(state, SpeechCompare.Pair.MODELS).suspiciouslyAlike }) SoftCard(container = MaterialTheme.colorScheme.tertiaryContainer) {
                Text(stringResource(R.string.compare_alike), color = MaterialTheme.colorScheme.onTertiaryContainer)
                if (progress == null) TextButton(onClick = onRedoSecond) { Text(stringResource(R.string.compare_redo_second)) }
            }
            if (comparison.both.isNotEmpty() && progress == null) Results(state, comparison, onPair, onLanguage, onJudge)
            if (state.first != null && progress == null) TextButton(onClick = { asking = true }) { Text(stringResource(R.string.compare_start_over)) }
        }
    }
}

/** What to call a run: the name given, or "Model 1" and "Model 2". */
@Composable
private fun nameOf(run: SpeechCompare.Run?, second: Boolean): String =
    run?.name?.ifBlank { null } ?: stringResource(if (second) R.string.compare_second else R.string.compare_first)

@Composable
private fun RunCard(
    second: Boolean, run: SpeechCompare.Run?, engine: String, progress: CompareService.Progress?, remaining: Int, locked: Boolean,
    durations: Map<Long, Long>, openApp: (() -> Unit)?, where: Int?, onRun: (Boolean, String) -> Unit, onStop: () -> Unit,
) = SoftCard {
    val running = progress?.takeIf { it.second == second }
    var name by rememberSaveable(run?.name) { mutableStateOf(run?.name ?: "") }
    Text(if (run == null) stringResource(if (second) R.string.compare_second else R.string.compare_first) else nameOf(run, second), style = MaterialTheme.typography.titleMedium)
    if (running != null) {
        LinearProgressIndicator(progress = { running.done / running.total.coerceAtLeast(1).toFloat() }, modifier = Modifier.fillMaxWidth())
        Text(stringResource(R.string.compare_progress, running.done, running.total))
        Text(stringResource(R.string.compare_keep_open), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = onStop) { Text(stringResource(R.string.compare_stop)) }
        return@SoftCard
    }
    run?.ok?.takeIf { it.isNotEmpty() }?.let { ok ->
        val said = ok.keys.sumOf { durations[it] ?: 0L }
        Text(
            pluralStringResource(R.plurals.compare_done, ok.size, ok.size, formatDuration(said), formatDuration(ok.values.sumOf { it.tookMs })),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (locked || progress != null) return@SoftCard
    if (remaining == 0) {
        if (run == null) Text(stringResource(R.string.compare_no_recordings))
        return@SoftCard
    }
    if (run == null) {
        Text(
            if (second) stringResource(R.string.compare_second_desc) else stringResource(R.string.compare_first_desc, engine),
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedTextField(
            name, { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.compare_name)) },
        )
    } else {
        Text(stringResource(R.string.compare_go_on_desc), style = MaterialTheme.typography.bodyMedium)
    }
    if (where != null) Text(stringResource(where), style = MaterialTheme.typography.bodyMedium)
    if (openApp != null) OutlinedButton(onClick = openApp) { Text(stringResource(R.string.compare_open_app, engine)) }
    Button(onClick = { onRun(second, name.trim()) }) {
        Text(pluralStringResource(if (run == null) R.plurals.compare_run else R.plurals.compare_go_on, remaining, remaining))
    }
}

/** What to call one of the texts compared. */
@Composable
private fun nameOf(state: SpeechCompare.State, source: SpeechCompare.Source): String = when (source) {
    SpeechCompare.Source.ORIGINAL -> stringResource(R.string.compare_original)
    SpeechCompare.Source.FIRST -> nameOf(state.first, false)
    SpeechCompare.Source.SECOND -> nameOf(state.second, true)
}

@Composable
private fun Results(
    state: SpeechCompare.State, comparison: SpeechCompare.Comparison,
    onPair: (SpeechCompare.Pair) -> Unit, onLanguage: (String?) -> Unit, onJudge: () -> Unit,
) {
    val left = comparison.toJudge.size
    val judged = comparison.different.size - left
    SoftCard {
        Text(stringResource(R.string.compare_judge_title), style = MaterialTheme.typography.titleMedium)
        val pairs = state.pairs
        Column(Modifier.selectableGroup()) {
            for (p in pairs) Row(
                Modifier.fillMaxWidth().selectable(selected = p == comparison.pair, role = Role.RadioButton, onClick = { onPair(p) }).padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = p == comparison.pair, onClick = null)
                Text(stringResource(R.string.compare_pair, nameOf(state, p.a), nameOf(state, p.b)))
            }
        }
        if (comparison.pair.a == SpeechCompare.Source.ORIGINAL) Text(
            stringResource(R.string.compare_original_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val languages = remember(state, comparison.pair) { state.languagesOf(comparison.pair) }
        if (languages.size > 1) FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (l in listOf(null) + languages) FilterChip(
                selected = l == comparison.language, onClick = { onLanguage(l) },
                label = { Text(if (l == null) stringResource(R.string.compare_all_languages) else languageName(l)) },
            )
        }
        Text(pluralStringResource(R.plurals.compare_different, comparison.both.size, comparison.different.size, comparison.both.size))
        if (left > 0) {
            Text(stringResource(R.string.compare_judge_desc), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onJudge) { Text(pluralStringResource(R.plurals.compare_judge, left, left)) }
        }
    }
    if (judged == 0) return
    val first = nameOf(state, comparison.pair.a)
    val second = nameOf(state, comparison.pair.b)
    SoftCard {
        Text(stringResource(R.string.compare_results), style = MaterialTheme.typography.titleMedium)
        val scores = comparison.scores()
        for (s in scores) {
            if (scores.size > 1 || s.language != null) Heading(languageName(s.language))
            ScoreText(s, first, second)
            // Each language has its own answer: one may have been judged more than another
            if (scores.size > 1 && s.judged > 0) ClearText(s, first, second)
        }
        val total = comparison.total()
        if (scores.size > 1) {
            Heading(stringResource(R.string.compare_all_languages))
            ScoreText(total, first, second)
        }
        ClearText(total, first, second)
    }
}

/** Whether the picks are more uneven than chance would explain. */
@Composable
private fun ClearText(s: SpeechCompare.Score, first: String, second: String) = Text(
    if (s.clear) stringResource(R.string.compare_clear, if (s.first > s.second) first else second)
    else stringResource(R.string.compare_unclear),
    style = MaterialTheme.typography.bodyMedium,
)

@Composable
private fun ScoreText(s: SpeechCompare.Score, first: String, second: String) = Text(
    listOf(
        stringResource(R.string.compare_better, first, s.first),
        stringResource(R.string.compare_better, second, s.second),
        stringResource(R.string.compare_as_good, s.neither),
        stringResource(R.string.compare_same_words, s.alike),
    ).joinToString("\n"),
)

/** A language's name in the app's language, from its English one. */
@Composable
private fun languageName(english: String?): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(english, locale) {
        Locale.getISOLanguages().firstOrNull { Locale.forLanguageTag(it).getDisplayLanguage(Locale.ENGLISH) == english }
            ?.let { Locale.forLanguageTag(it).getDisplayLanguage(locale) }?.replaceFirstChar { it.titlecase(locale) }
    } ?: english.orEmpty()
}

/** One recording and its two texts, in an order that doesn't say which is which. */
@Composable
fun JudgeContent(comparison: SpeechCompare.Comparison, note: Note, onBack: () -> Unit, onVerdict: (Verdict) -> Unit, player: @Composable () -> Unit) {
    val swapped = comparison.swapped(note.id)
    val (a, b) = comparison.texts(note.id).let { if (swapped) it.second to it.first else it }
    val (onlyA, onlyB) = remember(a, b) { SpeechCompare.differences(a, b) }
    val scroll = rememberScrollState()
    LaunchedEffect(note.id) { scroll.scrollTo(0) }
    Scaffold(
        topBar = { BackTopBar(stringResource(R.string.compare_judge_count, comparison.different.size - comparison.toJudge.size + 1, comparison.different.size), onBack) },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onVerdict(if (swapped) Verdict.SECOND else Verdict.FIRST) }, Modifier.weight(1f)) { Text(stringResource(R.string.compare_pick_1)) }
                        Button(onClick = { onVerdict(if (swapped) Verdict.FIRST else Verdict.SECOND) }, Modifier.weight(1f)) { Text(stringResource(R.string.compare_pick_2)) }
                    }
                    FilledTonalButton(onClick = { onVerdict(Verdict.NEITHER) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.compare_pick_neither)) }
                }
            }
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(formatWhen(note.created), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            player()
            Version(stringResource(R.string.compare_text_1), a, onlyA)
            Version(stringResource(R.string.compare_text_2), b, onlyB)
        }
    }
}

/** One model's text, with the words the other hasn't marked. */
@Composable
private fun Version(title: String, text: String, marked: List<IntRange>) = SoftCard {
    val style = SpanStyle(background = MaterialTheme.colorScheme.primaryContainer, color = MaterialTheme.colorScheme.onPrimaryContainer)
    Heading(title)
    if (text.isBlank()) Text(stringResource(R.string.compare_nothing_heard), color = MaterialTheme.colorScheme.onSurfaceVariant)
    else Text(
        buildAnnotatedString {
            append(text)
            for (r in marked) addStyle(style, r.first, r.last + 1)
        },
        style = MaterialTheme.typography.bodyLarge,
    )
}
