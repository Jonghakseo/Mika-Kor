# Make the per-task sandbox time limit an adjustable level in settings (#774)

## Why

Issue #774: when the user runs time-consuming sandbox tasks (installing dependencies, compiling, data processing), the sandbox commands in one task get only a hard-coded 30 minutes in total (`SandboxGuard.SANDBOX_BUDGET_MS`); once that is reached, further commands are refused, and the user has no way at all to raise it. Settings already has precedents of the same kind of "user-adjustable limit" (step limit per task, scheduled task duration, token budget), so it is enough to open up the sandbox time limit as levels following the same pattern.

Of the issue's three requests this change only does the "budget time" one: **sandbox space** is actually the phone's free physical storage (a minimum free threshold of 500 MB), with no software knob to adjust; the **upload size limit** is in the relay/RemoteTaskFiles link of the computer connection (200 MB), which is a different chain and not suited to being mixed into the same change.

## What Changes

- Add "Sandbox time limit per task" under Settings > Task running: levels 30 (default, same as today) / 60 / 120 / 240 minutes, a single-choice dialog, taking effect from the next task (same semantics as the step limit).
- `FeatureFlags` gets a new storage key with read/write (only values within the levels are accepted; anything else stored counts as the default 30).
- Wiring: the `toolDispatcher` of both the main task and subtasks in `TaskRun` gets the value → `SandboxCapability(budgetMs)` → `SandboxGuard(budgetMs)` (the constructor parameter already existed, it was just never set from outside).
- The exhaustion message no longer hard-codes "30 minutes" and outputs the number of minutes dynamically from the actual budget.
- New strings with translations in all languages; core/app unit tests.

## Capabilities

### New Capabilities

- `sandbox-time-budget`: the per-task cap on the total duration of sandbox commands: default value, user-adjustable levels, when it takes effect and the exhaustion behavior.

### Modified Capabilities

(No existing spec directory, not applicable.)

## Impact

- core: `SandboxGuard` (dynamic message), `SandboxCapability`/`TaskTools.toolDispatcher` (pass-through parameter, default unchanged).
- app: `FeatureFlags` (new key), `TaskRun` (two wiring points), `SettingsScreen`/`SettingsSubPages` (one settings row + level dialog), `strings_settings.xml` × all languages.
- Unchanged behavior: the default is still 30 minutes; the 10-minute cap per command (`timeoutSec` 1..600) is unchanged; treating repeated failures of the same command as a loop (sandbox_loop) is unchanged; terminals the user opens themselves are not bound by the budget.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
