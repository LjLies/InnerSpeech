// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech

import io.github.ljlies.innerspeech.assist.Frames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.sin

class FramesTest {
    /** Ten seconds, a picture every 200 ms, as sharp as [sharp] says; named by its time. */
    private fun film(sharp: (Long) -> Double) = Frames<Long>().apply { for (t in 200L..10_000L step 200) add(t, sharp(t)) { t } }

    @Test
    fun thePictureIsTheSharpestFromWhileSpeaking() {
        // The phone is lowered from 8.6 s on, which gives the sharpest picture of all, of the table
        val f = film { if (it == 7_000L) 50.0 else if (it > 8_600) 90.0 else 10.0 }
        assertEquals(7_000L, f.pick(now = 10_000, wordsAt = 8_500))
    }

    @Test
    fun aimedAfterSpeakingItIsFromTheEnd() {
        val f = film { if (it == 9_000L) 50.0 else 10.0 }
        assertEquals(9_000L, f.pick(now = 10_000, wordsAt = 4_000))
        assertEquals(9_000L, f.pick(now = 10_000, wordsAt = 0))
    }

    @Test
    fun withNothingFromThenTheLatestWillDo() {
        assertNull(Frames<Long>().pick(1_000, 900))
        val f = Frames<Long>().apply { add(9_900, 1.0) { 9_900 } }
        assertEquals(9_900L, f.pick(now = 10_000, wordsAt = 9_000))
    }

    @Test
    fun aBlurredPictureIsLessSharp() {
        fun picture(blur: Int) = ByteBuffer.wrap(ByteArray(100 * 80) { i ->
            val x = i % 100
            ((-blur..blur).sumOf { 128 + 100 * sin((x + it) * 1.3) } / (2 * blur + 1)).toInt().toByte()
        })
        val sharp = Frames.sharpness(picture(0), 100, 80, 100)
        assertTrue(sharp > 2 * Frames.sharpness(picture(2), 100, 80, 100))
    }
}
