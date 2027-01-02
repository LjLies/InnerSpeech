#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 LjL
# SPDX-License-Identifier: GPL-3.0-or-later
"""
Old notes that say "tomorrow" (LjL's log, 29 December 2026: "what do I have to do tomorrow?" was
answered with "buy shoes tomorrow", said nine days earlier), on invented notes; results in
docs/research.md section 7. Needs the LiteRT-LM Python package (pip install litert-lm numpy).

    python tools/ask_other_days_test.py MODELS_DIR [before|after] [tried|held-out|empty|empty-held-out|notes]

"tried" and "held-out" are questions about a time with nothing due or written then; it is now
Tuesday 29 December 2026, 00:28, and "tomorrow" is taken as the 30th so that the same questions stay
empty. "empty" and "empty-held-out" are those of ask_range_test.py, with its notes. "notes" are
questions that name no time: when something in a note was to be, and other facts.

"before" gives the model the notes the search found, with the line saying that nothing is there.
"after" first asks whether the question only asks what there is at that time (yes: nothing found),
then leaves out the notes that name other days and not that one, and writes the date after days named by other words.
Days named in the notes are marked {words|date}, as InTime reads them (ai/NamedDays.kt); {words|=date}
when the words are the date itself, which isn't written again.

An answer about a time with nothing in it passes when it cites nothing or is NOT FOUND; the
others when they cite the right note and have the word given, if there is one.
"""
import datetime as dt
import re
import sys
import time

import litert_lm
import numpy as np

import ask_range_test as ranges
from ask_topic_test import ASK, brackets, meaning_query

# AskPrompt.ONLY_WHAT_THERE_IS
ONLY = """You are given a question a person asks their own voice notes, and the time it names. Does it only ask what there is at that time: which notes, reminders, appointments or things to do? Answer YES. Or does it ask for something else, such as an idea, a fact or advice, that a note from any other day could answer? Answer NO. Answer with one word."""


def d(day, hour=0, minute=0, month=12, year=2026):
    return dt.datetime(year, month, day, hour, minute)


# written at, category, title, text
NOTES = {
    "claude": (d(19, 23), "Coding projects", 'To-do list reminder', '- Check back with Claude {tomorrow morning|2026-12-20}\n- And then again one hour later'),
    "asr": (d(20, 10), "App coding", 'Speech recognition note on text', 'The speech recognition writes the text too late when I stop talking. Look at it {tomorrow|2026-12-21}.'),
    "shoes": (d(20, 18), "Shopping", 'Buy Shoes {Tomorrow|2026-12-21}', '- Buy shoes {tomorrow|2026-12-21}.'),
    "bread": (d(21, 19), "Shopping", "{Tomorrow's|2026-12-22} Shopping List", '- Buy bread {tomorrow|2026-12-22}\n- Buy butter'),
    "assist": (d(21, 9), "App coding", 'Improve app assistant feature', '{The day after tomorrow|2026-12-23} I need to improve the assistant part of the app.'),
    "later": (d(22, 15), "Personal Planning", 'Do something {tomorrow|2026-12-23} later', '{Tomorrow|2026-12-23}, later in the day, I have to call the landlord about the heating.'),
    "domani": (d(16, 20), "Personal Planning", 'Ricordi {per domani|2026-12-17}', '{Domani|2026-12-17} devo portare la macchina dal meccanico e {dopodomani|2026-12-18} ritirare il pacco.'),
    "latte": (d(21, 20), "Shopping", 'Latte {per domani|2026-12-22}', 'Comprare il latte {per domani|2026-12-22}.'),
    "engine": (d(25, 11), "App coding", 'App transcription and engine speed', "The transcription engine got faster after the update, I think it's the cache."),
    "book": (d(8, 21), "Books", 'Book from Elena', "Elena told me to read The Leopard, she says it's better than the film."),
    "soup": (d(12, 13), "Cooking", 'Zuppa di lenticchie', 'Soffritto di cipolla, carota e sedano, poi le lenticchie e una foglia di alloro. Cuocere 40 minuti.'),
    "gift": (d(19, 17), "Gifts", 'Gift for Giulia', 'Giulia would like a blue wool scarf, not too expensive.'),
    "washer": (d(16, 19), "Home", 'Lavatrice rumorosa', 'La lavatrice fa un rumore forte durante la centrifuga. Controllare il filtro.'),
    "tiny": (d(29, 0, 24), "App coding", 'Tiny ASR comparison', '{Tomorrow in the afternoon|2026-12-29}, look up how tiny ASR could be used in the app.'),
}

