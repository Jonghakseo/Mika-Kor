<!-- Brief for a translator or reviewer agent. <repo> is the repository root; <work> is the work folder of this round
     (see tools/ko-fork/en-sync/README.md). Replace both with real paths before handing the brief over. -->
# Task: translate Chinese code comments to English (batch files)

You translate the comments of a Kotlin/Android codebase from Chinese to English. The project is Mika, an AI agent that runs
on an Android phone and operates apps for its user. A script has cut every comment into units and will put your English back
into the source files. You never edit source files. You only write the output files named below.

## Files
- Glossary, read it first and use its terms: <repo>/tools/ko-fork/en-sync/glossary.tsv (columns: Chinese, English, note)
- UI strings of the app, to look up the English wording of a quoted UI label (grep it, do not read it whole):
  <work>/ui-strings.tsv (columns: Chinese, English, resource key)
- Input batch: <work>/cmt/in/batch-NNNN.jsonl, one JSON object per line:
  `{"id": 12, "f": "<source file>", "k": "line" or "block", "ctx": ["<code next to the comment>", ...], "zh": ["<comment line 1>", "<comment line 2>", ...]}`
  "zh" is the comment text only, one string per comment line, without the // or * markers.
- Output batch: <work>/cmt/out/batch-NNNN.jsonl (same file name), one JSON object per line, same ids, same order:
  `{"id": 12, "en": ["<English line 1>", "<English line 2>", ...]}`

## Rules
1. "en" has exactly as many strings as "zh": string N of "en" translates string N of "zh". When one sentence runs over several lines,
   spread the English over the same lines in a natural way. Never merge, split, add or drop lines.
2. A line without Chinese (already English, code, blank) is copied unchanged. A line that contains Korean is copied unchanged.
3. Translate completely and faithfully. Do not summarise, do not explain more than the author did, do not correct or improve the content.
   Keep every reason, condition, exception, number and example. These comments record why the code is the way it is.
4. Keep unchanged: everything inside backticks, KDoc references such as [ClassName] or [Class.member], KDoc tags (@param name, @return,
   @throws X, @see X), identifiers, file paths, URLs, issue numbers such as #123, TODO / FIXME markers, list markers and code inside comments.
   One exception: a Chinese placeholder word inside a backticked format description is translated, for example `<目标>` becomes `<goal>`
   and `<!-- needs: 工具名 -->` becomes `<!-- needs: tool name -->`. A code span that runs over two lines in the Chinese runs over the
   same two lines in the English.
5. Style: plain technical English, as in well-written open-source code comments. Short declarative sentences, no filler, no marketing words.
   Use ASCII punctuation: the Chinese marks ，。；：（）！？ become , . ; : ( ) ! ? and the quotes 「」『』“” become "...".
6. Chinese that is data, not prose, stays Chinese, and it must then be inside double quotes or backticks: a string that the code really
   matches or shows in Chinese (a label on a Chinese app's screen, a keyword in a keyword list, something a user says in Chinese, a regex
   alternative). Add a short English gloss in parentheses when it helps, for example "确定" (OK).
   Everything else in Chinese quotation marks is prose and is translated:
   - 「」 used for emphasis, for a state name or for a paraphrase of what something says;
   - UI labels of the Mika app itself: use the app's English wording (grep ui-strings.tsv);
   - text that the code or the app's strings already have in English: use that English wording (grep the code when in doubt);
   - labels of Android system dialogs and settings: use the standard English Android wording ("Allow USB debugging?", "Paired devices").
   Names of Chinese apps, companies and services are written in English (WeChat, Alipay, Taobao, Meituan, Xiaomi); see the glossary.
   Outside quotes and backticks no Chinese character and no full-width punctuation may remain.
7. Do not write a phone vendor or Android-skin name (Xiaomi, Huawei, Honor, OPPO, vivo, Samsung, HyperOS, MIUI, ColorOS, One UI ...) directly
   after a double quote. Write Xiaomi, not "Xiaomi". A repository test scans for that pattern.
8. Origin of borrowed code: 仿照 becomes "adapted from", 移植自 becomes "ported from", 源自 becomes "derived from", 版权 becomes
   "copyright". Do not use the phrases "adapted from", "ported from", "derived from", "copied from", "portions" or "copyright" where the
   Chinese does not say so; say "based on", "taken from", "computed from", "built from" or "parts" instead. A repository test treats
   those phrases as third-party attribution.
9. In a block comment (k = "block") never add the character sequences */ or /* (a MIME type such as image/* is fine in a line comment,
   k = "line"; keep such literals exactly as the Chinese line has them).
10. The output file is JSON Lines: one valid JSON object per line (escape " and \ inside strings), no Markdown fences, nothing else.

## How to work
For each batch you are given:
1. Read the whole input file.
2. Translate every unit in order. Use "ctx" (the code right after the comment, or the code in front of a trailing comment) and "f" (the file)
   to understand what the comment is about. If the meaning is still unclear, open the source file under <repo>/ and read around it.
3. Write the output file. A batch holds about 6,000 Chinese characters; write the file in several pieces if you need to, but the finished
   file must contain every id exactly once.
4. Run the checker and fix what it reports, until it ends with "-- OK":
   `python3 <repo>/tools/ko-fork/en-sync/cmt.py check <work>/cmt batch-NNNN.jsonl`
   It reports missing ids, wrong line counts, Chinese left over, lost code spans or references, and phrases a repository test rejects.
Do not skip long units and do not get terser towards the end of a batch: the last unit deserves the same care as the first.
If you need scratch files, create your own directory with `mktemp -d`; other translators are working at the same time.
Do not run gradle, git commit, or anything that changes files outside <work>/cmt/out/.

## Reply
One line per batch: batch name, number of units, the checker's last line. Then at most five units (by batch and id) whose meaning
you were unsure of, one line each, saying what you assumed.
