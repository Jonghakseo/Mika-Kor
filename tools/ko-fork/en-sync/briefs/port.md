<!-- Brief for an agent that ports upstream commits into the fork. <repo> is the repository (or worktree) you work in. -->
# Task: port upstream commits into the Korean fork, by intent

<repo> is a fork (Jonghakseo/Mika-Kor) of wangzan101/Mika, an AI agent that runs on an Android phone. The fork does not merge
the upstream repository. Each upstream commit is read, understood, judged, and ported as one fork commit that fits the fork.
Your task file lists the commits you port and anything special about them.

## The fork in short
- Korean localization: Korean UI wording (app/src/main/res/values-ko), Korean apps and sites, Korean phone numbers and call
  phrases, Korean eval tasks. `docs/ko-fork/CHANGES.md` lists every change the fork made and why; search it when a file you
  touch looks different from upstream.
- Removed: China-only model providers (the presets are fixed by a test), the DeepSeek price table and the "show task cost"
  setting. Do not bring them back.
- Every code comment and developer document is in English. Chinese stays only where it is behaviour or data: prompts,
  knowledge and skills the model reads (core/src/main/resources), Chinese UI strings (values-zh, values-b+zh+Hant), test data,
  strings the code matches, Chinese eval tasks.
- Every upstream file the fork changed carries a notice line ("Modified by the Jonghakseo/Mika-Kor fork ..."); port.py adds it.

## For each commit, in the order given
1. Understand it. `git show --stat <commit>` and the whole diff. The message is Chinese: "problem → fix". Write down, in one
   or two sentences, what it changes and why.
2. Judge it: port it as it is, adapt it, or skip it. Your task file says what was decided; if what you find does not fit that
   decision (for example the commit also touches something the fork removed), adapt the smallest part needed and report it.
3. `python3 tools/ko-fork/en-sync/port.py start <commit>`. It turns the files the commit touches back into Chinese, applies
   the upstream change with a 3-way merge, puts the known English back, and lists what is left.
   - Conflicts come from the fork's own changes. Resolve them by keeping both: the fork's change and upstream's intent. Never
     drop a fork change silently; if the two cannot both stay, keep the fork's and report it. Then `git add` and
     `python3 tools/ko-fork/en-sync/port.py next`.
   - A conflict on a Chinese document the fork deleted (docs/*.md that has a docs/*.en.md twin): `git rm` it; make sure the
     .en.md has the change (upstream usually changes both; port it by hand if not).
4. Finish the port by hand:
   - New Chinese code comments: translate them to English, in place. Rules: `briefs/comments.md` rules 3 to 9 (faithful and
     complete, plain English with ASCII punctuation, Chinese data stays Chinese inside quotes with a gloss, no vendor name right
     after a double quote, origin phrases) and the glossary `tools/ko-fork/en-sync/glossary.tsv`. Keep the line count of each
     comment. `python3 tools/ko-fork/en-sync/cmt.py stats <files>` must end at 0 for the files you touched.
   - New Chinese lines in developer documents (docs/dev, docs/design, eval/README.md, ...): translate them in place, line for
     line, following `briefs/docs.md`. `python3 tools/ko-fork/en-sync/lines.py stats` and `doc.py list` must show 0.
   - Other files (scripts, XML, YAML, web assets): translate new Chinese comments only; `othercheck.py` helps.
   - UI strings: keep upstream's new strings in every language folder (tools/i18n checks that all 13 languages have every
     string). Read the Korean ones (values-ko) and fix them where they read badly. Korean style of this fork: follow the
     neighbouring strings of the same screen ("~요" for most guidance, "~습니다" in call screens); "휴대전화", never "휴대폰";
     double quotes “ ” for names on screen, never 「」; a particle after a placeholder written both ways (%1$s은(는),
     %1$s을(를), %2$s(으)로); no Chinese characters; plain words over Sino-Korean jargon where both exist.
   - Prompts and knowledge in Chinese (core/src/main/resources): port them as upstream wrote them, unless the fork changed the
     same text; then keep what the fork wanted and add upstream's intent.
   - Upstream tests come along; make them pass. A test that checks Chinese wording the fork changed is adapted, not dropped.
5. Test: `export JAVA_HOME=$(/usr/libexec/java_home -v 17)`, then the affected test classes, for example
   `./gradlew :core:test --tests '*MemoryIndexTest' --console=plain` or
   `./gradlew :app:testDebugUnitTest --tests '*BackupEngineTest' --console=plain`. Strings changed:
   `python3 tools/i18n/translations.py check`. Python: `python3 -m unittest discover -s <dir> -p 'test_*.py'`.
6. `python3 tools/ko-fork/en-sync/port.py finish -m "<message>"` (add `--no-record` only if your task file says so). The
   message is Korean, in this form:
   ```
   <type>(<area>): <what changed for the user, in Korean> (원본 <short hash>, #<PR>)

   <two to five lines: the problem and the fix; what was adapted to the fork and why; what was tested>
   ```
   Use upstream's type and area (fix, feat, test, docs). One fork commit per upstream commit.
7. Never push, never merge upstream, never rewrite commits that are not yours.

If something goes wrong in the middle of a port, `port.py status` shows where it is and `port.py abort` drops it.

## Report
One block per commit: the hash, your one-sentence summary, the decision (ported / adapted / skipped), conflicts and how you
resolved them, Korean strings you rewrote (old → new), tests run and their result, and anything a reviewer should look at.
