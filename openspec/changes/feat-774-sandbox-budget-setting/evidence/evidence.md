# Evidence timeline (real device: Huawei Mate X2, TET-AN50, API 31, 2026-11-21)

| Time | Action | Result |
|---|---|---|
| 17:32 | `./gradlew :app:assembleDebug` builds the debug package with the change | BUILD SUCCESSFUL |
| 17:33 | Check before installing: the latest run record is from 2026-11-20 (no active task), and a screenshot confirms the foreground is the empty chat home page | Safe to operate |
| 17:33 | `adb install -r app-debug.apk` | Success; the first launch shows the "Language" prompt, tapped "Not now" to keep the existing setting |
| 17:34 | Sidebar > Settings > Task running | The new row "Sandbox time limit per task" appears after "Time limit for scheduled tasks", with the default value **30 minutes** (screenshot 01) |
| 17:34 | Tap that row | Dialog title + description text + four single-choice levels: 30 / 60 / 120 / 240 minutes (screenshot 02) |
| 17:35 | Pick "240 minutes" | The row value is written back as **240 minutes** (screenshot 03); `run-as … cat shared_prefs/feature_flags.xml` shows `sandbox_budget_limit_minutes" value="240"` |
| 17:36 | Pick "30 minutes" again | prefs back to `value="30"`, the device is restored to its default state, left settings |

Unchanged default behavior and the guard math (when refusal happens for the default/custom levels, the minutes in the message, capTimeout clamping) are covered by `SandboxGuardTest` (core, 5 cases) and `FeatureFlagsSandboxBudgetTest` (app, 1 case); the full local run of the four test groups is below.

## Local tests (2026-11-21)

- `./gradlew :core:test`: all green (including the 5 new SandboxGuardTest cases)
- `./gradlew :core:cliTest`: OK
- `python3 -m unittest discover -s tools/i18n`: 12 cases OK; `python3 tools/i18n/translations.py check`: 3718 resources / 12 languages pass
- `python3 -m unittest discover -s tools -p 'test_pull_logs.py'`: OK
- `./gradlew :app:testDebugUnitTest`: all green (in the first round, TerminalHubTest.deletingProjectClosesSharedProjectTerminal had a one-off 15s timeout flake; rerunning it alone and rerunning the whole group were both green, unrelated to this change: that case's budget, raised from 2s to 15s, is a timing-sensitive item the maintainer just adjusted in 3b513b1e)
- `./gradlew :app:assembleDebug :app:compileDebugAndroidTestKotlin` (what the CI app group consists of): pass
- `./gradlew :core:relayTest` (Go group): BUILD SUCCESSFUL

## Device cases

Not run (this change involves no device cases; instrumentation on this phone is unusable because the accessibility service binding hangs, see AGENTS.md: this ROM state was verified over two rounds in a row, only a reboot clears it, and adb cannot get past the PIN lock).

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
