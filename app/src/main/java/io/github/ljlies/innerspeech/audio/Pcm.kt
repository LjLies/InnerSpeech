// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.audio

import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Brings sound down to a [factor]th of its sample rate, as it comes: Android's Opus decoder always
 * gives 48 kHz, and speech engines want 16.
 */
class Downsampler(private val factor: Int) {
    /** A low-pass filter (a windowed sinc) at the new rate's limit. */
    private val filter = FloatArray(2 * HALF * factor + 1).also { h ->
        val middle = HALF * factor
        for (i in h.indices) {
            val x = (i - middle).toDouble() / factor
            val sinc = if (i == middle) 1.0 else sin(PI * x) / (PI * x)
            h[i] = (sinc * (0.54 - 0.46 * cos(2 * PI * i / (h.size - 1)))).toFloat()
        }
        val sum = h.sum()
        for (i in h.indices) h[i] /= sum
    }

    /** What the next sample is made of, and may still be needed: silence before the start. */
    private var kept = ShortArray(HALF * factor)

    fun next(samples: ShortArray): ShortArray {
        if (factor == 1) return samples
        val all = kept + samples
        val count = maxOf(0, (all.size - filter.size + factor) / factor)
        val out = ShortArray(count) { n ->
            var sum = 0f
            for (k in filter.indices) sum += filter[k] * all[n * factor + k]
            sum.roundToInt().coerceIn(-32768, 32767).toShort()
        }
        kept = all.copyOfRange(count * factor, all.size)
        return out
    }

    /** The last samples, which were waiting for what comes after them. */
    fun end(): ShortArray = next(ShortArray(if (factor == 1) 0 else HALF * factor))

    private companion object {
        /** The filter's length on each side, in samples at the new rate. */
        const val HALF = 16
    }
}

/** Compares a recording with its compressed copy, brought back to WAV. */
object Pcm {
    /**
     * Why [copy] can't stand for [original], or null if it can: it has to be as long, and its
     * waveform has to follow the original's. Both are 16-bit mono WAV files at the same rate.
     * [lateMs]: the copy may start with this much of an encoder's delay, and have as much again
     * at its end.
     */
    fun difference(original: File, copy: File, lateMs: Int = 0): String? {
        val a = Wav.read(original) ?: return "the recording can't be read"
        val b = Wav.read(copy) ?: return "the copy can't be read"
        if (a.sampleRate != b.sampleRate || a.channels != 1 || b.channels != 1) return "the copy has another format"
        val late = if (lateMs == 0) 0 else delay(original, a, copy, b, lateMs * a.sampleRate / 1000)
        val extra = b.durationMs - late * 1000L / b.sampleRate - a.durationMs
        if (extra < -MAX_LENGTH_MS || extra > MAX_LENGTH_MS + lateMs) return "the copy lasts ${b.durationMs} ms, not ${a.durationMs}"
        val (likeness, loud) = likeness(original, a, copy, b.copy(dataOffset = b.dataOffset + late * 2L, dataBytes = b.dataBytes - late * 2L))
        return if (likeness >= (if (loud) MIN_LIKENESS else MIN_LIKENESS_QUIET)) null
        else "the copy sounds different (%.2f)".format(java.util.Locale.ROOT, likeness)
    }

    /** How many samples later the sound is in [copy], at most [most]: where its loudest half second fits best. */
    private fun delay(original: File, a: Wav.Info, copy: File, b: Wav.Info, most: Int): Int {
        val size = a.sampleRate / 2
        var loudest = ShortArray(0)
        var energy = -1.0
        var at = 0L
        samples(original, a).use { input ->
            var position = 0L
            while (true) {
                val block = input.readShorts(size)
                val sum = block.sumOf { it.toDouble() * it }
                if (sum > energy) { energy = sum; loudest = block; at = position }
                position += block.size
                if (block.size < size) break
            }
        }
        val around = samples(copy, b).use { input ->
            input.skipAll(at * 2)
            input.readShorts(loudest.size + most)
        }
        return (0..maxOf(0, around.size - loudest.size)).maxByOrNull { late ->
            var xy = 0.0
            var yy = 1.0
            for (i in 0 until minOf(loudest.size, around.size - late)) {
                xy += loudest[i].toDouble() * around[late + i]
                yy += around[late + i].toDouble() * around[late + i]
            }
            xy / sqrt(yy)
        } ?: 0
    }

