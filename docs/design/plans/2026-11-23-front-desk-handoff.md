# Front desk layer implementation: handoff notes (2026-11-23, second handoff)

For the agent taking over. With these notes you can carry on without looking back at the earlier conversation. The previous handoff (Task 3 halfway) has been carried out; this version is the current state.

## 1. Where things are and how far along

- **Working directory**: `/Users/bolyn/coding-projects/Mika/.claude/worktrees/front-desk` (git worktree, branch `front-desk`, branched from local main `2e33e150b`). All the work happens here. **Do not touch main, other branches or other worktrees, do not push, do not merge**, unless the user explicitly asks for it.
- **The three files to read** (all already committed on this branch):
  - Design (highest authority): `docs/design/specs/2026-11-23-front-desk-design.md`
  - Implementation plan (11 tasks + the inserted 3b): `docs/design/plans/2026-11-23-front-desk.md`
  - Chat screen prototype (the user has approved v2 + the variant with the in-progress bar above the composer): `docs/design/prototypes/2026-11-23-front-desk-chat.html`
- **Progress ledger** (most important, git-ignored, only on disk): `.superpowers/sdd/2026-11-23-front-desk/progress.md`. It has the preflight table, all rulings (Ruling A–K), the commit range of each task and the deferred minor issues. **The ledger + `git log` are authoritative**; do not redo completed tasks from memory.
- **Current state** (at the time of writing, HEAD = `c4ac312e2`):

| Task | Status | Commits |
|---|---|---|
| 1 Move the conversation brain into core | ✅ Done, review passed | `4e44b27cf` |
| 2 Task event classification + report rules | ✅ Done, review passed | `6fcb6813b` |
| 3 Dispatch tools + executor | ✅ Done, review passed | `ea95da0ef` |
| 3b Front desk only talks + dispatches (changed by the user, query tools removed) | ✅ Done, review passed | `455cb0c19`…`677a7ae66` |
| 4 Per-conversation resident FrontDesk | ✅ Done, review passed | `3db7ef9ff` |
| 5 Background receives additions from the front desk | ✅ Done, review passed | `1727a6f81` |
| 6 Wire up the app layer (passed after 1 round of fixes) | ✅ Done, review passed | `cef4d456f`…`37fb910c3` |
| 7 Front desk prompt + model selection | ✅ Done, review passed | `c4ac312e2` |
| 8 Connect voice call to the front desk | ⏸ **Implementer was dispatched; when stopped it had not yet touched the workspace** | Start `c4ac312e2` |
| 9 Chat screen goes through the front desk (prototype gate open) | Not started | — |
| 10 Front desk in AI calls | Not started | — |
| 11 Full regression + real-device verification | Not started | — |

**Where Task 8 stands**: shortly after the implementer (opus) was dispatched, the user stopped it, and the controller terminated it directly. **When terminated it was still in the code-reading phase; the workspace is clean, with no half-finished work at all** (verified). **First thing on taking over: dispatch a new Task 8 implementer** (opus, BASE = the HEAD at that time), following the prompt style in section 2 and carrying the rulings in section 3 (Ruling B/F/G/H/I are mandatory). The Task 8 brief has already been generated: `.superpowers/sdd/2026-11-23-front-desk/task-8-brief.md`; the report is written to `task-8-report.md` in the same directory.

## 2. How to execute (chosen by the user: subagent-driven)

Use the superpowers `subagent-driven-development` skill. For each task: dispatch an implementer subagent → dispatch a reviewer subagent → if there is anything Critical/Important, send it back to the original implementer to fix → once it passes, record it in the ledger → next one. Do not stop between tasks to ask the user.

**Scripts** (skill directory `/Users/bolyn/.claude/plugins/cache/superpowers-dev/superpowers/7.0.2/skills/subagent-driven-development/scripts/`, run from the worktree root):
- Generate the task brief: `bash <dir>/task-brief $PWD/docs/design/plans/2026-11-23-front-desk.md N` → writes `task-N-brief.md` (**the briefs for 8/9/10/11 have already been generated**, right in `.superpowers/sdd/2026-11-23-front-desk/`)
- Generate the review package: `bash <dir>/review-package $PWD/docs/design/plans/2026-11-23-front-desk.md <BASE> HEAD`. BASE is the HEAD you noted before dispatching the implementer; **do not use HEAD~1**

**Shared files already prepared** (in `.superpowers/sdd/2026-11-23-front-desk/`; have the subagents read them when dispatching, so the prompt can stay short):
- `implementer-rules.md`: implementer rules + this project's rules (only work in this worktree, localize 12 copies, test commands, etc.)
- `reviewer-rules.md`: review method and output format
- `global-constraints.md`: the global constraints from the plan

**Model**: always use **`opus`** (Ruling D: the `sonnet` alias returns 404 on this account).

