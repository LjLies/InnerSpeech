// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.assist

import java.nio.ByteBuffer

/**
 * The last seconds of what the camera saw, to choose the picture from once the person has finished
 * speaking: by then they may have lowered the phone, and it moved while they spoke. So the picture is
 * the sharpest from while the last words were said (docs/design.md, "Pointing at things").
 */
class Frames<T : Any> {
    private class Frame<T>(val at: Long, val sharp: Double, val picture: T)

    private val kept = ArrayDeque<Frame<T>>()

    /** A picture taken [at], in milliseconds; [make] it only if it's the sharpest of its moment. */
    @Synchronized
    fun add(at: Long, sharp: Double, make: () -> T) {
        val same = kept.lastOrNull()?.takeIf { it.at / MOMENT_MS == at / MOMENT_MS }
        if (same != null) {
            if (sharp <= same.sharp) return
            kept.removeLast()
        }
        kept += Frame(at, sharp, make())
        while (kept.first().at < at - KEEP_MS) kept.removeFirst()
    }

    /**
     * The picture to use at [now], the last words having come at [wordsAt]. Long after them, they said
     * what to do and the camera was then brought to it: the picture is from just before [now].
     */
    @Synchronized
    fun pick(now: Long, wordsAt: Long): T? {
        val until = if (now - wordsAt <= STILL_SPEAKING_MS) wordsAt else now
        return (kept.filter { it.at in until - WHILE_MS..until }.maxByOrNull { it.sharp } ?: kept.lastOrNull())?.picture
    }

    @Synchronized
    fun latest(): T? = kept.lastOrNull()?.picture

    @Synchronized
    fun clear() = kept.clear()

    companion object {
        private const val MOMENT_MS = 700L
        private const val KEEP_MS = 4_500L
        private const val STILL_SPEAKING_MS = 3_000L

        /** How long before the last words were written down to look: the speech engine writes them a little later. */
        private const val WHILE_MS = 2_500L

        /**
         * How sharp a picture is, to compare it with others of the same thing: how much the brightness
         * changes from one point to the next, in the middle of it. [y]: the brightness, a byte a point.
         */
        fun sharpness(y: ByteBuffer, width: Int, height: Int, rowStride: Int): Double {
            var sum = 0.0
            var n = 0
            for (row in height / 5 until height * 4 / 5 step 4) for (x in width / 5 until width * 4 / 5 step 4) {
                val at = row * rowStride + x
                val d = (y.get(at).toInt() and 255) - (y.get(at + 2).toInt() and 255)
                sum += d * d
                n++
            }
            return if (n == 0) 0.0 else sum / n
        }
    }
}
