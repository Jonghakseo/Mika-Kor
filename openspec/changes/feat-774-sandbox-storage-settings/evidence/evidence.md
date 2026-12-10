# On-device walkthrough evidence: sandbox storage level settings (#774 follow-up)

Device: Huawei Mate X2 (TET-AN50, API 31); package: app-debug.apk (built from this branch, based on main 3ad11d66).
Confirmed before the walkthrough: phone not locked, Mika on the home project list, no task running (screenshot 2026-11-22 07:28 kept in /tmp, not committed).

## Timeline (2026-11-22 07:29–07:32)

| Time | Step | Result |
|---|---|---|
| 07:29 | After `adb install -r app-debug.apk`, go to Settings > Task running | Two new settings rows appear: "Per-file upload limit = 200 MB" and "Per-workspace storage limit = 4 GB", matching the default levels → `01-defaults-200mb-4gb.png` |
| 07:30 | Tap "Per-file upload limit" | Dialog with four levels 200/512/1024/2048 MB; the subtitle states the scope and the default value → `02-attachment-dialog-tiers.png` |
| 07:30 | Select 1024 MB | Row value updates to "1024 MB" → `03-attachment-1024mb-set.png` |
| 07:31 | Tap "Per-workspace storage limit" | Dialog with four levels 4/8/16/32 GB → `04-workspace-dialog-tiers.png` |
| 07:31 | Select 16 GB | Row value updates to "16 GB" → `05-workspace-16gb-set.png` |
| 07:31 | `run-as … cat shared_prefs/feature_flags.xml` | `attachment_file_limit_mb=1024` and `workspace_limit_gb=16` persisted to disk |
| 07:32 | Restore the two rows to 200 MB / 4 GB | Row values and prefs both back to the defaults (`attachment_file_limit_mb=200`, `workspace_limit_gb=4`) → `06-restored-defaults.png` |

## Conclusion

- Zero change to default behavior: when not set, the two rows show 200 MB / 4 GB, matching the previously hardcoded values.
- Level selection, row value display, prefs persistence and restoring the defaults all work end to end (the row value display is behavioral evidence that the app reads prefs, not relying on reading values off screenshots).
- The device is the user's everyday phone; no task ran during the walkthrough and no other app was touched.

Local tests: `:core:test` `:core:cliTest` `:app:testDebugUnitTest` `relayTest` (Go) all green;
`python3 -m unittest discover -s tools/i18n`, `translations.py check` (3916 resources × 12 languages),
`test_pull_logs.py`, `:app:assembleDebug`, `:app:compileDebugAndroidTestKotlin` passed.
Device tests (connectedDebugAndroidTest) were not run, as usual (the accessibility service binding on this phone's ROM hangs, see AGENTS.md).

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
