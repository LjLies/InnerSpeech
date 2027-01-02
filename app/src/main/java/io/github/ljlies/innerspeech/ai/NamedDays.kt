// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.ai

import intime.InTime
import intime.TimeRange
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

    /** The days [text] names, said at [said]. A time of day alone ("at 5") names none, nor does a past day ("yesterday"). */
    fun of(text: String, said: LocalDateTime, night: Night.Window = Night.Window.DEFAULT): List<Named> =
        InTime.analyse(text, null, said).times.mapNotNull { t ->
            val p = t.parts
            val day = p.day
            if (t.past || day == null && p.anchor?.day == null && p.inSpan?.hasDate != true) return@mapNotNull null
            val at = InTime.resolve(night.asSlept(p, said), said).start ?: return@mapNotNull null
            Named(at.toLocalDate(), t.start, t.end, relative = day == null || '/' !in day)
        }.sortedBy { it.start }

    /** [text] with the date after each day it names by other words: "buy shoes tomorrow (Monday 21 December 2026)". */
    fun dated(text: String, said: LocalDateTime, night: Night.Window = Night.Window.DEFAULT): String =
        of(text, said, night).filter { it.relative }.foldRight(StringBuilder(text)) { named, out ->
            out.insert(named.end, " (${DAY.format(named.day)})")
        }.toString()

    /** Whether [note] names days, and none of them is in one of [ranges]: it's about another time. */
    fun elsewhere(note: Note, ranges: List<TimeRange>, night: Night.Window = Night.Window.DEFAULT, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val said = Instant.ofEpochMilli(note.created).atZone(zone).toLocalDateTime()
        val days = (of(note.displayTitle, said, night) + of(note.displayBody, said, night)).map { it.day }
        return days.isNotEmpty() && days.none { day -> ranges.any { it.touches(day) } }
    }

    private fun TimeRange.touches(day: LocalDate): Boolean {
        val from = from
        val to = to
        return (from == null || from < day.plusDays(1).atStartOfDay()) && (to == null || to > day.atStartOfDay())
    }
}
