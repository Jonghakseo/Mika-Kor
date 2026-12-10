## ADDED Requirements

### Requirement: Task answers render output ref cards

The final answer of a task (`Done`) and the wrap-up note after a stop (the summary of `Cancelled`) that contain `/workspace` refs
SHALL render ref cards below the answer text (photos laid out in a grid, files drawn as cards), through the same rendering entry point as the steer reply
(`FinishedReply`); opening SHALL go through the file gate to read the conversation workspace, and if the file can't be read, show that the file does not exist.

#### Scenario: A task answer with encoded refs
- **WHEN** the task's final answer contains `![图](/workspace/%E6%8A%A5%E5%91%8A.png)` and
  `[my report.csv](/workspace/my%20report.csv)`
- **THEN** a blue image thumbnail and a file card named `my report.csv` render below the answer; tapping the file card opens, through the file
  gate, `my report.csv` in the workspace

#### Scenario: The wrap-up note after a stop contains refs
- **WHEN** the wrap-up note (summary) written after the task was stopped contains `/workspace` Markdown refs
- **THEN** ref cards likewise render below the wrap-up note

### Requirement: Output refs are percent-decoded

`/workspace` link/image targets extracted from an answer SHALL be leniently decoded by URI percent escapes before rendering: valid
`%HH` sequences are decoded as UTF-8; invalid escape sequences and a literal `+` SHALL be kept as is; the decoded path SHALL still go through
out-of-bounds filtering (refs with `..` or that point outside the workspace are dropped).

#### Scenario: A space written as %20
- **WHEN** the model's reply contains `[报告](/workspace/my%20report.csv)`
- **THEN** the ref card shows the file name `my report.csv`, and opening it reads, through the file gate, the workspace's
  `my report.csv`

#### Scenario: A Chinese file name is URL-encoded
- **WHEN** the model's reply contains `![图](/workspace/%E6%8A%A5%E5%91%8A.png)`
- **THEN** the parsed ref path is `/workspace/报告.png`, and a thumbnail is rendered as a photo

#### Scenario: A literal plus sign is not treated as a space
- **WHEN** the ref target is `/workspace/a+b.png`
- **THEN** the parsed path is still `/workspace/a+b.png`

#### Scenario: An invalid percent sequence is kept as is
- **WHEN** the ref target is `/workspace/100%.csv` (`%.c` is not a valid escape)
- **THEN** the parsed path is still `/workspace/100%.csv`, and the ref is not dropped because decoding failed

#### Scenario: Out-of-bounds filtering still applies after decoding
- **WHEN** the ref target, after decoding, contains `..` or points outside the workspace
- **THEN** the ref is not rendered as a card

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
