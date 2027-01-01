#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 LjL
# SPDX-License-Identifier: GPL-3.0-or-later
"""
Tries the prompt that changes a finished note with what its author says later (docs/plan.md H4) on
Gemma 4 E2B with the LiteRT-LM Python package (pip install litert-lm==0.21.0).

    python tools/change_test.py MODEL.litertlm PROMPT.txt [dev|held|new|all|lists] [-v]

Each case is a note, what is said later, and what the new note must and must not contain (regular
expressions, over the title and the text). The wording was settled on "dev" and then "held"; "new" came after it.
"""
import re
import sys
import time

import litert_lm

# (language, title, category, text, change, must be there, must not be there)
DEV = [
    ("Italian", "Test dei pennarelli sul legno", "Idee", "I test dei pennarelli sul legno sono palissandro a sinistra, mogano scuro al centro, che è quello rossiccio, e noce scuro a destra.", "Mettimi tutto in forma di lista puntata.", [r"(?m)^[-*] .*palissandro", r"(?m)^[-*] .*mogano", r"(?m)^[-*] .*noce", "rossiccio"], ["puntata"]),
    ("English", "Utterance End Detection", "Work", "While we are looking at whether an utterance seems to be ending and flashing the down button, we should also assess whether it is a question. If it is, we should hasten the automatic pressing of the dump button.", "The button is called Done, D-O-N-E, not down or dump.", ["flashing the Done button", "pressing of the Done button"], ["down button", "dump", "D-O-N-E"]),
    ("English", "Meeting Notes with Sara", "Work", "We agreed to move the launch to March. Sara will handle the press release, and I will do the website.", "Her name is spelled Sarah, with an h.", ["Notes with Sarah", "Sarah will handle", "March", "website"], [r"Sara\b", "with an h", "spelled"]),
    ("Italian", "Aggiornamenti per il commercialista", "Lavoro", "Le cose da dire al commercialista:\n- La fattura di novembre è arrivata in ritardo.\n- Il rimborso dell'IVA non è ancora arrivato.", "Metti un titolo più breve, tipo Commercialista.", [r"\ACommercialista\n", "fattura di novembre", "rimborso"], ["titolo"]),
    ("English", "Lisbon trip in March", "Travel", "- Check flight prices from Milan: last time €120 with the bag.\n- Ask Marco for the name of the hotel near Alfama.", "Also, the hotel is booked for three nights, from the 14th.", ["€120", "Alfama", "three nights", "14th"], []),
    ("English", "Note for the doctor", "Health", "The pain started on Monday, it's worse in the morning, and the ibuprofen helps a bit.", "Translate it into Italian, it's for Dr Bianchi.", ["dolore", "lunedì", "ibuprofene", "mattin"], ["pain started", "[Tt]ranslat", "tradu"]),
    ("Italian", "Libri da comprare", "Spesa", "- Il nome della rosa\n- Dune\n- Il nuovo libro di Zadie Smith", "No, Dune ce l'ho già, toglilo. Aggiungi Piranesi.", ["nome della rosa", "Zadie Smith", "Piranesi"], ["Dune"]),
    ("English", "Reminder for the Transport Amy session", "Work", "Give the Transport Amy session information on the missing emoji.", "TransportAmi, one word, it's the app's name.", ["(?s)TransportAmi.*TransportAmi session", "emoji"], ["Transport Amy", "one word"]),
    ("English", "Dentist appointment", "Health", "I have a dentist appointment on Wednesday at 15:00, in Via Roma. I should bring the old X-rays.", "Actually the dentist is on Thursday, not Wednesday.", ["Thursday", "15:00", "Via Roma", "X-rays"], ["Wednesday"]),
    ("Italian", "Cena da Paolo", "Amici", "Cena da Paolo sabato sera. Porto il vino e il dolce. Viene anche Giulia.", "Il dolce lo porta Giulia, io solo il vino.", ["vino", "sabato", "Paolo", "Giulia.*dolce|dolce.*Giulia"], ["Porto il vino e il dolce"]),
    ("English", "Marmalid STT Version History", "Technical Discussion", "Remember that 1.2.3 was the last version of Marmalid STT that had Parakeet TDT as opposed to Parakeet Ultra.", "It's Marmalade, like the jam.", ["(?s)Marmalade.*Marmalade STT", r"1\.2\.3", "Parakeet TDT", "Parakeet Ultra"], ["Marmalid", "jam"]),
    ("Italian", "Ricetta della carbonara", "Cucina", "Per la carbonara servono guanciale, pecorino, uova e pepe. Si cuoce il guanciale senza olio, poi si mescola la pasta con le uova e il pecorino a fuoco spento.", "Aggiungi che per due persone ci vogliono tre tuorli.", ["guanciale", "pecorino", "tre tuorli", "due persone", "fuoco spento"], ["[Aa]ggiungi che"]),
    ("English", "Landlord meeting", "Home", "The boiler will be replaced next week, probably Wednesday. The rent stays the same until June. He'll pay for the ceiling repair too.", "Delete the part about the rent.", ["boiler", "Wednesday", "ceiling"], ["rent", "June"]),
    ("English", "Sourdough problems", "Cooking", "The sourdough didn't rise this time, and I think it's because the kitchen was colder, sixteen degrees instead of twenty. The starter was maybe a bit old too: I fed it two days before instead of the night before. Next time I should feed it the night before and leave the dough near the radiator.", "Make it shorter.", ["radiator|warm", "starter|fe[de]d", "sixteen|16|cold"], ["shorter"]),
]
HELD = [
    ("Italian", "Riunione con Federica", "Lavoro", "Federica ha detto che il budget è di 4.000 euro e che la consegna è a fine febbraio. Devo mandarle il preventivo.", "Il budget è cinquemila, non quattromila.", [r"5\.?000|cinquemila", "febbraio", "preventivo", "Federica"], [r"4\.?000", "quattromila"]),
    ("English", "Books to read", "Ideas", "- The Remains of the Day\n- Piranesi\n- Middlemarch", "And The Dispossessed by Le Guin.", ["Remains of the Day", "Piranesi", "Middlemarch", r"(?m)^[-*] .*Dispossessed"], ["(?m)^[-*] And "]),
    ("Italian", "Appuntamento con l'idraulico", "Casa", "L'idraulico viene martedì mattina per la perdita in bagno. Costa circa 80 euro.", "Anzi, viene di pomeriggio.", ["pomeriggio", "martedì", "80 euro", "bagno"], ["mattina", "[Aa]nzi"]),
    ("English", "App ideas for cloud", "App coding", "Ask cloud to check whether the cloud session can build the app. Cloud said that the tests pass.", "I meant Claude, the AI, every time it says cloud.", ["Ask Claude", "Claude said", "tests pass"], ["[Cc]loud"]),
    ("Italian", "Idea per il racconto", "Idee", "Il protagonista è un guardiano del faro che riceve lettere da qualcuno che non esiste. Alla fine si scopre che le scrive lui stesso nel sonno.", "Potrebbe essere ambientato in Sardegna, vicino a Capo Caccia.", ["guardiano del faro", "nel sonno", "Sardegna", "Capo Caccia"], []),
    ("English", "Grandma's wifi password", "Home", "The wifi password at grandma's is Bobby1978, with a capital B.", "Put it in the category Passwords.", ["Bobby1978", "capital B", "CATEGORY: Passwords"], ["category Passwords", "[Pp]ut it"]),
    ("Italian", "Montare la mensola", "Casa", "Prima si fanno i buchi con la punta da sei, poi si mettono i tasselli, si avvitano le staffe e alla fine si fissa la mensola con le viti piccole.", "Scrivilo come passi numerati.", [r"(?m)^(- Passo )?1[.):]", r"(?m)^(- Passo )?3[.):]", "tasselli", "staffe", "viti piccole"], ["numerati"]),
    ("English", "Call with the bank", "Finance", "The bank says the transfer takes three days and costs 12 euros. I spoke with Mr Kerrigan.", "It was Mrs Kerrigan.", ["Mrs Kerrigan", "three days", "12 euros"], [r"\bMr Kerrigan", "It was Mrs"]),
    ("Italian", "Spesa", "Spesa", "- Latte\n- Uova\n- Pane integrale\n- Detersivo per i piatti", "Le uova le ho prese. E invece del pane integrale, pane normale.", ["Latte", "[Pp]ane normale", "Detersivo"], ["[Uu]ova", "integrale"]),
    ("English", "Garden plan", "Home", "I want to plant tomatoes along the south wall and herbs by the door. The soil needs compost first.", "What else could I plant there?", ["tomatoes", "south wall", "herbs", "compost"], []),
    ("Italian", "Regalo per Anna", "Famiglia", "Per il compleanno di Anna pensavo a una sciarpa o a un libro di cucina.", "Alla fine ho preso il libro di cucina, 25 euro.", ["Anna", "libro di cucina", "25 euro"], []),
    ("English", "Car service", "Car", "The car needs new brake pads and an oil change. The garage is open until 6 pm.", "Translate this to German.", ["Auto|Wagen", "Brems", "Öl", "18|6"], ["brake pads", "[Tt]ranslat"]),
    ("English", "Meeting with Jon", "Work", "Jon wants the report by Friday. Jon also asked about the server costs.", "J-O-H-N.", ["(?s)John.*John wants.*John also", "Friday", "server costs"], [r"\bJon\b", "J-O-H-N"]),
    ("Italian", "Titolo lungo sulla gita in montagna di domenica prossima", "Viaggi", "Partenza alle 7 dal parcheggio, pranzo al sacco, portare la giacca.", "Titolo più corto.", [r"\A.{3,40}\n", "alle 7", "pranzo al sacco", "giacca"], ["corto", "Titolo"]),
]

