# fix-ja-step-reason-hidden evidence

Date: 2026-11-21 · Branch: `fix/ja-step-reason-hidden` (based on main 7101e997, v0.1.50)

## Locating the defect (code reading + character range facts)

- Introducing commit: f010acab (#765, released in v0.1.50).
- The original `shouldHideRawReason` in `ChatViewModel.kt`: under a non-Chinese UI, the reason is hidden as soon as `reason.any { it in '\u4e00'..'\u9fa5' }` holds.
- `languageDirective("ja")` (introduced in the same commit) requires the model to write all reasons in Japanese; written Japanese always mixes in Han characters ("検索"/"設定"/"連絡先"..., all within U+4E00–9FA5), and kana (U+3040–30FF) is the only reliable character-level signal to tell Japanese from Chinese.
- Conclusion: under a Japanese UI, reasons the model writes as instructed are almost always hidden, and `StepRow.text` (both entry points: the step row and the collapsed-state summary) degrades to the localized title.

## Behavior matrix (before fix -> after fix)

| UI | Reason | Before fix | After fix |
|---|---|---|---|
| ja | Japanese (kanji + kana) | Hidden | Shown |
| en and other non-Chinese | Chinese | Hidden | Hidden (unchanged) |
| en and other non-Chinese | Japanese | Hidden | Shown (a rare rule-breaking scenario; showing it loses less information) |
| zh Simplified/Traditional | Any | Shown | Shown (unchanged) |
| Non-Chinese | Pure Han characters, no kana ("設定確認") | Hidden | Hidden (cannot be told apart from Chinese; kept as is, stated plainly) |

## Test verification

Added/changed: `app/src/test/java/com/wangzan101/mika/ui/StepRowLanguageTest.kt`
- `testShouldKeepJapaneseReasonInNonChineseLocale`: under a non-Chinese UI, "検索ボタンをタップして連絡先を探す" and "「微信」アプリを開く" are not hidden; under a Chinese UI, Japanese is shown as usual.
- `testShouldHideKanjiOnlyReasonInNonChineseLocale`: "設定確認" is still hidden (the remaining limitation).
- `testStepRowTextShowsJapaneseReasonUnderJapaneseUi`: with ui_locale=ja, `StepRow.text` returns the Japanese reason directly (end-to-end assertion).

**Counterfactual verification** (guarding against tests that pass vacuously): after temporarily flipping the check back to the old `reason.any { it in '\u4e00'..'\u9fa5' }`,
`StepRowLanguageTest > testShouldKeepJapaneseReasonInNonChineseLocale FAILED`,
`StepRowLanguageTest > testStepRowTextShowsJapaneseReasonUnderJapaneseUi FAILED` (BUILD FAILED in 8s);
after restoring the fixed version, the same class was all green (BUILD SUCCESSFUL in 6s). The temporary change was applied and reverted with exact string replacement, not git checkout, and a `git diff` afterwards confirmed that only the real changes remained (4 lines of implementation + 34 lines of tests).

## Full local tests

- `./gradlew :core:test :core:cliTest :app:testDebugUnitTest` -> BUILD SUCCESSFUL (5m; cli 89 tests OK)
- `python3 -m unittest discover -s tools/i18n` → 12 tests OK
- `python3 tools/i18n/translations.py check` → 3699 resources across 12 UI languages passed
- relayTest (Go) was not run locally: the change only touches the app-side display check and does not touch core/relay code; left to CI to re-check.

## Not done (stated plainly)

- No real-device walkthrough: it would need an end-to-end task with a Japanese UI and a real model writing reasons in Japanese, which is costly and depends on model behavior; the check logic is covered by unit tests that inject a ui_locale stub (including the counterfactual).

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
