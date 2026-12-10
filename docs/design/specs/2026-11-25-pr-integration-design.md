# Feature-area integration design for 19 open PRs

Date: 2026-11-25
Baseline: `main` / `7ff1703f6`
Integration branch: `integration/pr-batch-2026-11-25`

## 1. Goals and principles

This work is not about stacking the diffs of 19 PRs one after another, but about organising them into feature commits that are semantically complete, architecturally consistent, and can be reviewed and rolled back independently. The final merge must satisfy all of the following:

- Functionally complete: the normal path, failure paths, lifecycle, persistence, compatibility and recovery form a closed loop.
- Clear architecture: follow the layering and directories of the current main; do not bring back old package names, old entry points or architecture that has been superseded.
- Extensible: where two or more PRs meet, establish explicit interfaces and policies; do not let special logic for one provider, OS version or screen spread into a global assumption.
- Verifiable: write tests that reproduce the problem first, then implement; run the relevant tests for each group, and finally run the full CI and the necessary device acceptance.
- Rollback-friendly: keep independent commits per feature area; do not squash 19 features into one giant commit that cannot be split.
- Generic Android: standard APIs are the main path, adaptation is based on detecting public capabilities, and no brand-specific private implementations are introduced.

Out of scope for this round: #847, #846, #836, #818, #722, #677, #308, #294, #277; no refactoring of unrelated modules; no building a large framework just for "architectural elegance".

## 2. Integration approach

### Chosen approach: feature-area integration branch

Create an isolated worktree and integration branch from the latest main. Each feature area goes through "semantic design → regression tests → complete implementation → related tests → independent code review" and is then committed to the integration branch. After all features are done, run the full verification, then merge into main through a single merge commit that keeps the feature commits.

Do not modify contributors' forks directly, and do not click Merge on the original PRs one by one. The original PRs stay as they are until the integrated version is merged; after the merge, each one is annotated with its corresponding feature commit and closed as integrated. Each feature commit uses `Co-authored-by` to keep the attribution of the original authors whose code was actually absorbed.

### Approaches not chosen

- Fix and merge PR by PR: the same meeting points get rebased again and again, and temporary compromises easily get carried into main.
- Squash everything into one commit: the boundaries for review, attribution and rollback are too poor.
- Merge first, refactor later: the intermediate versions would be in a known-defective state, which goes against the goal of this round.

## 3. Overall dependencies and commit boundaries

The order is as follows; small groups without dependencies can be investigated and have tests prepared in parallel, but commits enter the integration branch in this order:

1. #826: title and stop summary language.
2. #297: HTML conversation export.
3. #306: per-conversation override of the main model/group.
4. #827, #830, #854: settings and general buttons / recent tasks / search, kept as three separate feature commits.
5. #859: capsule edge wake-up.
6. #829, #849: system TTS engine and voice, then extend OpenAI-compatible speech and self-hosted ASR.
7. #856, #852, #853: screen lock credential, screen-off execution, plan UI.
8. #806: Light per-call tool calling. (#808 was closed on 2026-11-27; no periodic compaction and no fixed input cap, see §4.8.)
9. #804: complete pause/resume lifecycle.
10. #803, #811: background call standby, then dialing and history interactions.
11. #327: Feishu multi-window channel.
12. #266: ADB reconnection and read-only screen reading; whether to keep two commits is decided by the actual coupling.

#306 comes before #806 to avoid reworking model routing and conversation overrides on the old structure; #856 comes before #852/#853 to ensure there is only one set of semantics for lock screen classification; #829 comes before #849 to ensure that voice configuration and voice selection are based on the same catalog model.

## 4. Design per feature area

### 4.1 Title and stop summary (#826)

- The language is passed into core as an explicit parameter from the app's locale; the device's default language is not passed off as the user's language.
- The compatibility path for `null`/`system` is clearly defined; a fake language tag must not be constructed from a sample piece of text.
- Title length is handled per writing system, keeping the existing cleanup, timeout and fallback.
- Localisation of the stop summary header is concentrated in one function, covering full-width punctuation, existing translations and Chinese staying unchanged.
- Acceptance: language instruction, fallback, empty title, mixed scripts, tests for each supported language, and the prompt golden file.

