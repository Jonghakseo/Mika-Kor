# #589 real-device verification timeline (Huawei Mate X2, HarmonyOS 4.2, API 31)

## Environment

- Build branch `fix/589-pip-sound-toggle` @ 143e6576 (22 files +171/−25, includes all fixes), debug build installed on the real device.
- The task was submitted through the USB connection channel `POST /api/v1/tasks`: **Open Huawei Music, play the daily recommended songs, keep playing and don't stop** (run `28846183-…`).
- The sound toggle was triggered through a temporary debug-only broadcast calling `TaskRun.togglePipSound()` (the same entry point as the pip button; the temporary code was removed after verification and does not go into the PR).

**Why a broadcast instead of tapping the button**: while the task operates an app on the virtual display, the system input focus is held by the virtual display (`mFocusedWindow=com.huawei.music`, display 94), so every `adb shell input tap` is routed into the virtual display and the overlay of the Mika window on the main screen does not receive the injection; `input` has no `--display` parameter (API 31), and `sendevent` is rejected by the ROM (Permission denied). This is an environment limitation of this device, unrelated to the fix itself; the button tap chain (`AgentPip` → `ChatViewModel.togglePipSound` → `togglePipSoundIn` → `TaskRun.togglePipSound`) is covered by `ChatViewModelTest`.

## appops timeline (PLAY_AUDIO of com.huawei.music)

| Moment | Action | appops | Conclusion |
| --- | --- | --- | --- |
| T0 | Task opens Huawei Music (automatic mute takes effect) | `ignore` | Precondition holds |
| T1 | Trigger the sound toggle (1st time, should turn sound back on) | `Default mode: allow` | Sound back on ✓ |
| T2 | Trigger the sound toggle (2nd time, should mute again) | `ignore` | **Reverse mute ✓** |
| T3 | Trigger the sound toggle (3rd time, should turn sound back on again) | `Default mode: allow` | Repeatable ✓ |
| T4 | Cancel the task, `restoreAll` at the finish | `Default mode: allow` | Restored at finish ✓ |

logcat shows no `could not restore/mute again` failure log throughout.

Another independent task (`c2d97c75-…`, opening Huawei Music and staying on its home page) likewise verified the T0 automatic mute (`ignore`) and the T4 restore at finish (`allow`).

## Unit tests

- `AppMuterTest` adds four cases: muting again after turning sound back on returns to automatic management and the finish still restores; muting again mutes the app even when it is visible on the main screen (explicit intent takes priority); a failed mute-again keeps the turned-back-on state so it can be retried; the `userUnmuted` flow updates with the operations.
- `./gradlew :app:testDebugUnitTest :app:assembleDebug` all green; `:core:test` all green (core not touched).

## Screenshots (kept locally, not published with the PR)

- `mika-pip2.png`: the expanded small view while the task runs, with the "Turn sound back on" button at the top left (behavior before the change: pressing once turns sound back on, pressing again has no effect).
- `mika-tk2.png`: the preview expanded automatically while waiting for takeover (this layout has no control buttons; used for orientation during verification).
- `evidence-running.png`: the main screen state during verification.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
