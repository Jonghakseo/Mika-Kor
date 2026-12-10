## 1. Open path guard

- [x] 1.1 `CapsuleCardContent.kt`: add `runOverlayOpen(reduceMotion, animate)` (`withTimeoutOrNull((CARD_IN_MS * scale) + OPEN_GRACE_MS)`, scale taken from MotionDurationScale, `coerceAtMost(10f)`), and put the whole open branch of `OverlayMotion` (SETTLE wait, `opened()`, `animateTo`) under the guard; on timeout `snapTo(1f)` and call `opened()` afterwards, with `openedCalled` ensuring it happens exactly once; behavior of the animations-off branch unchanged
- [x] 1.2 Confirm that the edge window `CapsuleOverlay` (always `open = true`) benefits automatically through the same composable, with no change at call sites

## 2. Unit tests

- [x] 2.1 Add four `runOverlayOpen` scenarios to `OverlayMotionTest`: normal completion is not cut short by the catch-all, reduceMotion returns immediately, missing frames (`awaitCancellation`) settle after the timeout, and the slow-motion multiplier is scaled (a very large multiplier is capped at 10x)

## 3. Real-device evidence (Huawei Mate X2 / HarmonyOS 4.2)

- [ ] 3.1 The existing `CapsuleWindowDeviceTest.closedCardLeavesNoPixelsBehind` passes after the change (close leftover-frame regression); **blocked**: on this phone the accessibility binding gets stuck after the instrumentation force-stop (Binding pending, no more retries; a reboot would clear it but the PIN lock cannot be unlocked over adb), so neither device test case gets to its assertions; see evidence.md for details
- [ ] 3.2 Add an open-state geometry assertion to `CapsuleWindowDeviceTest`: after the card is opened, the bounds of the `capsule-card` node are within the screen, the left and right margins are symmetric (centering tolerance), and the height is not below the expected lower bound for that level; run on a real device with screenshots kept. The test case is written and compiles; blocked on this phone as above, waiting to be run on a device with a working accessibility environment
- [x] 3.3 Evidence persisted to `evidence/`: timeline + screenshots (whether they are published with the PR is up to the user). The timeline and unit test results are persisted; there are no real-device screenshots because the test case could not be run
- [x] 3.4 (Found during implementation) Fix the test infrastructure bug where `DeviceSupport.rebindAccessibility()` only accepts the full component name, which does not match the short form the app writes itself (`PermissionCommands.accessibilityService`), so the rebind was skipped

## 4. Build and wrap-up

- [x] 4.1 `./gradlew :app:testDebugUnitTest` (full) and `:app:assembleDebug` pass
- [x] 4.2 Commit (commit message in Chinese), push to the fork, open a PR linked to #323 with the measured evidence on its first screen; state truthfully that the original frame stall could not be reproduced and that the guard is proven by unit tests and the code path (PR #621)

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
