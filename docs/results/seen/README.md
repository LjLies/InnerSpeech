# What the speaker was looking at (2027-01-01)

Behind docs/research.md §9. Gemma 4 E2B, LiteRT-LM 0.21.0 Python package, x86 CPU, greedy. The cases
are in `tools/seen_test.py`, which reads the app's own prompts from `SeenPrompt.kt`:

- `is_it.log`: whether words said with nothing pointed at are about the screen, 56 of 66 (failures only).
- `what.log`: naming what the words point at, 24 of 25 (everything).
- `answer.log`: questions about the screen, 15 of 15 (everything).
- `r1.txt`…`r5.txt`: wordings of the first; `r2` was the app's until 2 January 2027.
- `aloud.log`: the wording since 2 January 2027, all its cases (failures only). `is_it.log` is from before.
