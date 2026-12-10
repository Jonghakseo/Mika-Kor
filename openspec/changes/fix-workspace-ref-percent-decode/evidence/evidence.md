# Evidence: percent escapes in output refs are not decoded + the main answer does not render cards

## 2026-11-20 morning (local + real device Mate X2, HarmonyOS 4.2 / API 31)

### A. Evidence of the library behavior (root cause of defect 2)

`commonmark-0.30.1-destinations.txt`: running commonmark-java 0.30.1, the same version as the project, directly,
the destination of `[x](/workspace/my%20file.csv)` is returned verbatim as `my%20file.csv`, and the Chinese
`%E6%8A%A5%E5%91%8A.png` is likewise verbatim. The parser does not decode, so unless the application layer decodes, the targets do not match the real file names.

### B. Walkthrough on a real device (found defect 1)

Installed main (c4ef434c + the decoding fix) -> submitted a task through connect-computer: "generate /workspace/my report.csv
(with a space) and `/workspace/报告.png` (Chinese name), deliver them in the reply as Markdown refs, and percent-encode the link targets
by URL rules" -> the task finished, and the answer contained `![…](/workspace/%E6%8A%A5%E5%91%8A.png)` and
`[my report.csv](/workspace/my%20report.csv)`.

- **01-before-main-answer-no-cards.png**: below the answer there is only inline text, **no cards/thumbnails at all**:
  `OutputRefs` is wired only into the steer reply (FinishedReply), not into the task's main answer (ExchangeStatus.Done).
  (This screenshot was taken on a build that contains only the decoding fix, to establish that the wiring is missing.)

### C. Retest on a real device (version with both the wiring and the decoding fixed)

The same task rerun (the fix branch includes the StatusCard wiring):

- **02-fixed-cards-rendered.png**: a teal thumbnail and a file card appear below the answer.
- Pixel scan: the bounding box of teal RGB(0,150,136) is 644×400px, aspect ratio 1.61 = 64×40 ✓
  (the decoded path read the real image through the file gate, not a placeholder).
- **03-fixed-filecard-decoded-name.png**: the file card name shows `my report.csv`
  (CSV type badge + file name, not `my%20report.csv`).
- **04-fixed-open-csv-viewer.png**: tapping the file card -> the in-app viewer opens, title `my report.csv`,
  content `name,score / Alice,90` correct (the whole chain openSent -> relative -> file gate works).
- **05-fixed-open-photo-viewer.png**: tapping the image card -> the full-size image viewer opens (the teal image is shown whole).

### D. Unit tests

- `MarkdownModelTest` +3, `WorkspaceRefTest` +2 (decoding shapes/bare form/literal + and invalid escapes/encoded out-of-bounds
  paths dropped/photo classification); targeted and full `:app:testDebugUnitTest` and `:core:test` all pass.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
