# Acceptance record for the scoped integration of five PRs

Date: 2026-11-25
Scope: `integration/pr-batch-2026-11-25`, design in `docs/design/specs/2026-11-25-pr-integration-design.md`.
Conclusion: acceptance passed within the defined scope.

## Scope and commits

This round only integrates #826, #297, #306, #827 and #830. The user has stopped the other 14 PRs; those PRs are not implemented and are outside the scope of this acceptance.

The design commits are `dc8319c62` and `2af96c9f4`. The feature commits after the rebase are:

| PR | Feature commit | Acceptance scope |
|---|---|---|
| #826 | `195f956fe` | Language of titles and stop summaries |
| #297 | `ba97697ec` | Safe HTML conversation export and preview |
| #306 | `71841c351` | Per-conversation main model override saved, and immutable run snapshot |
| #827 | `7ecb80646` | Multi-line display of card actions |
| #830 | `9b5c17022` | Recent tasks exclusion sync |

Each feature is kept as one atomic commit with the required contributor attribution; #297 keeps the attribution of two contributors.

## Full CI

The following checks were all actually run on the final folded commit sequence and passed:

- core: 4414 tests, 0 failures, 0 errors, 5 skipped.
- app: 3824 tests, 0 failures, 0 errors, 0 skipped.
- The debug APK build and androidTest compilation pass.
- CLI: 90 Python tests, plus the contract/integration checks, pass.
- relay: the Go and Kotlin integration tests pass.
- Translation tooling: 12 tests pass.
- Resource check: 4396 resources across 13 UI languages pass.
- Log tooling: 7 tests pass.

## Device acceptance

All 63 targeted feature tests were actually run on one selected Android 14 test phone, with 63 passed, 0 failed, 0 skipped, covering:

- HTML export preview.
- Model selection labels.
- Real TaskRun execution.
- Multi-line actions, the card and capsule UI.
- Recent tasks exclusion.

## Review conclusions

The independent review of each task passed; the fix rounds of #306 and #830 both passed a scoped re-review. The trailing whitespace in the design document, which the final full-branch review found first, was removed and passed the diff whitespace check. The four #306 Important issues added afterwards by the correction review (the NoModel judgment for the conversation override, binding the pending-save selection of a shared draft, the retry identity after the first Desk send is rejected, and Provider ownership for the configuration a conversation references) were all fixed with fail-first regression tests, and a targeted re-review confirmed that all four are resolved with no new Critical/Important regressions. These production fixes were folded back into #306's single atomic commit, and the final complete code tree matches the code tree at the time of the clean re-review.

The centering of the shared capsule TextLink affects slightly more than the footer; this is an accepted MINOR finding and is not changed in this round.

## Verification boundary

This record does not claim that acceptance against real model providers has been done, nor that the complete device instrumentation test suite for the whole app has been run. The existing AGP/compileSdk and Kotlin warnings remain non-blocking, pre-existing issues.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
