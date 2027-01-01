#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 LjL
# SPDX-License-Identifier: GPL-3.0-or-later
"""
Tries the prompt that finds what a later change to a note does to its reminders and to-dos
(docs/plan.md H4) on Gemma 4 E2B with the LiteRT-LM Python package (pip install litert-lm==0.21.0).

    python tools/change_items_test.py MODEL.litertlm PROMPT.txt [dev|new|fresh|all] [-v]

An expected answer is a set of lines; "|" alternatives are accepted, in regular expressions.
"""
import re
import sys
import time

import litert_lm

R = "Reminder"
T = "To-do"
# (language, items, what is said now, expected lines as regular expressions, in any order)
DEV = [
    ("English", ["Reminder, Wednesday 30 December at 15:00: Dentist"], "Actually the dentist is on Thursday, not Wednesday.", [r'TIME 1: .*"thursday"']),
    ("Italian", ["Reminder, martedì 5 gennaio alle 9:00: Idraulico per la perdita"], "Anzi, viene di pomeriggio alle quattro.", [r'TIME 1: .*"(4|16)(:00)?"']),
    ("English", ["To-do: Buy milk", "To-do: Buy eggs", "To-do: Buy bread"], "I've already got the eggs. I need butter too.", ["(DONE|REMOVE) 2", "TODO: .*[Bb]utter"]),
    ("Italian", ["To-do: Comprare Dune", "To-do: Comprare Il nome della rosa"], "No, Dune ce l'ho già, toglilo. Aggiungi Piranesi.", ["(DONE|REMOVE) 1", "TODO: .*Piranesi"]),
    ("English", ["Reminder, tomorrow at 10:00: Call Sara about the press release"], "Her name is spelled Sarah, with an h.", ["NONE"]),
    ("English", ["To-do: Do the website"], "Make it a bulleted list.", ["NONE"]),
    ("English", ["Reminder, Friday 1 January at 9:00: Check flight prices"], "Also, the hotel is booked for three nights, from the 14th.", ["NONE"]),
    ("Italian", ["Reminder, domani alle 18:00: Chiamare Anna"], "Anna l'ho già sentita.", ["(DONE|REMOVE) 1"]),
    ("Italian", ["To-do: Mandare il preventivo a Federica"], "Il budget è cinquemila, non quattromila.", ["NONE"]),
    ("English", [], "Remind me on Monday at nine to send it.", [r'REMIND: .*"monday".*\| .*[Ss]end']),
    ("Italian", ["Reminder, sabato 2 gennaio alle 20:00: Cena da Paolo"], "Il dolce lo porta Giulia, io solo il vino.", ["NONE|TODO: .*vino"]),
    ("English", ["Reminder, Monday 4 January at 8:00: Take the car to the garage", "To-do: Buy a present for Anna"], "The present has to be ready for Saturday.", [r'TIME 2: .*"saturday"']),
]
NEW = [
    ("English", ["Reminder, Tuesday 5 January at 11:00: Call the bank", "Reminder, Tuesday 5 January at 15:00: Pick up the parcel"], "The bank can wait until Thursday.", [r'TIME 1: .*"thursday"']),
    ("Italian", ["Reminder, lunedì 4 gennaio alle 10:00: Riunione con Giorgio"], "La riunione è stata annullata.", ["REMOVE 1"]),
    ("Italian", ["To-do: Comprare le crocchette per il gatto", "To-do: Prenotare il controllo dal veterinario"], "Il controllo l'ho prenotato.", ["(DONE|REMOVE) 2"]),
    ("English", ["To-do: Order the UART cable"], "Valetudo, V-A-L-E-T-U-D-O.", ["NONE"]),
    ("English", ["To-do: Fix the gate"], "Translate this to Italian.", ["NONE"]),
    ("Italian", ["Reminder, giovedì 7 gennaio alle 17:30: Dentista"], "Ricordamelo un'ora prima.", [r"TIME 1: .*(16|4):30.*"]),
    ("English", ["Reminder, Saturday 2 January at 9:00: Pancake breakfast"], "It was 250 grams, and add a pinch of salt.", ["NONE"]),
    ("German", ["Reminder, Montag 4. Januar um 10:00: Termin beim Zahnarzt"], "Nicht um 10, um 11 Uhr.", [r'TIME 1: .*"11(:00)?"']),
    ("Italian", ["To-do: Comprare il latte"], "E mi servono anche le pile.", ["TODO: .*[Pp]ile"]),
    ("English", ["Reminder, Friday 8 January at 14:00: Ask John about the report"], "He said the report is mostly about server costs.", ["NONE"]),
]