**Verification**: pure-core tasks run `./gradlew :core:test`; tasks that touch app (all of 8/9/10/11) run the full `./gradlew :app:testDebugUnitTest` (about 20 minutes). **Do not run bare `:app:test`** (it OOMs). Known local load flakiness can be ignored: `TerminalHubTest` 15s timeout, `McpServerStoreTest.cancelDuringConnectClosesWhatConnected` (when the diff doesn't touch the corresponding area).

## 3. Rulings already made (carry them when dispatching later tasks)

The original text is in the ledger; here are the ones later tasks will use:
- **Ruling A**: `DeskBrain.seed(prior)` only takes effect when the history is empty; each Turn expands into user (userText non-empty) + assistant (outcome non-empty), status is ignored.
- **Ruling B**: the cleaning function is in core `DeskLines.stripDetails`; `VoiceCallRoute` calls it; when Task 8 deletes `VoiceCallRoute`, confirm no other caller is left hanging. Result cap constant `DESK_RESULT_MAX_CHARS = 1_800`.
- **Ruling C**: the prototype is approved (v2 + the variant with the in-progress bar above the composer, 11-23 18:03), **the gate for Task 9 is open**, build it directly from the prototype.
- **Ruling E**: tasks that only change core do not run the full app suite.
- **Ruling F** (actual interface from Task 3): `DeskLedger.add(entry: DeskTaskEntry)`; the `DeskToolExecutor` constructor takes `conversationId: String` + `onDispatched: (DeskTaskEntry) -> Unit = {}`; `DISPATCH_DEDUPE_MS = 30_000L`; the tool result shapes are fixed (`started{task_id}` / `queued{task_id, position}` / `failed{reason}` / `ok` / `not_accepted` / `rejected{reason}` / `unknown_task` / `already_dispatched{task_id}` / `unavailable` / `unsupported`).
- **Ruling G**: `FrontDesk.track(taskId, title)` does not write to the ledger (the executor does); app wiring `onDispatched = { desk.track(it.taskId, it.title) }`.
- **Ruling H**: an interrupted report goes to the next attached surface, otherwise straight into the sink (written into the conversation, not read aloud again) - `FrontDesk.deliver` already behaves this way, and it is triggered when the bridge's `deliver` returns false.
- **Ruling I (changed by the user on 11-23)**: the front desk only talks + dispatches. User tools = dispatch/add/answer/cancel; Phone tools = only ask_owner; the query tools (check_tasks/web_search/recall_memory) have been deleted, and the task board + memory are put into the context by code via DeskBackground. **No task may wire the query tools back in.**
- **Ruling J**: the background block is a temporary trailing message (system stays byte-stable to hit the cache); memory is queried once per user utterance; the task board carries the latest ≤3 lines of progress for in-progress/awaiting-answer tasks.
- **Ruling K**: the model adapter has an opt-in do-not-cache message marker, and the moving cache point is placed before the do-not-cache block; default requests stay byte-for-byte unchanged.
- **Task 6 Ruling**: the desk's steer goes through the local `run.steer`, not the `steerRemote` in the plan text (that one is MCP-only).
- Before dispatching each task, take a look at the real code signatures; don't copy the plan text verbatim.
- Dispatch order: **`8 → 10 → 9 → 11 → 全分支终审`** (final review of the whole branch).

## 4. Key points of the remaining tasks

- **Task 8 (connect voice call to the front desk)**: delete `VoiceCallRoute`/`VoiceCallTaskLauncher` and their tests; create `VoiceDeskBridge`; `CallRealtimeSession.sendNotice`; both cascade + realtime (Volc); `onBargeIn` no longer cancels tasks; the task cards in the conversation stream are now driven by `desk.active`. Two deferred items in the ledger should be verified along the way in this task: rendering of desk_report lines, and sink notifications being throttled by `ReportPolicy` (do not build a second throttle in the bridge).
- **Task 9 (chat screen goes through the front desk)**: build it from the prototype; the gate is open (Ruling C).
- **Task 10 (front desk in AI calls)**: `PhoneDesk` has only `ask_owner`; the owner's reply goes through the notification `RemoteInput` (minSdk 29 satisfies API 24+); `OwnerReplyReceiver` is registered in the Manifest, not exported.
- **Task 11 (real device)**: build the perf package (`./gradlew :app:assemblePerf`; the release build is this variant, debug-signed), install it on the test phone (installing needs a tap on the phone, **only possible when the user is next to the phone**), force AOT with `adb shell cmd package compile -f -m speed com.wangzan101.mika` (note: `cmd compile` does not exist on this device; use `cmd package compile`). The test phone is a HONOR ANP-AN00 (A94VUT2C28001694, Android 14). Run the scenarios yourself with `LiveRunTest`. If the user isn't around, run everything that can run automatically, and write the real-device items into the acceptance document marked "pending real device".
- **Final review of the whole branch**: after all tasks are done, do it according to the skill's `references/final-review.md`, with the strongest model. Hand every `minor (deferred)` in the ledger to the final review for triage.
- When done, use `superpowers:finishing-a-development-branch` to ask the user how to merge; **do not merge into main yourself**.

## 5. Other notes

- The main repository `/Users/bolyn/coding-projects/Mika` still has untracked old copies of these three documents left from before the worktree was created (`docs/superpowers/{specs,plans,prototypes}/2026-11-23-front-desk*`). The official versions are on the branch (moved to `docs/design/` with main's directory restructuring); delete the old copies at merge time, don't touch them now.
- main's perf package (0.1.51, versionCode 52, `a85b8a7be`) has been installed on the test phone for the user to try; it is unrelated to this branch.
- For project rules see `CLAUDE.md` at the repository root and the user memory directory `/Users/bolyn/.claude/projects/-Users-bolyn-coding-projects-Mika/memory/MEMORY.md` (generic Android, no niche providers, fix at the root cause, prototype new UI first, etc.).
- After finishing each task, append a line `Task N: complete (commits a..b, review clean)` to the ledger; record minor issues as `Task N: minor (deferred): …`.
- Code and comments are in Chinese, following the surrounding style; commit messages are written as given in the task brief.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
