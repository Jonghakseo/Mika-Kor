# #638 locked pause stuck: verification evidence

## Unit tests (proof of the fix)

`./gradlew :core:test :core:cliTest :app:testDebugUnitTest` all green (2026-11-16).
All five `LockStateTest` cases pass, among them:

- `screenOnAndUnlockSeenWithoutAnyBroadcast` (new, minimal reproduction of #638): starting from screen off and locked,
  not a single SCREEN_ON / USER_PRESENT arrives, polling keeps reading while the screen is off (`reads > dark`),
  and after the system state changes to screen on + unlocked the gate lets the task through within two ticks. The old code fails at the first step of this case
  (the screen-off snapshot interactive=false blocks polling, so reads does not grow).
- `staleLockedHealsOnSubscribe` (new): rereads immediately when the subscription starts, so a missed unlock does not have to wait for the first 500ms.
- `unlockSeenWithoutAnotherBroadcast` (reworked): the "no reads while the screen is off" assertion is removed; when USER_PRESENT arrives first
  but the device is still locked, polling continues and only lets the task through once deviceLocked=false.
- `unlockSeenWhenKeyguardClearsBeforeDevice`, `noReadsWithoutSubscribers` (existing, no regression).

## Real-device regression (proof of no regression)

Huawei Mate X2 (TET-AN50, HarmonyOS 4.2 / API 31), debug build of this branch, real model glm-5.3-flash,
task injected through the "Computer connection" API (run 20261116-090428-bdn5xo):

1. When the task was created the phone's screen was off (turned off with the power button, before the PIN lock delay) → about 10 seconds later the task API status was `paused`
   which shows that the path of pausing on screen off as "locked" works (`!interactive` judgment, not touched by the change).
2. Power button turns the screen on → the task API status goes back to `running`, with no manual intervention at all;
   in `dumpsys window` the focused window is `com.android.settings.HWSettings`; after resuming, the task really did keep operating the phone
   (the first few steps in events.jsonl open Settings). **Screen-off pause → automatic continue on screen on, the chain is complete.**
3. After that the task kept retrying on the "go back to the home screen" step (navigation bar lookup failed, shell command rejected), a model capability problem,
   unrelated to this change; cancelled once the verification goal was met (`run-090428-events.jsonl` kept in full).

Limitation: this phone has a PIN lock and adb cannot unlock it, so the end-to-end chain "lock screen → enter PIN to unlock → continue automatically" cannot be completed on this phone
(on this ROM a brief screen off did not trigger the PIN keyguard; what was measured above is the screen-off/screen-on variant); that scenario is
covered deterministically by `screenOnAndUnlockSeenWithoutAnyBroadcast` with a virtual clock (resumes even when all broadcasts are lost).

Screenshot `01-task-running-after-resume.png`: the chat screen with the task running again after resuming (the state is judged by the API/event stream).

## Process notes

- During verification a pitfall in this phone's test environment was found and fixed along the way: when swapping providers.json in the app for experiments, the app
  rewrites provider-keys.json while running and drops provider keys that are not in the current configuration; **when swapping providers, always back up/restore
  provider-keys.json together with it**, otherwise the real model channel reports "API key invalid".
  (This pitfall is unrelated to this PR and has been recorded in the local AGENTS.md workflow.)

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
