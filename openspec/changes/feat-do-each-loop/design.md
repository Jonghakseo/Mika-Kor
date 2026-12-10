# Design: the cross-screen loop primitive `do_each`

## Context

The current batch capability matrix (explore findings):

| Tool | Surface | Shape | Can loop? |
|---|---|---|---|
| `do_steps` | single screen | linear batch (with expect conditions) | No (explicitly same screen) |
| `phone_run` | cross-screen | linear sequence (30 commands, each re-finds its target) | No |
| `web_script` | web page | one whole JS program | Yes (high bar: writing a program) |
| `phone_wait` / `web_wait_for` | each surface | conditional wait | — (could save polling, but goes unused) |

Evidence from a real record (`20261114-223716-79pbvk`, "watch ads to claim rewards"): 35 turns = 3 ads × (wait polling ~5 + close ×3 + claim ×1); tool distribution `wait` 9, `phone_observe` 8, `phone_tap` 12, `phone_wait` 2, `do_steps` 0, `phone_run` 0; input tokens 15K→148K (history O(N²), 95% cached).

The gap to fill: the phone side has no "cross-screen loop" shape; at the same time the decision layer has no teaching at all of "repetition → batch", and is instead pulled the opposite way by `effect`/`guard`.

## Goals / Non-Goals

**Goals:**

- One `do_each` primitive, surface-agnostic, expressing cross-screen loops of the kind "open → act → go back ×N".
- Declarative and low-bar: an array of steps like `do_steps`, not a JS program.
- The loop body reuses the step semantics of `do_steps` (expect conditional waits, local checks, stop on failure, controlled actions go through the gate).
- Decision layer: teach "repetition → do_each" at the wording level, without touching the runtime for now.

**Non-Goals:**

- No runtime repetition detection / planning phase (a later direction; this design only leaves the summary shape, without adding detection logic).
- `web_script` is not changed (kept as the escape hatch for arbitrary programs that do_each cannot cover).
- No parallel subagent version of "one agent per item" (that is a question of parallel subagents, orthogonal).

## Decisions

### D1: The loop structure is surface-agnostic; only item location and action execution are dispatched

`do_each` is one tool (`Verb.DoEach`), attached to both the phone and web tool groups. The loop engine (find the next one → skip those already done → run the loop body → check termination → summarize) is fully shared; two places dispatch by surface:

- **Item location**: on the phone it matches on the a11y tree (role/text/resourceId + optional container), on the web it matches on the DOM (cssSelector/role/text).
- **Action execution**: goes through the existing `ActionExecutor` (`phone_tap`/`web_tap` already share the execution and recording path).

The `mixed_surface` judgment follows that of `do_steps`: the item and body in one `do_each` must be on the same surface; mixed surfaces are rejected outright.

### D2: The loop head = an explicit `@item` in the body, not an implicit "open"

The loop body is a **complete step sequence for a single item**, whose first step is usually "open the current item", using the special reference `@item` to refer to the item located in this round; the last step, "go back to the list", is written by the model itself in the body (usually `back`). This is more flexible than "the engine opens implicitly + goes back implicitly":

- "Open → greet → go back": `body = [ tap @item, tap "打招呼", back ]`.
- "In-place loop" (scroll-and-collect, batch mark as read, without leaving the list): the `body` uses neither `@item` nor `back`, and expresses it just the same.

**Rejected alternative**: the engine opens/returns implicitly. It saves the boilerplate of the `@item` step, but it blocks the variant where "some loops don't open/don't go back", and it would need an extra `navigate` field to switch that, which is actually more verbose.

### D3: Parameter shape (draft, to be tightened in the prototype)

```
do_each(
  item: ItemPattern,        // {role?, text?, resourceId?, cssSelector?} fields taken according to the surface
  body: [Step],             // the steps for each item; may use @item
  until?: Until,            // {count: N} | {text: ...} | default "no more items and reveal has reached the end"
  skip?: Skip,              // {text_matches: ...} skip the items that match
  reveal?: "scroll"|"none", // when no undone item is found on the current screen, scroll to find more (list tasks default to scroll)
  max_items?: N,            // safety limit (by default taken from the per-call resource limit)
)
```

`Step` reuses the step shape of `do_steps`/`phone_run` (tap/type/scroll/swipe/key/back/wait/assert/observe), and carries the `expect`/`expect_gone`/`wait_stable` conditional waits, so that "wait for the ad to finish and the claim button to appear" is one conditional-wait step in the body rather than 14 external polls.

### D4: Per-round guard and a compact summary

Each round of the loop body goes through the normal execution and recording path and follows the stop rules of `BatchRunner`: a body step fails, the app switches, visual re-review is needed, an expect is not met, until is hit: all of these stop, and record which item and which step it stopped at. **Key point**: what the model gets at the end is a **compact summary**, not step-by-step screenshots:

```
{ done: 3, failed: 0, skipped: 0, stopped_at: null,
  per_item: [ {i:1, ok, note:"greeted"}, {i:2, ok, ...}, {i:3, ok} ] }
```

