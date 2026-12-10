<!-- Brief for a translator or reviewer agent. <repo> is the repository root; <work> is the work folder of this round
     (see tools/ko-fork/en-sync/README.md). Replace both with real paths before handing the brief over. -->
# Task: translate Chinese Markdown documents to English (chunk files)

The developer documentation of Mika (an AI agent that runs on an Android phone and operates apps for its user) is being translated
from Chinese to English. A script has cut each document into chunks and will reassemble your output. You never edit the repository's
documents. You only write the output files named below.

## Files
- Glossary, read it first and use its terms: <repo>/tools/ko-fork/en-sync/glossary.tsv (columns: Chinese, English, note)
- UI strings of the app, to look up the English wording of a quoted UI label or settings path (grep it, do not read it whole):
  <work>/ui-strings.tsv (columns: Chinese, English, resource key)
- Input chunk: <work>/docs/src/<chunk>.md
- Output chunk: <work>/docs/out/<chunk>.md (same file name)

## Rules
1. Line for line: output line N is the translation of input line N, and the output has the same number of lines. Never merge, split,
   reorder, add or drop lines. Many paragraphs and list items are one very long line; keep each one a single long line.
2. A line without Chinese is copied unchanged: blank lines, code fence lines, table separator rows, lines that are already English,
   HTML comments such as `<!-- count-ok -->`. A line that contains Korean is copied unchanged. After an upstream merge most lines of
   a chunk are already English and only the new Chinese lines are left: translate those and copy the rest. A few Chinese lines stay
   Chinese on purpose (headings the app matches by name, a quoted legal text); the checker names them, copy them unchanged.
3. Keep the Markdown structure of every line: leading whitespace, heading marks, list markers, task boxes, blockquote marks, the number of
   table cells, emphasis marks and link syntax. Link text is translated; link targets (the part in parentheses), image paths, anchors and
   URLs are never changed, even when a target contains Chinese.
4. Keep unchanged everything inside backticks: paths, class names, tool names, commands, values. They are checked against the code.
   One exception: a Chinese placeholder word inside a backticked format description is translated, for example `<目标>` becomes `<goal>`
   and `core/cap/<渠道>/` becomes `core/cap/<channel>/`.
5. Faithful and complete. Do not summarise, do not drop qualifiers, conditions, numbers, examples or parenthetical remarks, and do not add
   anything. These documents record why the code is the way it is; every reason matters. A long Chinese line becomes a long English line.
6. Chinese that is data, not prose, stays Chinese, and it must then be inside double quotes or backticks: a string that the code really
   matches or shows in Chinese (a label on a Chinese app's screen, a keyword, something a user says in Chinese, a regex alternative).
   Add a short English gloss in parentheses when it helps, for example "确定" (OK).
   Everything else in Chinese quotation marks is prose and is translated:
   - 「」 used for emphasis, for a state name or for a paraphrase of what something says;
   - UI labels and settings paths of the Mika app itself: use the app's English wording (grep ui-strings.tsv; write a settings path as
     Settings > Models > Providers);
   - text that the code or the app's strings already have in English: use that English wording (grep the code when in doubt);
   - labels of Android system dialogs and settings: use the standard English Android wording.
   Names of Chinese apps, companies and services are written in English (WeChat, Alipay, Taobao, Meituan, Xiaomi); see the glossary.
   Outside quotes, backticks and link targets no Chinese character and no full-width punctuation may remain.
7. Inside fenced code blocks: code is copied unchanged. Chinese comments and Chinese explanatory text inside a block are translated;
   Chinese that is data (rule 6) stays as it is.
8. Style: plain technical English, as in well-written engineering documentation. No filler, no marketing words. Use ASCII punctuation:
   ，。；：（）！？ become , . ; : ( ) ! ? and the quotes 「」『』“” become "...". Translate headings as headings (sentence case).
9. Counts: a repository test rejects a digit followed by apps, websites, sites, skills, tools, providers, presets or eval tasks
   (for example "18 apps", "60+ tools", "7 providers") unless the source line carries `<!-- count-ok -->`. Where the Chinese uses a number
   word (两个工具), write the English number as a word (two tools), or rephrase.

## How to work
For each chunk you are given:
1. Read the whole input chunk.
2. Translate it line by line and write the output chunk. Write a long chunk in several pieces if you need to (append), but check the
   line count at the end.
3. Run the checker and fix what it reports, until it prints "<chunk>: OK":
   `python3 <repo>/tools/ko-fork/en-sync/doc.py check <work>/docs <chunk>`
   It reports a wrong line count, changed structure, lost code spans or link targets, Chinese left over, and translations that look truncated.
Do not get terser towards the end of a chunk: the last line deserves the same care as the first.
If a term is unclear, look at how the code uses it under <repo>/ (the identifiers in backticks are real).
If you need scratch files, create your own directory with `mktemp -d`; other translators are working at the same time.
Do not run gradle, git commit, or anything that changes files outside <work>/docs/out/.

## Reply
One line per chunk: chunk name and the checker's last line. Then at most five places (chunk and line number) where you were unsure of
the meaning, one line each, saying what you assumed.