### 4.2 HTML export (#297)

- Port only the genuine P2 increment, wired into the current Export registry, snapshots and asset pipeline.
- The HTML backend keeps escaping by default, a URL scheme allowlist and a strict CSP; the WebView by default disables JS, file/content access and DOM storage.
- Preview navigation, the AssetLoader root directory, and cleanup on cancel and destroy are handled in one place; the old P1 is not copied.
- Acceptance: malicious Markdown/URLs/file names, attachments, cancel, destroy, the selected snapshot, and all current languages.

### 4.3 Conversation-level model override (#306)

- Conversation settings storage is the single persisted source of conversation overrides; absence means following the global setting.
- `TaskEnvironment` produces an immutable snapshot when a run starts; changes during a run only affect the next task.
- A branched conversation copies the source conversation's override snapshot when it is created and does not follow the source conversation afterwards; scheduled and channel tasks read the current override of the conversation they belong to each time they start.
- SameAsMain for Light/Vision points to the main model actually in effect for that conversation, rather than bypassing the conversation override and going back to the global main model; when the override is deleted or becomes invalid, it falls back to the global setting.
- Acceptance: new conversation, switching during a run, reopening, branching, scheduled, override deletion, and the model chip.

### 4.4 Settings and buttons (#827, #830, #854)

- #827 prefers local layout changes to fix the capsule and card button issues; where the global button component really has to change, keep its existing default visual contract, and enable long-text support through an explicit parameter.
- #830 uses the public `ActivityManager.AppTask.setExcludeFromRecents`; the settings write, the system call and the UI state must agree, and a failure must not silently show as success. Reapply on launch and on resume.
- #854: search entries are a stable data model, with matching, ranking, highlighting and navigation kept separate; only pages that can really be opened are registered, and when a capability is unavailable the existing visibility rules apply.
- The three features stay as independent commits; search, recent tasks and capsule styling are not mixed into one "settings improvements".
- Acceptance: Vietnamese and all languages, long text, large fonts, small screens, deep navigation, scroll position on return, hiding/restoring in recent tasks.

### 4.5 Capsule wake-up (#859)

- The capsule's appearance identity includes the run identity, instead of only comparing visual fields such as Running/Failed.
- Before and after screen-off, when the service instance is replaced, and when task A ends and task B starts, the collapsed/expanded state is decided by the same state machine.
- Test cleanup and preference restoration do not affect each other, and a shell cleanup failure must not pollute subsequent tests.
- Acceptance: different runs with the same appearance, auto-hide at the edge, wake-up, service rebuild, and opacity restoration.

### 4.6 Speech engines, voices and endpoints (#829, #849)

- Engine package names, voice names, recognition languages and model IDs are different types; one global string is not used to imply several kinds of state.
- System TTS engine selection is injected through the existing Voice catalog/adapter; engine enumeration and voice queries have timeouts, release, and fallback to the default engine.
- The result of setting a voice must be checked; model switching and clearing the voice run in transactional order: the corresponding voice may only be changed after the model switch succeeds, and on failure the old model and old voice are kept.
- OpenAI-compatible endpoints support http/https, an explicit base path and non-default ports; default ports are normalised in comparisons and in IDs. query, fragment and userinfo are always rejected, without guessing their meaning. Configurations already saved legitimately keep their original ID and credentials mapping; invalid configurations that must be corrected use an explicit, testable migration, and the key is never silently pointed at another endpoint.
- STT/TTS/Realtime each save their own model and voice configuration, and adapters read them according to capability; Realtime limits do not spread to regular TTS.
- New providers still go through the project's mainstream trust review; this group mainly extends existing protocols and does not introduce third-party aggregator platforms.
- Acceptance: engine failure, voice failure, model switch write failure, HTTP on the local network, addresses with a path/port, key reading, recognition language, resource release, and on-device synthesis.

### 4.7 Lock screen, screen-off execution and plans (#856, #852, #853)

