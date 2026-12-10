## ADDED Requirements

### Requirement: The task step card does not lose intermediate status lines

The task step card on the voice call screen (`VoiceCallFeed`) MUST take from a task snapshot (`DeskTaskView`) **every newly
appearing** status line and put it into the matching card: when a single snapshot carries several new status lines, all of these lines MUST become steps (order
preserved); lines that have scrolled out of the snapshot's recent rolling window MUST be filled in from the full-run `steps` history the snapshot carries, that is, no matter
how many intermediate snapshots the collector conflated away, the steps on the card MUST match the front desk ledger. A snapshot that brings no new line MUST NOT
produce a new step; progress a task already carries when it first appears on a card MUST become steps on the card directly.

#### Scenario: The collector conflates away intermediate snapshots and the window scrolls out intermediate steps
- **WHEN** a task produces several progress updates in a row, more than the recent window capacity (3 lines) appear between two `desk.active` collections,
  and intermediate steps have already scrolled out of the recent window
- **THEN** the next collected snapshot uses the full-run `steps` to fill all steps that scrolled out of the window into the card, without losing a single step

#### Scenario: A task already carries progress when it first appears on a card
- **WHEN** the task is already in progress when the call starts (the snapshot's full-run `steps` already has several steps), and the task appears on a card for the first time
- **THEN** the card opens with the snapshot's full-run steps, not just the last few lines

#### Scenario: Several new status lines in a single snapshot
- **WHEN** a snapshot's `recent`/`line` carries several new status lines (a snapshot after StateFlow conflation)
- **THEN** all of these lines become steps, order preserved

#### Scenario: A snapshot with no new lines produces no steps
- **WHEN** the status lines a snapshot carries contain no new line compared with the steps already on the card (a duplicate notification)
- **THEN** the content of the step card does not change

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