# Written after the wording was settled, never used to change it
FRESH = [
    ("English", ["Reminder, Monday 4 January at 9:00: Return the Covid tests", "To-do: Ask for the receipt"], "I have until Wednesday for the tests.", [r'TIME 1: .*"wednesday"']),
    ("Italian", ["Reminder, venerdì 8 gennaio alle 15:00: Parrucchiere"], "Il parrucchiere è alle cinque, non alle tre.", [r'TIME 1: .*"(5|17)(:00)?"']),
    ("Italian", ["To-do: Comprare latte", "To-do: Comprare carta igienica"], "La carta igienica non serve più.", ["(DONE|REMOVE) 2"]),
    ("English", ["To-do: Renew the passport", "To-do: Book the flight"], "The flight is booked, 120 euros with the bag.", ["DONE 2"]),
    ("Italian", ["Reminder, domenica 10 gennaio alle 7:00: Gita in montagna"], "Portare anche i bastoncini, e il pranzo costa quindici euro.", ["NONE|TODO: .*bastoncini"]),
    ("English", ["To-do: Learn the song"], "It's in D minor, and the chorus repeats three times.", ["NONE"]),
    ("English", ["Reminder, Saturday 9 January at 20:00: Dinner with Mia"], "Dinner is cancelled, remind me on Sunday at noon to call Mia.", ["REMOVE 1", r'REMIND: .*"sunday".*\| .*Mia']),
    ("Italian", ["To-do: Chiamare l'assicurazione"], "Metti un titolo più corto.", ["NONE"]),
    ("Spanish", ["To-do: Comprar pan"], "Añade tomates y quita el pan.", ["(DONE|REMOVE) 1", "TODO: .*[Tt]omates"]),
    ("English", ["Reminder, Tuesday 12 January at 18:00: Yoga class"], "It moved to next week, same time.", [r'TIME 1: .*(next week|same_time|tuesday)']),
]


def effective(lines, items):
    """The answer's lines without those that change nothing, as the app reads them (ChangeItemsPrompt)."""
    out = []
    for x in lines:
        if re.match(r"(TIME|DONE|REMOVE) \d+\b|REMIND: \{.*\} *\| *\S", x):
            clock = re.search(r'"clock": "(\d+)(?::(\d+))?"', x)
            n = re.match(r"TIME (\d+)", x)
            if n and clock and "in" not in x and 1 <= int(n[1]) <= len(items):
                old = items[int(n[1]) - 1]
                day = re.search(r'"day": "([^"]+)"', x)
                if f" {int(clock[1])}:{clock[2] or '00'}:" in old and (not day or day[1].lower() in old.lower()):
                    continue
            out.append(x)
        elif x.startswith("TODO: ") and not any(x[6:].strip().lower() in i.lower() for i in items):
            out.append(x)
    return out or ["NONE"]


def request(language, items, change):
    """As ChangeItemsPrompt.user() writes it."""
    listed = "\n".join(f"{i}. {t}" for i, t in enumerate(items, 1)) or "(empty)"
    return f"The list:\n{listed}\n\nWhat the user says now, in {language}:\n{change}"


def main():
    args = [a for a in sys.argv[1:] if a != "-v"]
    cases = {"dev": DEV, "new": NEW, "fresh": FRESH, "all": DEV + NEW + FRESH}[args[2] if len(args) > 2 else "dev"]
    system = open(args[1]).read().strip()
    engine = litert_lm.Engine(args[0], backend=litert_lm.Backend.CPU(), max_num_tokens=4096)
    right = 0
    for i, (language, items, change, expected) in enumerate(cases):
        conv = engine.create_conversation(
            system_message=system, sampler_config=litert_lm.SamplerConfig(top_k=1, top_p=1.0, temperature=0.0), max_output_tokens=300)
        start = time.time()
        answer = "".join(c.get("text", "") for c in conv.send_message(request(language, items, change))["content"]).strip()
        conv.close()
        lines = [x.strip() for x in answer.splitlines() if x.strip()]
        kept = effective(lines, items)
        ok = len(kept) == len(expected) and all(any(re.match(e, x) for x in kept) for e in expected)
        right += ok
        if not ok or "-v" in sys.argv:
            print(f"--- [{i}] {items} + {change}: {'ok' if ok else 'WRONG'} ({time.time() - start:.1f} s)")
            print("\n".join("    " + x for x in lines), flush=True)
    print(f"{right} of {len(cases)} right")


if __name__ == "__main__":
    main()
