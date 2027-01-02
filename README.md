# Inner Speech

Voice notes for a memory that needs help: summon the app, speak at once, and it keeps the
recording, writes down what you said, gives it a title and a category, and tidies it into a
readable note you can search for later. Everything runs on the phone.

<p>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" alt="The notes, with search and categories" width="200">
  &nbsp;<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" alt="A tidied note" width="200">
  &nbsp;<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" alt="To-dos and reminders from the notes" width="200">
  &nbsp;<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" alt="A question answered from the notes" width="200">
</p>

## Installing

- **F-Droid:** add the [LjL-Droid](https://github.com/LjLies/LjL-Droid) repository. Versions with
  a hyphen in their number are betas, offered only with "unstable updates" on.
- **APK:** from the [releases](https://github.com/LjLies/InnerSpeech/releases).

## How it works

1. **Speak at once.** The "New note" launcher shortcut and the Quick Settings tile start
   recording straight away (opening the app can too, with a setting); opening the app normally
   shows the notes. Audio is queued
   from the first moment, so nothing is lost while the speech engine gets ready. To finish, press Done, or
   say "end of note" and stop talking; Settings has the phrase.
2. **Recorded and written down together.** The recording is saved while a
   speech app on the phone transcribes it live, through Android's speech recognition API
   (`EXTRA_AUDIO_SOURCE`, Android 13+) or the Open Transcribe interface. If the live transcription
   falls short, or no engine is set up yet, the recording is transcribed from its file later.
3. **Tidied.** A language model on the phone (Gemma 4 E2B, through Google's LiteRT-LM) gives the
   note a title, a category (reusing yours) and tags, and turns the transcript into tidy text:
   fillers and false starts gone, self-corrections applied, bullets for lists. The transcript and
   the recording stay with the note: tap a word to play from it, and see the words being said
   as it plays.
4. **To-dos and reminders.** The same model picks out things to do and reminders ("remind me
   tomorrow at eleven…", rung with exact alarms; the app works out the date from the words).
   What it understood shows on the note, with Undo. To-dos are crossed off by tapping them.
5. **Corrected by saying so.** Under a note, say or type what to add or change ("the dentist is on
   Thursday", "it's Sarah, with an h", "make it a list"): the model works it into the note and its
   reminders and to-dos, and shows what changed, with Undo. The pencil edits the text by hand.
   A word that was misheard can be remembered in the glossary (Settings), and is then put right in
   new notes where it makes sense.
6. **Found again.** By words (full-text, accents ignored) and by meaning (EmbeddingGemma 2 on
   the phone: "pet injections" finds the note about the cat's vaccination, across Italian and
   English too), typed or spoken; filters by category. The button next to Settings sorts the
   notes by date, recording length or title. A question ("when is the dentist?") is
   answered from the notes found, citing them; one about a time ("what did I write last week?",
   "my appointments between tomorrow and Friday") from the notes and reminders of that time; the "Ask your notes" shortcut asks by voice.
   Notes can be exported to a zip and imported back.
7. **As the phone's assistant** (Settings, optional), opened by holding the home or power button
   or swiping from a corner. It takes a note or answers a question from the notes. On Android 12+ it also shows the screen you were on:
   touch or circle what you mean while you say "remind me about this on Thursday", or ask about it.
   Photo does the same with what the camera sees: aim, ask, and the picture is taken as you finish speaking.

## What it needs

- A speech app that works offline and takes recordings:
  - on Android 13+, a **speech recognition service** that honours `EXTRA_AUDIO_SOURCE`, such as
    [Marmalade STT](https://f-droid.org/packages/app.marmalade.stt/), the best fit: it corrects
    earlier words as it goes, and can also be the voice input for asking by voice. Many services
    don't take recordings (they listen to the microphone instead): **Settings → Test the speech
    engine** checks;
  - or an **Open Transcribe** app: [Scrib](https://f-droid.org/packages/org.scrib.transcriber/), or
    [Anti-Vocale](https://f-droid.org/packages/com.antivocale.app/) with its Open Transcribe option
    turned on.
- For tidying: the Gemma 4 E2B model, 2.6 GB, downloaded on request from Hugging Face; about 1.6 GB of memory while it works. The instructions it follows
  can be changed in Settings.
- For search by meaning: EmbeddingGemma 2 (165 MB), downloaded the same way.
- A 64-bit phone (arm64 or x86_64), Android 8+.

## Good to know

- **Permissions:** the microphone, to record; the camera, if you use Photo in the assistant; notifications and exact alarms, for reminders, which
  are set again after a reboot.
- **The screen**, if Inner Speech is the phone's assistant: Android shows it to the app only when you call
  the assistant, and not in apps that forbid screenshots. The picture is kept only with a note about it. Android's settings for the assistant app
  can turn this off.
- **What is sent where:** recordings and notes stay on the phone. The only network use is
  downloading the models from Hugging Face, when you ask for it, which shows Hugging Face your IP
  address.
- **Space:** a recording takes about 0.5 MB a minute, compressed once it's transcribed
  (to Opus, or AAC on Android 8 and 9).
- The titles, tidy text, to-dos, reminders and answers come from a small model and can be wrong:
  the transcript and the recording stay next to them, and every reminder shows the words its
  time was worked out from.

## Building

```bash
./gradlew assembleDebug
```

Unit tests: `./gradlew testDebugUnitTest`. Screens rendered to PNGs (Robolectric):
`./gradlew testDebugUnitTest --tests '*ScreenshotTest*' -Pscreenshots=DIR`.

## For contributors

- [docs/research.md](docs/research.md): what was checked before building it (speech APIs, Open
  Transcribe implementations, models and their licences, LiteRT-LM vs llama.cpp, measurements).
- [docs/design.md](docs/design.md): how the app is put together, and what's next.

## Licence

GPL-3.0-or-later; see [NOTICE.md](NOTICE.md) for the parts from elsewhere.
