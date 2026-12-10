# The cross-screen loop primitive `do_each`: think once, execute many times for repetitive tasks

## Why

In real run records, for tasks where "the same action is repeated for several items", the agent works item by item as "observe → act → observe", resending the entire history + a new screenshot every turn, so the cost accumulates as O(N²). Examples:

- The real record of watching ads to claim rewards (`20261114-223716-79pbvk`): 35 model call turns only accomplished "watch 3 ads and claim once for each"; `wait`+`observe` polled 14 times, `tap` to close ads 12 times, `do_steps`/`phone_run` 0 times; input tokens rose from 15K to 148K.
- Job-application greeting tasks, "open → greet → go back ×N", are the same: a cross-screen loop that no tool on the phone can express.

The root cause has two layers (see design for details):

1. **Capability layer**: the phone side has no "loop" primitive: `do_steps` only batches linear steps on a single screen, `phone_run` is cross-screen but linear, and only the web's `web_script` can loop (but it requires writing a whole JS program). No phone tool fills the "cross-screen loop" shape.
2. **Decision layer**: there is no mechanism that lets the model "recognize repetition and commit to a loop"; `batch.md` only teaches filling in forms, and the `effect`/`guard` vocabulary reads "repetition" as "stuck" and "verification" as "a virtue".

## What Changes

- Add the cross-screen loop primitive **`do_each`**, one tool serving both phone and web: it declaratively expresses "for a number of items, run the same sequence of steps on each one in turn", thinking once while the engine executes many times.
- The loop structure (find the next one / skip those already done / run the loop body / terminate / summarize the results) is shared; the only things dispatched by surface are "how an item is recognized" (phone a11y vs. web DOM) and the action executor (already abstracted by ActionExecutor).
- The decision layer **only gets wording for now, without touching the runtime**: `batch.md` adds the "repetition → do_each" teaching with a real example; the `guard.same_state` exemption is upgraded from "carry on" to "N items of the same kind remain, use do_each to do them all at once"; `do_each.md` is added.
- Runtime repetition detection / a planning phase is a later direction; this design only leaves the report shape (compact summary) in the engine, and does not implement detection logic.

## Capabilities

### New Capabilities

- `do-each`: the cross-screen loop primitive: item location (dispatched by surface), loop body steps (reusing the do_steps step semantics), skip/termination conditions, per-round guard, compact result summary.

### Modified Capabilities

- `batch` (`batch.md` wording), `feedback` (`guard.same_state` wording): text only.

## Impact

- core: a new loop executor (in the same family as `BatchRunner`): item locator interface + loop control + result summary; `Verb.DoEach`, registering `do_each` in `AgentTool`, `ToolSpec` generation.
- Surface wiring: phone item location goes through the a11y tree (role/text/resourceId), web through the DOM (cssSelector/role); actions go through the existing execution and recording path (controlled actions such as send/post/pay go through the gate as usual).
- prompts: add `tools/do_each.md`; change `capabilities/batch.md` and `feedback/loop.md` (`guard.same_state`).

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
