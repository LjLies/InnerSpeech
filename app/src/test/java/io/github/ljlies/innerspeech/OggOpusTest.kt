// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech

import io.github.ljlies.innerspeech.audio.OggOpusWriter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class OggOpusTest {
    private class Page(val flags: Int, val position: Long, val sequence: Int, val packets: List<ByteArray>)

    /** Reads the pages, checking each one's checksum; no packet of ours goes over two pages. */
    private fun pages(file: ByteArray): List<Page> {
        val pages = mutableListOf<Page>()
        var at = 0
        while (at < file.size) {
            val b = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("OggS", String(file, at, 4))
            val lacing = ByteArray(file[at + 26].toInt() and 0xFF) { file[at + 27 + it] }.map { it.toInt() and 0xFF }
            val start = at + 27 + lacing.size
            val page = file.copyOfRange(at, start + lacing.sum())
            val crc = ByteBuffer.wrap(page).order(ByteOrder.LITTLE_ENDIAN).run { getInt(22).also { putInt(22, 0) } }
            assertEquals(OggOpusWriter.crc(page), crc)
            val packets = mutableListOf<ByteArray>()
            var from = start
            var size = 0
            for (l in lacing) {
                size += l
                if (l < 255) {
                    packets += file.copyOfRange(from, from + size)
                    from += size
                    size = 0
                }
            }
            assertEquals(0, size)
            pages += Page(file[at + 5].toInt(), b.getLong(at + 6), b.getInt(at + 18), packets)
            at += page.size
        }
        return pages
    }

    /** A 20 ms packet: wideband CELT, one frame. */
    private fun packet(size: Int, fill: Int) = ByteArray(size) { if (it == 0) (23 shl 3).toByte() else fill.toByte() }

    @Test
    fun checksum() {
        // The usual check of CRC-32 with this polynomial, nothing reflected, from 0
        assertEquals(0x89A1897F.toInt(), OggOpusWriter.crc("123456789".toByteArray()))
    }

    @Test
    fun writesEveryPacketAndWhereTheSoundEnds() {
        val out = ByteArrayOutputStream()
        val packets = List(120) { packet(listOf(120, 254, 255, 256, 600)[it % 5], it) }
        OggOpusWriter(out, 1, 312, 16_000).run {
            packets.forEach { packet(it) }
            finish(2 * 48_000)
        }
        val pages = pages(out.toByteArray())
        assertEquals(pages.indices.toList(), pages.map { it.sequence })
        val head = ByteBuffer.wrap(pages[0].packets.single()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("OpusHead", String(head.array(), 0, 8))
        assertEquals(312, head.getShort(10).toInt())
        assertEquals(16_000, head.getInt(12))
        assertEquals("OpusTags", String(pages[1].packets.single(), 0, 8))
        val sound = pages.drop(2).flatMap { it.packets }
        assertEquals(packets.size, sound.size)
        packets.zip(sound).forEach { (a, b) -> assertArrayEquals(a, b) }
        // A page a second; the first page marked, and the last, which ends where the sound does
        assertEquals(listOf(2, 0, 0, 0, 4), pages.map { it.flags })
        assertEquals(listOf(0L, 0L, 48_000L, 96_000L, 312L + 96_000), pages.map { it.position })
    }

    @Test
    fun packetLengths() {
        fun samples(config: Int, count: Int, frames: Int = 0) =
            OggOpusWriter.samplesIn(byteArrayOf((config shl 3 or count).toByte(), frames.toByte()))
        assertEquals(960, samples(1, 0))
        assertEquals(2880, samples(11, 0))
        assertEquals(960, samples(13, 0))
        assertEquals(960, samples(31, 0))
        assertEquals(1920, samples(23, 1))
        assertEquals(360, samples(16, 3, 3))
        assertTrue(OggOpusWriter.samplesIn(ByteArray(0)) == 0)
    }
}
