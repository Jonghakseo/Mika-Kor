## Why

Issue #774 reported three hardcoded sandbox limits: the time budget (PR #780 already made it an adjustable level), workspace space (4 GB),
and the size of a single uploaded file (200 MiB). The last two are still hardcoded as constants in `Attachments`: chat attachments / WeChat images /
files sent with a task from the computer all run into the 200 MiB per-file and 4 GB per-workspace limits, and the user has no way at all to relax them, and can only watch
"upload failed: exceeds 200 MiB" happen. Following the same pattern as the already merged sandbox duration levels, these two storage limits are also opened up as
single-choice levels in settings.

## What Changes

- New FeatureFlags keys and reads: `attachment_max_mb` (levels 200/512/1024/2048, default 200, zero change to existing behavior) and
  `workspace_max_gb` (levels 4/8/16/32, default 4).
- The per-file limit and the per-workspace limit of `Attachments` change from object constants to injectable parameters (default value = the current constants, so existing callers and
  tests that pass nothing behave the same). The levels only cover the two device-side import entry points: chat attachments (MikaApp.importAttachments) and
  device file imports (#800's `DeviceWorkspaceImports`, both the SAF-granted folder and phone helper paths), and each import reads the level fresh;
  computer transfers (`RemoteTaskFiles`/`PhoneTaskFiles`) and the WeChat protocol layer (`WechatImages` 10 MiB) are out of scope and
  keep fixed limits (a scope decision made explicit in the PR #797 review).
- The "Task running" settings page gets two new single-choice level rows (following the SandboxBudgetDialog pattern): per-file limit and per-workspace limit.
- The failure message in chat "exceeds the 200 MiB limit" changes to carry the actual limit value (`chat_attach_too_large` gets a placeholder, and all
  translations are synced).
- The device free-space floor `MIN_FREE` (500 MiB) is a device safety line and is not opened up.

## Capabilities

### New Capabilities

- `sandbox-storage-limits`: the size limit for a single uploaded file and the workspace space limit can be adjusted by the user in settings in fixed levels,
  with defaults matching the existing 200 MiB / 4 GB; the levels only constrain the two entry points of chat attachments and device file imports, computer transfers and WeChat images
  keep fixed limits, and the settings copy states the scope.

### Modified Capabilities

(None: `sandbox-time-budget` is the capability from the previous, already merged slice, and its requirements are not touched here.)

## Impact

- `app/src/main/java/com/wangzan101/mika/cap/sandbox/Attachments.kt`: constants → injected parameters.
- `app/src/main/java/com/wangzan101/mika/settings/FeatureFlags.kt`: two new keys + level validation.
- `app/src/main/java/com/wangzan101/mika/MikaApp.kt`: the chat attachment call site is wired to FeatureFlags.
- `app/src/main/java/com/wangzan101/mika/task/DeviceWorkspaceImports.kt` (added in #800): injects a
  `limits: () -> AttachmentLimits` provider at construction, and `copy()` reads it fresh each time and passes it to `Attachments.importOne`;
  the `TaskRun.kt` construction site is wired to FeatureFlags. The WeChat/computer paths are unchanged (`WechatImageFiles.kt` and `PhoneTaskFiles.kt`
  have zero diff against main).
- `app/src/main/java/com/wangzan101/mika/settings/ui/SettingsSubPages.kt`, `SettingsScreen.kt`: settings rows + level dialogs.
- `app/src/main/res/values*/strings_chat.xml`: `chat_attach_too_large` gets a `%2$s` placeholder, synced across all languages.
- `app/src/main/res/values*/strings_settings.xml`: new strings × 12 languages.
- Unit tests: FeatureFlags level parsing, Attachments limit injection (a small limit rejects / passes after relaxing), message formatting.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
