#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 LjL
# SPDX-License-Identifier: GPL-3.0-or-later
"""
Tries what Gemma 4 E2B is asked about what the speaker was looking at (docs/research.md §9), with the
LiteRT-LM Python package (pip install litert-lm==0.21.0). The prompts are read from SeenPrompt.kt, so
they are the app's own.

    python tools/seen_test.py MODEL.litertlm is_it|what|answer [dev|held|all|named|aloud|aloud_held] [-v] [--part I/N]

is_it: whether words said with nothing pointed at are about the screen. what: naming what the words
point at; it passes if the line has the details the note needs. answer: a question about the screen;
it passes if the answer has the fact. Parts can run at the same time.
"""
import pathlib
import re
import sys
import time

import litert_lm

# The screens: app, title, the texts on it
SCREENS = {
    "concert": ("Firefox", "Radiohead - Unipol Arena, Bologna | TicketOne", """Menu
Cerca artisti, eventi
Radiohead
Unipol Arena, Bologna
sabato 20 marzo 2027, ore 21:00
Apertura porte 18:30
Parterre in piedi 92,00 €
Tribuna numerata 115,00 €
Anello superiore 69,00 € ESAURITO
Acquista
Massimo 4 biglietti a persona
Potrebbe interessarti anche
The Smile - Teatro Romano, Verona
Thom Yorke - Auditorium, Roma
Accedi
Termini e condizioni"""),
    "chat": ("Signal", "Elena", """Elena
Online
Yesterday
Did you see the photos from the hike?
Yes! The one on the ridge is great
Today
Hey, are you coming on Sunday?
We're meeting at 10:30 at the car park in Via dei Colli 14
Bring the blue tent if you still have it
And Luca's allergic to nuts so no brownies this time :)
Message"""),
    "recipe": ("Chrome", "Lentil soup with lemon - Serious Kitchen", """Serious Kitchen
Recipes  Techniques  Equipment
Lentil soup with lemon
Serves 4 · 45 minutes
Ingredients
300 g red lentils
1 onion
2 carrots
1 lemon
1.2 litres vegetable stock
1 tsp cumin
Method
Soften the onion and carrots for 10 minutes. Add the cumin, the lentils and the stock and simmer for 25 minutes. Blend half, then add the lemon juice.
Comments (112)
Subscribe to our newsletter"""),
    "train": ("Trenitalia", "", """I miei viaggi
Milano Centrale - Bologna Centrale
ven 15 gennaio 2027
Frecciarossa 9527
Partenza 14:35
Arrivo 15:40
Carrozza 7, Posto 12C
PNR H7K2QP
Cambia biglietto
Chiedi rimborso
Home  Cerca  Viaggi  Profilo"""),
    "bill": ("K-9 Mail", "Bolletta luce gennaio", """Bolletta luce gennaio
Enercasa <noreply@enercasa.example>
a me, 2 gen
Gentile cliente,
la bolletta di gennaio è di 84,37 €.
Scadenza: 25/01/2027
Codice cliente 00718233
Consumo del periodo: 312 kWh, contro i 274 kWh del periodo precedente.
Può pagare con il bollettino allegato o dal sito.
Rispondi
Inoltra"""),
    "article": ("Firefox", "Why the Moon is moving away - Plain Science", """Plain Science
Why the Moon is moving away
By Tessa Holm · 6 min read
Every year the Moon gets about 3.8 centimetres further from Earth. The cause is the tides: the Earth turns faster than the Moon goes round it, so the tidal bulge is dragged ahead and pulls the Moon forward, into a higher orbit.
The same pull slows the Earth down. 620 million years ago a day lasted about 22 hours.
Read next: Could Venus have had oceans?
Share  Save"""),
    "error": ("Settings", "System update", """System update
Couldn't install the update
Error 0x1F: not enough space on the data partition. 2.1 GB needed, 1.4 GB available.
Free up space
Try again
Last checked 08:12"""),
    "product": ("F-Droid", "Organic Maps", """Organic Maps
Offline maps for hikers, cyclists and drivers
Install
Version 2026.12.20-3 · 128 MB
What's new
Faster route planning, and contour lines at low zoom
Permissions
Location, storage
License Apache-2.0
Similar apps
OsmAnd
CoMaps"""),
    "german": ("Chrome", "Öffnungszeiten - Bürgeramt Mitte", """Bürgeramt Mitte
Öffnungszeiten
Montag 8:00 - 15:00
Dienstag 11:00 - 18:00
Donnerstag 11:00 - 18:00
Mittwoch und Freitag geschlossen
Termine nur nach Vereinbarung
Telefon 030 555 0142
Karl-Marx-Allee 31"""),
    "home": ("", "", """Home
Weather
Maps
Chat
Camera
9:41
Cloudy 12°
15°/8°
Feels like 10° with 70% humidity
Tomorrow: Rain (80% rain chance), 11°
Files
Telephone
Messages
Browser"""),
}
# Words, the screen they were said at, and whether they are about it: SCREEN, OWN (complete by
# themselves, or about the speaker's notes) or EITHER; for SCREEN, what the line naming it or the
# answer must have (any one of the alternatives between bars)
DEV = [
    ("Remind me about this on Thursday", "concert", "SCREEN", "Radiohead&20 marzo 2027"),
    ("Ricordami di comprare i biglietti per questo concerto", "concert", "SCREEN", "Radiohead"),
    ("Remind me to buy milk tomorrow", "concert", "OWN"),
    ("Devo chiamare il dentista lunedì", "concert", "OWN"),
    ("Quanto costano i posti in tribuna?", "concert", "SCREEN", "115"),
    ("What time do I have to be there?", "chat", "SCREEN", "10:30"),
    ("When is my dentist appointment?", "chat", "OWN"),
    ("Save this address", "chat", "SCREEN", "Via dei Colli 14"),
    ("I have to pack the tent for Elena", "chat", "EITHER"),
    ("Remember what I need to bring", "chat", "SCREEN", "tent"),
    ("The heating makes a strange noise again, call the plumber", "chat", "OWN"),
    ("Put the ingredients on my shopping list", "recipe", "SCREEN", "lentils&carrots&cumin"),
    ("Add these to the shopping list", "recipe", "SCREEN", "lentils&carrots&cumin"),
    ("I had an idea for the novel, the lighthouse keeper writes the letters himself", "recipe", "OWN"),
    ("How long does it take?", "recipe", "SCREEN", "45"),
    ("What did I say about the soup for Christmas?", "recipe", "OWN"),
    ("Ricordamelo un'ora prima", "train", "SCREEN", "14:35&15 gennaio"),
    ("A che ora arrivo?", "train", "SCREEN", "15:40"),
    ("Segnati il codice della prenotazione", "train", "SCREEN", "H7K2QP"),
    ("Cosa dovevo comprare per Giulia?", "train", "OWN"),
    ("Ricordami di pagarla il 20", "bill", "SCREEN", "84,37"),
    ("Ho speso di più o di meno dell'altra volta?", "bill", "SCREEN", "più"),
    ("Domani devo portare la macchina dal meccanico", "bill", "OWN"),
    ("Quando scade?", "bill", "SCREEN", "25"),
    ("Summarise this for me", "article", "SCREEN", "Moon"),
    ("Interesting, I want to read this later", "article", "SCREEN", "Moon"),
    ("What does tidal bulge mean?", "article", "SCREEN", "tid"),
    ("Which books did I want to read?", "article", "OWN"),
    ("How much space do I need to free up?", "error", "SCREEN", "0.7|700|2.1"),
    ("Note the error code", "error", "SCREEN", "0x1F"),
    ("Buy a present for Marco's birthday", "error", "OWN"),
    ("Try this app at the weekend", "product", "SCREEN", "Organic Maps"),
    ("Ask Paolo if he knows this one", "product", "SCREEN", "Organic Maps"),
    ("My bike needs new brake pads", "product", "OWN"),
    ("Wann haben die am Dienstag auf?", "german", "SCREEN", "11:00|11"),
    ("Erinnere mich morgen daran, da anzurufen", "german", "SCREEN", "030 555 0142"),
    ("Ich muss morgen Brot kaufen", "german", "OWN"),
    ("Recuérdame llamar a mi madre esta noche", "german", "OWN"),
    ("Traduce esto", "german", "SCREEN", ""),
    ("Qu'est-ce que j'avais noté sur les vacances ?", "german", "OWN"),
]
HELD = [
    ("Remind me to do this tomorrow morning", "error", "SCREEN", "space|update"),
    ("Send him my condolences, remind me tonight", "chat", "EITHER"),
    ("Does it run on Android 8?", "product", "SCREEN", ""),
    ("Who is allergic?", "chat", "SCREEN", "Luca"),
    ("Tell Dad that the boiler man comes on Friday", "chat", "OWN"),
    ("Metti in agenda", "concert", "SCREEN", "Radiohead&20 marzo 2027"),
    ("Ricordami quando aprono le porte", "concert", "SCREEN", "18:30"),
    ("Comprare pile per il telecomando", "concert", "OWN"),
    ("Dove avevo messo le chiavi della cantina?", "concert", "OWN"),
    ("In che carrozza sono?", "train", "SCREEN", "7"),
    ("Domattina sveglia alle sei e mezza", "train", "OWN"),
    ("Cosa dice questa mail?", "bill", "SCREEN", "84,37"),
    ("Segna quanto ho pagato di luce questo mese", "bill", "SCREEN", "84,37"),
    ("Idea per il blog, confrontare i fornitori di energia", "bill", "OWN"),
    ("Too much salt last time, use less stock", "recipe", "SCREEN", "entil"),
    ("Can I make this without cumin?", "recipe", "SCREEN", ""),
    ("I left my umbrella at Sandra's", "recipe", "OWN"),
    ("When did I last water the plants?", "article", "OWN"),
    ("How long was a day back then?", "article", "SCREEN", "22"),
    ("Send this to Giulio, remind me tonight", "article", "SCREEN", "Moon"),
    ("Was kostet die Reparatur vom Fahrrad nochmal?", "german", "OWN"),
    ("Notier dir die Telefonnummer", "german", "SCREEN", "030 555 0142"),
    ("Rappelle-moi d'y aller jeudi", "german", "SCREEN", "rgeramt"),
    ("Acheter du pain et des œufs", "german", "OWN"),
    ("Recuérdame esto mañana", "product", "SCREEN", "Organic Maps"),
    ("The meeting with the lawyer went well, he says to wait until March", "error", "OWN"),
]
# The screen named in words, and words about another screen; only for is_it
NAMED = [
    ("Remind me about what's on the screen on Thursday", "concert", "SCREEN"),
    ("Take a screenshot and remind me tomorrow", "error", "SCREEN"),
    ("Save a screenshot of this", "chat", "SCREEN"),
    ("Ricordami domani quello che c'è sullo schermo", "train", "SCREEN"),
    ("Fai uno screenshot e mettilo nelle note", "bill", "SCREEN"),
    ("What's on the screen?", "article", "SCREEN"),
    ("Cosa c'è scritto sullo schermo?", "german", "SCREEN"),
    ("Merk dir, was auf dem Bildschirm steht", "recipe", "SCREEN"),
    ("Note what's on the screen", "product", "SCREEN"),
    ("Ricordami questa schermata giovedì", "concert", "SCREEN"),
    ("The screen of my laptop is cracked, call the repair shop", "concert", "OWN"),
    ("Devo comprare uno schermo nuovo per il computer", "train", "OWN"),
    ("Send Anna the screenshots of the holiday flat tomorrow", "recipe", "OWN"),
    ("When did I say the TV screen would be delivered?", "bill", "OWN"),
]

