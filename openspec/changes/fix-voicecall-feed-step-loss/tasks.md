## 1. Fix the step source of VoiceCallFeed (first round: baseline diff; after the upstream refactor of 2026-11-24: use the full-run steps instead)

- [x] 1.1 (First round, committed with db9877ff) `VoiceCallFeed.onTask` changed to a "longest overlapping suffix diff" that fills in
  all new lines. After the upstream 2026-11-24 refactor (onTasks/DeskTaskView model) this API no longer exists.
- [x] 1.2 (Port) `VoiceCallFeed.steps(view)` changed to
  `(view.steps.map { it.text } + view.recent + listOfNotNull(view.line)).distinct()`,
  so card steps follow the snapshot's full-run history and are immune to collector conflation; the dedup-merge of `withTask` and the `ignored`
  baseline semantics are unchanged; the old model's `newSince` diff helper is removed.
- [x] 1.3 Update the doc comments related to `VoiceCallFeed` to match the implementation.

## 2. Unit tests (VoiceCallFeedTest, migrated to the onTasks API along with the upstream refactor)

- [x] 2.1 More progress than the recent window (3 lines) is produced between two collections: intermediate steps that scrolled out of the window are still filled in from
  the snapshot's full-run steps (lost before the fix).
- [x] 2.2 The snapshot already carries progress when the task first appears on a card: the card opens directly with the full-run steps (before the fix it had only recent+line).
- [x] 2.3 Regression: duplicate snapshots produce no steps; all lines of a single snapshot are taken, and the terminal-state line also goes onto the card (existing upstream cases
  keep passing).

## 3. Verification

- [x] 3.1 (First round) `./gradlew :app:testDebugUnitTest --tests '*VoiceCallFeedTest*'` all green.
- [x] 3.2 (First round) Local full run of `:core:test :core:cliTest :app:testDebugUnitTest` passes.
- [x] 3.3 (Port round) Rerun the tests above after rebasing onto the latest main; append the rebase event and results to
  `evidence/evidence.md`.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
