# do_each adoption: same-shape loop reminder + few-shot + guard dead-code cleanup

Date: 2026-11-21
Status: awaiting approval

## Intent and why

Measured cost structure: the money goes into "turns × history length + reading the screen", and the number of turns is the biggest lever. do_each (runs the same sequence of steps for each item of a list, compressing N turns into 1) is currently the only ready-made handle on this lever, but its adoption rate on real devices is 0/3: in the scenarios where it should be used, the model still goes item by item with observe→tap→back.

Root cause analysis (2026-11-21 session, evidence in the code):

1. **The mid-run reminder path is dead code**: `OperationGuards.arrived()` / `cycle()` have had zero calls since the first public commit (093965fcd), and `trail` / `visits` are never written. The only text that would suggest do_each while the model works item by item (`guard.same_state`, feedback/tools.md) is therefore never sent. Three accompanying test names (such as `returningToTheSameScreenWithoutAnythingNewNudgesAtThree`) claim it triggers, but their assertions are `isEmpty()`.
2. **The decision dynamics work against spontaneous adoption**: with turn-by-turn decisions, tapping the first item is the local optimum; do_each requires handing over the recognition rule plus a multi-step body in one go, and trusting an engine never used before; after doing 1~2 items manually, the observe→tap→back pattern is already established in the context.
3. **The main model's decision window is narrow**: `ModelRouter` sends simple steps with step>1 to the light model, and a weaker model is even less able to construct a valid composite call.

## Goals

- When item-by-item work (open details → action → back) repeats ≥3 times, the model receives one explicit do_each suggestion: delivered by the mechanism, not relying on the model to think of it on its own.
- The do_each tool description carries a realistic call example, lowering the barrier to constructing the first call.
- The same_state / state_cycle dead code is revived (rather than deleted), and test names and assertions agree again.

## Non-goals

- No change to the do_each engine itself (EachRunner / EachCursor / ScrollCursor).
- No change to the light model routing table (DoEach stays non-main-only: a do_each call from the light model is not blocked).
- No automatic triggering: the decision stays with the model, and the engine does not turn item-by-item operations into do_each on its behalf.
- No aim for a 100% adoption rate; the reminder is a nudge, and the model is entitled to keep going item by item.

## Anti-goals

- Reminder spam: normal back-and-forth between two screens (comparing two pages) and scrolling a feed (observe→scroll) must not trigger it; at most one reminder per task.
- Prompt bloat: the prompts were just slimmed down, so the few-shot increment must be small (target <200 tokens).
- Any app-specific special case: recognition only looks at the shape of the verb sequence and the UI state hash.
- Leaving behind more tests whose names do not match what they test.

## Constraints

- Prefix caching: the reminder is only appended as a new message between turns, and no already-sent message is changed (same as all notices).
- Generality: targets generic AOSP behaviour, detects by capability, and has no brand-specific cases.
- Fix the category, not the individual case: threeStateLoopIsCaught and the other two tests all get their real semantics back together, rather than only changing assertions to go green.

## Approach

### A. Same-shape loop recognition → do_each suggestion (main fix)

New class `EachLoopDetector` (core/agent), a pure state machine, one instance per task:

- **Input**: AgentLoop feeds `(verb, ok)` at the end of every turn (hooked near the existing `track.after(...)`).
- **Turns that count**: one on-screen verb per turn. When a do_steps batch, do_each, phone_run, a composite tool, or a non-screen verb (sandbox/memory/asking the user and so on) appears: reset the sequence, and this turn does not count; these are alternatives or interruptions in themselves.
- **Recognition**: keep the recent verb sequence and detect a repeating motif of length 2–5:
  - repeated fully ≥3 times (the last 3×L verbs have period L, L∈[2,5])
  - the motif contains exactly one `Back` and at least one `Tap`: the signature of "open details → action → back"
  - a turn with `ok=false` breaks the consecutive count
  - no trigger if the model has already used do_each in this task
- **False-positive protection**: a repetition without `Back` (observe→scroll through a feed) never triggers; the motif of a two-screen comparison (A B A B) contains no Back and does not trigger either.
- **After triggering**: once per task. It produces a reminder, which AgentLoop appends to the history at the end of the turn with `ctx.notice(source, text)` (the same delivery mechanism as `TurnPolicy.unconfirmed`, append-only, never modifying).
- **Text**: a new feedback key `loop.repeating_items` (prompts/feedback/loop.md): it states the detected pattern ("the last N steps have been repeating open→act→back"), suggests putting the remaining items into one do_each, and gives a hint at the minimal form of item/body (pointing to the tool description rather than repeating it in full).
- **Also**: call `track.markRecovery()` when injecting the suggestion, so that the next step is forced back to the main model and the strong model makes this batch decision (addresses root cause 3, reusing the existing "recovery step" semantics, zero new mechanisms).

