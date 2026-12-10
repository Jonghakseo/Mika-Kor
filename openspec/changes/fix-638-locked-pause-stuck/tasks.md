# Tasks: LockState polling self-heal (#638)

## 1. Implementation

- [x] 1.1 `DeviceStateWatcher.kt`: change the `LockState` polling guard from `last.interactive && last.locked` to `last.locked`;
      when a subscription starts (watched becomes true), `refresh()` once immediately before entering the polling loop
- [x] 1.2 Rewrite the comments of `LockState` / `Reading`: delete the old convention "do not read while the screen is off, wait for SCREEN_ON",
      state "re-read whenever locked, broadcasts are only a speed-up signal", and cite #638 (consistent with the #590/#627 comment style)

## 2. Tests

- [x] 2.1 Rework `LockStateTest.unlockSeenWithoutAnotherBroadcast`: also read while the screen is off;
      change the assertion to "with all broadcasts lost, polling sees the two steps screen on -> unlocked, and the gate lets the task through"
- [x] 2.2 Add `LockStateTest.screenOnAndUnlockSeenWithoutAnyBroadcast`:
      starting from screen off and locked, without calling refresh() even once, the gate lets the task through within two ticks (minimal reproduction of #638)
- [x] 2.3 Add `LockStateTest.staleLockedHealsOnSubscribe`: re-read as soon as the subscription starts, and an expired "locked" is corrected right then
- [x] 2.4 Re-check that existing cases do not regress: `unlockSeenWhenKeyguardClearsBeforeDevice`, `noReadsWithoutSubscribers`

## 3. Verification and delivery

- [x] 3.1 Full local unit tests: `./gradlew :core:test :core:cliTest :app:testDebugUnitTest` all green
- [x] 3.2 Build a debug package and install it on a real device: regression-check that the lock-screen pause path still works (screen off during a task -> the "Waiting for you to unlock" banner appears),
      with screenshots saved as evidence in evidence/
- [x] 3.3 Persist the evidence to evidence/ (timeline + screenshots), noting that automatic resume after unlocking is covered by unit tests
      (this phone's PIN lock cannot be unlocked via adb, so an end-to-end unlock is not possible; stated plainly in the PR)
- [ ] 3.4 Commit, push to the fork, open a PR linked to #638, with the body covering the root cause, the fix, test results and the limitations

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
