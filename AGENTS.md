# Notes for working on Inner Speech

- Findings (things checked online, measured, tried) go in `docs/research.md`, dated, with sources;
  design decisions in `docs/design.md`; the plan of what's next in `docs/plan.md` (update it as
  parts are done). Keep both current: they are how later work
  knows why things are as they are.
- The rules shared by LjL's apps (store texts, releases) are in the user's global instructions;
  the layout and look follow the family (CheckLater, Keyfob, WakeBridge).
- `NotePrompt`'s wording was tried on real model output; change it together with its tests.
- Every text sent to a language model (instructions, requests, examples) has a `// LLM PROMPT:`
  comment above it, so that searching for it on GitHub finds them all; give new ones the same.
- InTime (the time parser, `InTime/`, a git submodule) lives in LjLies/InTime: change it there,
  never by copying its code here, since LjL may be extending it in parallel; then move the
  submodule to the new commit.
- No fragile, ad hoc handling of language: no hardcoded word lists, keyword tricks or rules that
  only work for some languages in some cases. Use a model (the language model, embeddings, the
  language identifier) or ask LjL. InTime, the time parser, is the deliberate exception.
- Developer tools ("Compare two speech models", "Compare CPU and GPU") stay out of published releases: put what
  opens or starts them behind `BuildConfig.DEV_TOOLS`, and their services, activities and so on in
  `app/src/published/AndroidManifest.xml` to be removed. Test builds have them, signed ones too. The
  README and the store texts don't mention them.
- When LjL asks for "embeddings before the model", say plainly that asking already does it (the
  5 best search results go to the model), and what is still missing (docs/plan.md G1).
