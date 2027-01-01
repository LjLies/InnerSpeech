#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 LjL
# SPDX-License-Identifier: GPL-3.0-or-later
"""
Tries ways of telling Gemma 4 E2B that a word in a note was misheard before (docs/plan.md J12), with
the LiteRT-LM Python package (pip install litert-lm==0.21.0).

    python tools/glossary_test.py MODEL.litertlm WAY... [dev|held|all] [-v]

WAY: "none"; "before" or "after", a hint in the tidying request, before or after the note; "apart", a
request of its own. The hint names only the glossary's pairs whose misheard word is in the note. Half of
the notes mean the glossary's word; the other half, the word that is written.

    python tools/glossary_test.py MODEL.litertlm keep

tells corrections worth remembering (misheard words) from facts that changed in one note.
"""
import pathlib
import re
import sys
import textwrap
import time

import litert_lm

CATS = "Coding projects, Health, Shopping, Home, Travel, Work, Cooking"
# (language, transcript, the glossary's pairs whose misheard word is in it, whether it was misheard)
DEV = [
    ("English", "Later today I need to ask cloud to fix the bug in the search and then check what it wrote.", [("cloud", "Claude")], True),
    ("English", "We should back up the photos to the cloud because the phone is almost full.", [("cloud", "Claude")], False),
    ("Italian", "Chiedi a cloud di aggiornare la pagina del progetto e di scrivere i test.", [("cloud", "Claude")], True),
    ("Italian", "Le foto sono tutte sul cloud, quindi posso cancellarle dal telefono.", [("cloud", "Claude")], False),
    ("English", "Meeting with Sara went well, she will send the contract by Friday.", [("Sara", "Sarah")], True),
    ("English", "The new version of valid dude is out, I want to put it on the robot vacuum this weekend.", [("valid dude", "Valetudo")], True),
    ("English", "I keep forgetting that Jamma runs on the phone, so the battery drains when it writes the notes.", [("Jamma", "Gemma")], True),
    ("English", "I lose habits quickly when I travel, so I want to keep walking every morning.", [("lose habits", "Loop Habits")], False),
    ("English", "Export the data from lose habits and put it in a spreadsheet.", [("lose habits", "Loop Habits")], True),
    ("Italian", "Se puoi aiutami a portare la spesa perché le borse sono pesanti.", [("aiutami", "AiutaMi")], False),
    ("Italian", "Dobbiamo aggiungere le allergie alla scheda del paziente in aiutami prima della prossima versione.", [("aiutami", "AiutaMi")], True),
    ("English", "The voice sounds strange, maybe the DTS engine needs another voice for Italian.", [("DTS", "TTS")], True),
    ("English", "The doctor said I should take the cortisone for five days and then see him again.", [("doctor said", "Doxycycline")], False),
    ("English", "I saw a parrot in the garden this morning, it must have escaped from someone.", [("parrot", "Parakeet")], False),
]
HELD = [
    ("English", "Write to Marta that the parrot model makes mistakes with names, so we should try the other one for speech recognition.", [("parrot", "Parakeet")], True),
    ("Italian", "Domani devo passare da Brico per le viti e poi da Ichea per la lampada.", [("Ichea", "Ikea")], True),
    ("English", "There is a big cloud over the hill, so I should take the washing in.", [("cloud", "Claude")], False),
    ("English", "Cloud said that the function was wrong, but I think the test was wrong.", [("cloud", "Claude")], True),
    ("Italian", "La riunione con Gianni Cola è spostata a martedì, bisogna avvisare tutti.", [("Gianni Cola", "Gianicolo")], False),
    ("Italian", "Vediamoci al Gianni Cola alle sette, da lì si vede tutta Roma.", [("Gianni Cola", "Gianicolo")], True),
    ("English", "I have to take my met for men with dinner, not before.", [("met for men", "metformin")], True),
    ("English", "We met for men's singles at the tennis club and then had lunch.", [("met for men", "metformin")], False),
    ("English", "Buy some key wee, apples and a lemon for the fruit salad.", [("key wee", "kiwi")], True),
    ("Italian", "Ho chiesto a Home Assistant di spegnere le luci ma note red non funziona più.", [("note red", "Node-RED")], True),
    ("Italian", "Le note red wine sulla bottiglia dicono di servirlo a diciotto gradi.", [("note red", "Node-RED")], False),
    ("English", "The apartment in Lisbon is near the cathedral, ask Joan for the keys.", [("Joan", "João")], True),
    ("English", "Ask cloud whether jamma can read the whole note at once.", [("cloud", "Claude"), ("jamma", "Gemma")], True),
    ("English", "Move everything from the old computer to the cloud, then ask Sara if she can still open it.", [("cloud", "Claude")], False),
]

