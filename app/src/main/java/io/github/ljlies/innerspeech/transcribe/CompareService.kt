// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.transcribe

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.ljlies.innerspeech.App
import io.github.ljlies.innerspeech.MainActivity
import io.github.ljlies.innerspeech.R
import io.github.ljlies.innerspeech.Settings
import io.github.ljlies.innerspeech.ai.LoadedModel
import io.github.ljlies.innerspeech.data.Note
import io.github.ljlies.innerspeech.data.NoteStore
import io.github.ljlies.innerspeech.data.Recordings
import io.github.ljlies.innerspeech.data.Stage
import io.github.ljlies.innerspeech.record.RecordingService
import io.github.ljlies.innerspeech.record.RecordingState
import io.github.ljlies.innerspeech.store
import io.github.ljlies.innerspeech.work.ProcessingService
import io.github.ljlies.innerspeech.work.Understand
import io.github.ljlies.innerspeech.work.Work
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.io.File

/**
 * Transcribes the recordings for [SpeechCompare] with the speech engine chosen in the settings,
 * one by one, in the foreground so that it goes on when the app is left. Notes being recorded or
 * transcribed come first: the engine serves one request at a time. It can be stopped and gone on
 * with: what was transcribed is kept.
 */
class CompareService : Service() {
    /** [done] of [total] recordings; [second]: which run it is. */
    data class Progress(val second: Boolean, val done: Int, val total: Int)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, App.NOTIFY_COMPARE, notification(null), type)
        if (intent?.action == ACTION_STOP) {
            finish()
            return START_NOT_STICKY
        }
        if (job?.isActive == true) return START_NOT_STICKY
        val second = intent?.getBooleanExtra(EXTRA_SECOND, false) ?: false
        _problem.value = null
        job = scope.launch {
            try {
                run(second)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "The comparison failed", e)
                _problem.value = e.message ?: e.toString()
            } finally {
                finish()
            }
        }
        return START_NOT_STICKY
    }

    private fun finish() {
        _progress.value = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private suspend fun run(second: Boolean) {
        val settings = Settings(this)
        val engine = Engines.find(this, settings.engine) ?: throw TranscriptionException(getString(R.string.settings_engine_none))
        val transcriber = Engines.open(this, engine)
        val store = store
        val todo = remaining(store, SpeechCompare.state.value, second)
        val already = SpeechCompare.state.value.let { if (second) it.second else it.first }?.ok?.size ?: 0
        fun progress(done: Int) = Progress(second, already + done, already + todo.size).let {
            _progress.value = it
            getSystemService(NotificationManager::class.java)?.notify(App.NOTIFY_COMPARE, notification(it))
        }
        progress(0)
        // The writing model isn't needed, and a speech model may want its memory
        LoadedModel.release()
        var failures = 0
        for ((i, note) in todo.withIndex()) {
            // It may have been deleted meanwhile
            val file = store.get(note.id)?.let { store.audioFile(it) }?.takeIf { it.exists() }
            if (file != null) {
                // Made WAV again outside of the time taken, which is the speech model's
                val heard = try {
                    Recordings.asWav(this, file) { transcribe(transcriber, it, note.durationMs, settings.noteLanguage.ifBlank { null }) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Couldn't read a recording", e)
                    SpeechCompare.Heard("", 0, e.message ?: e.toString())
                }
                // Told from the note's own transcript, so it's the same for both models
                val language = if (second) null else Understand.languageOf(this, store, note)
                if (store.get(note.id) != null) SpeechCompare.update { s ->
                    fun added(run: SpeechCompare.Run?) = run?.copy(heard = run.heard + (note.id to heard))
                    if (second) s.copy(second = added(s.second))
                    else s.copy(first = added(s.first), languages = s.languages + (note.id to language!!))
                }
                failures = if (heard.error == null) 0 else failures + 1
                // An engine that no longer answers won't for the rest either
                if (failures == MAX_FAILURES) throw TranscriptionException(heard.error!!)
            }
            progress(i + 1)
        }
    }

    private suspend fun transcribe(transcriber: Transcriber, file: File, durationMs: Long, language: String?): SpeechCompare.Heard {
        var tries = 0
        while (true) {
            busy.first { !it }
            val heard = unlessBusy(busy) {
                val startedAt = SystemClock.elapsedRealtime()
                fun took() = SystemClock.elapsedRealtime() - startedAt
                try {
                    withTimeout(TIMEOUT_MS + durationMs * TIMEOUT_TIMES) {
                        SpeechCompare.Heard(transcriber.transcribeFile(file, language).text, took())
                    }
                } catch (e: TimeoutCancellationException) {
                    SpeechCompare.Heard("", took(), getString(R.string.compare_no_answer))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Transcription failed", e)
                    SpeechCompare.Heard("", took(), e.message ?: e.toString())
                }
            } ?: continue // a note took the engine: again once it's done
            if (heard.error == null || ++tries == TRIES) return heard
            delay(RETRY_MS)
        }
    }

    private fun notification(p: Progress?): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, App.CHANNEL_WORK)
            .setSmallIcon(R.drawable.ic_notification_writing)
            .setContentTitle(getString(R.string.compare_title))
            .apply {
                if (p != null) {
                    setContentText(getString(R.string.compare_progress, p.done, p.total))
                    setProgress(p.total, p.done, false)
                }
            }
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        _progress.value = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CompareService"
        private const val ACTION_STOP = "stop"
        private const val EXTRA_SECOND = "second"

        /** An answer is waited for this long, and this many times the recording's length. */
        private const val TIMEOUT_MS = 60_000L
        private const val TIMEOUT_TIMES = 3
        private const val TRIES = 3
        private const val RETRY_MS = 2_000L

        /** After this many recordings in a row that failed, it stops. */
        private const val MAX_FAILURES = 3

        private val _progress = MutableStateFlow<Progress?>(null)
        val progress: StateFlow<Progress?> = _progress.asStateFlow()

        /** Why the last run stopped before the end, if it did by itself. */
        private val _problem = MutableStateFlow<String?>(null)
        val problem: StateFlow<String?> = _problem.asStateFlow()

        /** A note is being recorded or transcribed: the engine is its. */
        private val busy: Flow<Boolean> = combine(RecordingService.state, ProcessingService.work) { r, w ->
            r.phase != RecordingState.Phase.IDLE || w?.step == Work.Step.TRANSCRIBING
        }.distinctUntilChanged()

        /** Runs [block], but drops it and returns null as soon as [busy] turns true. */
        internal suspend fun <T : Any> unlessBusy(busy: Flow<Boolean>, block: suspend () -> T): T? = coroutineScope {
            val work = async { block() }
            val watch = launch {
                busy.first { it }
                work.cancel()
            }
            try {
                work.await()
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive() // stopped altogether, not just for a note
                null
            } finally {
                watch.cancel()
            }
        }

        /**
         * The recordings a run still has to transcribe, newest first: all those there are, or for
         * the second run those the first has. One that failed before is tried again.
         */
        fun remaining(store: NoteStore, s: SpeechCompare.State, second: Boolean): List<Note> {
            val done = (if (second) s.second else s.first)?.ok?.keys.orEmpty()
            val wanted = if (second) s.first?.ok?.keys.orEmpty() else null
            return store.notes.value.filter {
                it.id !in done && (wanted == null || it.id in wanted) &&
                    it.stage != Stage.RECORDING && store.audioFile(it)?.exists() == true
            }
        }

        /** Starts a run, or goes on with it. [name]: what the user calls the model. */
        fun start(context: Context, second: Boolean, name: String) {
            SpeechCompare.update { s ->
                if (second) s.copy(second = (s.second ?: SpeechCompare.Run(name)).copy(name = name))
                else s.copy(
                    first = (s.first ?: SpeechCompare.Run(name)).copy(name = name),
                    seed = if (s.first == null) System.currentTimeMillis() else s.seed,
                )
            }
            ContextCompat.startForegroundService(context, Intent(context, CompareService::class.java).putExtra(EXTRA_SECOND, second))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, CompareService::class.java).setAction(ACTION_STOP))
        }
    }
}
