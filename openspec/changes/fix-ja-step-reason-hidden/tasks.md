## 1. Implementation

- [x] 1.1 `ChatViewModel.StepRow.shouldHideRawReason`: change the check to "contains Han characters (U+4E00–U+9FA5) and contains no kana (U+3040–U+30FF)", and update the comment to state that kana is the signal that tells Japanese from Chinese
- [x] 1.2 Add scenarios to `StepRowLanguageTest`: non-Chinese UI + Japanese reason (Han characters + kana) -> not hidden; non-Chinese UI + pure Han characters with no kana -> still hidden; Chinese UI + Japanese reason -> shown

## 2. Verification

- [x] 2.1 `./gradlew :app:testDebugUnitTest` all green (including no regression in the existing StepRowLanguageTest scenarios)
- [x] 2.2 `./gradlew :core:test :core:cliTest` unaffected (a pure app-side change; run once as a safety net)
- [x] 2.3 Evidence saved to `evidence/evidence.md`: the behavior matrix before and after the check change, and a summary of the test output

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
