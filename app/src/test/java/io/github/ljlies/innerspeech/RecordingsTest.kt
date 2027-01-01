// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech

import io.github.ljlies.innerspeech.audio.WavWriter
import io.github.ljlies.innerspeech.data.Backup
import io.github.ljlies.innerspeech.data.Change
import io.github.ljlies.innerspeech.data.Note
import io.github.ljlies.innerspeech.data.NoteStore
import io.github.ljlies.innerspeech.data.Recordings
import io.github.ljlies.innerspeech.data.Stage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.sin

/** What happens to the files and the notes; the codec here only copies, since the real one is the phone's. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RecordingsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val store = NoteStore(context, name = null)
    private val copying = Recordings.Codec({ a, b, _ -> a.copyTo(b, overwrite = true) }, { a, b, _ -> a.copyTo(b, overwrite = true) })

    @After
    fun clean() {
        store.audioDir.deleteRecursively()
    }

    private fun wav(name: String) = File(store.audioDir, name).also { f ->
        WavWriter(f, 16_000, 1).use { w -> ByteArray(32_000) { (sin(it / 2 / 9.0) * 3000).toInt().let { s -> if (it % 2 == 0) s else s shr 8 }.toByte() }.let { w.write(it, it.size) } }
    }

    private fun note(name: String, stage: Stage = Stage.DONE) = store.add(Note(0, 1000, durationMs = 1000, audio = wav(name).name, transcript = name, stage = stage))

    private fun names() = store.audioDir.list()!!.toSet()

    @Test
    fun replacesWhatIsWrittenDown() {
        val done = note("r1.wav")
        val waiting = note("r2.wav", Stage.TRANSCRIBING)
        store.addChange(Change(0, done, 2000, "at four", wav("r3.wav").name, Change.State.DONE))
        store.addChange(Change(0, done, 3000, "", wav("r4.wav").name, Change.State.TRANSCRIBING))
        val result = Recordings.compress(context, store, copying) { false }
        assertEquals(2, result.count)
        assertEquals(2000, result.durationMs)
        assertEquals("r1.ogg", store.get(done)!!.audio)
        assertEquals("r2.wav", store.get(waiting)!!.audio)
        assertEquals(listOf("r3.ogg", "r4.wav"), store.changes.value.sortedBy { it.at }.map { it.audio })
        assertEquals(setOf("r1.ogg", "r2.wav", "r3.ogg", "r4.wav"), names())
        // Nothing left to do
        assertEquals("", Recordings.compress(context, store, copying) { false }.report())
    }

    @Test
    fun keepsTheWavWhenTheCopyIsNotTheSame() {
        val id = note("k1.wav")
        val broken = Recordings.Codec(copying.encode, { _, out, _ -> WavWriter(out, 16_000, 1).use { it.write(ByteArray(32_000), 32_000) } })
        val result = Recordings.compress(context, store, broken) { false }
        assertEquals(0, result.count)
        assertEquals(1, result.kept.size)
        assertEquals("k1.wav", store.get(id)!!.audio)
        assertEquals(setOf("k1.wav"), names())
        // Not tried after every note
        assertEquals("", Recordings.compress(context, store, copying) { false }.report())
    }

    @Test
    fun leavesWhatIsPlayingOrDeletedMeanwhile() {
        val playing = note("p1.wav")
        val file = File(store.audioDir, "p1.wav")
        Recordings.playing(file, true)
        assertEquals(0, Recordings.compress(context, store, copying) { false }.count)
        Recordings.playing(file, false)
        val deleting = Recordings.Codec(copying.encode, { a, b, c -> copying.decode(a, b, c); store.delete(playing) })
        assertEquals(0, Recordings.compress(context, store, deleting) { false }.count)
        assertEquals(emptySet<String>(), names())
    }

    @Test
    fun stopsForSomethingElseAndGoesOnLater() {
        val id = note("s1.wav")
        var stop = false
        val stopping = Recordings.Codec({ _, _, check -> stop = true; check() }, copying.decode)
        assertEquals("", Recordings.compress(context, store, stopping) { stop }.report())
        assertEquals("s1.wav", store.get(id)!!.audio)
        assertEquals(1, Recordings.compress(context, store, copying) { false }.count)
    }

    @Test
    fun doesNotTakeAnotherRecordingsName() {
        File(store.audioDir, "n1.ogg").writeText("another")
        val id = note("n1.wav")
        Recordings.compress(context, store, copying) { false }
        assertEquals("n1-1.ogg", store.get(id)!!.audio)
        assertEquals("another", File(store.audioDir, "n1.ogg").readText())
    }

    @Test
    fun aacStartsLate() {
        val id = note("a1.wav")
        fun late(ms: Int) = Recordings.Codec(copying.encode, { file, wav, _ ->
            val sound = file.readBytes().drop(44).toByteArray()
            WavWriter(wav, 16_000, 1).use { w -> (ByteArray(ms * 32) + sound + ByteArray(3200)).let { w.write(it, it.size) } }
        }, "AAC", "m4a", lateMs = 200)
        val result = Recordings.compress(context, store, late(128)) { false }
        assertTrue(result.report(), result.report().endsWith("kB as AAC"))
        assertEquals("a1.m4a", store.get(id)!!.audio)
        assertEquals(setOf("a1.m4a"), names())
        note("a2.wav")
        assertEquals(1, Recordings.compress(context, store, late(700)) { false }.kept.size)
        assertTrue("a2.wav" in names())
    }

    @Test
    fun enginesGetWav() = runBlocking {
        val original = wav("e1.wav")
        assertEquals(original, Recordings.asWav(context, original, copying) { it })
        val opus = original.copyTo(File(store.audioDir, "e1.ogg"))
        val given = Recordings.asWav(context, opus, copying) {
            assertEquals("wav", it.extension)
            assertTrue(it.readBytes().contentEquals(original.readBytes()))
            it
        }
        assertFalse(given.exists())
        assertTrue(opus.exists())
    }

    @Test
    fun exportsAndImportsThem() {
        val id = note("b1.wav")
        Recordings.compress(context, store, copying) { false }
        val sound = store.audioFile(store.get(id)!!)!!.readBytes()
        val bytes = ByteArrayOutputStream().also { Backup.export(store, it) }.toByteArray()
        store.delete(id)
        Backup.import(store, ByteArrayInputStream(bytes))
        assertEquals("b1.ogg", store.notes.value.single().audio)
        assertTrue(store.audioFile(store.notes.value.single())!!.readBytes().contentEquals(sound))
    }
}
