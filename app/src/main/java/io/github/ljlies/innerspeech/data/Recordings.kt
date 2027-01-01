// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.data

import android.content.Context
import android.os.Build
import android.util.Log
import io.github.ljlies.innerspeech.audio.Compression
import io.github.ljlies.innerspeech.audio.Pcm
import io.github.ljlies.innerspeech.audio.Wav
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The notes' recordings as files: WAV while they're made and until they're transcribed (nothing
 * is lost if the app is killed), then Opus, or AAC on Android 8 and 9, a quarter of
 * the size (docs/design.md).
 */
object Recordings {
    /**
     * How a recording is compressed, and brought back to WAV, where it may be [lateMs] later;
     * replaced in tests, which have no codecs.
     */
    class Codec(
        val encode: (File, File, () -> Unit) -> Unit, val decode: (File, File, () -> Unit) -> Unit,
        val name: String = "Opus", val extension: String = "ogg", val lateMs: Int = 0,
    )

    /** The one of this phone's Android; its decoding reads both kinds. */
    private val PHONE = Compression::decode.let { decode ->
        if (Build.VERSION.SDK_INT >= 29) Codec(Compression::encodeOpus, decode)
        else Codec(Compression::encodeAac, decode, "AAC", "m4a", Compression.AAC_LATE_MS)
    }

    /** What [compress] did: how many recordings, their length, and their size before and after. */
    data class Result(val count: Int = 0, val durationMs: Long = 0, val before: Long = 0, val after: Long = 0, val format: String = "", val kept: List<String> = emptyList()) {
        /** For the Timings, in English like the rest of them. */
        fun report(): String = buildString {
            if (count > 0) append("$count recordings, ${durationMs / 1000} s in all: ${before / 1000} kB as WAV, ${after / 1000} kB as $format")
            for (reason in kept) append(if (isEmpty()) "" else "\n").append("Kept one as WAV: $reason")
        }
    }

    private class Stopped : Exception()

    /** Recordings being listened to, or paused part-way: replacing one would stop it. */
    private val playing = ConcurrentHashMap.newKeySet<File>()

    fun playing(file: File, yes: Boolean) {
        if (yes) playing += file else playing -= file
    }

    /** Recordings that couldn't be compressed: not tried again until the app is next started. */
    private val failed = ConcurrentHashMap.newKeySet<String>()

    /** The WAV files whose words are written down, newest first: of notes, and of changes to them. */
    internal fun waiting(store: NoteStore): List<File> {
        val notes = store.notes.value.filter { it.stage == Stage.DONE }.mapNotNull { it.audio }
        val changes = store.changes.value.filter { !it.waiting }.mapNotNull { it.audio }
        return (notes + changes).distinct().filter { it.endsWith(".wav") && it !in failed }.map { File(store.audioDir, it) }.filter { it.exists() }
    }

    /**
     * Compresses the recordings that are [waiting], until [stop]. Each WAV is deleted only once
     * its copy, decoded again, turned out to be the same recording.
     */
    fun compress(context: Context, store: NoteStore, codec: Codec = PHONE, stop: () -> Boolean): Result {
        var result = Result(format = codec.name)
        for (wav in waiting(store)) {
            if (stop()) break
            if (wav in playing) continue
            val check = { if (stop()) throw Stopped() }
            // Not in the audio folder: what a killed app leaves there would stay
            val small = File(context.cacheDir, "compress.${codec.extension}")
            val back = File(context.cacheDir, "compress.wav")
            try {
                val info = Wav.read(wav)
                codec.encode(wav, small, check)
                codec.decode(small, back, check)
                Pcm.difference(wav, back, codec.lateMs)?.let { throw IllegalStateException(it) }
                check()
                val sizes = wav.length() to small.length()
                if (replace(store, wav, small)) {
                    result = result.copy(
                        count = result.count + 1, durationMs = result.durationMs + (info?.durationMs ?: 0),
                        before = result.before + sizes.first, after = result.after + sizes.second,
                    )
                }
            } catch (_: Stopped) {
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't compress ${wav.name}", e)
                failed += wav.name
                result = result.copy(kept = result.kept + (e.message ?: e.toString()))
            } finally {
                small.delete()
                back.delete()
            }
        }
        return result
    }

    /** Puts [small] in the place of [wav]; false if it's no longer wanted, or being listened to. */
    private fun replace(store: NoteStore, wav: File, small: File): Boolean = synchronized(store.audioLock) {
        if (wav in playing) return false
        val notes = store.notes.value.filter { it.audio == wav.name }
        val changes = store.changes.value.filter { it.audio == wav.name }
        // Deleted meanwhile, or about to be transcribed again
        if (notes.isEmpty() && changes.isEmpty() || notes.any { it.stage != Stage.DONE } || changes.any { it.waiting }) return false
        val name = store.freeName(wav.nameWithoutExtension + "." + small.extension)
        val file = File(store.audioDir, name)
        try {
            file.outputStream().use { out ->
                small.inputStream().use { it.copyTo(out) }
                out.fd.sync() // on the disk before the WAV goes
            }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
        for (n in notes) store.update(n.id) { it.copy(audio = name) }
        for (c in changes) store.updateChange(c.id) { it.copy(audio = name) }
        // The note deleted in between took the WAV with it, not this one
        if (notes.none { store.get(it.id) != null } && store.changes.value.none { it.audio == name }) file.delete()
        wav.delete()
        true
    }

    /** Gives [block] the recording [file] as WAV, which is what speech engines take. */
    suspend fun <T> asWav(context: Context, file: File, codec: Codec = PHONE, block: suspend (File) -> T): T {
        if (file.extension == "wav") return block(file)
        val wav = withContext(Dispatchers.IO) { File.createTempFile("recording", ".wav", context.cacheDir) }
        try {
            withContext(Dispatchers.IO) { codec.decode(file, wav) { } }
            return block(wav)
        } finally {
            wav.delete()
        }
    }

    private const val TAG = "Recordings"
}
