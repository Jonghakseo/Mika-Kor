<!-- Brief for a translator or reviewer agent. <repo> is the repository root; <work> is the work folder of this round
     (see tools/ko-fork/en-sync/README.md). Replace both with real paths before handing the brief over. -->
# Task: translate Chinese comments in non-Kotlin source and config files to English (direct edits)

Repository: <repo> (Mika: an AI agent that runs on an Android phone). The Kotlin code is handled elsewhere.
You edit the files in your list directly, in place. After an upstream merge only some comments of a file are new and still Chinese:
translate those and leave the English ones as they are. Only comments change. Do not touch any other file. Do not run gradle or git commit.

Read first: <repo>/tools/ko-fork/en-sync/briefs/comments.md (rules 3, 5, 6, 7 and 8 there apply to you: faithful and complete,
plain English with ASCII punctuation, Chinese data stays in quotes, vendor names never right after a double quote, origin phrases)
and the glossary <repo>/tools/ko-fork/en-sync/glossary.tsv .

## What is a comment here
- `#` comments in shell, Python, YAML, .properties, .gitignore, .gitattributes, .conf and .txt files
- `<!-- ... -->` in XML and HTML
- `//` and `/* ... */` in JavaScript and CSS, also inside `<script>` and `<style>` in HTML
- Python docstrings count as comments and are translated, unless the file reads `__doc__` (then leave the module docstring unchanged)

## What is not a comment: never change it, even when it is Chinese
Code, string literals, YAML and JSON values, the text a shell `echo` prints, HTML text and attribute values, test data, regexes.
They are behaviour or user-visible text.

Two exceptions, because these files are documentation for people:
1. `.github/ISSUE_TEMPLATE/*.yml`: translate all human-readable text of the forms (name, description, title prefix, field labels,
   descriptions, placeholders, option texts, markdown bodies). Keep keys, ids, `labels:` values and the structure. Links to the Chinese
   pages `docs/faq.md` and `docs/setup-guide.md` become `docs/faq.en.md` and `docs/setup-guide.en.md` (same host and path otherwise).
2. `.github/workflows/*.yml`: translate `name:` values of workflows, jobs and steps, and messages a step prints for people (echo text,
   PR comment bodies). Keep every `${{ ... }}` expression, command, flag, path and id unchanged. A mention of `CONTRIBUTING.zh-CN.md`
   becomes `CONTRIBUTING.md`.

## Structure
Every file keeps exactly the same number of lines. A comment line stays one line; a multi-line comment keeps its lines.
Do not reflow, reindent or reorder anything. Do not add or remove blank lines.

## How to work
For each file: read it, translate its comments, then run
`python3 <repo>/tools/ko-fork/en-sync/othercheck.py <path relative to the repository root>`
(it compares with the last commit, which holds the state before your translation; JavaScript needs `node` and the `typescript`
module on `NODE_PATH`)
It prints `ok <file> :: ... chinese-left=N` when only comments changed, or `!!` with the reason (line count changed, code tokens changed,
syntax check failed, lines changed outside comments). Fix until it prints `ok`. For the two exceptions above the checker reports the
translated value lines as "changed outside # comments (review by hand)": that is expected there; list those files in your reply.
`chinese-left` counts Chinese characters still in the file: string literals and data are fine; a comment still in Chinese is not.

## Reply
One line per file: what you translated (comments only, or also form text / step names), and the checker line.
Then: any Chinese comment you left untranslated and why; anything you were unsure of (file and line).