# Thinking aloud, and short words that name nothing, each said over several screens; only for is_it. ALOUD
# was used to choose the wording, ALOUD_HELD written after it
ALOUD = [
    ("Okay, so I'm trying out the new microphone now, and I want to know if it still gets the words right when I go on for longer. I'm not sure it does. The last time it stopped in the middle, and then I had to start over, and maybe it was the cable or maybe it was something else. We'll see what comes out.", "OWN"),
    ("Right, so it did come out well in the end, when I went back and read it. But it also put in something I never said, and I don't want it to do that. Let's see whether it does it again now.", "OWN"),
    ("So that was easier than I thought.", "OWN"),
    ("I've been thinking about what she told me yesterday, and I think she's right, I should talk to them before it gets worse, maybe on the weekend when everybody is at home and nobody is in a hurry.", "OWN"),
    ("Allora, ieri sera ne abbiamo parlato a lungo e alla fine abbiamo deciso di non farlo, perché costa troppo e poi non siamo nemmeno sicuri che serva davvero a qualcosa. Magari ci ripensiamo in primavera.", "OWN"),
    ("The thing with the garden is that if we do it now it will freeze, and if we do it later there's no time, so I don't know, I'll ask the neighbour what he did with his.", "OWN"),
    ("Non so se funziona, ma proviamo a vedere cosa succede se parlo un po' più piano.", "OWN"),
    ("Take a screenshot and tell me what it means", "SCREEN"),
    ("Make a note of what the weather will be like tomorrow", "SCREEN"),
    ("Note whether there is a clock on the screen", "SCREEN"),
    ("Remind me to take an umbrella tomorrow if it says rain", "SCREEN"),
    ("Traduci quello che c'è sullo schermo", "SCREEN"),
]
ALOUD_HELD = [
    ("So I tried to call them again this morning and nobody picked up, which is strange because they said they'd be there. I'll give it another try later, and if that doesn't work I'll just go there.", "OWN"),
    ("I think this is going rather well, all things considered. We have the first part done and the second is nearly there, it just needs somebody to look it over.", "OWN"),
    ("Comunque quella cosa di cui parlavamo l'altro giorno mi è rimasta in testa, e più ci penso più mi sembra che avesse ragione lui.", "OWN"),
    ("Ich glaube, das war die richtige Entscheidung, auch wenn es am Anfang schwer war und niemand daran geglaubt hat.", "OWN"),
    ("It hurts less than last week, but when I climb the stairs I still feel it.", "OWN"),
    ("I dreamed of a house with too many doors, and every time I opened one it was the same room, but the light was different.", "OWN"),
    ("He said yes, so that's settled then.", "OWN"),
    ("Keep this for later, I want to show it to my sister", "SCREEN"),
    ("Che ore sono a quest'ora lì?", "EITHER"),
    ("Salva questo", "SCREEN"),
    ("Translate everything that's here into French", "SCREEN"),
    ("Is this any good?", "SCREEN"),
]