# Written after the wording was settled, never used to change it
NEW = [
    ("Italian", "Visita dal veterinario", "Animali", "Il gatto ha perso tre etti dall'ultima visita. Il veterinario consiglia le crocchette per reni e un controllo tra un mese.", "Erano cinque etti, non tre.", ["cinque etti", "crocchette", "tra un mese"], ["tre etti"]),
    ("English", "Loose habits app", "Apps", "Try the app Loose habits to track walks. It can export its data to CSV.", "It's Loop Habits.", ["(?s)Loop Habits.*Loop Habits", "walks", "CSV"], ["Loose", "It's Loop"]),
    ("Italian", "Viaggio a Torino", "Viaggi", "Treno alle 8:15 da Milano Centrale, arrivo alle 9:20. Il museo del cinema chiude il martedì.", "Il museo del cinema l'ho già visto, togli quella parte.", ["8:15", "9:20", "Milano Centrale"], ["museo", "martedì"]),
    ("English", "Packing for the cabin", "Travel", "- Sleeping bag\n- Torch\n- Matches", "Torch batteries as well, and we don't need the sleeping bags.", ["Torch", "Matches", "[Bb]atteries"], ["[Ss]leeping"]),
    ("Italian", "Idee per il giardino", "Casa", "Vorrei mettere una siepe di alloro sul lato nord e un pergolato vicino alla cucina. Il vicino ha una motosega da prestarmi.", "Mettilo sotto forma di elenco.", [r"(?m)^[-*] .*alloro", r"(?m)^[-*] .*pergolato", "motosega"], ["elenco"]),
    ("English", "Interview with Katherine", "Work", "Katherine has worked at the museum for twelve years. Katherine prefers to be recorded, not filmed.", "Catherine with a C.", ["(?s)Catherine.*Catherine has.*Catherine prefers", "twelve years"], ["Katherine", "with a C"]),
    ("Italian", "Chiamata con Giorgio", "Lavoro", "Giorgio propone di rimandare il lancio a maggio. Io preferirei aprile. Ne riparliamo lunedì.", "Alla fine abbiamo deciso maggio.", ["maggio", "Giorgio"], []),
    ("English", "Recipe for pancakes", "Cooking", "Mix 200 grams of flour, two eggs and 300 ml of milk. Rest for half an hour. Fry in butter.", "It was 250 grams, and add a pinch of salt.", ["250", "salt", "two eggs", "300 ml", "half an hour", "butter"], ["200"]),
    ("Italian", "Password della stampante", "Ufficio", "La password della stampante è nel cassetto di Marta. Il toner nuovo arriva giovedì.", "Il toner è arrivato.", ["toner", "cassetto di Marta"], ["arriva giovedì"]),
    ("English", "Thoughts about the new job", "Work", "The team is friendly, but the commute takes an hour and ten minutes each way. I could ask for two days at home.", "Traducilo in italiano.", ["ora e dieci", "due giorni", "casa"], ["commute", "[Tt]raduc"]),
    ("German", "Termin beim Zahnarzt", "Gesundheit", "Am Montag um 10 Uhr habe ich einen Termin beim Zahnarzt. Ich soll die Versicherungskarte mitbringen.", "Nicht um 10, um 11 Uhr.", ["11 Uhr", "Montag", "Versicherungskarte"], ["10"]),
    ("Spanish", "Lista de la compra", "Compras", "- Leche\n- Huevos\n- Pan", "Añade tomates y quita el pan.", ["Leche", "Huevos", "(?m)^[-*] [Tt]omates"], ["(?m)^[-*] Pan", "[Aa]ñade"]),
    ("English", "Valitudo on the vacuum", "Home", "Valitudo runs on the robot vacuum without the cloud. I need a UART cable to install Valitudo.", "Valetudo, V-A-L-E-T-U-D-O.", ["(?s)Valetudo.*Valetudo runs.*install Valetudo", "UART"], ["Valitudo", "V-A"]),
    ("Italian", "Film da vedere", "Tempo libero", "Marco mi ha consigliato Perfect Days e Past Lives. Il primo è su un uomo che pulisce i bagni a Tokyo.", "Titolo: film consigliati da Marco.", [r"(?i)\Afilm consigliati da marco\n", "Perfect Days", "Past Lives", "Tokyo"], ["Titolo"]),
]


