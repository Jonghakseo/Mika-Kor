## ADDED Requirements

### Requirement: a non-Chinese UI only hides step reasons that "look like Chinese"

When the UI language is not Chinese, a step reason written by the model is hidden as a whole and falls back to the localized action title only when it is judged to "look like Chinese", that is, it **contains CJK Han characters (U+4E00–U+9FA5) and contains no kana (U+3040–U+30FF)**; text containing kana is treated as Japanese and shown as usual. When the UI language is Chinese (Simplified/Traditional), no reason is hidden.

#### Scenario: Japanese UI shows Japanese reasons
- **WHEN** the UI language is Japanese and a step's reason is "検索ボタンをタップして連絡先を探す" (contains both Han characters and kana)
- **THEN** the step shows this reason in the step row and in the collapsed-state summary, without falling back to the localized title

#### Scenario: non-Chinese UI still hides Chinese reasons
- **WHEN** the UI language is English and a step's reason is "点击搜索按钮查找联系人" (contains Han characters, no kana)
- **THEN** the step falls back to the localized action title (such as Tap · WeChat) and does not show the original reason

#### Scenario: Chinese UI hides no reason
- **WHEN** the UI language is Simplified or Traditional Chinese, and the reason is in any language
- **THEN** the original reason is always shown (existing behavior unchanged)

#### Scenario: text of pure Han characters with no kana is still treated as Chinese
- **WHEN** the UI language is not Chinese and the reason is "設定確認" (has Han characters, no kana, cannot be told apart from Chinese)
- **THEN** keep hiding and falling back (a remaining limitation kept and stated plainly; such reasons are rare)

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
