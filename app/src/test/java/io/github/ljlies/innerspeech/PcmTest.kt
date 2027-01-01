// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech

import io.github.ljlies.innerspeech.audio.Downsampler
import io.github.ljlies.innerspeech.audio.Pcm
import io.github.ljlies.innerspeech.audio.WavWriter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

class PcmTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun tone(hz: Int, rate: Int, size: Int, loud: Double = 8000.0) =
        ShortArray(size) { (loud * sin(2 * PI * hz * it / rate)).toInt().toShort() }

    private fun wav(name: String, samples: ShortArray): File = tmp.newFile(name).also { f ->
        WavWriter(f, 16_000, 1).use { w ->
            val b = ByteArray(samples.size * 2) { (samples[it / 2].toInt() shr (8 * (it % 2))).toByte() }
            w.write(b, b.size)
        }
    }

    @Test
    fun downsamplingKeepsSpeechInPlaceAndDropsWhatDoesNotFit() {
        val d = Downsampler(3)
        val out = d.next(tone(1000, 48_000, 48_000)) + d.end()
        assertEquals(16_000, out.size)
        val wanted = tone(1000, 16_000, 16_000)
        // Not the very ends, which silence is mixed into
        for (i in 50 until 15_950) assertTrue("at $i", abs(out[i] - wanted[i]) < 60)
        val high = Downsampler(3).let { it.next(tone(12_000, 48_000, 48_000)) + it.end() }
        for (i in 50 until 15_950) assertTrue(abs(high[i].toInt()) < 60)
    }

    @Test
    fun downsamplingIsTheSameInPieces() {
        val all = ShortArray(10_000) { Random(it).nextInt(-9000, 9000).toShort() }
        val whole = Downsampler(3).let { it.next(all) + it.end() }
        val pieces = Downsampler(3).let { d ->
            var at = 0
            var out = ShortArray(0)
            for (size in generateSequence(1) { it * 2 + 1 }) {
                if (at >= all.size) break
                out += d.next(all.copyOfRange(at, minOf(at + size, all.size)))
                at += size
            }
            out + d.end()
        }
        assertArrayEquals(whole, pieces)
    }

    @Test
    fun tellsACopyFromSomethingElse() {
        val sound = ShortArray(16_000) { (sin(it / 9.0) * 3000 * sin(it / 2000.0)).toInt().toShort() }
        val original = wav("original.wav", sound)
        fun copy(name: String, change: (Int) -> Int) = Pcm.difference(original, wav(name, ShortArray(sound.size) { change(it).toShort() }))
        // A little noise, and without a constant offset: as Opus does
        assertNull(copy("near.wav") { sound[it] + Random(it).nextInt(-200, 200) + 500 })
        assertNotNull(copy("silent.wav") { 0 })
        assertNotNull(copy("noise.wav") { Random(it).nextInt(-3000, 3000) })
        assertNotNull(copy("late.wav") { if (it < 12) 0 else sound[it - 12].toInt() })
        assertNotNull(copy("halfway.wav") { if (it < 8_000) sound[it].toInt() else 0 })
        assertNotNull(Pcm.difference(original, wav("short.wav", sound.copyOf(12_000))))
        assertNotNull(Pcm.difference(original, tmp.newFile("empty.wav")))
    }

    @Test
    fun findsALateCopy() {
        val sound = ShortArray(48_000) { (Random(it / 5).nextInt(-3000, 3000) * sin(it / 9000.0)).toInt().toShort() }
        val original = wav("sound.wav", sound)
        fun copy(name: String, samples: ShortArray) = Pcm.difference(original, wav(name, samples), lateMs = 200)
        assertNull(copy("late.wav", ShortArray(2048) + sound + ShortArray(3000)))
        assertNull(copy("ontime.wav", sound))
        // Later than an encoder makes it, without its end, or something else altogether
        assertNotNull(copy("later.wav", ShortArray(5000) + sound))
        assertNotNull(copy("cut.wav", ShortArray(2048) + sound.copyOf(40_000)))
        assertNotNull(copy("other.wav", ShortArray(2048) + ShortArray(48_000) { Random(-it).nextInt(-3000, 3000).toShort() }))
        // Without being told that it may be late
        assertNotNull(Pcm.difference(original, wav("late2.wav", ShortArray(2048) + sound)))
    }

    @Test
    fun silenceIsLikeSilence() {
        // A faint voice, where rounding weighs, is still told from nothing at all
        val faint = wav("faint.wav", tone(300, 16_000, 16_000, loud = 28.0))
        assertNull(Pcm.difference(faint, wav("rounded.wav", tone(300, 16_000, 16_000, loud = 28.0).let { s -> ShortArray(s.size) { (s[it] + Random(it).nextInt(-20, 21)).toShort() } })))
        assertNotNull(Pcm.difference(faint, wav("gone.wav", ShortArray(16_000))))
        assertNull(Pcm.difference(wav("quiet.wav", ShortArray(16_000) { (it % 2).toShort() }), wav("silence.wav", ShortArray(16_000))))
    }
}
