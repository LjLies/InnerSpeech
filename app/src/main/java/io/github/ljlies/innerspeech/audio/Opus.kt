// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import androidx.annotation.RequiresApi
import io.github.ljlies.innerspeech.audio.Pcm.readNBytesInto
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Recordings to Opus (in Ogg) and back, with the phone's own encoder and decoder. */
object Opus {
    /** Android has an Opus encoder from version 10. */
    val canEncode: Boolean get() = Build.VERSION.SDK_INT >= 29

    /**
     * Transcribing from it is as good as from the WAV, in noise too, where 48,000 may not be
     * (docs/research.md §1); a quarter of the size.
     */
    const val BIT_RATE = 64_000

    private const val TIMEOUT_US = 10_000L

    /** A codec that gives nothing for this long, with all it needs, has hung. */
    private const val STUCK_MS = 10_000L

    /** Encodes [wav], one of our recordings, as [out]. [check] is called often, and may throw to stop it. */
    @RequiresApi(29)
    fun encode(wav: File, out: File, check: () -> Unit = {}) {
        val info = Wav.read(wav) ?: throw IOException("Not a WAV recording")
        if (info.channels != 1 || info.bitsPerSample != 16) throw IOException("Unexpected WAV format")
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, info.sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            wav.inputStream().buffered().use { input ->
                out.outputStream().buffered().use { output ->
                    input.skip(info.dataOffset)
                    var left = info.dataBytes / 2 * 2
                    // Some silence after the end, to push the last words out of the encoder
                    var silence = info.sampleRate * 2L * TAIL_MS / 1000
                    var fed = 0L
                    var delayNs = DEFAULT_DELAY_NS
                    var writer: OggOpusWriter? = null
                    pump(codec, check, feed = { buffer ->
                        val chunk = ByteArray(minOf(buffer.remaining().toLong() / 2 * 2, left + silence).toInt())
                        val sound = minOf(left, chunk.size.toLong()).toInt()
                        val read = ByteArray(sound)
                        if (input.readNBytesInto(read) < sound) throw IOException("The recording ended early")
                        read.copyInto(chunk)
                        left -= sound
                        silence -= chunk.size - sound
                        buffer.put(chunk)
                        val at = fed / 2 * 1_000_000 / info.sampleRate
                        fed += chunk.size
                        Fed(chunk.size, at, last = left + silence == 0L)
                    }, format = { f ->
                        delayNs = delay(f.getByteBuffer("csd-1"), true) ?: delay(f.getByteBuffer("csd-0"), false) ?: delayNs
                    }, take = { data, config ->
                        if (config) delay(ByteBuffer.wrap(data), false)?.let { delayNs = it }
                        else {
                            val w = writer ?: OggOpusWriter(output, 1, (delayNs * 48 / 1_000_000).toInt(), info.sampleRate).also { writer = it }
                            w.packet(data)
                        }
                    })
                    (writer ?: throw IOException("The encoder gave nothing")).finish(info.dataBytes / 2 * 48_000 / info.sampleRate)
                }
            }
        } finally {
            codec.release()
        }
    }

    /**
     * The encoder's delay, which the file has to tell the decoder to skip: by itself ([alone]), or
     * in the parcel of headers Android's encoder gives. Not the one in OpusHead in there, which
     * is counted at the recording's sample rate instead of at 48 kHz.
     */
    private fun delay(data: ByteBuffer?, alone: Boolean): Long? {
        data ?: return null
        val b = data.duplicate().order(ByteOrder.nativeOrder())
        if (alone) return if (b.remaining() >= 8) b.getLong(b.position()).takeIf { it in DELAYS } else null
        val bytes = ByteArray(b.remaining()).also { b.get(it) }
        val at = String(bytes, Charsets.ISO_8859_1).indexOf("AOPUSDLY")
        if (at < 0 || at + 24 > bytes.size) return null
        return ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder()).getLong(at + 16).takeIf { it in DELAYS }
    }

    /** Decodes [file] to [wav], 16-bit mono, at 16 kHz if the decoder's rate is a multiple of it. */
    fun decode(file: File, wav: File, check: () -> Unit = {}) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var writer: WavWriter? = null
        try {
            file.inputStream().use { extractor.setDataSource(it.fd) }
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No sound in the recording")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).also { codec = it }
            decoder.configure(format, null, null, 0)
            decoder.start()
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var down: Downsampler? = null
            fun write(samples: ShortArray) {
                val bytes = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                bytes.asShortBuffer().put(samples)
                writer!!.write(bytes.array(), samples.size * 2)
            }
            pump(decoder, check, feed = { buffer ->
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) Fed(0, 0, last = true)
                else Fed(size, extractor.sampleTime, last = false).also { extractor.advance() }
            }, format = { f ->
                rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                if (f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) != AudioFormat.ENCODING_PCM_16BIT) {
                    throw IOException("Unexpected decoder output")
                }
            }, take = { data, config ->
                if (!config) {
                    val d = down ?: run {
                        val factor = if (rate % Recorder.SAMPLE_RATE == 0) rate / Recorder.SAMPLE_RATE else 1
                        writer = WavWriter(wav, rate / factor, 1)
                        Downsampler(factor).also { down = it }
                    }
                    val all = ByteBuffer.wrap(data).order(ByteOrder.nativeOrder()).asShortBuffer()
                    write(d.next(ShortArray(all.remaining() / channels) { i ->
                        var sum = 0
                        for (c in 0 until channels) sum += all[i * channels + c]
                        (sum / channels).toShort()
                    }))
                }
            })
            write((down ?: throw IOException("The decoder gave nothing")).end())
        } finally {
            runCatching { writer?.close() }
            codec?.release()
            extractor.release()
        }
    }

    private class Fed(val size: Int, val timeUs: Long, val last: Boolean)

    /** Runs all of something through [codec]. [take] gets each piece that comes out, and whether it's a header. */
    private fun pump(
        codec: MediaCodec, check: () -> Unit, feed: (ByteBuffer) -> Fed, format: (MediaFormat) -> Unit, take: (ByteArray, Boolean) -> Unit,
    ) {
        val info = MediaCodec.BufferInfo()
        var fedAll = false
        var movedAt = System.nanoTime()
        while (true) {
            check()
            var wait = TIMEOUT_US
            if (!fedAll) {
                val index = codec.dequeueInputBuffer(0)
                if (index >= 0) {
                    val fed = feed(codec.getInputBuffer(index)!!.apply { clear() })
                    codec.queueInputBuffer(index, 0, fed.size, fed.timeUs, if (fed.last) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    fedAll = fed.last
                    wait = 0
                    movedAt = System.nanoTime()
                }
            }
            val index = codec.dequeueOutputBuffer(info, wait)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) format(codec.outputFormat)
            if (index >= 0) {
                movedAt = System.nanoTime()
                if (info.size > 0) {
                    val data = ByteArray(info.size)
                    codec.getOutputBuffer(index)!!.apply { position(info.offset) }.get(data)
                    take(data, info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0)
                }
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            }
            if (System.nanoTime() - movedAt > STUCK_MS * 1_000_000) throw IOException("The phone's codec stopped answering")
        }
    }

    private const val TAIL_MS = 40

    /** libopus's at any sample rate, and what can be believed of an encoder's. */
    private const val DEFAULT_DELAY_NS = 6_500_000L
    private val DELAYS = 0L..100_000_000L
}
