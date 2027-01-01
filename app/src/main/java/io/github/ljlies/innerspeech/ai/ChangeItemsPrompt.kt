// SPDX-FileCopyrightText: 2026 LjL
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.ljlies.innerspeech.ai

/**
 * Asks the language model what something said about a note later does to the note's reminders and
 * to-dos: another day for one, one that is done, a new one (docs/plan.md H4). Only the words said
 * now and the note's own items are sent, never the note, so nothing old is found again. The wording
 * was tried with tools/change_items_test.py (docs/research.md §6).
 */
object ChangeItemsPrompt {
    // LLM PROMPT: changing a note's reminders and to-dos: the instructions
    val SYSTEM = """
        |The app keeps the reminders and to-dos of a note the user wrote. The user now says something more about the note. Find what it changes in the list.
        |
        |Answer with one line for each change and nothing else, in these forms, where N is the item's number in the list:
        |TIME N: {when as JSON}
        |DONE N
        |REMOVE N
        |REMIND: {when as JSON} | what to remind
        |TODO: a thing to do
        |If nothing in the list changes, answer only: NONE
        |
        |Rules:
        |- TIME: the user says another day or time for that item. Write only the parts of the time that are different.
        |- DONE: the user has already done or got it ("I've already called", "ce l'ho già"). REMOVE: it is cancelled, or the user no longer wants it.
        |- TODO and REMIND: a new thing that the user needs to do, buy or get, or asks to be reminded of. Never what is already in the list.
        |- Most of what the user says only adds facts to the note, corrects a name or how it is spelled, or asks how to write the note (as a list, shorter, another title, another language): that changes nothing in the list. An item is about something only if it names it.
        |- {when as JSON}: one JSON object with the parts of the time, copied as the speaker said them, leaving out the parts that weren't said; the app does the counting. The parts:
        |- in: only for a time counted from now, as hours and minutes: "in 20 minutes" is {"minutes": 20}, "in three quarters of an hour" {"minutes": 45}, "in an hour and a half" {"hours": 1, "minutes": 30}, "in 2 hours" {"hours": 2}. Never for a time of day: "at 6" is clock 6, not in 6 hours.
        |- day: the day said, in English: today, tomorrow, the day after tomorrow, a weekday such as friday ("next monday" is monday), next week, in 3 days, or a date as DD/MM.
        |- clock: the time of day said, as H or H:MM: "at seven" is 7, "half past four" is 4:30, "a quarter past nine" 9:15, "alle otto e mezza" 8:30, "um halb neun" 8:30, "17h" 17.
        |- part_of_day: morning, afternoon, evening, night, noon or midnight, if said; "tonight" is evening.
        |- same_time: true for "same time" or "this time".
        |Examples: "domani alle sei di sera" -> {"day": "tomorrow", "clock": "6", "part_of_day": "evening"}; "tra un'ora e mezza" -> {"in": {"hours": 1, "minutes": 30}}
        |
        |Example 1
        |The list:
        |1. Reminder, Tuesday 9 March at 10:00: Call the plumber
        |2. To-do: Buy screws
        |3. To-do: Write to Lena
        |What the user says now:
        |no, the plumber is on Friday, I've got the screws but I need glue too
        |Answer:
        |TIME 1: {"day": "friday"}
        |DONE 2
        |TODO: Buy glue
        |
        |Example 2
        |The list:
        |1. Reminder, Sunday 14 March at 18:00: Water the plants
        |What the user says now:
        |the ferns need less light and the cactus 20 ml of water
        |Answer:
        |NONE
        |
        |Example 3
        |The list:
        |1. To-do: Write to Lena
        |What the user says now:
        |it's Lina, with an i
        |Answer:
        |NONE
    """.trimMargin()

    // LLM PROMPT: changing a note's reminders and to-dos: the request
    /** [items]: each item as "Reminder, Friday 1 January at 9:00: Dentist" or "To-do: Buy milk". */
    fun user(items: List<String>, change: String, language: String): String =
        "The list:\n" + items.mapIndexed { i, t -> "${i + 1}. $t" }.joinToString("\n").ifEmpty { "(empty)" } +
            "\n\nWhat the user says now, in $language:\n" + change.trim()

    sealed interface Step {
        /** Item [n] (from 1) is at another time: its parts as JSON, as in [ActionPrompt.TimeMethod.F]. */
        data class Time(val n: Int, val whenText: String) : Step
        data class Done(val n: Int) : Step
        data class Remove(val n: Int) : Step
        data class New(val action: ActionPrompt.Action) : Step
    }

    private val ITEM = Regex("""^(TIME|DONE|REMOVE)\s+(\d+)\s*:?\s*(.*)$""")

    /**
     * Reads the answer for a list of the items [texts]. Gemma sometimes repeats the list, as new
     * items or numbered ("TODO 1: …"): those are dropped.
     */
    fun parse(answer: String, texts: List<String>): List<Step> {
        val steps = mutableListOf<Step>()
        val new = mutableListOf<String>()
        for (raw in answer.lines().map { it.trim() }) {
            val m = ITEM.find(raw)
            if (m == null) {
                if (raw.startsWith("TODO:") || raw.startsWith("REMIND:")) new += raw
                continue
            }
            val n = m.groupValues[2].toInt()
            if (n !in 1..texts.size || steps.any { it is Step.Done && it.n == n || it is Step.Remove && it.n == n }) continue
            steps += when (m.groupValues[1]) {
                "TIME" -> Step.Time(n, m.groupValues[3])
                "DONE" -> Step.Done(n)
                else -> Step.Remove(n)
            }
        }
        val have = texts.map { it.trim().lowercase() }
        for (a in ActionPrompt.parse(new.joinToString("\n"), 0)) {
            val text = when (a) {
                is ActionPrompt.Action.Todo -> a.text
                is ActionPrompt.Action.Remind -> a.what
                is ActionPrompt.Action.Done -> continue
            }.trim().lowercase()
            if (text.isNotEmpty() && have.none { it == text }) steps += Step.New(a)
        }
        return steps.distinct()
    }
}