- Credential recognition stays a pure function with conservative classification: PIN, password, SIM PIN and pattern are kept apart; a resource ID is only one piece of evidence, and "there is a numeric keypad next to it" does not override a declared text password type.
- `TaskGate` clearly distinguishes the lock screen policy for phone versus web/sandbox: web/sandbox tasks can start and continue while the screen is locked/off; phone tasks must first satisfy the unlock policy, otherwise they wait for the user, and never operate blindly behind the lock screen.
- A non-secure lock screen is woken/dismissed only when the user has authorised unattended unlocking; PIN/password requires a valid credential and the corresponding authorisation, and after bounded retries on failure it waits for the user; pattern, SIM PIN and credential screens that cannot be classified are always handed back to the user, with no automatic attempts.
- CPU wake-ups use owned leases: tasks, background workflows and alarm dispatch each hold their own, and they are released once all have ended; a retained web page must not unintentionally extend a task's CPU lease.
- Late binding of the accessibility service and wake/dismiss retries use one unified bounded wait, rather than ad-hoc delays piled up in various places.
- The plan editor's draft is the single source of truth: hiding a condition must not equal turning it off while still saving it; relative times use the now at the moment of the tap; 12/24-hour format, time zones and crossing the year use the same formatting policy.
- The credential Dialog's own window must set the secure flag; a toggle failure must be visible; a new plan's chat can still be opened before it has been materialised.
- Acceptance: PIN/password/SIM, web/phone on the lock screen, Doze, process recreation, wake lock release, screenshot protection for credentials, hidden conditions, relative times, crossing the year and time zones, and real instrumentation.

### 4.8 Light tool calling (#806); no periodic compaction and no fixed input cap (#808 closed)

- Forced tool calling and the output cap are per-call options, not set on the whole Light client; plain-text Light calls are not affected.
- Providers explicitly declare their forced-tool/max-token capabilities and how they degrade when unsupported; the 400/422 fallback does not swallow real errors.
- Retries merge the usage of both attempts; the `task_progress` pseudo-call is verified separately from the first real action; privileged / final summary / steer review routing stays consistent.
- Decided on 2026-11-27: we do not do #808's periodic compaction every 15 steps, nor add a unified 100k input cap; #808 has been closed. Reason: periodically rewriting history changes the request prefix and invalidates the provider's prompt cache; Mika keeps the request prefix append-only and only compacts by size when close to the context window, and this behaviour does not change. The existing per-round folding (`compactionEveryRounds`) and size-triggered compaction stay as they are.
- Each real request recomputes the prompt transforms that need to change; overflow retries and regular retries do not share stale state.
- Acceptance: all providers, unsupported forced tools, plain-text Light, retry usage, and the combination with #306.

### 4.9 Pause and resume (#804)

- The persisted paused state is the single authoritative state, and the current engine state is only a projection; Shizuku, the watchdog, repair, pairing and notifications all read the same policy.
- Every asynchronous handover point rechecks paused, including connections that have passed the startup guard but have not yet delivered the Binder.
- Pause covers running tasks, the helper, the accessibility service, Wireless debugging and automatic recovery; resume keeps the pairing material, and pausing never turns into unbinding.
- When paused, side-effecting tasks that are running or queued are cancelled; new scheduled triggers are recorded as not run because of the pause and are not run late after resuming. New channel messages get an explicit paused status back, and no hidden queue is formed that would run automatically after resuming. Resuming only reopens new work from then on.
- UI copy only promises the capabilities that are actually paused, and does not describe the lifecycle pause as bank-grade security isolation.
- Acceptance: pausing while connecting, late handoff, switching transport, process restart, recovery of the accessibility service and Wireless debugging.
- On the computer side (CLI / MCP / HTTP), requests that would act on the phone all go through `PauseFlag.refuseRemote()` and return `UNAVAILABLE` with the pause explanation; the chat screen and the floating capsule (including the front desk model) block at the point of sending and show a notice.
- TODO: the desktop companion apps (`companions/`) are currently read-only (`CompanionApi` only has GET), so there is no write entry point to block; when a write entry point is added later, it must go through `refuseRemote()` so that the desktop side also receives the same pause explanation instead of failing silently.

### 4.10 Calls (#803, #811)