    private fun InputStream.readShorts(count: Int): ShortArray {
        val bytes = ByteArray(count * 2)
        val size = readNBytesInto(bytes) / 2
        return ShortArray(size).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
    }

    /**
     * The correlation of two recordings, 1 for the same waveform (silence is like anything as
     * quiet), and whether the original is loud enough for it to say much.
     */
    private fun likeness(original: File, a: Wav.Info, copy: File, b: Wav.Info): Pair<Double, Boolean> {
        var n = 0L
        var x = 0.0; var y = 0.0; var xx = 0.0; var yy = 0.0; var xy = 0.0
        samples(original, a).use { one ->
            samples(copy, b).use { two ->
                val left = ByteArray(BLOCK)
                val right = ByteArray(BLOCK)
                while (true) {
                    val size = minOf(one.readNBytesInto(left), two.readNBytesInto(right)) / 2
                    if (size == 0) break
                    val l = ByteBuffer.wrap(left).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    val r = ByteBuffer.wrap(right).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    for (i in 0 until size) {
                        val p = l[i].toDouble()
                        val q = r[i].toDouble()
                        x += p; y += q; xx += p * p; yy += q * q; xy += p * q
                    }
                    n += size
                }
            }
        }
        if (n == 0L) return 0.0 to true
        // Without the mean: Opus takes away a constant offset, which can't be heard
        val varX = xx / n - (x / n) * (x / n)
        val varY = yy / n - (y / n) * (y / n)
        if (varX < SILENT && varY < SILENT) return 1.0 to false
        val likeness = if (varX <= 0 || varY <= 0) 0.0 else (xy / n - (x / n) * (y / n)) / sqrt(varX * varY)
        return likeness to (varX >= QUIET)
    }

    /** The samples of [file], up to the end that its header gives. */
    private fun samples(file: File, info: Wav.Info): InputStream {
        val input = file.inputStream().buffered(BLOCK)
        input.skipAll(info.dataOffset)
        return Limited(input, info.dataBytes)
    }

    private fun InputStream.skipAll(bytes: Long) {
        var left = bytes
        while (left > 0) {
            val skipped = skip(left)
            if (skipped <= 0) break
            left -= skipped
        }
    }

    private class Limited(private val input: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int = if (left <= 0) -1 else input.read().also { if (it >= 0) left-- }

        override fun read(buf: ByteArray, offset: Int, length: Int): Int {
            if (left <= 0) return -1
            return input.read(buf, offset, minOf(length.toLong(), left).toInt()).also { if (it > 0) left -= it }
        }

        override fun skip(bytes: Long): Long = input.skip(minOf(bytes, left)).also { left -= it }

        override fun close() = input.close()
    }

    /** Fills [buf] as far as there's something to read; returns how far. */
    internal fun InputStream.readNBytesInto(buf: ByteArray): Int {
        var size = 0
        while (size < buf.size) {
            val got = read(buf, size, buf.size - size)
            if (got < 0) break
            size += got
        }
        return size
    }

    private const val BLOCK = 32_768
    private const val MAX_LENGTH_MS = 100L

    /** Speech in Opus at our bitrate gives 0.97 and more, even with noise (docs/research.md §1). */
    private const val MIN_LIKENESS = 0.9

    /** For a very quiet recording, where rounding to whole steps weighs: 0.68 was the least seen. */
    private const val MIN_LIKENESS_QUIET = 0.5
    private const val QUIET = 50.0 * 50

    /** The mean square of a recording of next to nothing: two or three steps out of 32,768. */
    private const val SILENT = 9.0
}
