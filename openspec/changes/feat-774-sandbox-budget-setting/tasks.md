## 1. core: guard and pass-through

- [x] 1.1 `SandboxGuard.exhausted()` outputs the number of minutes in its message dynamically from `budgetMs`; add `SandboxGuardTest`: under the default/custom budget, no refusal before it is used up and refusal once it is (error code, usedMs, message containing the actual minutes), and `capTimeout` squeezes into the remaining time while leaving valid requests untouched
- [x] 1.2 `SandboxCapability` gets a `budgetMs: Long = SANDBOX_BUDGET_MS` constructor parameter used in `guard()`; `TaskTools.toolDispatcher` gets a `sandboxBudgetMs` parameter passed through (default unchanged, zero changes for other callers)
- [x] 1.3 `./gradlew :core:test` all green

## 2. app: storage and wiring

- [x] 2.1 `FeatureFlags` gets `sandboxBudgetMinutes()`/`setSandboxBudgetMinutes()` (levels 30/60/120/240, 0/invalid = default 30); add `FeatureFlagsSandboxBudgetTest`: default, level round trip, invalid value fallback
- [x] 2.2 The two `toolDispatcher` calls in `TaskRun`, for the main task and subtasks, pass in `sandboxBudgetMs`

## 3. app: settings entry point and text

- [x] 3.1 `SettingsSubPages.DuringWorkScreen` gets a parameter, a `ListRow` (showing the current level in minutes) and a `SandboxBudgetDialog` (RadioRow levels, no "No limit"); `SettingsScreen` wires the state and callback
- [x] 3.2 `strings_settings.xml` (values + all language directories) gets `settings_sandbox_budget`, `settings_sandbox_budget_sub` and plurals `settings_sandbox_budget_minutes_n`; `python3 tools/i18n/translations.py check` passes
- [x] 3.3 `./gradlew :app:testDebugUnitTest` all green

## 4. Verification and delivery

- [x] 4.1 Full local run: `:core:test :core:cliTest :app:testDebugUnitTest` + the two i18n checks of the cli group
- [x] 4.2 Real-device smoke test: default level behavior unchanged + after setting 240, it takes effect for new tasks (evidence from logcat/run records, put in evidence/)
- [ ] 4.3 `openspec validate`; branch, commit (in Chinese), PR (linked to #774, with test results and a description of the evidence)

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