- Background standby uses the public JobScheduler/notification/permission mechanisms. The user's enabled state is kept across reboots and temporary loss of permissions, and can automatically re-arm when the permission comes back; an explicit stop cancels later automatic recovery until the user enables it again. A full quit follows the existing quit semantics and does not secretly come back to life.
- Notification routing only opens the existing settings page; no second background state machine is built.
- Dial pad cursor/selection, delete, undoing clear, and history filtering are UI state logic and do not change the boundaries for SIM, outgoing call review, and outgoing calls from the lock screen.
- Acceptance: Doze, reboot, permission changes, explicit stop, real dialing, backspace with a selection, undoing clear, and filter reset.

### 4.11 Feishu multi-window (#327)

- Reuse the current `Channel`, Outbox, RunInbox, TaskCenter and persisted deduplication; no second executor is built.
- Window selection is only routing information; replies, additions and cancels all cross-check the owner, the window and the run ID together, and an expired nonce does not act on a new task.
- Other sources such as local or scheduled are read-only; only windows created by Feishu can be controlled from Feishu; payment and takeover still go back to the phone.
- Migration of old bindings keeps the original channel ownership: a conversation originally created by Feishu migrates into one Feishu-owned default window and keeps its selection; conversations from local or other sources are read-only and do not gain Feishu control because of the binding migration. After the default window is deleted, old buttons and controls are always rejected, and the user must explicitly create or select a window.
- Old binding migration, plaintext in cards, the private chat restriction, and not resending when the result is uncertain all stay explicit.
- Acceptance: multiple windows in parallel/queued, expired buttons, deleting a window, the owner boundary, network switching, lock screen, reboot, and real card callbacks.

### 4.12 ADB reconnection and read-only screen reading (#266)

- The ADB server port, the bounded scan after a stale endpoint, and candidate verification stay in the current `core/src/main/kotlin/com/wangzan101/mika/core/device/adb/`; the old package is not brought back.
- Read-only screen reading uses the shell UID and the public capabilities of UiAutomation, masks passwords, limits nodes and depth, and does not suppress the accessibility service.
- The two capabilities are kept as one commit only if sharing the connection lifecycle is really necessary; otherwise they are committed separately.
- Acceptance: non-default server, bounded scan after rejection, USB unplug/replug, virtual display display id, no password leaks, and continuous telemetry.

## 5. Test and review gates

Before each feature commit:

1. Reproduce the original PR's problem with a regression test; first confirm that the test fails on the old implementation.
2. Run the affected core/app/CLI/relay tests, resource checks and compilation.
3. Do an independent code review, checking correctness, architecture, project rules and unrelated changes; fix the problems found, then review again.
4. Update the corresponding architecture/user documentation, and do not keep outdated dependency descriptions.

Before the final merge:

- Run full local verification equivalent to GitHub CI.
- Device tests that can be automated must actually be executed, not just compiled; real device/external service acceptance that cannot be executed must be explicitly listed as unverified and cannot be claimed as done.
- When there is no acceptance evidence for the real paths of lock screen, voice, pause, calls, Feishu and ADB, do not merge directly into main.
- Finally review the complete commit sequence and the cumulative diff, confirming there are no generated artifacts, keys, rollbacks to old directories or unrelated formatting sneaked in.

## 6. Current verification resources and limits

- One connectable Android device has been detected and can be used for test build acceptance; for actual installs and cases that change system settings, explain the impact first, use test data, and do not read or use real credentials.
- This machine currently has no `go`, so the relay build and tests can't be run for now; the tool must be installed and they must pass before merging, and until then they are not recorded as passed.
- Usable credentials for real model services, third-party TTS, SIM/calls and a Feishu test tenant have not been confirmed yet. The parts that can be done with local fake services and instrumentation are done first; real external paths without evidence are explicitly kept as unverified, and no acceptance conclusions are fabricated.

## 7. Merging, attribution and rollback

- Feature commits stay atomic; commit messages describe behaviour, architecture and verification, and carry `Co-authored-by` for the actual contributors.
- The final merge uses a merge commit that keeps the feature commits, not a full squash.
- Only after the merge are the 19 original PRs closed, with comments pointing to the corresponding feature commits; they are not closed midway through the integration.
- When any feature needs to be rolled back, prefer reverting the corresponding feature commit, to avoid affecting the other capabilities in the same batch.
- If main moves forward during the integration, periodically rebase the integration branch and rerun the affected tests; conflicts are not resolved by force-overwriting main.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
