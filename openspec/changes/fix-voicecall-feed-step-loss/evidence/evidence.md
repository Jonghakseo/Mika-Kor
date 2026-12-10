# fix-voicecall-feed-step-loss evidence timeline

Date: 2026-11-23. No device connected (USB not plugged in); this round's verification is at JVM unit-test level, with no real-device walkthrough.

## Locating the defect (code review)

- Defect introduced by: 8bd0d661 "Redesign the voice call screen as a conversation feed" (merged 2026-11-23, not yet released).
- `VoiceCallFeed.onTask` (lines 44–70 before the change): when `lines != taskBaseline`, it appends only `lines.lastOrNull()`
  as a step. When several new status lines accumulate between two callbacks, all but the last one are lost.
- Trigger mechanism: `VoiceCallRoute.lines` is a StateFlow; `VoiceCallController:312` uses
  `combine(route.busy, route.lines)` to collect in `callScope` on `Dispatchers.Default`. A StateFlow
  conflates and drops intermediate values for a collector that cannot keep up (the semantics stated in the official documentation); during a call, the audio/protocol/state collectors compete in the same pool,
  and once the `combine` collector coroutine misses an `_lines` update within its rescheduling window, a single `onTask` callback carries several lines.
- Contract basis: the `VoiceCallFeed` class doc, "Doing a task: ... after that, each new status line adds one step".

## Red/green comparison (JVM unit tests, :app:testDebugUnitTest --tests VoiceCallFeedTest)

The new tests were first run against the **old implementation** (with the fix in VoiceCallFeed.kt removed by `git stash`):

```
VoiceCallFeedTest > front eviction in the rolling window keeps the diff on new lines FAILED
VoiceCallFeedTest > steps are not lost when several status lines land in one update FAILED
8 tests completed, 2 failed
```

Full rerun after restoring the fix:

```
BUILD SUCCESSFUL in 6m 15s
```

The test-results XML confirms that all 8 cases ran (including the 3 new ones):
partial user speech…/ a repeated update with no new lines adds no step / the feed keeps only
the latest items / blank text is ignored / a task card collects new status lines… / front
eviction in the rolling window… / steps are not lost when several status lines land in one
update / assistant draft grows in one bubble…

## Full verification

- `./gradlew :core:test :core:cliTest :app:testDebugUnitTest` → BUILD SUCCESSFUL (6m 5s).
- `./gradlew :app:assembleDebug` → BUILD SUCCESSFUL (1m 30s, artifact 153,099,186 bytes).
- relayTest (Go) and the i18n/python checks were not run locally and are left to PR CI; this change does not touch strings or the protocol layer,
  so they are expected to be unaffected.

## Not done

- Real-device call walkthrough (no device). The step card rendering `steps.forEachIndexed` has no dependency on per-line animation, and the only UI behavior
  change is "several lines appear at once when one callback carries several lines", with no change to the interaction surface.

## 2026-11-25 rebase port (after the upstream refactor)

### What happened

- PR #822 was based on a40f6a98; upstream 2026-11-24 bbf2872d/17a30645/19c8ff89 refactored VoiceCallFeed into
  the `onTasks(List<DeskTaskView>)` model, and the PR became dirty (kkkaqi's PR #833 on the same issue is dirty as well).
- Rebased onto origin/main (6d364993); VoiceCallFeed.kt conflicted: the old API `onTask(busy, lines)` no longer exists.

### Characterising the remaining defect (code review)

- The new model `steps(view) = (view.recent + listOfNotNull(view.line)).distinct()`: multiple lines in a single snapshot are already
  all picked up; but the `recent` window holds only 3 lines (`DESK_RECENT_LINES`), so when, between two `desk.active` collections, the task produces
  more than 3 distinct progress lines, the lines that scrolled out of the window never appear in any collected snapshot and are lost from the card for good.
- The full history in `DeskTaskView.steps` (≤60 steps) is maintained entry by entry by `FrontDesk.updateView` and carried with every snapshot,
  but VoiceCallFeed did not use it.

### Fix

- `steps(view)` becomes `(view.steps.map { it.text } + view.recent + listOfNotNull(view.line)).distinct()`;
  the old model's `newSince` diff is removed; the openspec planning artifacts (proposal/design/tasks/spec) are updated to the new approach as well.

### Verification

- `./gradlew :app:testDebugUnitTest --tests '*VoiceCallFeedTest*'` → BUILD SUCCESSFUL (all 9 cases green,
  including 3 added in the port: `a step that scrolled out of the recent window is still kept from the full history`,
  `a task first seen mid-run seeds its card with the steps it already has`,
  `a repeated update with no new lines adds no step`).
- Full `:core:test :core:cliTest :app:testDebugUnitTest`: 3 failures: `StringResourcesTest.otherLanguagesMatchEnglish`
  (values-ja missing a key), `VolcRealtimeAgentToolsTest.aNoticeEndsSpokenOnlyWhenItsResponseFinishes`,
  `DocsConsistencyTest.docsMentionOnlyThingsThatExist` (architecture.md mentions a NeedStatusCard that does not exist).
  All three fail the same way in a clean origin/main (6d364993) workspace, and upstream main's own check-runs show failures in
  app/cli/core; all are already red on main and unrelated to this branch (this branch's diff covers only VoiceCallFeed,
  its tests and the openspec documents).
- `:core:cliTest` rerun on its own → BUILD SUCCESSFUL.

### Real device

- Not done (this round is a conflict-resolution port, and the change's semantics are in the same area as the first round: the card gains the backfilled step lines, and the rendering path is unchanged).

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
