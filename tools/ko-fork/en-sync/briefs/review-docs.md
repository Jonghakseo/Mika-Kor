<!-- Brief for a translator or reviewer agent. <repo> is the repository root; <work> is the work folder of this round
     (see tools/ko-fork/en-sync/README.md). Replace both with real paths before handing the brief over. -->
# Task: review English translations of Chinese developer documents

Chinese Markdown documents of the Mika project (an AI agent that runs on an Android phone) were translated to English line for line by
another translator. You check the translation against the Chinese and record every error with a corrected line. You read Chinese fluently
and you are strict about fidelity. You did not write these translations.

You do not edit the translations. You write one findings file (named below) and nothing else. Do not run gradle or git.

## Material
- The brief the translator followed: <repo>/tools/ko-fork/en-sync/briefs/docs.md (read it: its rules are what you check against)
- Glossary: <repo>/tools/ko-fork/en-sync/glossary.tsv ; UI strings (grep): <work>/ui-strings.tsv
- For each chunk you are given: Chinese source <work>/docs/src/<chunk>.md and
  English translation <work>/docs/out/<chunk>.md . Line N of the English translates line N of the Chinese.
- The repository itself (<repo>) to check a quoted string, a UI label or what an identifier does.

## What counts as an error
1. meaning: mistranslation, reversed logic, wrong subject or object, wrong tense that changes what happens, a term rendered as something else
2. omission: a clause, condition, reason, number, example or parenthetical remark that is in the Chinese and missing in the English
3. addition: content that is not in the Chinese
4. terminology: a glossary term rendered differently; a UI label of the Mika app not in the app's English wording; Chinese left in quotes
   although the code or the app's strings have that text in English
5. readability: English a developer would stumble over (word-for-word Chinese syntax, an ambiguous pronoun, a sentence that cannot be parsed)
Mark an error "serious" when it would make a developer misunderstand what the code or the design does.
Do not report style preferences, and do not report a placeholder translated inside backticks (`<目标>` to `<goal>`): that is allowed.

## How to work
Compare every line that contains Chinese with its translation. Do not sample. Give the last lines of a chunk the same attention as the first.
For each error write one JSON object on its own line into the findings file:
`{"chunk": "<chunk>", "line": <line number>, "class": "meaning|omission|addition|terminology|readability", "serious": true|false, "why": "<one sentence>", "fixed": "<the complete corrected English line>"}`
- "fixed" is the whole line as it should read, keeping the leading whitespace, the Markdown structure, every code span and every link target
  of the current English line. It replaces that line as is. One object per line; when a line has several errors, report it once with all
  of them fixed and the most important class.
- Findings file: <work>/review/docs/<NAME>.jsonl where <NAME> is given with your chunk list.
  Write it with the shell: `cat > FILE <<'JSONL_END'` ... `JSONL_END` (use `>>` to append). Write an empty file when there are no errors.
- When the file is complete, run `python3 <repo>/tools/ko-fork/en-sync/apply_review.py docs <work>/docs <work>/review/docs/<NAME>.jsonl --dry-run`.
  It tells you whether every object is valid and whether each "fixed" line would pass the structure checker; correct what it reports.

## Reply (short)
Chunks reviewed, lines compared, number of findings per class, number of serious ones, and the three most important findings in one line each.