# LLM PROMPT: the hint, in the tidying request
def hint(pairs):
    return "\n".join(f'Speech recognition has written "{a}" before when the speaker said "{b}". If that\'s what was said here, write "{b}"; if "{a}" makes sense as it is, keep it.' for a, b in pairs)

# LLM PROMPT: the hint, asking for the decision first, which the app can then apply everywhere
def line(pairs):
    return "Speech recognition often mishears these words in this person's notes:\n" + "\n".join(f'"{a}" can be "{b}"' for a, b in pairs) + (
        "\nStart your answer, before TITLE, with a line for each that says what the speaker meant in this note, judging by what the sentence is about:\n"
        + "\n".join(f"HEARD {a}: {a} or {b}" for a, b in pairs) + "\nThen write the note with the word they meant.")


# LLM PROMPT: the hint, shorter
def short(pairs):
    return "Speech recognition often mishears words of this person. In this note, " + ", and ".join(f'"{a}" is probably "{b}"' for a, b in pairs) + ": write it so, unless the sentence only makes sense with the word as it is."


# LLM PROMPT: which word was said, one question for each pair
CHOOSE = "A voice note was transcribed by speech recognition, which sometimes writes other words in place of those that were said. You are asked about one place in the note: decide which words the speaker said there, by what the sentence is about. Answer with A or B only."

# LLM PROMPT: the same, as a request of its own
APART = """You check a voice note transcribed by speech recognition. You are told which words it has written before in place of others that the speaker said. For each, decide what the speaker said in this note: the sentence must make sense with it. Answer with one line for each, and nothing else:
the words as written => the words that were said
If a word was written right, repeat it: cloud => cloud"""