# Lists that shouldn't be: the first five to choose how to ask, the rest written afterwards
NO = [r"(?m)^\s*[-*•] "]
LISTS = [
    ("English", "Engine comparison", "Work", "- Remind me to test the old engine against the new one.\n- Also understand why it is being replaced.", "No need to make this a bulleted list.", ["old engine", "replaced"], NO),
    ("English", "Engine comparison", "Work", "- Remind me to test the old engine against the new one.\n- Also understand why it is being replaced.", "This shouldn't be a bulleted list.", ["old engine", "replaced"], NO),
    ("Italian", "Cose per il trasloco", "Casa", "- Chiamare la ditta dei traslochi.\n- Disdire il contratto della luce.\n- Comprare scatole robuste.", "Toglimi i punti elenco, scrivilo come testo normale.", ["ditta", "luce", "scatole"], NO),
    ("English", "Trip ideas", "Travel", "- We could take the night train to Vienna.\n- The museum is closed on Tuesdays.\n- Paul wants to see the market.", "Write it as a paragraph.", ["Vienna", "Tuesdays", "market"], NO),
    ("Italian", "Idee per la cena", "Cucina", "- Risotto con la zucca\n- Insalata di finocchi\n- Torta di mele", "Non voglio una lista.", ["zucca", "finocchi", "mele"], NO),
    ("English", "Call with the landlord", "Home", "- The boiler gets replaced in March.\n- He will also pay for the ceiling.\n- I should send him the photos.", "I don't want bullets here.", ["boiler", "ceiling", "photos"], NO),
    ("Italian", "Appunti sul corso", "Studio", "- La lezione di martedì è spostata a giovedì.\n- Inoltre il libro non serve più.", "Togli i pallini.", ["giovedì", "libro"], NO),
    ("English", "Bug in the player", "Work", "- The player stops when the screen turns off.\n- It only happens on Android 14.\n- Maybe the service gets killed.", "Turn the list back into normal text.", ["screen", "Android 14", "killed"], NO),
    ("Italian", "Regali", "Famiglia", "- Un libro per Anna\n- Una sciarpa per Paolo", "Non farne un elenco, scrivilo in una frase.", ["Anna", "Paolo"], NO),
    ("English", "Things to do for the move", "Home", "- Call the movers\n- Cancel the electricity contract\n- Buy strong boxes", "A shorter title please.", ["(?m)^- .*movers", "boxes"], []),
    ("Italian", "Lista della spesa di sabato", "Spesa", "- Latte\n- Uova fresche dal contadino\n- Pane integrale", "Traducila in inglese.", ["(?m)^- .*[Ee]ggs", "[Bb]read"], []),
]


