# design: adjustable sandbox storage limits (#774 follow-up)

## Context

PR #780 already turned the cumulative duration of sandbox commands into a level picker (single choice) on the "Task running" page, following this pattern:
new FeatureFlags key (only accepts values within the levels; values outside them fall back to the default) → call sites read the flags and pass them through →
level dialog on the settings page (`SandboxBudgetDialog` pattern) → new strings × 12 languages.
This change applies the same rework to the two hardcoded limits that remain from #774:

- 200 MiB per file: `Attachments.MAX_BYTES`, checked in `copyOne` as it accumulates chunk by chunk;
- 4 GB per workspace: `Attachments.WORKSPACE_MAX`, compared in `roomFailure` (chat attachments) and in the
  room checks of `WechatImageFiles`/`PhoneTaskFiles` themselves.

All three import paths converge on `Attachments.importInto` / `Attachments.withTaskFiles`.

## Goals / Non-Goals

**Goals**
- Both limits are adjustable by level, and the default behavior is byte-for-byte identical to the current one (not set = 200 MiB / 4 GB).
- The levels cover chat attachments and device file imports (#800's `DeviceWorkspaceImports`: SAF-granted folders + phone helper),
  and each import reads the level fresh (not a snapshot taken at construction).
- The over-limit message carries the actual level value instead of a hardcoded 200 MiB.

**Non-Goals**
- Computer transfers (the `MAX_BYTES` 200 MiB of core `RemoteTaskFiles`, the fixed workspace check of app `PhoneTaskFiles`)
  are not tied to the levels: the CLI on the computer side has no settings UI, and separate limits on the two sides would be misleading; they stay fixed and this is written into the settings copy (PR #797 review).
- WeChat images are not tied to the levels: the protocol layer's `WechatImages.MAX_BYTES` (10 MiB) applies on its own during download/validation, and holding the whole
  `ByteArray` in memory is not suited to raising the limit to hundreds of MB; the app-side room check keeps the fixed `WORKSPACE_MAX`.
- The device free-space safety line `MIN_FREE` (500 MiB, for device safety) is not touched.
- Not touched: browser upload staging `UploadStaging` (web automation domain, a different matter), the share limits
  `ShareRules.MAX_BYTES` / `SHARE_MAX_BYTES` (sandbox → user export, a foolproofing measure),
  `AttachSources.MAX_BYTES` (UI decoding cache, not a contract with the user).
- No custom numeric input, only levels (consistent with the level convention for task steps/duration/token budget).

## Decisions

1. **Inject the limits with a small value object, not loose parameters.**
   Add `data class AttachmentLimits(val maxFileBytes: Long, val workspaceMaxBytes: Long)` to `Attachments`,
   with a companion `DEFAULT` (= the current constants). `importInto`/`withTaskFiles`/`roomFailure` get a
   `limits: AttachmentLimits = AttachmentLimits.DEFAULT` parameter.
   The alternative (two loose Long parameters on each method) would have to be threaded through three layers along the `withTaskFiles` chain, which is tiring to read;
   the alternative (turning Attachments into a stateful class) touches too much. The constants themselves are kept:
   `MIN_FREE`, the tests and the existing references in WechatImageFiles/PhoneTaskFiles keep using them.

2. **Level values: per file 200/512/1024/2048 MiB, per workspace 4/8/16/32 GB.**
   Same as the duration levels: "the default is the first level, and each level doubles". Capped at 32 GB: the rootfs and all workspaces share the
   phone's user partition, and anything larger can easily eat up the system storage; per file capped at 2 GiB: anything larger should steer the user toward
   the computer connection/a file manager, as the chat attachment channel is not suited to carrying several GB.
   prefs store the number of MB (`attachment_max_mb`) and the number of GB (`workspace_max_gb`),
   and on read `takeIf { it in levels } ?: default`: the same defense as `sandboxBudgetMinutes`.

3. **The settings entry point goes on the "Task running" page (DuringWorkScreen), right next to the sandbox duration levels.**
   From the user's point of view, #774 is one group of three "sandbox limits" (time/space/per file), and duration is already on
   DuringWorkScreen; moving it elsewhere would split them up. The UI copies `SandboxBudgetDialog` (single-choice levels,
   no "No limit"). The displayed value reuses the existing size formatting of `SandboxCopy.size`.

4. **Over-limit copy: `chat_attach_too_large` gets `%2$s` (the actual level value), and the render site formats
   the current level.** The render site (the AttachmentFailureReason.TOO_LARGE
   branch in ChatScreen) already has a context, so reading FeatureFlags once and formatting is enough; the byte count is not carried in
   `AttachmentFailure` (the reason enum is mapped by ChatViewModel, and extending the model
   touches a lot). Reading the level is a single SharedPreferences getInt, rendering is infrequent, so there is no performance issue.

5. **Wiring points: two entry points, the level read fresh each time.**
   `MikaApp.importAttachments` (chat attachments) and `TaskRun`, when constructing `DeviceWorkspaceImports`, inject a
   `limits: () -> AttachmentLimits` provider, and `copy()` reads it fresh on every import and passes it to `Attachments.importOne`
   (#800 consolidated device imports into this class; SAF `fromFolder` and helper `fromHelper` share `copy`, so wiring one place covers both paths).
   The WeChat and computer paths are not wired (see Non-Goals). A settings change takes effect immediately (the next import reads the new value): storage limits have no
   consistency problem with "tasks in progress", since an import is instantaneous and per file.

## Risks / Trade-offs

- [After the level is raised, the user partition fills up] → the `MIN_FREE` 500 MiB safety line is rechecked in copyOne every 16 MiB,
  is not affected by the level, and remains the last resort.
- [A language is missed when adding the placeholder to `chat_attach_too_large`] → the parity check in `tools/i18n`
  goes red, and CI blocks it.
- [The scope is misunderstood as applying to all entry points] → the settings subtitle states "only chat attachments and device file imports; WeChat/computer keep fixed limits";
  `DeviceWorkspaceImportsTest` asserts that the provider is read fresh each time (changing the level on the same instance takes effect, guarding against a regression to a construction-time snapshot).

## Migration Plan

Only new prefs keys, default value = current behavior, no migration needed; rollback = delete the settings rows (leftover keys in prefs are read by nobody).

## Open Questions

None: the level set and the entry point location follow the pattern from #780 that the maintainers already accepted.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