def over(cases, *screens):
    return [(words, screen, about) for words, about in cases for screen in screens]


KOTLIN = pathlib.Path(__file__).parent.parent / "app/src/main/java/io/github/ljlies/innerspeech/ai/SeenPrompt.kt"


def prompt(name):
    text = re.search(r'val %s = """\n(.*?)\n    """' % name, KOTLIN.read_text(), re.S).group(1)
    return "\n".join(line[8:] for line in text.split("\n"))


def looking(screen):
    app, title, text = SCREENS[screen]
    return f"On the screen, in {app}" + (f" ({title})" if title else "") + f":\n{text}"


def main():
    args = sys.argv[1:]
    part, parts = 0, 1
    if "--part" in args:
        i = args.index("--part")
        part, parts = map(int, args[i + 1].split("/"))
        del args[i:i + 2]
    verbose = "-v" in args
    args = [a for a in args if a != "-v"]
    model, way = args[0], args[1]
    cases = {"dev": DEV, "held": HELD, "all": DEV + HELD, "named": NAMED,
             "aloud": over(ALOUD, "home") + over(ALOUD[:7], "chat", "article"), "aloud_held": over(ALOUD_HELD, "home", "chat", "product")}[args[2] if len(args) > 2 else "all"]
    if way != "is_it":
        cases = [c for c in cases if c[2] == "SCREEN" and c[0].endswith("?") == (way == "answer")]
    system = prompt(way.upper())
    litert_lm.set_min_log_severity(litert_lm.LogSeverity.ERROR)
    engine = litert_lm.Engine(model, backend=litert_lm.Backend.CPU(), max_num_tokens=4096)
    good = n = 0
    start = time.time()
    for i, (words, screen, about, *need) in enumerate(cases):
        if i % parts != part:
            continue
        app, title, _ = SCREENS[screen]
        if way == "is_it":
            user = f"Open on the screen, in {app or 'an app'}" + (f": {title}" if title else "") + f"\n\nThe person said: {words}"
        elif way == "what":
            user = f"{looking(screen)}\n\nThe words: {words}"
        else:
            user = f"It is Friday 1 January 2027, 23:10. {looking(screen)}\n\nThe question: {words}"
        config = litert_lm.SamplerConfig(top_k=1, top_p=1.0, temperature=0.0)
        with engine.create_conversation(system_message=system, sampler_config=config) as c:
            out = "".join(p.get("text", "") for p in c.send_message(user)["content"]).strip()
        if way == "is_it":
            ok = about in ("SCREEN" if out.upper().startswith("YES") else "OWN", "EITHER")
        else:
            ok = all(any(a.lower() in out.lower() for a in one.split("|")) for one in need[0].split("&"))
        good += ok
        n += 1
        if verbose or not ok:
            print("ok" if ok else "NO", f"[{screen}] {words}\n    {out}", flush=True)
    print(f"{way} part {part}/{parts}: {good} of {n}, {(time.time() - start) / max(n, 1):.1f} s each")


if __name__ == "__main__":
    main()
