// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.annotation.RequiresApi
import io.github.ljlies.innerspeech.audio.Pcm.readNBytesInto
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Recordings to Opus (in Ogg), or to AAC (.m4a) on Android 8 and 9, which have no Opus encoder; and
 * back. With the phone's own encoders and decoders.
 */
object Compression {
    /**
     * For both. Transcribing from Opus at this rate is as good as from the WAV, in noise too,
     * where 48,000 may not be (docs/research.md §1); a quarter of the size.
     */
    private const val BIT_RATE = 64_000

    /**
     * How much later the sound may be in the AAC copy, in ms: the encoder's delay, which Android's
     * .m4a files don't tell (2048 samples at most, and some margin).
     */
    const val AAC_LATE_MS = 200

    private const val TIMEOUT_US = 10_000L

    /** A codec that gives nothing for this long, with all it needs, has hung. */
    private const val STUCK_MS = 10_000L

    /** Encodes [wav], one of our recordings, as Opus. [check] is called often, and may throw to stop it. */
    @RequiresApi(29)
    fun encodeOpus(wav: File, out: File, check: () -> Unit = {}) {
        out.outputStream().buffered().use { output ->
            var delayNs = DEFAULT_DELAY_NS
            var writer: OggOpusWriter? = null
            val info = encode(wav, MediaFormat.MIMETYPE_AUDIO_OPUS, OPUS_TAIL_MS, check, {
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            }, format = { f, _ ->
                delayNs = delay(f.getByteBuffer("csd-1"), true) ?: delay(f.getByteBuffer("csd-0"), false) ?: delayNs
            }, take = { data, piece, from ->
                if (piece.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) delay(ByteBuffer.wrap(data), false)?.let { delayNs = it }
                else {
                    val w = writer ?: OggOpusWriter(output, 1, (delayNs * 48 / 1_000_000).toInt(), from.sampleRate).also { writer = it }
                    w.packet(data)
                }
            })
            (writer ?: throw IOException("The encoder gave nothing")).finish(info.dataBytes / 2 * 48_000 / info.sampleRate)
        }
    }

    /** Encodes [wav] as AAC in an .m4a file, which starts with the encoder's delay, up to [AAC_LATE_MS]. */
    fun encodeAac(wav: File, out: File, check: () -> Unit = {}) {
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            var track = -1
            encode(wav, MediaFormat.MIMETYPE_AUDIO_AAC, AAC_LATE_MS, check, {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            }, format = { f, _ ->
                track = muxer.addTrack(f)
                muxer.start()
            }, take = { data, piece, _ ->
                // The header is in the format already
                if (piece.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    if (track < 0) throw IOException("The encoder didn't give its format")
                    val at = MediaCodec.BufferInfo().apply { set(0, data.size, piece.presentationTimeUs, MediaCodec.BUFFER_FLAG_KEY_FRAME) }
                    muxer.writeSampleData(track, ByteBuffer.wrap(data), at)
                }
            })
            if (track < 0) throw IOException("The encoder gave nothing")
            muxer.stop() // writes the index, without which the file can't be read
        } finally {
            runCatching { muxer.release() }
        }
    }

    /**
     * Runs [wav] through the encoder for [mime], with [tailMs] of silence after it to push the last
     * words out, and returns what the WAV was.
     */
    private fun encode(
        wav: File, mime: String, tailMs: Int, check: () -> Unit, options: MediaFormat.() -> Unit,
        format: (MediaFormat, Wav.Info) -> Unit, take: (ByteArray, MediaCodec.BufferInfo, Wav.Info) -> Unit,
    ): Wav.Info {
        val info = Wav.read(wav) ?: throw IOException("Not a WAV recording")
        if (info.channels != 1 || info.bitsPerSample != 16) throw IOException("Unexpected WAV format")
        val wanted = MediaFormat.createAudioFormat(mime, info.sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            options()
        }
        val codec = MediaCodec.createEncoderByType(mime)
        try {
            codec.configure(wanted, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            wav.inputStream().buffered().use { input ->
                input.skip(info.dataOffset)
                var left = info.dataBytes / 2 * 2
                var silence = info.sampleRate * 2L * tailMs / 1000
                var fed = 0L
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
                }, format = { format(it, info) }, take = { data, piece -> take(data, piece, info) })
            }
        } finally {
            codec.release()
        }
        return info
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
            }, take = { data, piece ->
                if (piece.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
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

    /** Runs all of something through [codec]. [take] gets each piece that comes out, and what the codec says of it. */
    private fun pump(
        codec: MediaCodec, check: () -> Unit, feed: (ByteBuffer) -> Fed, format: (MediaFormat) -> Unit, take: (ByteArray, MediaCodec.BufferInfo) -> Unit,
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
                    take(data, info)
                }
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            }
            if (System.nanoTime() - movedAt > STUCK_MS * 1_000_000) throw IOException("The phone's codec stopped answering")
        }
    }

    private const val OPUS_TAIL_MS = 40

    /** libopus's at any sample rate, and what can be believed of an encoder's. */
    private const val DEFAULT_DELAY_NS = 6_500_000L
    private val DELAYS = 0L..100_000_000L
}