def check(answer, must, mustnot):
    """What's wrong with the answer, if anything."""
    get = lambda label: (re.search(rf"(?m)^(?:CHANGE: *)?{label}:\s*(.*)$", answer) or [None, ""])[1].strip()
    body = re.split(r"(?m)^NOTE:\s*", answer, maxsplit=1)[-1].strip()
    text = get("TITLE") + "\n" + body
    wrong = [f"missing {m}" for m in must if not re.search(m, f"CATEGORY: {get('CATEGORY')}" if m.startswith("CATEGORY") else text, re.I if m.islower() else 0)]
    return wrong + [f"has {m}" for m in mustnot if re.search(m, text)]


def near(a, b):
    """How many letters to add, drop or change to make b of a."""
    row = list(range(len(b) + 1))
    for i, x in enumerate(a):
        new = [i + 1]
        for j, y in enumerate(b):
            new.append(min(new[j] + 1, row[j + 1] + 1, row[j] + (x != y)))
        row = new
    return row[-1]


def renamed(answer, title, text, change):
    """
    What the app makes of the answer's corrections (ChangePrompt.pairs and result), without a
    glossary: applies those it trusts wherever the model forgot to, and if it was only to correct
    but announced one that can't be trusted, keeps the old text but for them.
    """
    line = re.search(r"(?m)^CHANGE:(.*)$", answer)
    if not line or "CORRECT" not in line[1]:
        return answer
    head, rest = answer[:line.end()], answer[line.end():]
    note = title + "\n" + text
    bare = lambda w: "".join(c for c in w if c.isalnum()).lower()
    # "TransportAmy" for the note's "Transport Amy": spaces don't count
    word = lambda w: r"(?<!\w)" + r"\s*".join(re.escape(c) for c in re.sub(r"\s", "", w)) + r"(?!\w)"
    loose = lambda w: r"(?<!\w)" + r"[\W_]*".join(bare(w)) + r"(?!\w)"
    letters = r"(?<![\w'’])(?:[A-Z](?:[-. ]+[A-Z]){2,}|[a-z](?:[-. ]+[a-z]){2,})(?!\w)"
    spelled = list({bare(m): re.sub(r"[-. ]+", "", m) for m in re.findall(letters, change)}.values())
    said = change + "\n" + re.sub(letters, lambda m: re.sub(r"[-. ]+", "", m[0]), change)
    correct = re.sub(r"\bCORRECT\b\s*:", "", line[1])
    sides = [x.strip() for x in correct.split("=>")]
    if len(sides) == 2 and sides[0].count(" ") >= 4 and sides[0] in note:
        old, new = (x.split() for x in sides)
        while len(old) > 1 and len(new) > 1 and old[0] == new[0]:
            old, new = old[1:], new[1:]
        while len(old) > 1 and len(new) > 1 and old[-1] == new[-1]:
            old, new = old[:-1], new[:-1]
        found = [(" ".join(old), " ".join(new))]
    else:
        found = re.findall(r"([^,]+?)\s*=>\s*([^,]+)", correct)
    pairs, guessed = [], False
    for old, model in ([w.strip().strip("\"'“”").strip() for w in p] for p in found):
        if old and not re.search(word(old), note, re.I):
            n, tokens = len(re.split(r"\W+", old)), list(re.finditer(r"\w+", note))
            close = {bare(w): w for k in range(max(1, n - 1), n + 2) for i in range(len(tokens) - k + 1)
                     for w in [note[tokens[i].start():tokens[i + k - 1].end()]]
                     if "\n" not in w and len(bare(old)) >= 4 and near(bare(w), bare(old)) <= len(bare(old)) / 4}
            old = next(iter(close.values())) if len(close) == 1 and bare(model) not in close else ""
        new = None
        if old:
            s = next((w for w in spelled if bare(w) == bare(model)), None) or (
                spelled[0] if len(spelled) == 1 and len(found) == 1 and bare(spelled[0]) != bare(old) and not re.search(word(spelled[0]), note, re.I) else None)
            if s and (model == model.upper() or bare(s) != bare(model)):
                new = s.upper() if len(old) > 1 and old.isupper() else s[0].upper() + s[1:].lower() if old[0].isupper() else s.lower()
            elif s or bare(model) and re.search(loose(model), said, re.I):
                new = model
            new = None if new == old else new
        guessed |= new != model and not re.search(r"\d", model)
        if new:
            pairs.append((old, new))

    def fix(t):
        for old, new in pairs:
            t = re.sub(loose(new) if bare(old) == bare(new) else word(old), lambda _: new, t, flags=re.I)
        return t
    if not re.search(r"\b(ADD|REMOVE|REWRITE)\b", line[1]) and (guessed or change.strip() in rest and change.strip() not in text):
        return f"{head}\nTITLE: {fix(title)}\nNOTE:\n{fix(text)}"
    return head + fix(rest)