# The titles and texts of ask_range_test.py's notes that name days
RANGE_TEXTS = {
    "blood": ('Blood test', 'I have a blood test {on the 10th at 8|=2026-12-10}, on an empty stomach.'),
    "plumber": ('Plumber {on Tuesday|2026-12-15}', 'The plumber comes {next Tuesday at 11|2026-12-15} for the kitchen sink.'),
    "dentist": ('Dentist appointment', 'I have the dentist {on Thursday at 10|2026-12-24}.'),
    "car": ('Tyres', 'The garage said the front tyres will last until spring. Remind me {on Monday the 28th|=2026-12-28} to book the change.'),
    "vet": ('Vet for Micio', 'Portare Micio dal veterinario {mercoledì 30 alle 16|=2026-12-30}.'),
    "call": ('Call Dad {tonight|2026-12-23}', 'Remind me to call Dad {tonight at 9|2026-12-23} about {Christmas|=2026-12-25} lunch.'),
}

TOMORROW, AFTER = (d(30), d(31)), (d(31), d(1, month=1, year=2027))
SATURDAY, WEEKEND = (d(2, month=1, year=2027), d(3, month=1, year=2027)), (d(2, month=1, year=2027), d(4, month=1, year=2027))
NEXT_WEEK = (d(4, month=1, year=2027), d(11, month=1, year=2027))

# question, range, the right note (none: nothing found)
TRIED = [
    ("What do I have to do tomorrow?", TOMORROW, ""),
    ("What do I need to do the day after tomorrow?", AFTER, ""),
    ("Is there anything to buy tomorrow?", TOMORROW, ""),
    ("What reminders do I have for tomorrow?", TOMORROW, ""),
    ("Do I have to call someone tomorrow?", TOMORROW, ""),
    ("What's on my list for the day after tomorrow?", AFTER, ""),
    ("Cosa devo fare domani?", TOMORROW, ""),
    ("Cosa devo fare dopodomani?", AFTER, ""),
    ("Devo comprare qualcosa domani?", TOMORROW, ""),
    ("Che impegni ho domani?", TOMORROW, ""),
    ("Was muss ich morgen machen?", TOMORROW, ""),
    ("What do I have to do this weekend?", WEEKEND, ""),
    ("What could I cook tomorrow?", TOMORROW, "soup"),
    ("Which book could I start tomorrow?", TOMORROW, "book"),
    ("What could I give Giulia tomorrow?", TOMORROW, "gift"),
    ("Cosa posso controllare sulla lavatrice domani?", TOMORROW, "washer"),
    ("Che regalo posso comprare a Giulia domani?", TOMORROW, "gift"),
]
# Written after the wording was settled
HELD_OUT = [
    ("What's planned for tomorrow?", TOMORROW, ""),
    ("Am I busy the day after tomorrow?", AFTER, ""),
    ("Anything I should remember for tomorrow?", TOMORROW, ""),
    ("Do I have to go anywhere on Saturday?", SATURDAY, ""),
    ("Do I have to pay anything next week?", NEXT_WEEK, ""),
    ("Ho qualcosa in programma per dopodomani?", AFTER, ""),
    ("Devo chiamare qualcuno la settimana prossima?", NEXT_WEEK, ""),
    ("Cosa c'è da fare sabato?", SATURDAY, ""),
    ("Muss ich morgen etwas einkaufen?", TOMORROW, ""),
    ("Qu'est-ce que je dois faire demain ?", TOMORROW, ""),
    ("¿Tengo algo que hacer mañana?", TOMORROW, ""),
]
# No time in the question: the right note, and a word the answer must have
ABOUT_NOTES = [
    ("When did I want to buy shoes?", "shoes", "21"),
    ("When should I improve the assistant?", "assist", "23"),
    ("Quando dovevo portare la macchina dal meccanico?", "domani", "17"),
    ("When do I have to call the landlord?", "later", "23"),
    ("Quando devo comprare il latte?", "latte", "22"),
    ("When was I supposed to check back with Claude?", "claude", "20"),
    ("When did I plan to buy bread?", "bread", "22"),
    ("Quando dovevo ritirare il pacco?", "domani", "18"),
    ("What day did I want to look at the late speech text?", "asr", "21"),
    ("When do I have to look up tiny ASR?", "tiny", "29"),
    ("Che giorno dovevo comprare il latte?", "latte", "22"),
    ("What did I want to call the landlord about?", "later", "heating"),
    ("Dove devo portare la macchina?", "domani", "meccanico"),
    ("What's on my shopping list?", "bread", "butter"),
    ("What is wrong with the speech recognition?", "asr", "late"),
    ("Which book did Elena recommend?", "book", "leopard"),
    ("What part of the app needs improving?", "assist", "assist"),
]

