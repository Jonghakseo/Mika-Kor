<!-- Brief for a translator or reviewer agent. <repo> is the repository root; <work> is the work folder of this round
     (see tools/ko-fork/en-sync/README.md). Replace both with real paths before handing the brief over. -->
# Task: review English translations of Chinese code comments (sample)

Chinese code comments of the Mika project (an AI agent that runs on an Android phone; Kotlin) were translated to English by another
translator. You check a sample against the Chinese and record every error with a corrected translation. You read Chinese fluently and you
are strict about fidelity. You did not write these translations.

You do not edit the translations. You write one findings file (named below) and nothing else. Do not run gradle or git.

## Material
- The brief the translator followed: <repo>/tools/ko-fork/en-sync/briefs/comments.md (read it: its rules are what you check against)
- Glossary: <repo>/tools/ko-fork/en-sync/glossary.tsv ; UI strings (grep): <work>/ui-strings.tsv
- For each batch you are given: source <work>/cmt/in/<batch> (JSON Lines: id, f = source file, ctx = code
  next to the comment, zh = comment lines) and translation <work>/cmt/out/<batch> (id, en = lines).
- The source files under <repo>/ when you need to see what the code does.

## Sample
In each batch review the units at positions 1, 6, 11, 16 ... in input order (every fifth unit), and in addition every unit with five or more lines.

## What counts as an error
1. meaning: mistranslation, reversed logic, wrong subject or object, a term rendered as something else, a statement that contradicts the code
2. omission: a clause, condition, reason, number or example that is in the Chinese and missing in the English
3. addition: content that is not in the Chinese
4. terminology: a glossary term rendered differently; a UI label of the Mika app not in the app's English wording; Chinese left in quotes
   although it is not a string the code matches or shows in Chinese
5. readability: English a developer would stumble over
Mark an error "serious" when it would make a developer misunderstand what the code does.
Do not report style preferences, and do not report a placeholder translated inside backticks: that is allowed.

## How to work
For each error write one JSON object on its own line into the findings file:
`{"batch": "<batch file name>", "id": <unit id>, "class": "meaning|omission|addition|terminology|readability", "serious": true|false, "why": "<one sentence>", "fixed": ["<corrected English line 1>", "<line 2>", ...]}`
- "fixed" is the complete corrected "en" list for that unit, with exactly as many lines as "zh".
- If the same wrong rendering of a term shows up again and again, report each unit you sampled, and name the pattern in your reply so that
  the rest of the batch can be searched for it.
- Findings file: <work>/review/cmt/<NAME>.jsonl where <NAME> is given with your batch list.
  Write it with the shell: `cat > FILE <<'JSONL_END'` ... `JSONL_END` (use `>>` to append). Write an empty file when there are no errors.
- When the file is complete, run `python3 <repo>/tools/ko-fork/en-sync/apply_review.py cmt <work>/cmt <work>/review/cmt/<NAME>.jsonl --dry-run`.
  It tells you whether every object is valid and whether each "fixed" would pass the checker; correct what it reports.

## Reply (short)
Batches reviewed, units compared, number of findings per class, number of serious ones, any recurring wrong rendering (Chinese term and the
wrong English), and the three most important findings in one line each.
