// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.assist

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import io.github.ljlies.innerspeech.data.NoteStore
import io.github.ljlies.innerspeech.data.Seen
import io.github.ljlies.innerspeech.record.RecordingState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * What the user was looking at when they called the assistant: the screen as it was, with the texts
 * the app under it says are there, or a photo they then took. Kept only in memory, until it's saved
 * with a note ([Glimpse.seen], [Look.save]).
 */
class Glimpse(
    val picture: Bitmap?,
    val pieces: List<Piece> = emptyList(),
    val app: String = "",
    val title: String = "",
    val uri: String = "",
    val camera: Boolean = false,
) {
    /** A text on the screen and where it is, in the picture's pixels. */
    data class Piece(val text: String, val at: Rect)

    /** What was pointed at: some of the [pieces], by their place in the list, or a part of the picture. */
    data class Pointed(val pieces: Set<Int> = emptySet(), val area: Rect? = null, val whole: Boolean = false) {
        val any: Boolean get() = pieces.isNotEmpty() || area != null || whole
    }

    /** The piece at a point: the smallest, if they are one inside the other. */
    fun pieceAt(x: Int, y: Int): Int? = pieces.indices.filter { pieces[it].at.contains(x, y) }.minByOrNull { pieces[it].at.run { width().toLong() * height() } }

    /** The piece a finger at a point was for: a finger is thicker than a line of text, and lines are shown small. */
    private fun pieceNear(x: Int, y: Int): Int? = pieceAt(x, y) ?: run {
        val w = picture?.width ?: return null
        fun away(r: Rect) = maxOf(r.left - x, x - r.right, 0) to maxOf(r.top - y, y - r.bottom, 0)
        pieces.indices.filter { i -> away(pieces[i].at).let { (dx, dy) -> dx < w / 6 && dy < w / 16 } }
            .minByOrNull { i -> away(pieces[i].at).let { (dx, dy) -> dx + dy * 3 } }
    }

    /** After a tap: the text there is pointed at, or no longer; where there is none, that part of the picture. */
    fun tapped(now: Pointed, x: Int, y: Int): Pointed {
        val piece = pieceNear(x, y)
        if (piece != null) return Pointed(if (piece in now.pieces) now.pieces - piece else now.pieces + piece)
        val p = picture ?: return now
        if (now.area?.contains(x, y) == true) return Pointed()
        val r = p.width / 5
        return Pointed(area = Rect(x - r, y - r, x + r, y + r).inside(p))
    }

    /** After drawing round something: the texts mostly inside it, or if there are none, that part of the picture. */
    fun circled(area: Rect): Pointed {
        val inside = pieces.indices.filter { i ->
            val at = pieces[i].at
            val both = Rect(at)
            both.intersect(area) && both.width().toLong() * both.height() * 2 > at.width().toLong() * at.height()
        }
        if (inside.isNotEmpty()) return Pointed(inside.toSet())
        return Pointed(area = picture?.let { area.inside(it) })
    }

    /** The part of the picture that [pointed] is about, with a margin; all of it if nothing is. */
    fun part(pointed: Pointed): Rect? {
        val p = picture ?: return null
        val all = Rect(0, 0, p.width, p.height)
        if (pointed.area != null) return pointed.area
        if (pointed.pieces.isEmpty()) return all
        val r = Rect(pieces[pointed.pieces.first()].at)
        for (i in pointed.pieces) r.union(pieces[i].at)
        r.inset(-p.width / 25, -p.width / 25)
        return if (r.intersect(all)) r else all
    }

    /** This as what a note or a question is about, without the picture, which goes apart. */
    fun seen(pointed: Pointed): Seen {
        val texts = if (pointed.pieces.isNotEmpty()) pointed.pieces.sorted().map { pieces[it].text } else if (pointed.area != null) emptyList() else pieces.map { it.text }
        val text = texts.joinToString("\n")
        // A screen with hardly any text is a picture, a map, a video: what it shows says more
        val thin = pointed.pieces.isEmpty() && text.length < THIN && picture != null
        return Seen(app = app, title = title, uri = uri, text = if (thin) "" else text, pointed = pointed.any || camera, camera = camera)
    }

    /** The part of the picture that [pointed] is about, as a JPEG small enough to keep and to send. */
    fun jpeg(pointed: Pointed): ByteArray? {
        val p = picture ?: return null
        val r = part(pointed) ?: return null
        if (r.width() < 2 || r.height() < 2) return null
        val scale = minOf(1f, MAX_SIDE / maxOf(r.width(), r.height()).toFloat())
        val cut = Bitmap.createBitmap(p, r.left, r.top, r.width(), r.height(), Matrix().apply { setScale(scale, scale) }, true)
        return ByteArrayOutputStream().also { cut.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
    }

    private fun Rect.inside(p: Bitmap): Rect? = takeIf { it.intersect(0, 0, p.width, p.height) }

    companion object {
        private const val MAX_SIDE = 1600
        private const val THIN = 40
    }
}

/** The [Glimpse] the assistant has now. */
object Look {
    private val _current = MutableStateFlow<Glimpse?>(null)
    val current: StateFlow<Glimpse?> = _current.asStateFlow()

    fun set(glimpse: Glimpse?) {
        _current.value = glimpse
    }

    /**
     * The assistant was called over [screen]. Called again to come back to an answer, or to a photo
     * while speaking, it goes on with what that was about.
     */
    fun called(screen: Glimpse?, now: RecordingState) {
        val kept = _current.value
        if (kept != null && (now.request != null || now.phase != RecordingState.Phase.IDLE && kept.camera)) return
        _current.value = screen
    }

    /** Keeps [glimpse] with note [noteId], for the note's processing to work out what it means there. */
    fun save(store: NoteStore, noteId: Long, glimpse: Glimpse, pointed: Glimpse.Pointed) {
        val jpeg = glimpse.jpeg(pointed)
        val name = "seen-$noteId.jpg".takeIf { jpeg != null }
        if (jpeg != null) File(store.seenDir, name!!).writeBytes(jpeg)
        val seen = glimpse.seen(pointed).copy(noteId = noteId, picture = name)
        if (seen.text.isNotBlank() || name != null) store.setSeen(seen)
    }
}