MARK = re.compile(r"\{([^|{}]*)\|(=?)([\d-]+)}")


def plain(text):
    return MARK.sub(lambda m: m[1], text)


def dated(text):
    """NamedDays.dated."""
    return MARK.sub(lambda m: m[1] if m[2] else f"{m[1]} ({ranges.day(dt.datetime.fromisoformat(m[3]))})", text)


def elsewhere(note, asked):
    """NamedDays.elsewhere."""
    days = [dt.datetime.fromisoformat(m[3]) for m in MARK.finditer(note[2] + "\n" + note[3])]
    return bool(days) and not any((r[0] is None or r[0] < x + dt.timedelta(days=1)) and (r[1] is None or r[1] > x) for x in days for r in asked)


def main(models, way, name):
    if name.startswith("empty"):
        now = ranges.NOW
        notes = {k: (n[0], n[1], *RANGE_TEXTS.get(k, (n[2], n[3]))) for k, n in ranges.NOTES.items()}
        cases = [(c[0], [x for x in (c[2], c[1]) if x], " ".join(c[3:]), "")
                 for c in (ranges.EMPTY_CASES if name == "empty" else ranges.EMPTY_HELD_OUT)]
    else:
        now, notes = d(29, 0, 28), NOTES
        cases = [(q, [], right, word) for q, right, word in ABOUT_NOTES] if name == "notes" else \
            [(q, [r], right, "") for q, r, right in (TRIED if name == "tried" else HELD_OUT)]
    emb = litert_lm.EmbeddingEngine(f"{models}/embeddinggemma-2-text-270m.litertlm")

    def vec(t):
        v = np.array(emb.compute_embedding(t).embedding)
        return v / np.linalg.norm(v)

    vectors = {k: vec(f"{n[1]}: {plain(n[2])}\n{plain(n[3])}") for k, n in notes.items()}
    gemma = litert_lm.Engine(f"{models}/gemma-4-E2B-it.litertlm", backend=litert_lm.Backend.CPU(), max_num_tokens=4096)
    greedy = litert_lm.SamplerConfig(top_k=1, top_p=1.0, temperature=0.0)

    def generate(system, user, tokens=200):
        c = gemma.create_conversation(system_message=system, sampler_config=greedy, max_output_tokens=tokens)
        try:
            return "".join(getattr(x, "text", "") for x in c.send_message(user).contents).strip()
        finally:
            c.close()

    text = dated if way == "after" else plain
    passed, count, start = [0, 0], [0, 0], time.time()
    for q, asked, right, word in cases:
        v = vec(meaning_query(q))
        found = sorted(notes, key=lambda k: -float(v @ vectors[k]))
        if way == "after" and asked and generate(ONLY, f"Question: {q}", 5).upper().startswith("YES"):
            found, a = [], "(only asks what there is) NOT FOUND"
        else:
            if way == "after" and asked:
                found = [k for k in found if not elsewhere(notes[k], asked)]
            found = found[:5]
            user = f"Today: {ranges.day(now)}\n\nNotes:\n" + "\n\n".join(
                f"[{i + 1}] {ranges.day(notes[k][0])} · {notes[k][1]}: {text(notes[k][2])}\n{text(notes[k][3])}" for i, k in enumerate(found))
            if asked:
                user += "\n\n" + ranges.EMPTY.replace("{time}", " or ".join(ranges.spoken(r) for r in asked))
            a = generate(ASK, f"{user}\n\nQuestion: {q}")
        cited = {found[int(x) - 1] for m in brackets.findall(a) for x in m.split(",") if 0 < int(x) <= len(found)}
        nf = "NOT FOUND" in a.upper()
        ok = not nf and bool(cited & set(right.split())) and word in a.lower() if right else nf or not cited
        passed[bool(right)] += ok
        count[bool(right)] += 1
        print(f"{'OK ' if ok else 'BAD'} {q}\n      right={right.split()} cited={sorted(cited)}\n      {a!r}", flush=True)
    print(f"##### {name}, {way}: nothing there {passed[0]} of {count[0]}, an answer in the notes {passed[1]} of {count[1]}; "
          f"{(time.time() - start) / len(cases):.1f} s on average")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else "after", sys.argv[3] if len(sys.argv) > 3 else "tried")