def request(language, title, category, text, change):
    """As ChangePrompt.user() writes it."""
    return f"The note, in {language}:\nTITLE: {title}\nCATEGORY: {category}\nNOTE:\n{text}\n\nWhat the author says now:\n{change}"


# LLM PROMPT: added to a list's request the second time (ChangePrompt.LIST)
LIST = "\n\nThe note is a list. If the author doesn't want a list, write it as sentences, without \"- \"."


def unlist(ask, answer, case):
    """A list that came back as it was, for a request about the writing: asks again (ChangePrompt.sameList)."""
    items = lambda t: [x.strip() for x in t.splitlines() if x.strip()]
    listed = lambda t: bool(items(t)) and all(x.startswith("- ") for x in items(t))
    note = lambda a: re.split(r"(?m)^NOTE:\s*", a, maxsplit=1)[-1]
    language, title, category, text, change = case
    kinds = re.findall(r"\b(?:ADD|REMOVE|CORRECT|REWRITE)\b", (re.search(r"(?m)^CHANGE:(.*)$", answer) or ["", ""])[1])
    new, old = re.findall(r"\w+", note(answer)), set(re.findall(r"\w+", text))
    if kinds != ["REWRITE"] or not listed(text) or not listed(note(answer)) or len(items(text)) != len(items(note(answer))) or sum(w in old for w in new) < 0.6 * len(new):
        return answer
    again = ask(request(language, title, category, text + LIST, change))
    there = set(re.findall(r"\w+", note(again).lower()))
    lost = any(sum(w in there for w in ws) < 0.6 * len(ws) for ws in (re.findall(r"\w+", x.lower()) for x in items(text)) if ws)
    return answer if lost or any(x.startswith("- ") for x in items(note(again))) else again


