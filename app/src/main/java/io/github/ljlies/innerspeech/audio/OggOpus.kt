// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.audio

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Puts Opus packets in an Ogg file (RFC 3533, RFC 7845). Android's own MediaMuxer does too, but it
 * gives every 20 ms packet a page of its own, a fifth more on top of the sound, and neither
 * marks the last page nor says where the sound ends.
 *
 * Times are in samples at 48 kHz, as everywhere in Ogg Opus. [preSkip]: how much the decoder has
 * to drop at the start, the encoder's delay. Doesn't close [out].
 */
class OggOpusWriter(
    private val out: OutputStream, private val channels: Int, private val preSkip: Int, inputRate: Int, private val serial: Int = 1,
) {
    private var sequence = 0

    /** The page being filled: the lengths of its packets as Ogg writes them, and the packets. */
    private val lacing = ByteArrayOutputStream()
    private val body = ByteArrayOutputStream()
    private var pageSamples = 0

    /** Samples in the pages written and in the one being filled. */
    private var samples = 0L

    init {
        val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
            .put("OpusHead".toByteArray(Charsets.US_ASCII)).put(1).put(channels.toByte())
            .putShort(preSkip.toShort()).putInt(inputRate).putShort(0).put(0)
        add(head.array())
        page(0, FIRST)
        val vendor = "InnerSpeech".toByteArray(Charsets.US_ASCII)
        val tags = ByteBuffer.allocate(16 + vendor.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("OpusTags".toByteArray(Charsets.US_ASCII)).putInt(vendor.size).put(vendor).putInt(0)
        add(tags.array())
        page(0, 0)
    }

    fun packet(packet: ByteArray) {
        // Before adding, not after: the last page is only known to be the last in finish()
        if (pageSamples >= PAGE_SAMPLES || lacing.size() + packet.size / 255 + 1 > 255) page(samples, 0)
        add(packet)
        val length = samplesIn(packet)
        pageSamples += length
        samples += length
    }

    /** Ends the file, with [length] samples of sound: what the encoder gave beyond them isn't played. */
    fun finish(length: Long) {
        page(minOf(samples, preSkip + length), LAST)
        out.flush()
    }

    private fun add(packet: ByteArray) {
        repeat(packet.size / 255) { lacing.write(255) }
        lacing.write(packet.size % 255)
        body.write(packet)
    }

    private fun page(position: Long, flags: Int) {
        val page = ByteBuffer.allocate(27 + lacing.size() + body.size()).order(ByteOrder.LITTLE_ENDIAN)
            .put("OggS".toByteArray(Charsets.US_ASCII)).put(0).put(flags.toByte())
            .putLong(position).putInt(serial).putInt(sequence++).putInt(0)
            .put(lacing.size().toByte()).put(lacing.toByteArray()).put(body.toByteArray())
        page.putInt(22, crc(page.array()))
        out.write(page.array())
        lacing.reset()
        body.reset()
        pageSamples = 0
    }

    companion object {
        private const val FIRST = 2
        private const val LAST = 4

        /** A page a second, as opusenc does: what a player can jump to. */
        private const val PAGE_SAMPLES = 48_000

        private val CRC = IntArray(256) { i ->
            var r = i shl 24
            repeat(8) { r = (r shl 1) xor (if (r < 0) 0x04c11db7 else 0) }
            r
        }

        /** Ogg's checksum: CRC-32 with the bits the other way round from zip's. */
        internal fun crc(bytes: ByteArray): Int {
            var crc = 0
            for (b in bytes) crc = (crc shl 8) xor CRC[(crc ushr 24) xor (b.toInt() and 0xFF)]
            return crc
        }

        /** How long an Opus packet lasts, from its first bytes (RFC 6716 §3.1). */
        internal fun samplesIn(packet: ByteArray): Int {
            if (packet.isEmpty()) return 0
            val toc = packet[0].toInt() and 0xFF
            val config = toc shr 3
            val frame = when {
                config < 12 -> intArrayOf(480, 960, 1920, 2880)[config and 3]
                config < 16 -> intArrayOf(480, 960)[config and 1]
                else -> intArrayOf(120, 240, 480, 960)[config and 3]
            }
            return frame * when (toc and 3) {
                0 -> 1
                1, 2 -> 2
                else -> if (packet.size > 1) packet[1].toInt() and 0x3F else 0
            }
        }
    }
}
