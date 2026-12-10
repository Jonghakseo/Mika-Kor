# Make the per-task sandbox time limit an adjustable level in settings (#774)

## Context

`SandboxGuard` (core/cap/sandbox) adds up the `durationMs` of every sandbox command from the start of the task; once it exceeds `SANDBOX_BUDGET_MS = 30 分钟`, `exhausted()` returns a refusal result, and `capTimeout()` squeezes a single command's `timeoutSec` into the remaining time. The constructor already has a `budgetMs` parameter (the JVM tests use a tiny budget), but the app side never passes it, so it is always the default. Settings already has three precedents of the same kind: the step limit per task (a custom number), the scheduled task duration (fixed levels 15/30/60/120, null = no limit) and the token budget. The level dialog pattern follows "scheduled task duration" (`TriggerRunLimitDialog`: RadioRow lists the levels).

## Goals / Non-Goals

**Goals:**
- The user can pick one level out of 30/60/120/240 minutes for the per-task cap on the total duration of sandbox commands, default 30 (same as today), taking effect from the next task.
- The number of minutes in the exhaustion message matches the actual budget (no longer hard-coded 30).
- Subtasks (ChildAgent) get a budget at the same level as the main task (each adding up independently, consistent with each having an independent step budget).

**Non-Goals:**
- No "No limit" level: the duration guard is the last resort against battery drain/heat, and repeated failures of the same command have a separate `sandbox_loop` guard, so loops are not caught by the time limit.
- The `timeoutSec` check of 1..600 seconds per command is not touched.
- "Sandbox space" (physical free storage + the 500 MB threshold) and "upload size" (the relay link, 200 MB) are not touched: they are the issue's other two requests and are handled separately.
- Not added to SelfConfig (`settings_set`): similar limits such as the scheduled task duration are not exposed to the model either.

## Decisions

- **Levels 30/60/120/240, stored as minutes (Int), 0 = not set and uses the default 30.** Same style as `TRIGGER_RUN_MINUTES`: only values within the levels are accepted, and a stored invalid value counts as not set. A cap of 240 is enough to cover long jobs such as installing dependencies plus compiling, without turning the guard into a mere formality.
- **core takes `Long` milliseconds, and the app side converts.** `FeatureFlags.sandboxBudgetMinutes(): Int` serves the UI/storage; when `TaskRun` wires it up, it passes `* 60_000L` to `toolDispatcher(sandboxBudgetMs = …)` (a new parameter defaulting to `SANDBOX_BUDGET_MS`, so core unit tests and other callers need zero changes).
- **`SandboxCapability` gets a `budgetMs` constructor parameter**, `guard() = SandboxGuard(budgetMs)`; the `SANDBOX_BUDGET_MS` constant stays as the default value and the conversion base.
- **The exhaustion message becomes dynamic**: `"Sandbox commands in this task have used their ${budgetMs / 60_000} minutes. …"`, in English for the model, differing from the existing text only in the number of minutes.
- **The settings entry point goes on the "Task running" page**, right after "Time limit for scheduled tasks" (both are task duration limits), reusing `MikaIcons.Clock`, `RadioRow` and `trPlural`.

## Risks / Trade-offs

- A 240-minute foreground task drains battery/heats up: the user chooses it and bears it, and not offering an "unlimited" level is already the minimal compromise; the default level is unchanged, so existing users see zero change in behavior.
- Subtasks each having a full budget can in theory add up to 240×N of sandbox time: subtasks are orchestrated by the main task and each has a step budget, and this is already the case today (30 minutes each), so the ratio is unchanged.
- The new strings need to be synced across 11 language directories, with the `tools/i18n` check as the safety net.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
