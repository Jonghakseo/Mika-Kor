## ADDED Requirements

### Requirement: The per-task sandbox time limit can be set by the user

The cap on the total run time of sandbox commands in one task SHALL be chosen by the user in settings from fixed levels (30, 60, 120, 240 minutes), with a default of 30 minutes (same as the existing behavior). The setting takes effect when a task starts, and a task in progress is not affected by the change. When a value outside the levels appears in storage, it SHALL be treated as the default 30 minutes.

#### Scenario: Default matches current behavior

- **WHEN** the user has never set the sandbox time limit
- **THEN** once sandbox commands in a task add up to 30 minutes, further commands are refused, the same behavior as before the setting was introduced

#### Scenario: Raising the level takes effect from the next task

- **WHEN** task A is in progress and the user changes the limit from 30 minutes to 120 minutes
- **THEN** task A is still refused at 30 minutes; task B, started afterwards, runs with 120 minutes

#### Scenario: A stored invalid value falls back to the default

- **WHEN** the sandbox time limit in storage has been written as a value outside the levels (such as 45 or a negative number)
- **THEN** reading treats it as 30 minutes, and the settings page shows the default level

### Requirement: The exhaustion message reflects the actual limit

The message returned to the model when the sandbox time is used up SHALL state the actually configured number of minutes, and must not hard-code 30 minutes.

#### Scenario: Message at the 120-minute level

- **WHEN** in a task with a limit of 120 minutes the sandbox commands add up to 120 minutes
- **THEN** the tool returns `sandbox_budget_exhausted`, and the message says 120 minutes

### Requirement: Subtasks use the same level

The sandbox time limit of a subtask (child agent) SHALL use the same level as the main task that started it, each adding up independently, without using up the other's allowance.

#### Scenario: Subtasks add up independently

- **WHEN** the main task has used 25 minutes of sandbox time, the configured level is 60 minutes, and then a subtask is dispatched
- **THEN** that subtask adds up from 0 and is refused only at 60 minutes; the main task keeps adding up against its own 60 minutes

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
