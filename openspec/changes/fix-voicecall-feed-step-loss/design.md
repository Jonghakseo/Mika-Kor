## Context

The pipeline after the upstream 2026-11-24 refactor (bbf2872d/17a30645/19c8ff89):

- `FrontDesk.updateView` (`core/.../frontdesk/FrontDesk.kt`) follows the task state flow entry by entry and maintains
  `views: StateFlow<List<DeskTaskView>>`: each task's `recent` holds the 3 most recent distinct progress lines
  (`DESK_RECENT_LINES`=3, rolling eviction), and `steps` holds every step taken over the whole run
  (`DeskStep(text, atMs)`, at most `DESK_STEPS_MAX`=60, appended at the tail).
- `VoiceCallController` runs `desk.active.collect { feed.onTasks(it) }` in `callScope`;
  when a StateFlow collector cannot keep up, intermediate snapshots are conflated and dropped.
- `VoiceCallFeed.onTasks`/`withTask` (`VoiceCallFeed.kt`): the card steps are taken from
  `steps(view) = (view.recent + listOfNotNull(view.line)).distinct()` and merged with the steps already on the card, deduplicated with
  `!in`. Multiple lines in a single snapshot are already all picked up; but the `recent` window holds only 3 lines, so when the task produces
  more than 3 distinct progress lines between two collections, the lines that scrolled out of the window never appear in any collected snapshot and are lost from the card for good,
  even though the `steps` field of every snapshot always carries the full history.

## Goals / Non-Goals

**Goals:**
- Card steps are immune to "the collector conflates and drops snapshots": the full-run `steps` carried by the snapshot are authoritative, so no matter how many
  intermediate snapshots are dropped, the steps on the card match the front desk ledger.
- When a task first appears on a card (it was already running when the call started, or the first snapshot after dispatch is the first one collected), the card directly carries all
  the progress so far.
- Keep the existing behavior: multiple lines from `recent + line` in a single snapshot still all go on the card; a repeated snapshot produces no step;
  the `ignored` baseline semantics, under which old tasks that have already finished do not go on a card, are unchanged.

**Non-Goals:**
- Do not change how `FrontDesk` maintains `recent`/`steps` (the window behavior is the front desk's display contract; using the full history on the card side
  is enough to be immune to conflation).
- Do not change the collection wiring of `VoiceCallController`, do not add a cap on the number of steps on the step card, and do not change the rendering style.

## Decisions

1. **The step source becomes "full-run steps first, recent + line as the catch-all".**
   `steps(view) = (view.steps.map { it.text } + view.recent + listOfNotNull(view.line)).distinct()`.
   `distinct()` keeps the order of first occurrence, and `steps` itself is appended in the order things happened, so the order is naturally correct; `recent + line`
   stays as the catch-all covering forms that `steps` does not record (such as `line` in a non-moving phase). The downstream deduplicating merge in `withTask`,
   `card.steps + seen.filter { it !in card.steps }`, is left untouched.
2. **No diffing on the card side.** The baseline diff of the old approach was designed for "the snapshot carries only the window"; once the snapshot carries the full history,
   the diff degenerates into redundant state (which also has to handle the baseline becoming invalid), and a plain full deduplicating merge is simpler and stronger.
3. **The 60-step cap of `DeskTaskView.steps` is acceptable.** For an extremely long task with more than 60 steps, dropping the oldest steps is a trade-off of the front desk
   ledger itself; it is enough for the card to stay consistent with the ledger.

## Risks / Trade-offs

- A card carries the full-run steps as soon as it first appears: an extremely long task has a full card of steps the moment the card opens (the old implementation carried only ≤4 lines). This is
  a direct consequence of "do not lose steps", and the UI only shows the latest two steps, so a full card adds no visual burden.
- If upstream ever changes the semantics of `view.steps` (for example into a summary), the `recent + line` catch-all is still there, and the behavior degrades to
  the current behavior, no worse.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