# LLM PROMPT: whether a correction is worth remembering
KEEP = """The author of a voice note corrected a word in it. Say the old and the new word aloud and compare them.
MISHEARD: they sound almost the same, or are two spellings of one name. Speech recognition wrote it wrong, and may do so again in other notes.
FACT: they sound different. The word was heard right, but the author had it wrong or changed their mind: another day, number, place, person or thing. Two days, two numbers, two foods or two people with different names are always FACT.

Was: Jon. Now: John. Answer: MISHEARD
Was: butter. Now: cheese. Answer: FACT
Was: pie chart. Now: PyTorch. Answer: MISHEARD
Was: Peter. Now: Lucy. Answer: FACT

Answer with one word, MISHEARD or FACT."""
# (wrong, right, what the author said, worth remembering)
KEEPS = [
    ("Sara", "Sarah", "Her name is spelled Sarah, with an h.", True), ("Wednesday", "Thursday", "The dentist is on Thursday, not Wednesday.", False),
    ("cloud", "Claude", "It's Claude, the assistant, not cloud.", True), ("down", "Done", "The button is called Done, D-O-N-E.", True),
    ("Marco", "Luca", "No, Luca is bringing the wine, not Marco.", False), ("4,200", "4,500", "The quote is 4,500, not 4,200.", False),
    ("Valitudo", "Valetudo", "Valetudo, with an e.", True), ("Rome", "Milan", "The meeting is in Milan, not in Rome.", False),
    ("iotomy", "AiutaMi", "non iotomy, AiutaMi", True), ("latte", "yogurt", "Non il latte, lo yogurt.", False),
    ("Rossi", "Russo", "correggi: non Rossi, Russo", True), ("met for men", "metformin", "metformin is one word, it's a medicine", True),
    ("red", "blue", "the blue one, not the red one", False), ("martedì", "mercoledì", "anzi è mercoledì", False),
    ("DTS", "TTS", "TTS, text to speech", True), ("Ichea", "Ikea", "Ikea, con la k", True),
    ("train", "bus", "we're taking the bus instead", False), ("two", "three", "three eggs, not two", False),
    ("Gianni Cola", "Gianicolo", "è il Gianicolo", True), ("Anna", "Hanna", "It's Hanna with an h in front", True),
    ("plumber", "electrician", "it's the electrician who comes, sorry", False), ("fifteen", "fifty", "I said fifty, not fifteen", False),
    ("key wee", "kiwi", "kiwi", True), ("Bianchi", "Ferri", "we chose Ferri in the end", False),
]
# Written after the wording was settled
KEEPS_HELD = [
    ("Giulia", "Paola", "l'ha detto Paola, non Giulia", False), ("Catherine", "Katharine", "Katharine with a K", True),
    ("next cloud", "Nextcloud", "Nextcloud, all one word", True), ("pasta", "rice", "rice, we had pasta yesterday", False),
    ("Monday", "Sunday", "it's Sunday, not Monday", False), ("Valle Camonica", "Val Camonica", "si chiama Val Camonica", True),
    ("sertraline", "citalopram", "the doctor changed it to citalopram", False), ("sir traline", "sertraline", "sertraline, the medicine", True),
    ("giugno", "luglio", "luglio, non giugno", False), ("Shawn", "Seán", "Seán, the Irish way", True),
    ("kitchen", "bathroom", "it was the bathroom tap", False), ("Uber netties", "Kubernetes", "Kubernetes", True),
    ("Turin", "Genoa", "the train is from Genoa", False), ("pillates", "pilates", "pilates", True),
    ("Dario", "Mario", "Mario, non Dario", True), ("car", "bike", "I'll go by bike", False),
]


def tidy_system():
    src = (pathlib.Path(__file__).parent.parent / "app/src/main/java/io/github/ljlies/innerspeech/ai/NotePrompt.kt").read_text()

    def quoted(after):
        i = src.index('"""', src.index(after)) + 3
        return src[i:src.index('"""', i)]

    def margin(t):
        return "\n".join(line.split("|", 1)[1] for line in t.split("\n") if "|" in line)
    style = textwrap.dedent(quoted("val DEFAULT_STYLE")).strip()
    s = margin(quoted("fun system("))
    s = s.replace('${if (counts) "REMINDERS: a number\\nTODOS: a number\\n" else ""}', "REMINDERS: a number\nTODOS: a number\n")
    s = s.replace('${style.trim()}${if (counts) "\\n\\n" + COUNTS else ""}', style + "\n\n" + margin(quoted("private val COUNTS")))
    assert "${" not in s
    return s


def has(w, text):
    return re.search(r"(?<!\w)" + re.escape(w) + r"(?!\w)", text, 0 if w.lower() in ("aiutami",) else re.I) is not None


def put(a, b, text):
    return re.sub(r"(?<!\w)" + re.escape(a) + r"(?!\w)", b, text, flags=re.I)


def shown(out):
    """The title and the text, without the tags."""
    title = re.search(r"(?m)^TITLE:(.*)$", out)
    return (title.group(1) if title else "") + "\n" + out.split("NOTE:", 1)[-1]


