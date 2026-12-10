# Proactive WeChat result push + opt-in unlock for local tasks: design

Date: 2026-11-21
Status: awaiting approval
Research notes: in-session research notes (a close reading of two feature branches, including a list of guardrails and a list of defects; the notes are not checked in, and all conclusions have been carried into this spec)

## Intent and why

Two small but valuable features, both built on the existing foundation:

1. **Proactive WeChat result push**: the delivery layer of the WeChat channel (binding, Outbox, deduplication) has long been ready; the only missing piece is the tool entry point on the model side. When the user says explicitly in a task "send it to me on WeChat when you're done", the model can push the result proactively to the bound owner's WeChat.
2. **Opt-in unlock for local tasks**: unlock authorization is currently only available to tasks from scheduled/WeChat sources; local (started from the UI) tasks have no authorization path. About 70% of the similar work in the fork (the relock obligation, the guard notification, interaction counting) we merged into main just today in a better form (TaskRelock with the WAIT_IDLE grace period); what really needs adding is only ~90 lines.

## Goals

- F1: for a task with Ui source whose opening task text carries an explicit "发我微信" (send it to me on WeChat) intent, the model can use `wechat_send_owner(text)` to push text to the private chat of the currently bound owner; when the conditions are not met, the tool does not appear among the offered tools at all.
- F2: Settings gets a "Run tasks while locked" toggle that is off by default and independent of the existing "Allow remote wake and unlock" toggle; once it is on, Ui/trigger tasks can wake and unlock the screen with the locally encrypted credential.
- All new strings in 11 languages; the prompt golden files regenerated to match.

## Non-goals

- The model does not choose the recipient (the delivery target is always the private chat of the currently bound owner).
- No image/file push (the fork also only has text).
- No change to the existing semantics of the remote unlock toggle; the two toggles do not affect each other.
- No automatic retry after an unlock failure (credential safety: stop on failure and hand over to the user).

## Anti-goals

- Any form of persisting the credential to disk in plaintext, displaying it, or re-injecting it in a retry after a failure.
- A push tool that appears without an explicit intent (to stop the model from deciding on its own to send things out).
- Duplicate delivery (dedup by digest; never resend automatically when the delivery result is uncertain).
- Reinventing the TaskRelock/relock system merged just today: it must be reused.

## Constraints

- Generic AOSP; no brand-specific cases; no traces of the external project in code/comments/docs.
- Tool descriptions go in `core/src/main/resources/prompts/tools/`; golden files regenerated with `-PupdateSnapshots` (including `*PromptLayoutTest*`).
- Every new string complete in 11 languages.

## Design

### F1 Proactive WeChat result push

- **New tool `wechat_send_owner(text)`** (new core file WechatOwnerCapability.kt, later generalized to `ChannelOwnerCapability.kt` + `prompts/tools/wechat_send_owner.md`): Risk.Write; the tool description states clearly "delivery succeeded = received on the WeChat side, not necessarily read; the same text is not sent twice in the same run".
- **Existence gating (rather than a runtime check)**: the tool is offered only when ① the task source is Ui (excluding scheduled/subtask/WeChat sources) and ② the opening task text passes the "explicit owner-directed send" gate. The gate: the fork's version only has Chinese patterns (an English task can never match, which means it is broken for non-Chinese users) and its length window drops long sentences; **our version has at least bilingual Chinese and English patterns, with no length truncation** (my decision, fixing a fork defect).
- **Sending side** (new app file WechatOwnerSender.kt, later generalized to `ChannelOwnerSender.kt`): revalidate the binding at send time (enabled + account + owner context token + an existing private chat thread); if the binding changes mid-run → unavailable, reported truthfully. Outbox digest dedup guarantees idempotency; add a TOCTOU `accepts` recheck before sending (main already has it on the image path but not on the text path; added along the way).
- **Change points**: `AgentTool`/`TaskTools` registration, `WechatStore` (boundOwnerPeer lookup), `WechatChannel`, `TaskRun` (offer gate), `ChatViewModel` (facts passed to the task), `strings_tools.xml` ×11.
- Size: ~200 lines of new code + ~160 lines of tests.

### F2 Opt-in unlock for local tasks

- **Configuration path**: `DeviceAccessConfig/DeviceAccessStore` gets `localEnabled` (default false), independent of the remote toggle, neither one pulling the other along; `DeviceAccess.unlockLocal` uses the same encrypted credential store (revision check, never displayed).
- **Authorization decision**: `taskUnlockAuthorization` gets a Ui branch: Ui/trigger tasks get wake-and-unlock authorization when the toggle is on; trigger tasks need only one of the two toggles (the UI text must explain how the two toggles relate).
- **Guards (all reusing the system merged today)**: before unlocking, the accessibility service must be running and the guard notification must be postable (so the relock obligation can hold; otherwise refuse to unlock); permissions are rechecked before every step, and a revocation mid-run aborts before the credential is entered; `beginLocalAttempt` persists a "blocked" marker before the credential is entered, so there is never an automatic retry after a failure/cancellation/crash; only an unlock we performed carries a relock obligation (if the user had not locked the phone in the first place, the guard is removed immediately and no false alarm is raised; the fork has a false-positive defect here, our `clearUnlockGuardIfSafe` behaviour is correct, keep it); relock waits until all tasks have ended, and if the user touches the main screen it yields and waits for idle (the fork raises an alert at the first touch; our WAIT_IDLE is strictly better, keep it).
- **Settings UI**: a separate toggle + explanatory text; guidance strings for failure/interruption (5 keys ×11 languages; the relock strings already exist).
- **Behaviour change (to be mentioned in the release notes)**: once Ui tasks have an authorization path, an unlock failure changes from "task failed" to "wait for the user to unlock manually" (through recoverUnlockFailure).
- Size: ~90 lines changed + ~120 lines of tests.

## Verification

- JVM: `:core:test :app:testDebugUnitTest` all green (including new tests: gate positive and negative cases in Chinese and English, existence of the Ui gating, dedup not sending twice, the localEnabled authorization matrix, unlock failure handed over to the user).
- Golden files: regenerate `*PromptSurface*` + `*PromptLayoutTest*`.
- Real device (needs the user present): ① "把 XX 结果发我微信" (send me the XX result on WeChat) end to end; ② toggle on → a local task on the lock screen wakes the screen and runs automatically → relocks automatically at the end; ③ toggle off → a local task does not unlock. Real-device results will be filled back into this document.

## Risks and mitigations

| Risk | Mitigation |
|---|---|
| The model abuses push to pester the owner | Existence gating (without an explicit intent the tool does not exist) + a fixed target that cannot be chosen + dedup |
| Credential leak/retry injection | Persist the blocked marker before input, stop on failure; reuse the existing encrypted store, no new path added |
| Explicit intent in languages other than Chinese and English is missed | The gate's pattern table is extensible; a miss = the tool does not appear (the conservative direction, never opened by mistake) |
| Confusion between the semantics of the two toggles | The settings page text states the relationship; trigger tasks need only one of them |

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