The model reads back the outcomes of N items in one call, and N turns are compressed into 1: this is exactly the payoff of "think once, execute many times" in tokens.

### D5: Boundaries with existing tools (the one-line criterion taught to the model)

| Scenario | Use |
|---|---|
| A known handful of steps within one screen (filling in a form) | `do_steps` |
| A fixed route across a few screens, walked once | `phone_run` |
| **The same action done for several items (open → act → go back)** | **`do_each`** |
| Arbitrary programs / data transformation / multiple tabs (web only) | `web_script` (escape hatch) |

`do_each` does not replace `do_steps`/`phone_run`; those are "linear", and `do_each` is "loop". `web_script` is kept for the long term, but once `do_each` covers ninety percent of its "click item by item" uses, it degrades into a rarely used outlet for arbitrary programs.

### D6: The decision layer only gets wording (the runtime is not touched)

1. Append to `capabilities/batch.md`: "When the same action has to be done for several items (open each → act → go back, such as greeting one by one or claiming rewards one by one), use `do_each` to do them all at once instead of one item per turn."
2. Change the `guard.same_state` exemption in `feedback/loop.md` from "If you are deliberately going through items one by one, carry on." to "…going through items one by one, **put the remaining items in one do_each call instead of doing them one at a time**."
3. Add `tools/do_each.md`, with a real example of the job-application kind (open → greet → go back ×N).
4. The runtime is not touched: no new "same action 3 times in a row" detection, no new planning phase.

## Risks / Trade-offs

- **"Find the next one, skip those already done" is the hardest part of the engine** (see Q1): refs change every time, so deduplication has to rely on a stable key (text/resourceId/position), and items with the same name are ambiguous. Get this working in a prototype first, then finalize the design.
- **Failure semantics**: when one greeting fails during job applications, should it stop or skip and continue? The default is "stop and report" (safe), with `on_error: skip` as an option (see Q4).
- **"Go back to the list" is not always back**: the last step of the body is written by the model; the engine is only responsible for "relocate the item after going back, and stop if it can't be located", and does not guess the way back on the model's behalf.
- **Turning "repetition" from a stuck signal into a batch signal could let real stuck loops through**: the guard's exemption only lets things through when "going through items one by one" in the first place; after changing it to "use do_each", if the model mistakes going in circles for a loop, the until/max_items of `do_each` cap the count as a last resort, so it is no worse than now.

## Migration Plan

Only a new tool + wording changes in two prompts, no existing data to migrate. Rollback = revert the commit; until the model is taught, it will not call `do_each`, and the behavior is the same as today.

## Open Questions

- **Q1 stable key (verified in prototype ✅)**: what is the key for item deduplication? How are items with the same name told apart? The prototype `core/.../agent/EachCursor.kt` (+ `EachCursorTest`) works: **`role|name`, and on a same-name conflict it falls back to `role|name#k` (the index within the container)**. Key finding: `resourceId` exists in real a11y trees but **list items are structurally identical**: N cards have the same widget type and exactly the same resourceId, so it cannot tell item 1 from item 2, hence "prefer resourceId" was rejected. refs are reordered on every snapshot and cannot be used. The key of a uniquely named item does not depend on position (it does not change even if the list is reordered); only true same-name items fall back on position. Remaining edge case: position keys become invalid when the list scrolls / items are removed; this goes under Q2 (reveal).
- **Q2 reveal semantics (verified in prototype ✅)**: `ScrollCursor` works; stop condition = "just scrolled once, and this screen read showed no new contentKey". contentKey (`role|name`) is stable across scrolling: items scrolled off screen keep their keys and are not redone; `ordinal` (the same-name index) depends on position, becomes invalid after scrolling, and cannot be used as a cross-screen key. Edge case: same-name items converge into "done once": the element information is not enough to tell two same-name items apart across scrolling, and the real fix is finer item matching that makes contentKey unique, not the key.
- **Q3 in-place loops (verified in prototype ✅)**: loops that don't open the item (scroll-and-collect, batch mark as read/claim) **need no new mechanism**: the executor only cares whether "this item got done"; when an item is removed in place, the list shifts up but the contentKey doesn't change, and the cursor deduplicates as usual. v1 supports it directly; it is expressed simply by a `body` without `@item`/`back` (`EachRunnerTest.inPlaceRemovalDedupsWhenItemsShiftUp`).
- **Q4 on_error (verified in prototype ✅)**: both `stop` (the safe default: the failed item is not recorded as done and is left to the layer above to decide on a retry, and the rest are not done) and `skip` (a failure is also recorded as done and the rest continue, for the job-application kind where "one failure doesn't block a whole screen") need to be exposed in v1; `EachRunner.OnError` handles both. The summary contains `done/failed/stoppedAt/perItem`.
- **Q5 relationship with do_steps**: should do_steps eventually be folded into a `count=1` special case of `do_each`, or should they coexist long term? This design has them coexist for now, and will fold them together after observing usage.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
