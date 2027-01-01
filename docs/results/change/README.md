# Changing a finished note (2027-01-01)

Behind docs/research.md §6, "Changing a finished note by saying so". Gemma 4 E2B, LiteRT-LM 0.21.0
Python package, x86 CPU, greedy. The cases are in `tools/change_test.py` and
`tools/change_items_test.py`, which print what is here:

    python tools/change_test.py MODEL.litertlm docs/results/change/p5.txt all
    python tools/change_items_test.py MODEL.litertlm docs/results/change/i3.txt all

- `p0.txt`, `p2.txt`…`p5.txt`: instructions for changing the text. `p0` is the wording of December
  2026 (plan.md H4); `p2` and `p3` start with RENAME lines; `p4` and `p5` with a CHANGE line. `p5` is
  the app's (`ChangePrompt`).
- `p*.dev.log`, `.held.log`, `.all.log` (both), `.new.log`: what came out, and the score. A log shows
  only the cases that failed.
- `p5.rules.log`: `p5` again, with what the app does since the first phone log (`renamed()` in the
  tool). `p6`, `p7`: `p5` and a sentence on corrections being misheard too, scored the same way.
- `p8.txt`, `p8.all.log`: `p5` and "no longer as a list". `p5.lists.log`: `p5` on the lists (`lists` in
  the tool), asking twice as the app does.
- `i1.txt`…`i3.txt`: instructions for the reminders and to-dos. `i3` is the app's
  (`ChangeItemsPrompt`); `i3.all.log` is its output.
- `long.py`: the two long notes, with three changes each. Run it beside the model (`g.litertlm`) and
  `p5.txt`.
