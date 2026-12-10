## Why

The task step card on the call screen loses steps. In `VoiceCallFeed.onTask(busy, lines)` from the upstream 8bd0d661 redesign, each callback
adds only the **last** entry of `lines` to the card, while the producer delivers through a StateFlow, which conflates and drops intermediate values when the collector cannot keep up,
so of several new status lines accumulated between two callbacks only the last one makes it onto the card (the first round of this change fixed this with a "baseline diff").

On 2026-11-24 upstream bbf2872d/17a30645/19c8ff89 refactored this whole area: `VoiceCallFeed` became
`onTasks(views: List<DeskTaskView>)`, and the card steps are taken from `(view.recent + view.line).distinct()` and then merged with
the steps already on the card, deduplicated. After the refactor **multiple new status lines in a single snapshot all make it onto the card**, but a residual gap remains:
`recent` is a rolling window of only 3 lines (`DESK_RECENT_LINES`), so if between two `desk.active` collections the task produces
more than 3 distinct progress lines, the intermediate steps that scrolled out of the window are still lost; meanwhile every `DeskTaskView` snapshot carries its own **full-run
`steps` history** (at most `DESK_STEPS_MAX`=60 steps, accumulated entry by entry by `FrontDesk.updateView`), and it is not used by
`VoiceCallFeed` at all.

## What Changes

The source of the card steps in `VoiceCallFeed` changes from "`recent + line` (a window of ≤4 lines)" to "the text of the snapshot's full-run `steps`
+ `recent + line` as the catch-all": the complete history carried by any snapshot makes the card steps immune to conflation by the collector; no matter how many
snapshots were dropped in between, the next snapshot received still carries the full run. Alongside this, the unit tests of the old API are ported to the new `onTasks` API, with new coverage for:
intermediate steps that scrolled out of the window are still backfilled from the full history, a task carries its existing progress when it first appears on a card, and a repeated snapshot produces no step.

## Capabilities

### New Capabilities

- `voicecall-task-steps`: the status line collection contract of the task step card on the voice call screen: every status line that newly appears in a snapshot
  must become a step (multiple lines in a single snapshot are all picked up, lines that scrolled out of the recent window are backfilled from the full-run steps, and no new line
  means no step).

### Modified Capabilities

(None: `openspec/specs/` currently has no voicecall-related spec, so this fix establishes its contract as a new capability.)

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