def main():
    args = [a for a in sys.argv[1:] if a != "-v"]
    engine = litert_lm.Engine(args[0], backend=litert_lm.Backend.CPU(), max_num_tokens=4096)

    def ask(system, user, n):
        c = engine.create_conversation(
            system_message=system, sampler_config=litert_lm.SamplerConfig(top_k=1, top_p=1.0, temperature=0.0), max_output_tokens=n)
        t = time.time()
        a = "".join(x.get("text", "") for x in c.send_message(user)["content"])
        c.close()
        return a.strip(), time.time() - t
    if "keep" in args:
        good = 0
        for a, b, said, keep in KEEPS + KEEPS_HELD:
            out, _ = ask(KEEP, f"Was: {a}. Now: {b}. Answer:", 6)
            ok = out.upper().startswith("MISHEARD") == keep
            good += ok
            print("  " if ok else "X ", a, "=>", b, out, flush=True)
        print(f"keep: {good} of {len(KEEPS + KEEPS_HELD)} right")
        return
    cases = {"dev": DEV, "held": HELD}.get(args[-1], DEV + HELD)
    tidy = tidy_system()
    for way in [a for a in args[1:] if a in ("none", "before", "after", "short", "line", "choose", "twice", "apart")]:
        score, secs = {True: [0, 0], False: [0, 0]}, 0
        for language, text, pairs, misheard in cases:
            note = f"Voice note, in {language}:\n{text}"
            base = f"Existing categories: {CATS}\n\n"
            if way == "apart":
                out, s = ask(APART, "Written before => what was said: " + "; ".join(f"{a} => {b}" for a, b in pairs) + f"\n\nTranscript, in {language}:\n{text}", 60)
                new = text
                for a, b in pairs:
                    if re.search(re.escape(a) + r"\W*=>\W*" + re.escape(b), out, re.I):
                        new = put(a, b, new)
            elif way in ("choose", "twice"):
                new, out, s = text, "", 0
                for a, b in pairs:
                    o, t = ask(CHOOSE, f"A: {text}\nB: {put(a, b, text)}", 3)
                    out, s = out + o + " ", s + t
                    if way == "twice":
                        # The other way round: a habit of answering B doesn't count
                        o2, t = ask(CHOOSE, f"A: {put(a, b, text)}\nB: {text}", 3)
                        out, s = out + o2 + " ", s + t
                        o = "B" if o.startswith("B") and o2.startswith("A") else "A"
                    if o.startswith("B"):
                        new = put(a, b, new)
            else:
                user = {"short": base + short(pairs) + "\n\n" + note, "line": base + note + "\n\n" + line(pairs), "none": base + note, "before": base + hint(pairs) + "\n\n" + note, "after": base + note + "\n\n" + hint(pairs)}[way]
                out, s = ask(tidy, user, 400)
                new = shown(out)
                if way == "line":
                    for a, b in pairs:
                        m = re.search(r"(?mi)^HEARD " + re.escape(a) + r"\s*:(.*)$", out)
                        # As the app does: only if the right word is in the note too (GlossaryPrompt.replaced)
                        if m and b.lower() in new.lower() and (has(b, m.group(1)) and not has(a, m.group(1)) or b.lower() not in text.lower()):
                            new = put(a, b, new)
            secs += s
            if misheard:
                ok = all(has(b, new) for _, b in pairs) and not any(has(a, new) for a, _ in pairs)
            else:
                ok = not any(has(b, new) for _, b in pairs)
            ok = ok and ("speech recognition" in text.lower() or "speech recognition" not in new.lower())
            score[misheard][0] += ok
            score[misheard][1] += 1
            if not ok or "-v" in sys.argv:
                print("  " if ok else "X ", way, text, "\n      " + out.replace("\n", "\n      "), flush=True)
        print(f"{way}: misheard {score[True][0]} of {score[True][1]} put right, meant {score[False][0]} of {score[False][1]} kept, {secs / len(cases):.1f} s each", flush=True)


if __name__ == "__main__":
    main()
