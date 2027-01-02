// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.ai

import intime.InTime
import intime.Parts
import intime.TimeRange
import io.github.ljlies.innerspeech.data.Change
import io.github.ljlies.innerspeech.data.Night
import io.github.ljlies.innerspeech.data.Note
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The days a note's own words name ("buy shoes tomorrow"), worked out by InTime from when the note
 * was recorded. Gemma takes an old note's "tomorrow" for the question's, and doesn't work the day
 * out even with both dates in front of it (LjL's log, 29 December; docs/research.md section 7).
 */
object NamedDays {
    /** A day named in a text, by the words from [start] to [end]; [relative] unless they give the date itself. */
    data class Named(val day: LocalDate, val start: Int, val end: Int, val relative: Boolean)

    private val DAY = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.ENGLISH)

    /**
     * When a day that [note] names was said, if that was in one of the [changes] made to it and not in
     * the note itself: "the dentist is tomorrow", said of last week's note. Compared by the day, not by
     * the words, since the note may say it differently ("tomorrow at 15:00") or in another language.
     */
    fun later(note: Note, changes: List<Change>, zone: ZoneId = ZoneId.systemDefault()): (Parts) -> LocalDateTime? {
        fun named(text: String, at: LocalDateTime) = InTime.analyse(text, null, at).times.map { it.parts.named() }.toSet()
        val added = changes.filter { it.noteId == note.id && it.before != null }.map { c ->
            val at = Instant.ofEpochMilli(c.at).atZone(zone).toLocalDateTime()
            at to named(c.text, at) - named("${c.before?.title}\n${c.before?.body}", at)
        }
        return { day -> added.lastOrNull { day.named() in it.second }?.first }
    }

    /** What these say of the day, without the hour. */
    private fun Parts.named() = Triple(day, anchor?.day, inSpan)

    /** The days [text] names, said at [said], or for some at the time that [later] gives. A time of day alone ("at 5") names none, nor does a past day ("yesterday"). */
    fun of(text: String, said: LocalDateTime, night: Night.Window = Night.Window.DEFAULT, later: (Parts) -> LocalDateTime? = { null }): List<Named> =
        InTime.analyse(text, null, said).times.mapNotNull { t ->
            val p = t.parts
            val day = p.day
            if (t.past || day == null && p.anchor?.day == null && p.inSpan?.hasDate != true) return@mapNotNull null
            val from = later(p) ?: said
            val at = InTime.resolve(night.asSlept(p, from), from).start ?: return@mapNotNull null
            Named(at.toLocalDate(), t.start, t.end, relative = day == null || '/' !in day)
        }.sortedBy { it.start }

    /** [text] with the date after each day it names by other words: "buy shoes tomorrow (Monday 21 December 2026)". */
    fun dated(text: String, said: LocalDateTime, night: Night.Window = Night.Window.DEFAULT, later: (Parts) -> LocalDateTime? = { null }): String =
        of(text, said, night, later).filter { it.relative }.foldRight(StringBuilder(text)) { named, out ->
            out.insert(named.end, " (${DAY.format(named.day)})")
        }.toString()

    /** Whether [note] names days, and none of them is in one of [ranges]: it's about another time. */
    fun elsewhere(
        note: Note, ranges: List<TimeRange>, night: Night.Window = Night.Window.DEFAULT, zone: ZoneId = ZoneId.systemDefault(), changes: List<Change> = emptyList(),
    ): Boolean {
        val later = later(note, changes, zone)
        val said = Instant.ofEpochMilli(note.created).atZone(zone).toLocalDateTime()
        val days = (of(note.displayTitle, said, night, later) + of(note.displayBody, said, night, later)).map { it.day }
        return days.isNotEmpty() && days.none { day -> ranges.any { it.touches(day) } }
    }

    private fun TimeRange.touches(day: LocalDate): Boolean {
        val from = from
        val to = to
        return (from == null || from < day.plusDays(1).atStartOfDay()) && (to == null || to > day.atStartOfDay())
    }
}
