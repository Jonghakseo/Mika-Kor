## 1. Fix

- [x] 1.1 `MarkdownModel.workspaceRefs`: after extracting Link/Image targets, apply lenient percent-decoding following the `ProxyAddress` precedent
  (`+` pre-replaced with `%2B`, `runCatching` keeps the original string on failure), and return the targets deduplicated after decoding
- [x] 1.2 Confirm that `WorkspaceRef.outputRefsParsed` needs no change (after decoding, the normalize filtering still guards against
  `..` and out-of-bounds paths)

## 2. Tests

- [x] 2.1 `MarkdownModelTest`: `%20`, Chinese `%E6%8A%A5`, literal `+`, invalid `%` sequences,
  the bare `<>` form unaffected, `%2F` still confined by normalize after decoding
- [x] 2.2 `WorkspaceRefTest`: the `Item.path` parsed from an encoded ref is the decoded path, photo classification is correct,
  encoded out-of-bounds refs (such as `%2E%2E`) are dropped
- [x] 2.3 Run `:app:testDebugUnitTest` with the relevant filters and the full `:core:test` to confirm there is no regression

## 3. Main-answer wiring (found in the real-device walkthrough: Done/Cancelled do not render ref cards)

- [x] 3.1 Add a `conversationId` parameter to `StatusCard` (passed in at the `exchange()` call site); for the answer of `Done`
  and the summary of `Cancelled`, draw `OutputRefs` below `MarkdownText` and above `ReplyActions`,
  and opening follows `FinishedReply`'s `openSent` + failure toast
- [x] 3.2 Reinstall the fixed build and retest on a real device: when the task answer contains `%20`/`%E6` refs, cards appear, names are decoded and they can be opened;
  take screenshots as evidence

## 4. Delivery

- [ ] 4.1 Commit (commit message in Chinese), push branch `fix/workspace-ref-percent-decode`, open a PR that links the
  background of the output refs feature, with the unit test results and an explanation of the measured commonmark 0.30.1 behavior in the body
- [ ] 4.2 Wait for all four CI groups (app/core/cli/relay) to be green; save the real-device walkthrough evidence under `evidence/` and add it to the PR

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
