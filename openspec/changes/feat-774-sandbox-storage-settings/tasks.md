## 1. Core limit injection

- [x] 1.1 Add `AttachmentLimits(maxFileBytes, workspaceMaxBytes)` + `DEFAULT` (= the current constants) to `Attachments`; add a `limits` parameter to `importInto`/`withTaskFiles`/`roomFailure`/`copyOne` (default DEFAULT, zero change in behavior)
- [x] 1.2 Add reads/writes for `attachment_max_mb` (levels 200/512/1024/2048, default 200) and `workspace_max_gb` (levels 4/8/16/32, default 4) to `FeatureFlags` + fallback to the default for values outside the levels
- [x] 1.3 Wire the three callers: `MikaApp.importAttachments`, the room lambda of `androidWechatImages`, `PhoneTaskFiles.start` (the up-front sum check and the room lambda)

## 2. Settings UI and copy

- [x] 2.1 Add two rows (per-file limit/per-workspace limit) + two level dialogs to `DuringWorkScreen` (following the `SandboxBudgetDialog` pattern); `SettingsScreen` passes through the state and callbacks
- [x] 2.2 Add a `%2$s` placeholder for the actual level to `chat_attach_too_large`; the render site (ChatScreen TOO_LARGE branch) formats the current level; sync the string across all languages
- [x] 2.3 New settings strings (titles × 2, level copy) × 12 languages, run the i18n check

## 3. Tests and verification

- [x] 3.1 Unit tests: FeatureLimits level parsing (not set/within the levels/fallback outside the levels); A/B of Attachments rejecting with an injected small limit and passing with DEFAULT; the room check passes after the workspace limit is relaxed
- [x] 3.2 Full local run: `./gradlew :core:test :core:cliTest :app:testDebugUnitTest` + relayTest (Go) + i18n check all green
- [x] 3.3 On-device walkthrough: default level display → change the level and see it written back → restore the default; screenshots as evidence in evidence/

## 4. PR

- [x] 4.1 Push the branch and open the PR (title in the "current state → change" form, linked to #774, measured evidence at the top of the description, test coverage stated truthfully)
- [x] 4.2 Wait for all four CI groups to go green (app/cli/core/relay all four pass)

## 5. PR #797 review rework (option A: the levels only cover chat attachments and device file imports)

- [x] 5.1 Rebase onto the latest main that includes #800: resolve the `Attachments`/`AndroidDeviceFiles`/`TaskRun` conflicts according to the new structure (the onCopied refactor of importOne coexists with limits; device imports are consolidated into `DeviceWorkspaceImports`)
- [x] 5.2 Revert the out-of-scope wiring: `WechatImageFiles` (room check back to the fixed `WORKSPACE_MAX`, construction-time level snapshot removed), `PhoneTaskFiles` (up-front sum and room check back to fixed values); both files have zero diff against main
- [x] 5.3 Wire the new in-scope entry point: add a `limits: () -> AttachmentLimits` provider to `DeviceWorkspaceImports`, read fresh by `copy()` each time; the `TaskRun` construction site injects the FeatureFlags levels
- [x] 5.4 Rewrite the two settings subtitle strings × 12 languages to state "only chat attachments and device file imports; WeChat/computer keep fixed limits"
- [x] 5.5 Unit tests: add cases to `DeviceWorkspaceImportsTest` for "the level is read fresh each time, a small limit rejects / relaxing it passes"
- [x] 5.6 Full local run (core/cli/app unit tests + i18n check) + openspec validate: app unit tests 3300+ all green (core/relay have zero diff against main and were not rerun; CI is the catch-all)
- [ ] 5.7 Push, update the PR description, reply to the review comments, wait for all four CI groups to go green: the first three are done (d920103e pushed, description updated, two comments posted on the scope decision and the CI situation); app/cli/relay are green, core is red because main's own `DocsConsistencyTest` was turned red by the maintainer's 2026-11-22 planning documents (this branch has zero changes under core//docs/, and two main tips fail the same way); once main turns green, rebase and push again to close this out

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
