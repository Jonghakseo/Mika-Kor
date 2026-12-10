# Proposal: percent-escaped `/workspace` link targets in output refs cannot be resolved

## Why

main `b63f358d` (output refs, not yet shipped in a release) has two gaps, both hit one after the other during a real-device walkthrough (PR #748):

1. **The main answer does not render ref cards at all**: `OutputRefs` is wired only into the steer reply (`FinishedReply`);
   the task answer (`ExchangeStatus.Done`) and the wrap-up note after a stop (`Cancelled.summary`) only draw
   `MarkdownText`, even though prompt `6e927608` explicitly tells the task sandbox "deliver result files as Markdown refs".
   The model complied, but the user sees no cards. Measured in the walkthrough: the task answer contained
   `![…](/workspace/%E6%8A%A5%E5%91%8A.png)` and `[my report.csv](/workspace/my%20report.csv)`,
   and the screen showed only inline text, with no thumbnail and no file card.
2. **Percent escapes in link targets are not decoded**: `MarkdownModel.workspaceRefs` does not percent-decode Markdown link/image targets
   (commonmark-java 0.30.1, as measured, returns `my%20file.csv` and `%E6%8A%A5%E5%91%8A.png` verbatim).
   When the model refers to a file name containing a space by CommonMark rules it must write `%20` (a bare space is invalid in a `[](...)` target),
   and when it refers to a Chinese file name by URL convention it often writes the `%E6%8A%A5` form. Even when such refs render, they are cards whose names contain
   the encoded string; opening them goes through the file gate, which looks up the literal path, cannot find the file and always shows "File does not exist"; image thumbnails are empty placeholders. Fix it while it is still unreleased.

## What Changes

- `StatusCard` (`ChatScreen`) gets `OutputRefs` wired in: the answer of `Done` and the wrap-up note (summary) of `Cancelled`
  render ref cards below `MarkdownText`, and opening goes through the existing `AttachFiles.openSent` (the way `FinishedReply`
  does it, with `conversationId` passed in as a new parameter).
- Link/image targets extracted by `MarkdownModel.workspaceRefs` first get **lenient percent-decoding** (`%HH` is decoded as UTF-8;
  invalid escapes are kept as is), and only then go into dedup and the subsequent `SandboxPaths.normalize` filtering.
- Decoding follows an existing precedent in the repository (`ProxyAddress.decodeCredential`): before `URLDecoder`, `+` is replaced with
  `%2B`, so a literal `+` in a file name must not be turned into a space; when decoding throws, the original string is kept (a file name with a literal `%` can still be
  referenced with the bare `[](<...>)` form).
- Add `MarkdownModelTest` (decoding shapes) and `WorkspaceRefTest` (the decoded path goes into `Item.path`, photo
  classification is correct); the wiring follows the maintainer's test scope for this feature (unit tests for the parsing layer + a real-device walkthrough).

## Capabilities

### New Capabilities
- `workspace-ref-parsing`: extraction of `/workspace` output refs in answers and their parsing before rendering (including percent-escape
  decoding semantics and out-of-bounds filtering).

### Modified Capabilities

(None: the feature has only just landed on main, and there is no matching spec under openspec/specs yet.)

## Impact

- `app/src/main/java/com/wangzan101/mika/ui/MarkdownModel.kt` (one place in workspaceRefs, about +10 lines)
- `app/src/test/.../MarkdownModelTest.kt`, `WorkspaceRefTest.kt` (new cases)
- Downstream `WorkspaceRef.kt`/`ChatAttachments.kt`/`AttachSources.openSent` need no change; once they receive the decoded
  path, display and opening work again.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
