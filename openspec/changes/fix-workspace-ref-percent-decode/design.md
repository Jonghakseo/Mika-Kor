# Design: percent-decoding the link targets of output refs

## Context

- Output ref pipeline: `MarkdownModel.workspaceRefs` (commonmark-java walks Link/Image targets) ->
  `outputRefsParsed` (`SandboxPaths.normalize` filters out-of-bounds paths) -> `AttachmentMessage.Item(path)` ->
  card name / thumbnail (`AttachImage.Sent` -> `AttachFiles.relative` + file gate) / opening
  (`AttachFiles.openSent`, same gate).
- Evidence (local JDK + commonmark-java 0.30.1, the version the project uses): for `[x](/workspace/my%20file.csv)` the
  destination is returned verbatim as `my%20file.csv`, and the bare `[](<...>)` form is returned verbatim too. The parser does not decode;
  the application layer uses whatever it gets. The current code does not decode, so encoded targets do not match the real file names.
- Precedent in the repository: `ProxyAddress.decodeCredential` uses `URLDecoder.decode(v.replace("+", "%2B"),
  "UTF-8")`; `WebUrlPolicy`/`SearchEngine` use `runCatching { URLDecoder.decode(...) }` for fault tolerance.

## Goals / Non-Goals

**Goals:**
- Refs that the model writes with escapes such as `%20` and `%E6%8A%A5`, following CommonMark/URL conventions, show the correct file name, can be opened,
  and their thumbnails load.
- A literal `+` or a literal invalid `%` sequence in a file name is not mangled.

**Non-Goals:**
- No change to the path resolution of `openSent`/thumbnails (what they receive is already the final path; no two-candidate fallback is needed).
- The edge case where a `/opt/mika/skills` ref renders but cannot be opened is not handled (a separate matter that this change does not touch).

## Decisions

1. **The decode point is where `workspaceRefs` extracts targets** (not `outputRefsParsed` or further downstream).
   Reason: it has a single caller (`WorkspaceRef.kt`), so decoding in one place gives the whole pipeline (name, classification, thumbnail, opening) the correct path
   naturally; dedup also happens after decoding, so `a%20b` and `a b` are not counted as two cards.
2. **Use `java.net.URLDecoder` with `+` pre-replaced, keeping the original string on failure**, following the `ProxyAddress` precedent:
   `runCatching { URLDecoder.decode(dest.replace("+", "%2B"), "UTF-8") }.getOrDefault(dest)`.
   - `+` must be protected: a file name can contain a literal `+`, and URLDecoder would treat it as a space.
   - On failure (an invalid `%` sequence throws IllegalArgumentException) the original string is kept: a file name that literally contains `%` (such as
     `100%.csv`) can still be referenced with the bare `[](<...>)` form instead of being dropped entirely.
3. **Decoding comes before `SandboxPaths.normalize`**: a `/` decoded from `%2F` takes part in normalization as a path separator and is still
   confined to `/workspace`, so no new out-of-bounds surface is added.
4. **The main-answer wiring is added to `StatusCard` the way `FinishedReply` does it**: the answer of `Done` and the
   wrap-up note (summary) of `Cancelled` are both "answer-like text", so below `MarkdownText` and above the action area
   (`ReplyActions`) `OutputRefs` is drawn, and opening copies `FinishedReply`'s
   `AttachFiles.openSent` + failure toast. `conversationId` is passed as a new parameter of `StatusCard` from
   `exchange()` (the value already exists there). `Failed.reason` is a failure reason, not an answer, so it is not wired;
   the streaming draft (`DraftText`) is not wired (`FinishedReply` also draws only after the reply is complete).
   Test scope follows the maintainer's precedent for this feature (7edc0747): JVM unit tests for the parsing layer + a walkthrough on a real device, no
   Compose tests for the rendering layer.

## Risks / Trade-offs

- [A file name with a literal `%20`, referenced through the bare `<>` form, is wrongly decoded to a space] -> Accepted: in a link target, `%` is
  an escape character by URI semantics (consistent with browsers); the chance of the model producing a file name with a literal `%` is far lower than the chance of it encoding spaces/Chinese by the rules.
  The edge case is recorded in the design and the tests.
- [After decoding, `Item.path` changes; will old cards already rendered in past conversations break?] -> Old cards came from rendering by the old version and were already
  affected by the same defect (they could not be opened); re-rendering after decoding instead turns them from unopenable into openable, so there is no regression surface.

## Migration Plan

A single-commit fix + unit tests; no data migration. Rolling back means reverting the one place in `workspaceRefs`.

## Open Questions

(None)

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
