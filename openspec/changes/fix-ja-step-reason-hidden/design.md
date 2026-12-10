## Context

`StepRow.shouldHideRawReason` (app/src/main/java/com/wangzan101/mika/chat/ui/ChatViewModel.kt) is a pure-function check introduced by #765 (v0.1.50): non-Chinese UI + the reason contains Han characters -> hide. Its callers `StepRow.text` and the last-line summary in the collapsed state both rely on it. The existing unit test `StepRowLanguageTest` (app/src/test/.../ui/StepRowLanguageTest.kt) covers scenarios such as hiding Chinese under an en UI and not hiding under a zh UI, by injecting the `isChineseLocale` parameter.

## Goals / Non-Goals

- Goal: under a Japanese UI, a Japanese reason written as instructed is no longer misjudged as Chinese and hidden; the original purpose of hiding Chinese reasons that break the rule under a non-Chinese UI stays unchanged.
- Non-Goal: no "per-UI-language allowlist" (such as letting everything through under a ja UI); no translation; no changes to `languageDirective` or the prompt side.

## Decisions

- **Tighten the check to "contains Han characters and contains no kana"** (kana is the single range `\u3040`–`\u30ff`, covering both the hiragana and katakana blocks), instead of a special case by UI language:
  - kana is the only reliable character-level signal to tell Japanese from Chinese, and it does not depend on the UI language;
  - a special case that lets things through under a ja UI would also let through Japanese reasons that break the rule under an en UI; the rule would be more convoluted and still would not solve the real question of "what language is this text".
- The remaining limitation (Japanese strings of pure Han characters with no kana are still hidden) is accepted and recorded plainly in the proposal/spec: they cannot be told apart at the character level, and the fallback title is already localized, so the information loss is limited.
- Fix the implicit global dependency in the default parameter along the way? **No.** `isChineseLocale: Boolean = uiLocale().language == "zh"` depends on `UiText.source` (a stub is already injected in the unit tests); keep it as it is, for the smallest change surface.

## Risks / Trade-offs

- The model breaks the rule and writes Japanese under an en UI (hidden before, shown after the fix): showing a foreign language loses less information than discarding the model's explanation, and this scenario is far rarer than the main path under a ja UI.
- A Chinese reason that quotes a single kana character (such as "ナ" inside a Chinese sentence) would be judged as Japanese and shown: natural Chinese text contains no kana, so this exists only in theory.

## Migration Plan

No state migration; the behavior takes effect directly with the next release. Historical steps already being displayed are not affected (display is computed at read time).

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