### B. Few-shot (in the tool description)

`prompts/tools/do_each.md`: replace the existing one-line example with a realistic 4-step body (open → wait for the details to load → action → back), with the scenario written generically as "operating on a list item by item". Add it only in this one place, the tool description; do not touch capabilities/batch.md, and do not duplicate it in two places. Keep the increment within 200 tokens.

### C. Reviving same_state / state_cycle

Revive rather than delete: the two channels divide the work. A looks at verb shape and precisely covers the item-by-item list scenario (whether or not the detail pages share a structure); C looks at the UI state hash and covers "irregular repeated revisits" (getting lost as in A→B→C→A→D→A) and periodic circling.

- **Wiring `frame()`**: when the hash of a new frame differs from the previous frame (and the frameId has changed):
  - append the hash to `trail` (only when different from the neighbour, capped at TRAIL_KEEP=64)
  - if the hash is already in `seenStates` (back to an old state) → `out += arrived(hash)`
  - then `out += cycle()`
- **The gate stays as is (decided by the builder check)**: we considered loosening the cycle gate of `arrived()` so that list scenarios also go through same_state, and rejected it: `cycle()` is non-empty for a single round trip (rounds=1), so the list scenario would be suppressed every time it returns to the list screen; if the gate were loosened to "suppress only once rounds reach the reminder level", a 3-period loop would fire 3 same_state reminders in a row before state_cycle got its turn, which violates the reminder-spam anti-goal. Keep "while circling, cycle speaks": same_state covers irregular revisits, state_cycle covers periodic loops, and channel A covers lists.
- **First level of cycleLadder 2→3**: A B A B (2 rounds) is a legitimate two-screen comparison, so a first level of 2 is too sensitive; raise it to 3 (remind only after A B A B A B, three round trips); level 4 and the stop level are unchanged. sameStateLadder [3,6,stop] is unchanged.
- **Tests get their real semantics back**:
  - `returningToTheSameScreenWithoutAnythingNewNudgesAtThree`: use an irregular revisit sequence (each time returning to the same screen via a different new page), and assert that on the 3rd arrival there is a same_state Warn whose reminder carries the do_each suggestion.
  - `threeStateLoopIsCaught`: go round 1→2→3 three full times, and assert a state_cycle Warn (with no same_state at any point: periodic loops are reported by the cycle channel alone).
  - `cycleStopFollowsTheStepBudget`: budget 30 → stop level max(6, 30/5)=6 rounds; assert that stop appears at the corresponding frame count.
  - `backAndForthBetweenTwoStatesDoesNotStopProgress`: 3 frames, 2 rounds < 3; after the first level is raised, the empty assertion still holds; kept as is, and its name matches what it tests.

### Options not taken (recorded for reference)

- "Loosen the cycle gate of arrived() so list scenarios go through same_state": every return to the list screen is suppressed by the half cycle with rounds=1, and opening it up makes a 3-period loop fire 3 same_state reminders in a row, violating the spam anti-goal; list scenarios are covered by channel A, so this is dropped.
- "Follow the semantics of the old comment (reset visits whenever a new state is seen)": this would make same_state almost never trigger, so reviving it would lose its point; dropped.

## Verification

- JVM: `:core:test` all green, with the guard tests rewritten plus unit tests for EachLoopDetector:
  - typical list patterns ([Observe,Tap,Back]×3, [Tap,Back]×3) trigger once
  - observe→scroll through a feed does not trigger; a two-screen comparison does not trigger
  - a failed turn breaks the count; no repeat after triggering once; no trigger after the model has used do_each
  - when do_steps/a composite tool appears, it is not counted and does not falsely trigger
- Full regression: `./gradlew :app:testDebugUnitTest` (note: a bare `:app:test` runs out of memory).
- Real device (needs the user present): rerun 3 list-type tasks with LiveRun; the `loop.repeating_items` reminder appears in the record; adoption target ≥1/3 (the model issues a do_each call after the reminder). Real-device results will be filled back into this document.

## Risks and mitigations

| Risk | Mitigation |
|---|---|
| The reminder comes rather late (only at the 3rd repetition) | Acceptable: the first 2~3 items are a necessary phase for the model to understand the list; reminding too early would interrupt normal exploration instead |
| The light model still cannot construct a valid do_each after the reminder | markRecovery when injecting the suggestion, forcing the main model for the next step |
| Few-shot adds tokens | Only the tool description is touched, in one place, with a 200-token cap |
| Reviving cycle causes false positives on normal two-screen operations | First level 2→3; the warn level only reminds and does not stop |
| The model still ignores the reminder once it is in the history | That is what a nudge is by design; the real-device adoption rerun will provide real data before deciding whether to escalate |

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
