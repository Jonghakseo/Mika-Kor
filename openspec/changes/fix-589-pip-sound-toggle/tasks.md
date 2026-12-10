## 1. Mute ledger (AppMuter)

- [x] 1.1 `AppMuter` adds `muteAgain(packageName, user): Boolean` (calls `audio.mute` directly, moves the key from `unmuted` back to `muted` and clears it out of `early`; on failure it stays in `unmuted` so it can be retried), and exposes the `unmuted` set as a `StateFlow<Set<String>>` (updated on `unmute`/`muteAgain`)
- [x] 1.2 `AppMuterTest` adds cases: muting again after turning sound back on returns to automatic management, after muting again `restoreAll` still restores from the ledger, a failed mute-again keeps it retryable, the `userUnmuted` flow updates with the operations

## 2. Task and takeover routing (TaskRun / Takeover)

- [x] 2.1 `TakeoverPort` adds `muteAgain(packageName)` (the TaskRun anonymous implementation calls `p.audio.muteAgain` directly), `Takeover` adds a symmetric `muteBack(): Boolean`
- [x] 2.2 `TaskRun.unmute()` becomes `togglePipSound()`: target key ∈ `unmuted` → take the "mute again" path (during takeover through `Takeover.muteBack()`, otherwise `p.audio.muteAgain`), otherwise keep the existing turn-sound-back-on path
- [x] 2.3 `TaskRun` exposes `pipSoundOn: StateFlow<Boolean>` (`combine` of the target app flow and the `userUnmuted` flow; during takeover the taken-over package wins), and TaskService provides it publicly for the task being shown

## 3. Small view UI and strings

- [x] 3.1 Make the `AgentPip` sound button stateful: a `soundOn: Boolean` parameter, when the sound is back on the icon/label is "Turn sound off" (`pip_mute`), a tap calls `onToggleSound`; ChatViewModel/ChatScreen/MainActivity wired the same way as `frames`/`pipInput`
- [x] 3.2 Add the `pip_mute` string and sync it to 8 language directories (values, zh, b+zh+Hant, ko, fa, in, ar, pt)

## 4. Verification

- [x] 4.1 `./gradlew :app:testDebugUnitTest` (the new AppMuter cases and the existing ones all green) + `:app:assembleDebug` build
- [x] 4.2 Real-device verification: the task mutes automatically → turn sound back on from the small view → press again to mute it back (appops/dumpsys evidence) → restored at the finish; screenshots and timeline saved in `openspec/changes/fix-589-pip-sound-toggle/evidence/`

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
