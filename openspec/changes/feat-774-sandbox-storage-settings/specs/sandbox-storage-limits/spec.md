## ADDED Requirements

### Requirement: The size limit for a single uploaded file can be set by the user

The size limit for a single file the user imports into the sandbox workspace (chat attachments, device file imports) SHALL be chosen by the user in settings from fixed levels (200, 512, 1024, 2048 MiB), with a default of 200 MiB (consistent with the existing behavior). The levels SHALL only constrain the two entry points of chat attachments and device file imports (SAF-granted folders, phone helper), and each import SHALL read the current level fresh; WeChat images and files sent with a task from the computer SHALL keep fixed limits and are not affected by this setting. When storage contains a value outside the levels, it SHALL be treated as the default 200 MiB. The device free-space safety line (500 MiB) SHALL NOT be affected by this setting and always applies.

#### Scenario: The default matches the current behavior

- **WHEN** the user has never set the per-file limit and attaches a 300 MiB file to the chat
- **THEN** the file is rejected from import, with the same failure reason and message as before the setting was introduced

#### Scenario: A larger file is accepted after raising the level

- **WHEN** the user raises the per-file limit to the 1024 MiB level and then attaches the same 300 MiB file to the chat
- **THEN** the file is imported into the workspace inbox/ successfully

#### Scenario: An invalid stored value falls back to the default

- **WHEN** the per-file limit in storage has been written as a value outside the levels (such as 300)
- **THEN** it is read as 200 MiB, and the settings page shows the default level

### Requirement: The workspace space limit can be set by the user

The space limit of a single workspace (the conversation's sandbox directory) SHALL be chosen by the user in settings from fixed levels (4, 8, 16, 32 GB), with a default of 4 GB (consistent with the existing behavior). The remaining-room checks for chat attachments and device file imports SHALL use the current level; the remaining-room checks for WeChat images and files sent with a task from the computer SHALL keep the fixed 4 GB. When storage contains a value outside the levels, it SHALL be treated as the default 4 GB.

#### Scenario: The default matches the current behavior

- **WHEN** the user has never set the workspace limit and a workspace already uses more than 4 GB
- **THEN** new files are no longer imported into that workspace, a message says the workspace has reached its limit, and the behavior is the same as before the setting was introduced

#### Scenario: Importing continues after raising the level

- **WHEN** the workspace already uses 4.2 GB and the user raises the limit to the 8 GB level
- **THEN** new files can continue to be imported into the workspace until usage exceeds 8 GB

#### Scenario: An invalid stored value falls back to the default

- **WHEN** the workspace limit in storage has been written as a value outside the levels (such as 6)
- **THEN** it is read as 4 GB, and the settings page shows the default level

### Requirement: The failure message reflects the actual limit

The failure message for a file over the per-file limit SHALL state the actually configured limit value, and SHALL NOT hardcode 200 MiB.

#### Scenario: Entry points out of scope are not affected by the levels

- **WHEN** after the per-file limit is raised to the 1024 MiB level, the user sends a 201 MiB task attachment file from the computer
- **THEN** the computer transfer path still rejects it at the fixed 200 MiB, WeChat images are still limited by the protocol layer's fixed 10 MiB, and the behavior is the same as before the setting was introduced

#### Scenario: The message at the 512 MiB level

- **WHEN** the limit is at the 512 MiB level and the user attaches a 600 MiB file
- **THEN** the failure message for that file in chat states 512 MiB (or an equivalent readable size), not 200 MiB

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
