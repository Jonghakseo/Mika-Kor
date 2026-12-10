## Why

#765 (f010acab) in v0.1.50 added two things in the same commit that cancel each other out:

1. `SystemPrompt.languageDirective("ja")` instructs the model "すべての思考、進捗メモ、ツールの理由…は日本語で" (all thinking, progress notes, tool reasons... in Japanese), so under a Japanese UI the step reason is written in Japanese as instructed;
2. `ChatViewModel.StepRow.shouldHideRawReason` (app/src/main/java/com/wangzan101/mika/chat/ui/ChatViewModel.kt:142), so that "under a non-Chinese UI it is not jarring when the model ignores the instruction and writes Chinese", hides the whole reason for **any** reason containing Han characters in U+4E00–9FA5 and falls back to the localized action title.

The check has only one signal, the Han character range, while **almost every sentence of written Japanese contains Han characters** ("検索", "設定", "連絡先"...; only kana can tell Japanese from Chinese). Result: users with a Japanese UI almost never see the model's step explanations; the more faithfully the model follows the instruction, the more completely the information is lost. Languages other than Japanese are not affected (Korean Hangul and Western scripts are not in the Han range; a Chinese UI always shows the reason).

Both display entry points for the step reason go through `StepRow.text` (ChatViewModel.kt:135): the step row itself and the last-line summary in the collapsed state (`:254`), so hiding eats both at once.

## What Changes

- The "looks like Chinese" check of `shouldHideRawReason` is tightened from "contains Han characters" to "**contains Han characters and contains no kana**" (hiragana U+3040–U+309F, katakana U+30A0–U+30FF): Japanese sentences always mix in kana (particles/inflections), so on this basis they are no longer misjudged.
- Behavior matrix (after the fix):

| UI language | Reason language | Before fix | After fix |
|---|---|---|---|
| ja | Japanese (follows the instruction) | Hidden ✗ | Shown ✓ |
| en and other non-Chinese | Chinese (breaks the rule) | Hidden ✓ | Hidden ✓ (original purpose kept) |
| en and other non-Chinese | Japanese (breaks the rule) | Hidden | Shown (a rare corner case; showing loses less information than discarding) |
| zh (Simplified/Traditional) | Any | Shown ✓ | Shown ✓ (unchanged) |

- The remaining limitation is recorded plainly: short Japanese strings of pure Han characters with no kana (such as "設定確認") still cannot be told apart from Chinese and stay hidden; such reasons are rare and the fallback title is already localized.

## Capabilities

### New Capabilities

- `step-reason-language`: under a non-Chinese UI, a step reason is hidden and falls back to the localized title only when it "looks like Chinese (contains Han characters and contains no kana)"; text containing kana (Japanese) is no longer misjudged as Chinese.

### Modified Capabilities

(None: the hide-and-fall-back behavior of `StepRow` was newly introduced by #765 with v0.1.50, and there is no earlier existing spec.)

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
