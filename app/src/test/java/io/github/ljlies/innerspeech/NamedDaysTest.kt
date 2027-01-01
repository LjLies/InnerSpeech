// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech

import intime.TimeRange
import io.github.ljlies.innerspeech.ai.NamedDays
import io.github.ljlies.innerspeech.data.Change
import io.github.ljlies.innerspeech.data.Note
import io.github.ljlies.innerspeech.data.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

/** The days old notes name, as in LjL's log of 29 December 2026 (invented texts). */
class NamedDaysTest {
    private val said = LocalDateTime.of(2026, 12, 20, 18, 0) // a Sunday

    private fun dated(text: String, said: LocalDateTime = this.said) = NamedDays.dated(text, said)

    private fun note(text: String, title: String = "Note") =
        Note(1, said.toInstant(ZoneOffset.UTC).toEpochMilli(), title = title, body = text, stage = Stage.DONE)

    private fun day(day: Int) = LocalDateTime.of(2026, 12, day, 0, 0).let { TimeRange(it, it.plusDays(1)) }

    private fun elsewhere(note: Note, vararg ranges: TimeRange) = NamedDays.elsewhere(note, ranges.toList(), zone = ZoneOffset.UTC)

    @Test
    fun theDateGoesAfterTheWords() {
        assertEquals("- Buy shoes tomorrow (Monday 21 December 2026).", dated("- Buy shoes tomorrow."))
        assertEquals(
            "Domani (Monday 21 December 2026) devo portare la macchina dal meccanico e dopodomani (Tuesday 22 December 2026) ritirare il pacco.",
            dated("Domani devo portare la macchina dal meccanico e dopodomani ritirare il pacco."),
        )
    }

    @Test
    fun onlyDaysNamedByOtherWords() {
        for (text in listOf("The meeting is at 5.", "I saw Marco yesterday.", "Flour, butter, salt", "The insurance is due on 15 January.")) {
            assertEquals(text, dated(text))
        }
    }

    @Test
    fun tomorrowSaidInTheNightIsTheDayAlreadyBegun() {
        assertEquals("Look it up tomorrow (Tuesday 29 December 2026).", dated("Look it up tomorrow.", LocalDateTime.of(2026, 12, 29, 0, 24)))
    }

    @Test
    fun aNoteAboutAnotherDayIsElsewhere() {
        val shoes = note("Buy shoes tomorrow.")
        assertTrue(elsewhere(shoes, day(30)))
        assertFalse(elsewhere(shoes, day(21)))
        // Either of two readings will do
        assertFalse(elsewhere(shoes, day(30), day(21)))
        assertTrue(elsewhere(note("Buy shoes.", title = "Shoes tomorrow"), day(30)))
        // One of its days is enough, and so is part of it
        assertFalse(elsewhere(note("Domani il meccanico, dopodomani il pacco."), day(22)))
        assertFalse(elsewhere(shoes, TimeRange(said.plusDays(1), said.plusDays(1).plusHours(2))))
        assertFalse(elsewhere(shoes, TimeRange(null, said.plusDays(2))))
    }

    @Test
    fun aNoteThatNamesNoDayCanAnswerAboutAny() {
        assertFalse(elsewhere(note("Giulia would like a blue wool scarf."), day(30)))
    }

    @Test
    fun aDaySaidInAChangeCountsFromTheChange() {
        val before = Change.Snapshot("Dentist", "The dentist is on Wednesday at 15:00. Buy shoes today.", "", emptyList(), true, false, emptyList(), emptyList())
        val change = Change(
            1, 1, said.plusDays(9).toInstant(ZoneOffset.UTC).toEpochMilli(), "No, the dentist is tomorrow.", state = Change.State.DONE, before = before,
        )
        val note = note("The dentist is tomorrow at 15:00. Buy shoes today.")
        assertEquals(
            "The dentist is tomorrow at 15:00 (Wednesday 30 December 2026). Buy shoes today (Sunday 20 December 2026).",
            NamedDays.dated(note.body, said, later = NamedDays.later(note, listOf(change), ZoneOffset.UTC)),
        )
        assertFalse(NamedDays.elsewhere(note, listOf(day(30)), zone = ZoneOffset.UTC, changes = listOf(change)))
        // The note said "tomorrow" before the change too: its own day
        val already = change.copy(before = before.copy(body = "The dentist is tomorrow."))
        assertTrue(NamedDays.elsewhere(note("The dentist is tomorrow at 15:00."), listOf(day(30)), zone = ZoneOffset.UTC, changes = listOf(already)))
    }
}
