# Design

How Inner Speech is put together, and why. The research behind the choices is in
[research.md](research.md).

## The idea

An app for a memory that needs help: summoned in a moment, listening at once, and then doing as
much as it can by itself (writing down what was said, making it readable, titling and filing it)
so the note can be found and read easily later.

## Something to see at once

The models are slow, so the app shows something meaningful before they are done (LjL, 24
December): what it can already tell by itself (InTime's times, the search, the counts), in the
place and shape of what is coming. Live text appears while one speaks, skeletons stand for the
to-dos that were counted, a question's time and the notes from it come before the answer. Three
rules follow:

- What's shown early is true by itself, and looks provisional (dimmed, shimmering).
- The final thing cross-fades into its place, rather than the screen being rebuilt.
- What may still be replaced can't be tapped, until a moment after the swap, so that a tap never
  lands on something other than what was aimed at.

## A note's way

```
speak ──► RecordingService ──► WAV file (audio/note-<time>.wav)
              │   (mic, 16 kHz mono)
              └──► LiveSession ──► speech engine (live text on screen)
Done ──► engine finishes ──► note: TIDYING   (whole recording transcribed)
                          └─► note: TRANSCRIBING (engine stopped early / failed / none chosen)
ProcessingService: TRANSCRIBING ──► file transcription ──► TIDYING ──► Gemma 4 E2B ──► DONE
                                                   (to-dos, reminders; then the tidy note)
```

Each note has a `Stage` (`data/Note.kt`): RECORDING, TRANSCRIBING, TIDYING, DONE. Whatever can't
happen now (no engine chosen, model not downloaded, an error) leaves the note waiting, with a
`problem` to show; it moves on when that changes (an engine chosen, the model installed, the app
opened again). The recording is never lost: a note left at RECORDING by a crash is repaired at
start (`App.recoverInterrupted`).

## Parts

| Package | What |
|---|---|
| `audio` | `Recorder` (AudioRecord thread, 100 ms buffers, level), `Wav`/`WavWriter` (header synced every 2 s, repair after a crash), `Compression` (the phone's encoders and decoders), `OggOpusWriter` (the file around it), `Pcm` (is the copy the same recording?) |
| `record` | `RecordingService`: microphone foreground service; tees audio to the file and the live session; finishes the note |
| `transcribe` | `Transcriber` (live + file), `QueuedSession` (queue + writer thread, so the mic never waits), `RecognizerTranscriber` (SpeechRecognizer + `EXTRA_AUDIO_SOURCE`, pipe live / file afterwards, segmented session), `OpenTranscribeTranscriber` (AIDL, `openStream` or `transcribe`), `Engines` (discovery), `EngineTest` (TTS sentence → engine, watching for a microphone opened meanwhile) |
| `ai` | `Bench` + `BenchService` (the CPU/GPU speed test in its own process), `Model` (the pinned `.litertlm` files: Gemma 4 E2B, EmbeddingGemma 2; SHA-256), `ModelDownloadService` (queued, resumable), `NoteModel` (LiteRT-LM engine; fresh conversation per request, greedy, loop guard, timeout), `NotePrompt` (fixed format + editable writing rules, answer parser, chunking, loop detection), `ChangePrompt` and `ChangeItemsPrompt` (a change to a finished note, and to its to-dos and reminders), `SearchModel` (LiteRT-LM `EmbeddingEngine`, shared, closed when idle) |
| `work` | `ProcessingService`: transcription from files, then the model's part (`Understand`: to-dos and reminders; then tidying), newest note first; then what was said about finished notes (`Changing`); then the search vectors of new or edited notes; the writing model is `ai/LoadedModel`'s, shared with questions |
| `data` | `Note` (with timed `Segment`s and `Word`s), `Timing` (pieces of the transcript in the recording), `NoteStore` (SQLite + FTS4 unicode61 index + `vectors`, `todos`, `reminders`, `changes` tables; StateFlows), `Search` (hybrid ranking), `When` (the reminder's time from the parts the model read), `Backup` (export/import zip), `Recordings` (compressing them, and back to WAV for the engines) |
| `remind` | `Reminders`: exact alarms kept in step with the `reminders` table, the ringing notification (Done, In 15 minutes), the notification of what a note gave (Undo, Confirm, or Pin for suggestions) |
| `ui` | Compose, Material 3, the family's look (soft cards, rounded shapes, own palette: teal) |

## Decisions

- **The app owns the microphone**, and the speech engine gets a copy of the audio: that's what
  lets it record and transcribe at once, and keep the recording.
- **Recorded as WAV, kept as Opus** (AAC on Android 8 and 9) (LjL: no reason to keep WAV forever, nor for a setting if
  there's no difference). WAV loses nothing if the app is killed mid-note, but is 1.9 MB a minute.
  Once the words are written down and no note is waiting, `ProcessingService` turns the WAV files
  into Opus at 64 kbit/s, 0.5 MB a minute (`Recordings.compress`): those of new notes, of changes
  to notes, and of older notes too, newest first.
  - Right away, without waiting for the charger: some 5 seconds of work for a minute of speech
    on a phone, which no note waits for.
  - The WAV is deleted only after the Opus file, decoded again, turned out as long as it and with
    the same waveform (`Pcm.difference`); if not, the WAV stays and Timings says why.
  - It gives way to a new recording, a waiting note and the speech model comparison, and leaves a
    recording that is being listened to for the next time.
  - Speech engines take WAV: to transcribe again, `Recordings.asWav` makes a temporary one.
  - Android 8 and 9 have no Opus encoder: AAC (.m4a) there, at the same rate, with the phone's own
    encoder. Not an unencumbered format, but those phones are the likelier ones to be short of
    space (LjL). Android's .m4a doesn't tell the encoder's delay, so the sound starts about a
    tenth of a second late in it, which the check before deleting the WAV allows for.
- **Two transcription routes** (Android's API with an allowlist by test; Open Transcribe), because
  neither alone covers the engines people have (research.md §1).
- **Gemma 4 E2B on LiteRT-LM**, CPU or GPU, with fallback to the CPU (research.md §2).
- **CPU (with XNNPACK or YNNPACK) or GPU, decided by a test** (`Processor`, `Bench`,
  `BenchService`): the same steps as real notes, through the same `NoteModel`, on each: load the
  model, read both sets of instructions, tidy a note and look for its to-dos, then the same note
  again as the next one in a row, with the instructions already read. Judged on a note after a
  break plus the next one: the model stays loaded for the next note (LjL, 2026-12-13), but a slow
  load still counts. The faster of the CPU's two engines; the GPU only if ≥ 1.3× faster than that.
  A load that makes the cache isn't counted: the model is loaded again. Until 2026-12-25 the test
  read the instructions again for each note and left out the to-dos, which flattered the GPU
  (research.md §2); results from then count as untested.
  It runs in a `:bench` process, so a GPU driver crash or hang kills only that (the screen
  notices the process dying, or a 4-minute timeout, and goes on with the next processor). The
  process is bound as `BIND_IMPORTANT`, to get the cores that the app on screen gets. While the
  GPU runs, the dialog showing the test times its frames: a gap over 0.5 s while it writes is a
  freeze (over 1 s while it loads the model: a stutter once is bearable; LjL, 2026-12-13), and the
  screen is kept on while it runs. A GPU that froze the screen isn't chosen; if the dialog was
  left, a freeze can't be ruled out and the GPU isn't chosen either. The result is kept per model
  revision and LiteRT-LM version. Settings: Automatic (the test's choice; YNNPACK until
  it's run), CPU with either engine, GPU. The processing waits while a test runs, so two
  copies of the model are never loaded.
- **YNNPACK until the test has run** (LjL, 2026-12-25): it won on both phones tried, and needs no
  cache (0.8 GB). There's no way to know about other phones, and it's experimental: if the app dies
  twice in a row while using it, Automatic goes to XNNPACK until the test is run (once could be
  Android stopping the app). If it won't start, that load uses XNNPACK.
- **No cache kept for YNNPACK** (2026-12-25): once notes run on it, the files made for XNNPACK and
  the GPU are deleted, at the next note or when the comparison, which needs them, is turned off.
  Going back to those, or testing again, makes them anew, and that first load is slow.
- **Not adapting to how the notes come** (2026-12-25): LjL suggested choosing by habit, one note
  after a break or many in a row, if different processors won. On the two phones measured
  YNNPACK wins or nearly ties both ways, so it isn't built; the test keeps the parts apart, should
  a phone with two clear winners turn up.
- **Comparing the processors** (debug mode, 2026-12-21, only in test builds since 2026-12-27; `Compare`,
  `LoadedModel`): a switch on
  the Timings screen, off by default. The app keeps using the answers of the processor it runs
  on; each request the writing model answers is kept (system text, request, answer; at most 20).
  When the model would be unloaded anyway (10 minutes after its last use), it is instead
  unloaded, loaded on the other processor (its LOAD is logged as usual), sent the same requests
  one by one, and unloaded; the processing service stays up until that's done. A "Compare now"
  button under the switch (with how many requests wait, at most 50) does it at once, so that LjL
  can compare a batch of notes and share the log right after. The waiting requests are also kept in a
  file (`compare-pending.json`, removed once compared): in LjL's log of 21 December a batch was
  never compared, most likely because the app was stopped before the 10 minutes were up. Each gets a
  COMPARE entry:
  same or different, and when different both answers and the first character where they part.
  Since LiteRT-LM 0.21.0 the requests go in turn to each `Processor` that didn't answer them.
  Requests are compared one by one with the same input, so a later request that depended on an
  earlier answer is still a fair test. Never two copies of the model at once: the phones have
  under 1 GB free with one loaded. A note that comes while a comparison runs waits for it (a
  minute or more), then loads the model again. The first version compared 5 s after each use:
  LjL's log of 21 December showed every note then reloading and reading both sets of
  instructions again (two PRIMEs of 5–8 s, ~11 s a note), which waiting for the unload avoids. If the GPU won't start, the entry says so and
  nothing is compared. Runtime-agnostic: it compares the text a `NoteModel` returned.
- **Questions get an answer** (`AskPrompt`, `Asker`): a search that looks like a question (ends
  with "?", or starts with a question word or an opener such as "please", "tell me", "vorrei
  sapere", in English, Italian, German, French or Spanish; not "per favore") offers an answer from the notes; one asked by voice,
  with the keyboard's search key or from the "Ask your notes" shortcut is answered at once. The 5
  best notes found go to Gemma with the question; the answer cites them by number and they show
  under it, with their days. When it cites all 5, it is asked again with 10, then 20, the answer
  staying on screen with a pulsing line under its notes; only the last is read aloud. While
  Gemma reads, a spinner stands in the search box where the clear button is. Without the search model, Gemma's keywords pick the notes. The
  model is the writer's, loaded on demand and let go after a minute, or at once if a note needs
  processing; the asker waits for the processing rather than loading a second copy.
- **A question that names a time is answered from that time** (`RangeRequest`; LjL, 24
  December): "my appointments between tomorrow and next week", "what did I write yesterday?".
  InTime works out the dates (`InTime.range`, told the question's language as a note's is, when it's clear; two times in a question are the ends of a range),
  and Gemma gets the reminders due and the notes written then, under a heading each, and tells
  which was asked about. "On Monday" can be the last or the next one: both are given, marked as
  already past or still to come. At most 10 reminders for each and 10 notes in all; of more, the
  notes the search found, then the nearest to now, and the heading says how many there are. If the answer isn't
  there, the question goes on as any other, and the card says so. When nothing was due or
  written then, Gemma is first asked only whether the question is about what there is at that time: if so, the
  answer is that there's nothing. Otherwise ("what could I cook tomorrow?") it goes on, the request says that
  the time is empty, and notes whose own words name other days and not that one are left out
  (`NamedDays`), since Gemma takes an old note's "tomorrow" for the question's (research.md §7).
  In the notes given to an ordinary question, the date follows a day named by other words
  ("tomorrow (Monday 21 December 2026)"). "Tomorrow" asked in the night is the day already begun, as in a note. That there's nothing is known before Gemma starts, so the card says it at once, with the
  dates and no lines (LjL: charts of nothing, months away, are odd).
  Of the last and the next one, the one with nothing in it isn't shown, nor given to Gemma, unless it's the next and the
  closer ("Fri, 25 Dec: nothing", when only last Friday has something).
  The answer's card shows the time as soon as the question is sent (`AskedTimeline`; LjL): the
  question's own words, the dates they were read as, and a line for reminders and one for notes with the
  range as a bar, a dot for each and a mark for now. A time InTime doesn't read shows none. When
  there are too many for Gemma, the card says so and the ones it reads have larger dots. Up to 10
  notes from that time (written then, or with a reminder due then) are listed at once, dimmed,
  and cross-fade to the ones the answer came from; they open only 0.3 s after that. More than 10
  aren't listed: they would say little and push the answer around.
- **Following the recording without speech recognition of our own** (`Timing`): every note gets
  timed pieces: the engine's own (Open Transcribe's sentence timings; Android 14's word timings,
  asked for with `EXTRA_REQUEST_WORD_TIMING`, used when a service sends them); for a live Android
  session, the time each piece arrived (a piece runs from the previous one's end to its arrival:
  marked estimated); otherwise sentences timed by their share of the text. Pieces that don't match
  the transcript (edited, or from another run) fall back to the estimate. A tap on a word plays
  from it (0.4 s earlier when estimated); while playing, the sentence is shaded and the word,
  found by its position in the sentence, marked. A note not yet tidied shows its transcript that
  way in place of the text.
- **One cache marker per backend**: the GPU's compiled programs are a cache of their own.
  Downloaded, not bundled: 2.6 GB, and F-Droid has no partial updates.
- **The model answers in a fixed labelled format** (TITLE / CATEGORY / TAGS / NOTE), parsed
  leniently (Italian labels, markdown, missing labels). Existing categories are given to the
  model so it reuses them. It picks a topic in the same background request. While the library
  has fewer than eight category names, localized starter topics supplement the existing
  choices. The first use gives a starter topic its stored label. Later notes can reuse that
  label across languages. Category matching ignores case and accents.
- **Plain SQLite**, no Room: tables for notes and vectors and an FTS4 index, no annotation
  processing.
- **Hybrid search**: words first (what you remember saying), then meaning (what it was about),
  then, for queries of 3+ words, notes with some of the words (research.md §7: before the meaning
  results they did harm).
  A vector is keyed by its model and the text it was made from, so edits and a future model
  change re-index by themselves. Brute-force cosine over all notes: thousands take milliseconds.
- **To-dos and reminders: the model says what was said, the app works out when** (research.md
  §6). `ActionPrompt` gets the note alone and asks for `TODO` / `REMIND: when | what` lines,
  with three examples. By default (method F, 2026-12-12) the "when" is one JSON object: `in`
  {hours, minutes} for a time counted from now, or `day` (today, tomorrow, a weekday, a date)
  with `clock` and `part_of_day`, saying apart what LjL called relative and absolute times. The
  older methods B–D, kept in Settings for comparing, have for each reminder a second narrow request (`WhenPrompt`: the note, its "when"
  and "what" in; one JSON object of time parts out: `days_later`, `weekday`, `clock`,
  `part_of_day`, `same_time`…), and `When` does the sums, counted
  from when the note was recorded (so a note tidied later still means its own "tomorrow"). Gaps:
  no time → 9:00; hours 1-6 without "morning" → afternoon; a time gone → the next one.
  Gemma is not told the date: given it, it starts working dates out and gets them wrong, and
  given a time calculator as a tool it didn't call it (research.md §6, 2026-12-11). It is good
  at the other half, turning "ten minutes from now" or "fra un quarto d'ora" into "in 10/15
  minutes"; `When` reads those and the common spoken forms, and "same time" is the time the note
  was said (put back from the transcript when Gemma leaves it out of the "when").
- **The instructions are read once per model load** (`NoteModel`): for each system text a
  LiteRT-LM `Session` that has read it (the preface `Conversation.renderMessageIntoString` puts
  before a request) is kept, four at most, and each request continues a `clone()` of it.
- **One loaded model for notes and questions** (`LoadedModel`, 2026-12-12): whoever needs the
  writing model next (the processing of a note, a question) gets the same copy, with the
  instructions it has read, one at a time; it's unloaded 10 minutes after its last use, or
  when the speed test starts. Before, a question unloaded the notes' copy, and the next note
  loaded it and read its instructions again. The key
  is the text itself, so edited instructions simply get a session of their own. Same answers as
  a fresh conversation (18 of 18); if the session way ever fails, a fresh conversation every
  time from then on. Sessions have no output limit, so answers are cut at ~4096 characters.
- **The model gets ready while a note is dictated** (`Warmup`, 2026-12-25; LjL): one second into
  a recording it is loaded and reads the instructions for tidying, which after a break is about
  8 s of waiting before the title appears. Those for the to-dos are read after the tidying, as
  before: a reading can't be interrupted, and a note done during that one had to wait for it. The
  text comes from the same place as the note's own request, since what was read is found by it; a
  note over one request's length needs other instructions, and reads them then. Only when loading is
  light: YNNPACK, or a complete cache; and when the free memory, above the level where Android
  stops other apps, holds a quarter of the model's file size (Gemma 4 E2B took 1.1 GB of its 2.6).
  It was half at first, which refused with 1.4-1.5 GB free on both phones, although the same model
  loaded in 3.3 s right after the note; Android can stop apps in the background for the rest, and
  has to for the note anyway. In the assistant it waits until the words look like a note, since a question
  would have to wait for instructions it doesn't need. A recording thrown away reads nothing more.
  The speech engine comes first (LjL): until it has finished, all this runs with Linux's idle
  policy (`IdlePriority`), since a low priority alone (nice 9) wasn't enough, and reading on the
  slow cores only did worse (research.md §2). The runtime's threads take both from the thread that
  loads the model; Android's `chrt` sets the policy. They return to normal as soon as the speech
  engine is done, even in the middle of a reading (if they can't, the model is unloaded). Nothing
  is read ahead if the policy can't be set, or if the model was already loaded for something else.
  On by default, with a switch on the Timings screen; each dictation's DICTATE entry says how long the
  speech engine took to finish, how it and the microphone kept up, and what was read.
- **Timings** (`Timings`, Settings → Timings): the last 100 model loads, requests (with time to
  the first words, and whether the instructions were already read), transcriptions and
  indexings, kept in a small file; to see on the phones what's slow.
- **What of the Timings is shared is chosen** (`TimingsShare`, 2026-12-22, from LjL's notes of that
  day): the Share button opens a screen to leave out categories or single notes and questions, and
  to share the words or only numbers. Numbers only is the default, for users other than LjL; the
  choice is remembered. Each step says which note, or which question and its notes, it is about
  (`Timings.about`, carried by the coroutine, so new steps get it without passing it along). The
  log on the phone stays whole: a note's category is only known after it has been written, and may
  change, so the choice is applied when sharing. A question is left out with any of the notes it
  was answered from. Once a category is left out, so is what can't be told to be outside it
  (deleted notes, notes with no category yet), unless ticked by hand;
  and its name is taken out of the list of categories in the other notes' requests.
  A slider takes only the latest steps, and the log can be shared as a .txt file instead of text: 100
  steps with their words were too much for KDE Connect and for a Matrix message (LjL). Clear is
  away from Share and asks first: it could lose a long CPU and GPU comparison by mistake.
  The shared text starts with the app's version, the Android version and the phone's model
  (2026-12-26): LjL wants sharing logs to work the same way in all the apps, as in LjL-Droid's
  docs/app-guidelines.md ("Sharing logs"), which also sets the layout and wording of both screens:
  change them there first. The Share screen starts with what the shared text tells about the user.
- **An unsure time is checked, not guessed** (LjL's plan, 2026-12-11): the model may end a
  reminder's "when" with "?", and a "when" the app can't read is unsure too. Such a reminder is
  kept with the best guess (or the next day at 9:00) in state `CHECK`: it doesn't ring; the note
  and the to-do list show "Check the time", with "It's right" and Change (the date and time
  dialog starts from the guess). Times will move to the calculator tool (research.md §6) once
  the model comparison is done; the check stays.
- **Notes are prose unless they're a list**: the tidy prompt asks for paragraphs and gives one
  example each way; without it Gemma put every sentence on its own bullet (research.md §2,
  "Bullets"). It's also told that the recogniser's full stops can just be pauses.
- **Never silently wrong**: what was understood shows on the note right under its title
  (reminders with the words their time came from, with Change, Done, Remove; to-dos removable;
  crossings with Undo; "which one?" when the model wasn't sure), and as a notification with Undo.
  A note that only crossed things off is a *command* (`Kind.COMMAND`): not tidied, out of the
  list, reachable from what it crossed off.
- **One notification for what a note gave** (LjL, 2026-12-21: a note saved from the assistant
  is never shown, so a reminder suggested later went unseen). `Reminders.found` posts one
  notification per note, built from the note's open reminders and to-dos as they are, on the
  "What a voice note asked for" channel, whatever took the note. What differs is when:
  reminders on a pinned card always (they will ring); to-dos, and an unpinned card's
  suggestions, only while the app isn't on screen (the assistant, the tile, the screen off),
  since in the app the card already shows them. A pinned card's has Undo and up to two Confirm
  buttons for times to check; a suggestion's has Pin, which makes its items active (reminders
  then ring). Reworded items update it silently; pinning or unpinning on the card clears it.
  The assistant asks for the notification permission with the microphone's. Its status bar
  icon says what it's about: an alarm clock with a reminder (as on a ringing reminder), a
  ticked box with only to-dos; the microphone stays for recording. While notes are being
  written and the app isn't on screen, "Writing down your notes" moves to a second channel
  ("with the app closed") so its pen shows in the status bar: default importance with no sound
  or vibration, since some phones hide a low ("silent") one's icon; on screen,
  and while it only waits ready, it stays minimal (no status bar icon).
- **Notes don't cross off to-dos** (LjL, 2026-12-12; was: the newest 30 open items numbered for
  the model with every note). With 14 or more, the model copied them all back into its answer,
  and a note that only mentioned "done" crossed off an unrelated to-do (research.md §6).
  Crossing off is an action, done by tapping; by voice it may come back as an "assist" in
  search (plan.md G1). Commands and "which one?" stay for notes made before.
- **Done glows when the words stop** (`RecordScreen`, 2026-12-12): testers didn't see that a
  note needs Done. 2.5 s after the last words (and a quiet room, or 6 s without words), Done
  breathes: a layered glow swelling every 2 s with a wave going out, faded in and out; nothing
  animates while it's off. The first glow of a recording also gives one short buzz, through the
  system's touch feedback (no permission, off if the person turned touch feedback off), for a
  phone not being looked at. Only once, so that pausing to think isn't nagged.
  - 2026-12-13: the first version (3.5 s, a breath every 2.8 s as WakeBridge's, fainter) was
    too subtle (LjL).
- **Reminder times from InTime** (2026-12-13): a note's one reminder takes the time InTime
  (LjLies/InTime, a git submodule built with the app) reads in the transcript, resolved by its own
  `resolve`, and "You said" shows the words it read. The model's time JSON is the fallback: for
  notes with several reminders (InTime gives one time per note) and for languages InTime doesn't
  read. An InTime time is taken as sure; the model's "?" no longer makes it wait for checking.
  In a language InTime reads, when it finds no time, the model's time is used but always waits
  in "Check the time".
  Reminders also show how long until they're due, worded by Android
  (`DateUtils.getRelativeTimeSpanString`).
  InTime lists every time in a note (LjLies/InTime#2); the app takes the best one to come: not
  said about the past (InTime marks those `"past": true`), not only how long, and not more than an
  hour before the note was said. Durations and past times stay in InTime's output: what to ignore
  is the app's decision, so the library stays general.
- **Night hours** (2026-12-13, LjL's rules): a setting for when night is. A bare hour at night
  moves to the day without asking; a time meant for the night, or counted from now and landing
  in it, waits to be checked; "tomorrow" said after midnight is today's date. A reminder waiting
  to be checked has a Confirm button on the notification, so it isn't missed.
- **Action cards** (2026-12-15, G9). With both options enabled, tidying a single chunk
  counts reminders and to-dos before the body. The next request extracts the items even for
  zero or one. Two explicit zeroes finish the note and show a muted suggestion while
  extraction runs. A single item uses the G8 shortcut immediately, including InTime for
  reminders. Background extraction can refine the item's wording while preserving its
  time and state. Positive counts and older notes stay pinned by default. Long
  notes and actions without tidying still use direct extraction.
  The pin applies to the whole card. Unpinned rows stay on the note and in backups, outside
  the agenda, summary and alarms. Checking a guessed time is separate from activating a card.
  A swipe dismisses an unpinned card, cancels pending extraction and leaves tidying alone.
  If fewer items survived extraction than the total count, the footer offers another pass
  with the counted reminders and to-dos named apart, and may suggest to-dos the note implies (a
  recipe's ingredients) (2026-12-20). Keep the existing rows until a
  larger result is available.
- **Suggestions when nothing was counted** (2026-12-20, LjL): after two zeroes the extraction
  request asks for a reminder for an appointment or event of the speaker's own, and for to-dos
  the note implies (a recipe's ingredients); that reminder is kept although the note doesn't say
  "remind me": the card is unpinned, so nothing rings until it is pinned. A reminder is kept the
  same way when tidying counted one. Asking for any clear to-do brought back statements made
  into to-dos (research.md §6).
  A single counted to-do still shows at once. When InTime finds one time to come in the note,
  ACTIONS is told so and decides (a deadline counts as a time to remind at, LjL 21 December): if it answers a reminder, the to-do becomes a reminder at
  InTime's time waiting to be checked, on the same card; an edited or ticked to-do stays (LjL's
  ci486 log, 20 December). Several counted to-dos and no reminder, with times to come, get the same line;
  the reminders ACTIONS answers wait to be checked (ci499). An X in the time's colour beside a time waiting to be
  checked says "no time": its reminders become to-dos (LjL, 21 December: an icon, not words, not
  a second alarm; checking confirms a time, the X is the other answer). The snackbar can undo it.
  Not on sure times. From LjL's ci542 log: a to-do that repeats a reminder of the same answer is
  always dropped (on the 201 battery notes it changes one answer and no exact score); a to-do
  shown at once becomes several when ACTIONS answers several; the card offers to look again
  when it has fewer reminders than tidying counted, and looking again keeps an answer with more
  reminders even if it has no more items. Looking again at
  a short note without counts gets the time line too, and a to-do that repeats a reminder ACTIONS
  answered beside it is dropped ("TODO: milk" and "REMIND: tomorrow | milk"). A suggestion's pin shakes once when
  it first appears, to say that pinning makes it stick.
  Compare prompts with `tools/action_test.py MODEL app/src/test/resources/todo-tested-prompt.txt --expand`.
- **Requests about the note are the tidy request's** (2026-12-13): its rules say "don't answer
  questions found in it", no longer "or follow instructions"; with that, more requests about the
  note were done, and nothing that only looked like an instruction. The to-do request is told
  that a to-do is the speaker's own thing to do or get, later, and that another step writes the
  note and takes its requests. A list that only informs may still become to-dos when the count
  says several; LjL: a fair suggestion, better offered than added (plan.md G9).
- **The speed test's result goes to Timings** (2026-12-13), with the longest waits for the screen,
  so it can be shared without screenshots. The processor setting sits under the models.
- **No Google Play libraries** (2026-12-12): LiteRT-LM 0.20 brought Play's model delivery through
  LiteRT 2.4.1, and the build excluded it; LiteRT 2.5.0 no longer has it (research.md §2, §6).
- **Reminders ring with `USE_EXACT_ALARM`** (Android 13+; `SCHEDULE_EXACT_ALARM` on 12): reminders
  are what the app is for. Alarms follow the table (`Reminders.follow`), so editing or deleting a
  reminder anywhere is enough; a restart, a time change or an update only needs the process to
  start, and reminders whose time passed meanwhile ring then.
- **The notes list can be sorted** (`NoteOrder`; LjL, 2027-01-01, to find recordings where the
  microphone was left on): newest, oldest, longest or shortest recording first, or by title. By
  length rather than file size: it's already on the card, and the size follows from it, since
  recordings are all compressed alike. The button is filled while the order isn't the usual one,
  and a new note brings back newest first, or it would be lost among the others. The order isn't
  kept when the app is closed. Search results are sorted within their two groups.
- **The app opens to the notes**: recording on open is a setting, off by default; the launcher
  shortcut and the Quick Settings tile record at once.
- **Speech apps suggested by fit** (Scrib, Marmalade, Anti-Vocale), each opening its page in an
  F-Droid client if one is installed (`market://`, else f-droid.org).
- **Export/import**: one zip, `notes.json` + `audio/`; import adds only notes not already there
  (same time and transcript), keeps to-dos, crossings and reminders, and never looks at imported
  notes for new reminders.
- **Renamed from InnerMonologue to Inner Speech** (LjL, 2026-12-21), before the first release:
  shorter under a launcher icon, and it fits an app centred on speech that may later offer speech
  recognition and voices to other apps. The package ID changed with it, so Android sees another
  app: notes move by exporting from the old one and importing into the new one (files exported
  under the old name are accepted). Settings and the downloaded models don't move. Recorded test
  results keep the old name where it was part of what was sent or logged.
- **The note fills in as it's written** (LjL, 2026-12-14): while the model tidies a note (or a
  note is transcribed again), its title and text show in their places, in the notes list and on
  the note, fading in as each starts and growing as the model writes them; only the status line
  says what's happening. The card with the model's raw answer, which looked like debugging, is
  gone. The answer is read as it grows by `NotePrompt.draft`, the same reading as the finished
  one, so nothing here depends on the runtime: any backend that hands over text as it comes works.
- **Editing a note by keyboard** (LjL, 2026-12-19: notes looked immutable). Editing existed
  from the start but didn't show (a tap on the title, ⋮ › "Edit the text" in a small dialog). Now
  a pencil in the note's top bar opens M3's full-screen editor: ✕ on the left, Save on the
  right, title and text as plain fields in the note's own type sizes, the cursor at the end of the
  text so that adding to a note is pencil and type; a tap on the title opens it at the title.
  Leaving with changes asks before discarding them. The text is edited as written, "- " and
  "## " included (a hint line says so): no rich-text toolbar for two kinds of line.
  What an edit does to the rest:
  - Off while a step is still writing the note: its answer would land on top of the changes.
  - Words index (FTS): rewritten in the same transaction, as every `NoteStore.update` does.
  - Search by meaning: its key is the hash of title and text, so the next run re-reads the note.
  - Category: unchanged; it has its own chip. Tags: unchanged (the model's; still searchable).
  - To-dos and reminders: unchanged, and not looked for again, since that would duplicate or undo
    what the user ticked. A change said in the box at the bottom does move them (below). "Look again for to-dos" still reads what was said, not the edit.
  - Text written on a note the model never tidied marks it tidied, so tidying all the untidied
    notes (after installing the model) doesn't write over it. "Tidy it again" and "Write it down
    again" on a tidied note ask first, since they replace the title and text, edits included.
    An `edited` flag (so that only edited notes ask) waits for #47's change to the database.
- **Changing a note by saying so** (LjL, plan.md H4). A box with a microphone at the bottom of a
  finished note, "Add or correct…". What is said or typed there is an addition ("and eggs"), a
  correction ("it's Sarah, with an h", "the dentist is on Thursday") or a request about the
  writing ("make it a list", "in English"); nobody has to say which.
  - **The box is always there.** Chosen while building it, for the same reason as the question
    box: nothing to find first. The alternative is a button that opens it, which leaves the note
    the room. It isn't shown while a step still writes the note.
  - **The words are kept.** Each change (`data/Change.kt`, table `changes`) has its words, its time
    and, when spoken, its own recording. They are under "What you said", after the note's own,
    found by the word search and exported with the note.
  - **Two requests.** The first (`ChangePrompt`) writes the whole note again, after a line that
    says what it understood: ADD, REMOVE, CORRECT: wrong => right, or REWRITE. The second
    (`ChangeItemsPrompt`) gets the note's open to-dos and reminders, numbered, and the new words,
    and answers only with what changes: another time, done, removed, new. It sees the new words,
    not the note, so that nothing already taken from the note is taken again. A request only
    about the writing skips it.
  - **The app checks the answer**, which the CHANGE line makes possible. A correction is applied
    everywhere (title, text, tags, to-dos, reminders), if the wrong word is in the note and the
    right one was said, whatever its hyphens, spaces and capitals. What the author said settles
    what the model got wrong: letters said one by one win over the word it chose, and are
    written with the capitals of the word they replace; a word of the glossary is written as there,
    unless the author now says another. If the wrong word isn't in the note, the one that is nearly
    the same is meant, if there is only one: spoken corrections are misheard too. When an answer was
    only to correct and a correction can't be trusted, or the author's sentence got into the note,
    the model's text isn't used, only the corrections that can. Title and tags stay unless the request was about the writing; the category
    changes only to one that was named. An answer that was to add or correct but lost much of a
    line isn't used: the app corrects the word, or puts the addition at the end as it was said.
  - **Times.** "Tomorrow" counts from when the change was said, not from the note's day. What
    wasn't said stays: "on Thursday" keeps the hour, "at five" keeps the day. "An hour before" is
    before the time the reminder has. InTime reads the time in the words; if it finds none, in a
    language it reads, the reminder doesn't move, whatever the model says. Several times at once,
    or one in the past, wait to be checked. When a question is asked, a day that came into the
    note with a change is dated from the change too, not from the note (`NamedDays.later`).
  - **What changed is shown.** The text shows the old words crossed out and the new ones
    coloured, until the bar that says "Note changed" is closed; the bar also names the reminders
    that moved. Nothing is marked when most of the text is new.
  - **Undo** brings back title, text, category, tags, to-dos and reminders as they were. Only the
    last change can be undone, and only while the note is as it left it: an edit or a ticked
    to-do after it would be lost. Undoing forgets the words too.
  - **Nothing is lost when it doesn't work.** If the model changes nothing, fails, or the note is
    longer than 3,200 characters (note, answer and instructions share 4,096 tokens), the bar says
    so and offers to add the words at the end as they are.
  - **It waits its turn.** Changes are saved at once and done by `ProcessingService`, one after
    another, also with the app closed or after a restart. "Tidy it again" and "Look again for
    to-dos" start from what was said first, so they have the changes done again after.
  - Search by meaning needs nothing: its key is the text, so the note is read again.
- **Prompts: the decision first, then the work** (LjL's summary, 2027-01-01). When something in the
  text needs attention, have the model state what it decided on a line of its own before it writes
  the result: REMINDERS and TODOS before the note, CHANGE before a changed note, HEARD for a
  misheard word. It attends to it better (research.md §1, §6), and the app can read the line, to check the
  answer and finish what was done by half. Two cautions: the line can be wrong when the result is
  right, so act on it only if the two agree; and its form matters (RENAME lines made lists lose
  items), so try it on the batteries.
- **A glossary of misheard words** (LjL, plan.md J12). Pairs of what the speech engine writes and
  what was said: "cloud", "Claude". Not only names.
  - **Added by a correction, if the user wants.** After a change with a CORRECT line, one short
    request asks whether the word was misheard or the fact changed (`GlossaryPrompt`). If misheard,
    the "Note changed" bar offers to remember it. Never silently (LjL agreed): a wrong pair would be
    asked about in every later note with that word. Settings › Glossary shows them all, to add, change
    or remove.
    Words spelled out, or only written another way (a hyphen, capitals), are offered without asking.
  - **Used inside the tidying request** (LjL's idea, instead of a request of its own). The app looks
    for the known misheard words in the transcript. Only the pairs found are added to the request, so a
    long glossary costs nothing, and a note without any is tidied as before. A pair caught this way
    must have been heard wrong the same way before; a new mishearing needs a new correction.
  - **The model decides, the app replaces.** The answer starts with a line for each,
    "HEARD cloud: Claude", before the title. If the note it then writes has the right word, the app
    corrects any left in the title, text and tags, and what to-dos and reminders are looked for in.
    If the note kept the word as it was, so does the app, whatever the line says. No blind replacing: most of these words
    are also real ones.
  - **Shown under the text**, "“cloud” was heard, “Claude” written", each with Undo, which puts the word back
    in the text and the items and is kept when the note is tidied again. The transcript stays as heard.
  - Limits: nothing is replaced with tidying off. In a note long enough to be tidied in parts, the
    first part decides, and its to-dos are looked for before that.
- **Editable writing rules, fixed format**: the user can change how notes are written
  (Settings → How notes are written), not the labelled answer format the app parses.

- **The reminders and to-dos card (C3, LjL 2026-12-19; mockups: "Action card layouts").** Every
  group has a heading: each time over the reminders that ring then (tapping it changes all of
  their times), then "To do" with a checklist icon over the to-dos. The items' boxes sit between
  the heading's icon and its text, so items are only slightly indented and keep most of the
  width. A time to check is an alarm with a question mark in the error colour, not words; the alarm
  and the time breathe (fade out and back every 2 s, all together), here and in the To do list,
  because the question mark alone may not say that nothing will ring yet (LjL, 2026-12-22). They
  stay steady when the phone's animations are off. The pin
  is Material Symbols' "keep", top right: solid in the primary colour on a pinned card, a muted
  outline on a suggestion. A suggestion is an outlined, quieter card that swipes away whole; on a
  pinned card rows swipe away one by one (Undo in a snackbar) and the card only gives a little,
  its pin shaking. Skeletons take the same layout and style, and show only for items TIDY
  counted. Work in progress is shown with shapes, not words: the note's text shimmers while it's
  written, and text a model changes cross-fades. The To do list puts every box in one column,
  with the time and the note's title on one small line.
- **Categories are labels, one set whatever the note's language** (LjL, 2026-12-19, for people
  who speak two languages). Starter topics only for an empty library, in the app's language;
  a note is always sent with a language (its own, else most notes', else the phone's).
- **No language lists of our own** (LjL, 2026-12-21). Each list of languages comes from what
  decides it: the app language from the translations in the APK (the `values-xx` folders, which
  also make Android's per-app language list); the notes' language from the speech engine
  (Open Transcribe's `supportedLanguages`, Android's `checkRecognitionSupport`), or every
  language when the engine doesn't say, the phone's own first; the languages whose reminder
  times InTime reads, from InTime's `Lang`. They are different lists on purpose: the app is
  translated into fewer languages than the notes can be spoken in. Still fixed per language,
  for now: the engine test's sentence (`EngineTest`), the starter topics, and the question
  words and openers in `AskPrompt`.
- **Comparing speech models** (LjL, 2026-12-27; `SpeechCompare`, `CompareService`, Settings →
  Compare two speech models): an A/B test on the user's own recordings.
  - A developer tool: it's in the test builds, signed ones included, and not in published releases
    (LjL, 2026-12-27; `BuildConfig.DEV_TOOLS`, `src/published`). Not in debug builds only: those
    have another key, so they can't be installed over the copy that has the real notes.
  - An app can't tell a speech app which model to use (research.md §1), so there are two runs, and
    the user changes the model between them. So it isn't tied to Marmalade or to any model: a run
    is only a name the user gives it, and the two can also be two speech apps. A button opens the
    speech app, on its models where it lets others do that.
  - **Notes are never written to**: the texts live in a file of their own
    (`noBackupFilesDir/speech-compare.json`), until started over; a deleted note's go too. Nothing
    is tidied, searched for to-dos or indexed again.
  - Both runs transcribe the saved files, never the live text, so they are heard the same way.
    A note being recorded or transcribed takes the engine; the interrupted recording is done again.
    A run can be stopped and gone on with; three failures in a row stop it.
  - The texts the notes already have can be compared with either run (LjL, 2026-12-27): "original"
    against model 1 or 2, each pair with choices and results of its own. They are copied when the
    comparison is made, so transcribing a note again doesn't change what was judged. Unlike the
    runs, they were mostly written live, by whatever engine and model was in use (the app doesn't
    record which), so that comparison says which text is better, not strictly which model.
  - There is no right text to count errors against, so the user judges, and only where the words
    differ (capitals and punctuation aside). Blind: which model's text comes first is random. In
    random order too, so stopping early leaves a fair sample.
  - One language can be judged on its own (LjL, 2026-12-27: the first test was mostly English), to
    give one with few recordings more picks. It uses the same texts and choices, so nothing is
    transcribed again. The language is the one told from the note's own transcript.
  - Results by language, each with a sign test (5%) for whether the split could be chance.
  - If five or more texts all come out identical to the letter, it asks whether the model was
    changed.
- **A note's language is told by a small neural identifier** (2026-12-21, after LjL found the
  common-word list had never been decided): MediaPipe's language detector, run in Kotlin
  (`LanguageId`), each language weighed by how much the person uses it (its share of their
  notes it is sure of, the speech setting and phone languages counting as one note each; 0.02
  for one never used). Named when it is at least 0.6 sure; otherwise the
  speech setting's language, then most notes', then the phone's. No word lists or other
  per-language tricks (AGENTS.md).

## The assistant (planned, 2026-12-14)

LjL: Inner Speech can optionally be the phone's assistant app. Invoked (long press on home or
power, the corner swipe, a headset button), it listens at once and takes either a note or a
request of the kind the search bar takes (words to find, or a question for the notes), and
answers a request aloud. Off until the user turns it on in Settings. The steps are in plan.md
(I); what was checked is in research.md §8.

- **Invoked as an activity, not a voice interaction service.** Android's "Digital assistant app"
  list takes an app with an activity for `android.intent.action.ASSIST`, or one with a
  `VoiceInteractionService` (now used too from Android 12: "Pointing at things"). The service also needs a `RecognitionService` and a session service
  of our own: much more code, for things we don't need (hotwords, reading the screen). So an
  `AssistActivity` for `ACTION_ASSIST` (and `ACTION_VOICE_COMMAND`, a headset's long press).
  It is a disabled component until the user turns the assistant on, so the app isn't even in
  the system's list before that.
- **Turning it on** (Settings → Assistant, a short guided screen):
  1. what it does, and that it's optional;
  2. the microphone (already asked for notes);
  3. "Choose Inner Speech": the app can't ask for the assistant role itself (the role is
     not requestable), so this opens the system's page (`Settings.ACTION_VOICE_INPUT_SETTINGS`,
     else the default apps page) and checks `RoleManager.isRoleHeld` on return;
  4. a voice for answers: the system's text-to-speech, with a sample sentence in the note
     language; if no engine or voice is there, the TTS settings and F-Droid engines (SherpaTTS,
     RHVoice, eSpeak NG) to install.
  Each step shows done or not, and the screen can be left and resumed. Turning it off disables
  the activity again.
- **One screen that listens, then decides.** The assistant records exactly as a note does
  (`RecordingService`, the WAV, the live engine), so nothing said is lost while it is still
  unsure what was meant. A small label shows what it thinks it is ("Note" / "Question" /
  "Search"), and tapping it switches.
- **Note or request, decided as the words come** (`RequestDetector`, plain Kotlin, no model:
  a model can't be asked every half second, and this keeps it independent of the runtime). It
  reads the live text and says *note*, *request* (question or search) or *unsure*:
  - a request starts like one: a question word first (`AskPrompt.isQuestion`'s list), "?" from
    the engine, or a search opening ("find", "search", "show me", "cerca", "trova",
    "mostrami"…);
  - a note starts like one ("remind me", "ricordami", "I have to", "devo", "note that"…), or
    becomes one: more than one sentence without a "?", or more than ~30 words, or ~15 s of
    speech. A request that keeps going turns into a note; a note never turns back;
  - *unsure* behaves as a note: never cut off.
  Word lists for English and Italian first (the app's languages), others as found; the
  engine's "?" works in any language. Tested on JVM with made-up and real openings.
- **Ending as a request** reads the label when Done is pressed or the silence is reached. The
  first version used a function from an earlier composition (Compose keeps lambdas and function
  references), which still saw the label before anything was said, and saved questions as
  notes (LjL's ci211, 2026-12-14).
- **When a request ends.** Once a request's words stop for ~1.5 s (quiet room, as Done's glow
  measures it), it ends by itself; a ring fills round Done during that time, and speaking again
  resets it. A note isn't ended: Done glows as now. (This is also plan.md H3's "Done presses
  itself in Ask".) As soon as the words look like a request, the language model starts loading,
  so the answer comes sooner.
- **What a request gets.** The text goes to search as if typed. A question is answered by
  `Asker` as in the search bar, shown with the notes it cites, and read aloud; a search shows
  the notes found and says how many, with the first titles. The recording of a request is
  thrown away when the assistant closes; until then "Save as a note" keeps it as an ordinary
  note.
- **On the lock screen** (LjL, 2026-12-14): it shows over it (`showWhenLocked`), so notes can
  be taken; a request asks to unlock (`requestDismissKeyguard`) before anything from the notes
  is shown or read aloud. Opening a note asks to unlock too.
- **Spoken answers** (`Speaker`, also plan.md G5): Android's `TextToSpeech`, so the user's own
  engine and voice (an F-Droid one works), nothing bundled. The answer's text only, not the
  notes it cites. Language: the note language if set, else the phone's. Audio focus is taken
  for the speech (`USAGE_ASSISTANT`, ducking others) and given back. A tap anywhere, or Back,
  stops it. Setting "Read answers aloud": only when asked
  by voice (default; LjL, 2026-12-14: a typed question isn't read aloud), every answer, never.

## Pointing at things (2027-01-01)

Called over another app, the assistant shows the screen as it was, a little smaller, above the words.
While speaking, the user touches what they mean by "this", or draws round it. What is pointed at stays
bright and the rest dims. Through the camera it works the same way for things that aren't on the
phone. What was checked is in research.md §9.

- **Why pointing.** Telling from words alone whether they are about the screen fails about once in seven,
  and a note with the wrong thing in it is worse than none. A finger says it for sure, at the
  same time as the voice. Words alone still work: the model then decides, and when it says no,
  what was on the screen is thrown away.
- **Text first, picture if there is none.** Android gives the texts on the screen with their places, so
  names, dates and codes are copied exactly and quickly. The picture goes to the model only for a part without text, a screen
  with hardly any, or a photo.
- **A note** keeps the picture of the part pointed at, one line saying what it was, and the page's address. The note and its
  to-dos are written from the words and that line. Nothing said at all keeps the
  thing pointed at as the note.
- **A reminder's time** comes from the words. If they have none ("remind me an hour before"), it's the
  time in what was pointed at, read by InTime, and always waits to be checked.
- **A question** about something pointed at is answered from it; with nothing pointed at, the model
  chooses between the screen and the notes. A button under the answer looks in the other place.
  The silence that ends a question counts from the last touch.
- **Privacy.** Android gives the screen only when the assistant is called, never from the lock screen or
  from apps that forbid screenshots. Password fields are skipped. It stays in memory, and is saved only with a note. So is what the
  camera sees: the pictures not chosen are dropped.
- **The way in** is a `VoiceInteractionService` (`AssistService`) from Android 12, which only collects
  the screen and opens `AssistActivity`. Older versions open the activity directly, without the screen.

## Ending a note by saying so (2027-01-02)

LjL's idea, for when Done can't be pressed, with gloves on for instance. It works in every recording: a note, a change to
one, the assistant.

- **The user's own phrase, not a list of ours** (`EndPhrase`): "end of note" in English and "fine nota" in Italian until
  it's changed in Settings, in any language, several with commas between them, or none. Until then both work,
  whatever language the app is in.
- **The recording screen tells of it** under the words, with the phrase in the language being spoken
  (`Understand.languageOf`, on the words so far). A question has no hint, since it ends by itself.
- **Only as the last words, then silence.** Done's ring fills for two seconds, and going on talking empties it, so
  a note that mentions the phrase isn't cut off. With the screen off the recording ends a second later.
- **Compared by letters**, without capitals, accents, punctuation or spaces, and with one letter wrong in eight, since
  engines write it differently each time.
- **It's left out of the note**, also when the recording is transcribed again: text that ends with the phrase
  loses it, however the recording was ended. The recording keeps it.
- It needs an engine that writes while one speaks; with the others there's nothing to go by.

### Through the camera (2027-01-02)

The first version opened the phone's camera app: tap Photo, take the picture, confirm it, and only then ask. LjL found
that more trouble than it was worth, next to how the screen works. Now Photo shows what the camera sees in the assistant itself, and
the picture is taken by itself when the words end.

- **From while the last words were said** (`Frames`), not from when the recording ends, a second and a half of
  silence later: by then the phone may have been lowered. Of those two and a half seconds, the sharpest picture. If Done is
  pressed long after the words, the camera was brought to the thing afterwards, and the picture is from just before.
- **A touch takes a photo**, to point at something in it as on the screen. It is full size, up to 12 megapixels, because only
  the part pointed at is sent to Gemma: a tenth of the live view's width is 96 pixels, of the photo's 300.
- **Questions about photos are read at half detail** (140 tokens, not 280), in about half the time. "Look closer" under the answer
  asks again at full detail, for small print. Notes keep full detail: nobody waits for them. So does a screen without texts.
- **The answer shows the picture above it**, so a wrong or blurred one is seen at once.
- **CameraX**, which knows the phones' differences; Apache-2.0, without Play services. The pictures are frames of the
  live view, 1280×960, since Gemma sees about half a megapixel. The camera runs only while it shows.
- It needs the camera permission, asked at the first tap on Photo.

## A hot phone (2027-01-02)

After a quarter of an hour of questions about pictures, a phone was hot enough for its camera app to warn of it, and
Android slows the processor down by then. Android 10 and newer tell apps how hot the phone is (`PowerManager`'s thermal status, no
permission). From "severe" on, `Heat` has the app:

- say so next to what is being worked on, since it takes longer;
- not read the instructions ahead while a note is dictated, which can wait and would slow the speech engine;
- still do what the user asked: nothing is refused.

Timings notes the level, whenever it isn't "none", so slow steps explain themselves.

## Next

The detailed plan for the next parts (asking your notes, to-dos and reminders, CPU/GPU
choice, following the recording) is in [plan.md](plan.md). Other ideas:


- Measure on the Pixel 7a and the OnePlus 8T (research.md §5), and adjust the prompt on real
  Italian notes.
- Tune the search thresholds on real notes; split long notes into several vectors.
- Pause and resume while recording (keep feeding silence to the engine, or split sessions).
- A home screen widget that records with one tap; recording from the lock screen.
- Compress old recordings; automatic periodic export.
- A small fine-tuned multilingual tidying model that could be bundled (research.md §2).