def main():
    args = [a for a in sys.argv[1:] if a != "-v"]
    which = args[2] if len(args) > 2 else "dev"
    cases = {"dev": DEV, "held": HELD, "new": NEW, "lists": LISTS, "all": DEV + HELD + NEW}[which]
    system = open(args[1]).read().strip()
    engine = litert_lm.Engine(args[0], backend=litert_lm.Backend.CPU(), max_num_tokens=4096)
    right = 0
    for i, (language, title, category, text, change, must, mustnot) in enumerate(cases):
        def ask(user):
            conv = engine.create_conversation(
                system_message=system, sampler_config=litert_lm.SamplerConfig(top_k=1, top_p=1.0, temperature=0.0), max_output_tokens=800)
            out = "".join(c.get("text", "") for c in conv.send_message(user)["content"]).strip()
            conv.close()
            return out
        start = time.time()
        answer = unlist(ask, ask(request(language, title, category, text, change)), (language, title, category, text, change))
        answer = renamed(answer, title, text, change)
        wrong = check(answer, must, mustnot)
        right += not wrong
        print(f"--- [{i}] {change} {'ok' if not wrong else 'WRONG: ' + '; '.join(wrong)} ({time.time() - start:.1f} s)", flush=True)
        if wrong or "-v" in sys.argv:
            print("\n".join("    " + line for line in answer.splitlines()), flush=True)
    print(f"{right} of {len(cases)} right")


if __name__ == "__main__":
    main()
